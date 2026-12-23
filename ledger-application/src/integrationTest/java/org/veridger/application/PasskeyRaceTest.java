// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.IssuedCode;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.OwnerIdentity;

/**
 * PSK-RACE-01 and PSK-RACE-02: two owner operations on the passkeys that run at the same time (two revocations, two codes, two
 * registrations). The two meet deterministically, with
 * the lock of the database and not the clock: a second connection holds the row of the counter {@code OWNER_AUDIT}, which
 * every one of these operations needs (for its audit row), the two operations are started and waited for in
 * {@code pg_stat_activity}, and the second connection commits. An operation that checked first and locked later has then
 * done its check on the state that the other one has not yet committed.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class PasskeyRaceTest {

    private static final OwnerIdentity CLI = OwnerIdentity.of("cli:owner");
    private static final OwnerIdentity WEB = OwnerIdentity.of("passkey:owner");
    private static final String USER = "dXNlci1oYW5kbGU";

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static NewPasskey passkey(String label) {
        String id = UUID.randomUUID().toString().replace("-", "");
        return new NewPasskey(id, USER, b64("cose-key-" + id), 0, 1, 0, 0, "internal", b64("attestation-" + id), label);
    }

    /**
     * The reset of the owner (no live passkey) and then {@code count} live passkeys, as an installation from before the
     * one-passkey rule holds them (the service refuses to register a second one); their credential ids.
     */
    private static List<String> livePasskeys(Scenario s, int count) {
        PasskeyService service = s.bean(PasskeyService.class);
        service.issueCode(CLI, true);
        List<NewPasskey> made = java.util.stream.IntStream.range(0, count).mapToObj(i -> passkey("key" + i)).toList();
        made.forEach(key -> LegacyPasskeys.insert(s, key));
        return made.stream().map(NewPasskey::credentialId).toList();
    }

    /** Runs the two calls while a second connection holds the audit counter, and returns what each of them ended with. */
    private static List<@Nullable Throwable> runTogether(Scenario s, Runnable first, Runnable second) throws Exception {
        HeldTransaction<Integer> holder = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
        holder.awaitHeld();
        Future<Boolean> one = Parallel.start(() -> {
            first.run();
            return Boolean.TRUE;
        });
        Future<Boolean> two = Parallel.start(() -> {
            second.run();
            return Boolean.TRUE;
        });
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10)).until(() -> s.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND wait_event_type = 'Lock'").query(Long.class).single() >= 2);
        holder.release();
        return java.util.Arrays.asList(failure(one), failure(two));
    }

    /** The failure of a finished call, or null. */
    private static @Nullable Throwable failure(Future<?> call) throws Exception {
        try {
            call.get(60, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8471")
    @Test
    @DisplayName("two passkeys revoked at the same time leave one live; the other revocation is PASSKEY_LAST_KEY")
    void theLastPasskeyIsKeptWhenTwoAreRevokedTogether(Scenario s) throws Exception {
        PasskeyService service = s.bean(PasskeyService.class);
        List<String> keys = livePasskeys(s, 2);

        List<@Nullable Throwable> ended = runTogether(s, () -> service.revoke(keys.getFirst(), null, WEB),
                () -> service.revoke(keys.get(1), null, WEB));

        assertThat(service.live()).as("the last live passkey is never closed").hasSize(1);
        assertThat(ended).filteredOn(Objects::isNull).hasSize(1);
        assertThat(ended).filteredOn(Objects::nonNull).singleElement().isInstanceOfSatisfying(
                AdminException.class, e -> assertThat(e.code()).isEqualTo(AdminCode.PASSKEY_LAST_KEY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8472")
    @Test
    @DisplayName("one passkey revoked twice at the same time is revoked once; the other call is NOT_FOUND, not a duplicate key")
    void theSamePasskeyRevokedTwiceIsRevokedOnce(Scenario s) throws Exception {
        PasskeyService service = s.bean(PasskeyService.class);
        List<String> keys = livePasskeys(s, 3);

        List<@Nullable Throwable> ended = runTogether(s, () -> service.revoke(keys.getFirst(), null, WEB),
                () -> service.revoke(keys.getFirst(), null, WEB));

        assertThat(service.live()).hasSize(2);
        assertThat(ended).filteredOn(Objects::isNull).hasSize(1);
        assertThat(ended).filteredOn(Objects::nonNull).singleElement().isInstanceOfSatisfying(
                LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8473")
    @Test
    @DisplayName("two codes asked for at the same time leave one code that can be spent: the later one ends the earlier")
    void aNewCodeEndsTheEarlierOneWhenTwoAreAskedForTogether(Scenario s) throws Exception {
        PasskeyService service = s.bean(PasskeyService.class);
        livePasskeys(s, 0);
        IssuedCode[] issued = new IssuedCode[2];

        runTogether(s, () -> issued[0] = service.issueCode(CLI, false), () -> issued[1] = service.issueCode(CLI, false));

        long spendable = Stream.of(issued[0], issued[1]).filter(code -> {
            try {
                service.spendCode(code.code());
                return true;
            } catch (AdminException e) {
                return false;
            }
        }).count();
        assertThat(spendable).as("one code is open at a time").isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8474")
    @Test
    @DisplayName("PSK-RACE-01 / PSK-RACE-02: two passkeys registered at the same time leave one live: the other registration is PASSKEY_ALREADY_REGISTERED and leaves no row of its own")
    void onlyOnePasskeyIsLiveWhenTwoAreRegisteredTogether(Scenario s) throws Exception {
        PasskeyService service = s.bean(PasskeyService.class);
        livePasskeys(s, 0);
        NewPasskey a = passkey("a");
        NewPasskey b = passkey("b");
        int audits = s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PASSKEY_REGISTERED'")
                .query(Integer.class).single();

        List<@Nullable Throwable> ended = runTogether(s, () -> service.save(a, WEB), () -> service.save(b, WEB));

        assertThat(service.live()).as("one passkey is live, never two").hasSize(1);
        assertThat(ended).filteredOn(Objects::isNull).hasSize(1);
        assertThat(ended).filteredOn(Objects::nonNull).singleElement().isInstanceOfSatisfying(
                AdminException.class, e -> assertThat(e.code()).isEqualTo(AdminCode.PASSKEY_ALREADY_REGISTERED));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_passkey WHERE credential_id IN (:a, :b)")
                .param("a", a.credentialId()).param("b", b.credentialId()).query(Integer.class).single())
                .as("the refused registration left no credential row").isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PASSKEY_REGISTERED'")
                .query(Integer.class).single()).as("and no audit row").isEqualTo(audits + 1);
    }
}
