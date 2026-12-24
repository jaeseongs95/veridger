// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.IssuedCode;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.HeldTransaction.Met;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.value.OwnerIdentity;

/**
 * PSK-RACE-01 and PSK-RACE-02: two owner operations on the passkeys that run at the same time (two revocations, two codes, two
 * registrations). The two meet deterministically, with
 * the lock of the database and not the clock: a second connection holds the row of the counter {@code OWNER_AUDIT}, which
 * every one of these operations needs (for its audit row), the first operation is started and waits for it, the other one is
 * started and waits for the first, and the second connection commits. An operation that checked first and locked later has then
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
    private static List<String> livePasskeys(LedgerAppContext ctx, int count) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        service.issueCode(CLI, true);
        List<NewPasskey> made = java.util.stream.IntStream.range(0, count).mapToObj(i -> passkey("key" + i)).toList();
        made.forEach(key -> LegacyPasskeys.insert(ctx, key));
        return made.stream().map(NewPasskey::credentialId).toList();
    }

    /** Runs the two calls while a second connection holds the audit counter, the second one queued behind the first. */
    private static <A, B> Met<A, B> runTogether(LedgerAppContext ctx, Callable<A> first, Callable<B> second) throws Exception {
        return HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update())
                .commitBeforeBoth(first, second);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8471")
    @Test
    @DisplayName("two passkeys revoked at the same time leave one live; the other revocation is PASSKEY_LAST_KEY")
    void theLastPasskeyIsKeptWhenTwoAreRevokedTogether(LedgerAppContext ctx) throws Exception {
        PasskeyService service = ctx.bean(PasskeyService.class);
        List<String> keys = livePasskeys(ctx, 2);

        Met<Optional<ErrorCode>, Optional<ErrorCode>> ended = runTogether(ctx,
                () -> Expect.outcome(() -> service.revoke(keys.getFirst(), null, WEB)),
                () -> Expect.outcome(() -> service.revoke(keys.get(1), null, WEB)));

        assertThat(service.live()).as("the last live passkey is never closed").hasSize(1);
        assertThat(ended.first()).isEmpty();
        assertThat(ended.second()).contains(AdminCode.PASSKEY_LAST_KEY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8472")
    @Test
    @DisplayName("one passkey revoked twice at the same time is revoked once; the other call is NOT_FOUND, not a duplicate key")
    void theSamePasskeyRevokedTwiceIsRevokedOnce(LedgerAppContext ctx) throws Exception {
        PasskeyService service = ctx.bean(PasskeyService.class);
        List<String> keys = livePasskeys(ctx, 3);

        Met<Optional<ErrorCode>, Optional<ErrorCode>> ended = runTogether(ctx,
                () -> Expect.outcome(() -> service.revoke(keys.getFirst(), null, WEB)),
                () -> Expect.outcome(() -> service.revoke(keys.getFirst(), null, WEB)));

        assertThat(service.live()).hasSize(2);
        assertThat(ended.first()).isEmpty();
        assertThat(ended.second()).contains(LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8473")
    @Test
    @DisplayName("two codes asked for at the same time leave one code that can be spent: the later one ends the earlier")
    void aNewCodeEndsTheEarlierOneWhenTwoAreAskedForTogether(LedgerAppContext ctx) throws Exception {
        PasskeyService service = ctx.bean(PasskeyService.class);
        livePasskeys(ctx, 0);

        Met<IssuedCode, IssuedCode> issued = runTogether(ctx, () -> service.issueCode(CLI, false),
                () -> service.issueCode(CLI, false));

        Expect.fails(() -> service.spendCode(issued.first().code()), AdminCode.PASSKEY_CODE_INVALID);
        assertThat(Expect.outcome(() -> service.spendCode(issued.second().code()))).as("the later code is open").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8474")
    @Test
    @DisplayName("PSK-RACE-01 / PSK-RACE-02: two passkeys registered at the same time leave one live: the other registration is PASSKEY_ALREADY_REGISTERED and leaves no row of its own")
    void onlyOnePasskeyIsLiveWhenTwoAreRegisteredTogether(LedgerAppContext ctx) throws Exception {
        PasskeyService service = ctx.bean(PasskeyService.class);
        livePasskeys(ctx, 0);
        NewPasskey a = passkey("a");
        NewPasskey b = passkey("b");
        int audits = ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PASSKEY_REGISTERED'")
                .query(Integer.class).single();

        Met<Optional<ErrorCode>, Optional<ErrorCode>> ended = runTogether(ctx,
                () -> Expect.outcome(() -> service.save(a, WEB)), () -> Expect.outcome(() -> service.save(b, WEB)));

        assertThat(service.live()).as("one passkey is live, never two").hasSize(1);
        assertThat(ended.first()).isEmpty();
        assertThat(ended.second()).contains(AdminCode.PASSKEY_ALREADY_REGISTERED);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_passkey WHERE credential_id IN (:a, :b)")
                .param("a", a.credentialId()).param("b", b.credentialId()).query(Integer.class).single())
                .as("the refused registration left no credential row").isEqualTo(1);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PASSKEY_REGISTERED'")
                .query(Integer.class).single()).as("and no audit row").isEqualTo(audits + 1);
    }
}
