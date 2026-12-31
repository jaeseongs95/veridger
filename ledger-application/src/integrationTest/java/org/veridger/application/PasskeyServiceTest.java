// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.IssuedCode;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.PasskeyUser;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.StoredRows;

/**
 * Passkey service contract: the one-time code, its spending, the reset from the owner's shell, the
 * storage of a passkey (append-only history), the one live passkey (a second registration and a code for it are refused),
 * the closing of a passkey by a revocation row, the one owner entity and the audit rows, on the PostgreSQL of the test PC.
 * An installation made before the one-passkey rule can hold several live passkeys: {@link LegacyPasskeys} writes them. The passkeys are one set per database: every test starts from the reset of that set (a
 * code issued with the removal of the existing passkeys), which is itself the operation under test in PSK-SVC-04.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ)
class PasskeyServiceTest {

    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final SignInBinding TOKEN = new SignInBinding(AdminSignInMethod.TOKEN, "1e".repeat(32));
    private static final OwnerIdentity CLI = OwnerIdentity.of("cli:owner");
    private static final OwnerIdentity WEB = OwnerIdentity.of("passkey:owner");
    private static final String USER = "dXNlci1oYW5kbGU";

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static NewPasskey passkey(String label) {
        String id = UUID.randomUUID().toString().replace("-", "");
        return new NewPasskey(id, USER, b64("cose-key-" + id), 0, 1, 0, 0, "internal,hybrid", b64("attestation-" + id),
                label);
    }

    /** An empty set of passkeys and a fresh code (the reset the owner runs from the shell). */
    private static IssuedCode reset(LedgerAppContext ctx) {
        return ctx.bean(PasskeyService.class).issueCode(CLI, true);
    }

    private static List<@Nullable String> audit(LedgerAppContext ctx, String operation) {
        return ctx.jdbc().sql("SELECT actor || ' ' || subject || ' ' || COALESCE(detail, '') FROM owner_audit "
                + "WHERE operation = :operation ORDER BY id DESC").param("operation", operation).query(String.class)
                .list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8475")
    @Test
    @DisplayName("PSK-SVC-01: a code is 20 characters of the alphabet in groups of four, lives 15 minutes and is stored only as its SHA-256")
    void svc01_codeShape(LedgerAppContext ctx) {
        IssuedCode issued = reset(ctx);

        assertThat(issued.code()).matches("[A-HJ-NP-Z2-9]{4}(-[A-HJ-NP-Z2-9]{4}){4}");
        assertThat(issued.expiresAt()).isEqualTo(TestClock.START.plus(Duration.ofMinutes(15)));
        String hash = Sha256.ofText(issued.code().replace("-", "")).hex();
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_passkey_code WHERE code_hash = :hash")
                .param("hash", hash).query(Integer.class).single()).isEqualTo(1);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_passkey_code WHERE code_hash = :code")
                .param("code", issued.code()).query(Integer.class).single()).as("the code itself is never stored")
                .isZero();
        assertThat(reset(ctx).code()).as("every code is another one").isNotEqualTo(issued.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8476")
    @Test
    @DisplayName("PSK-SVC-02: a code is spent once (any letter case, with or without dashes); a missing, unknown, expired or used code is PASSKEY_CODE_INVALID")
    void svc02_spendCode(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        IssuedCode issued = reset(ctx);

        for (@Nullable String code : new @Nullable String[] {null, "", "AAAA-AAAA-AAAA-AAAA-AAAA"}) {
            Expect.fails(() -> service.spendCode(code), AdminCode.PASSKEY_CODE_INVALID);
        }
        service.spendCode(issued.code().replace("-", "").toLowerCase(java.util.Locale.ROOT));
        Expect.fails(() -> service.spendCode(issued.code()), AdminCode.PASSKEY_CODE_INVALID);

        IssuedCode late = reset(ctx);
        ctx.clock().set(TestClock.START.plus(Duration.ofMinutes(15)).plusSeconds(1));
        Expect.fails(() -> service.spendCode(late.code()), AdminCode.PASSKEY_CODE_INVALID);
        ctx.clock().set(TestClock.START);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8477")
    @Test
    @DisplayName("PSK-SVC-03: asking for a new code ends the earlier one that was not used")
    void svc03_aNewCodeReplacesTheEarlierOne(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        IssuedCode first = reset(ctx);
        IssuedCode second = service.issueCode(CLI, false);

        Expect.fails(() -> service.spendCode(first.code()), AdminCode.PASSKEY_CODE_INVALID);
        service.spendCode(second.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8478")
    @Test
    @DisplayName("PSK-SVC-04: a code without the flag is refused while a passkey is live and keeps the live passkeys; with it every live passkey gets a revocation row (PASSKEY_RESET and PASSKEY_CODE_ISSUED rows with the count) and the credential rows stay")
    void svc04_resetNeedsTheFlag(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey one = passkey("one");
        NewPasskey two = passkey("two");
        LegacyPasskeys.insert(ctx, one);
        LegacyPasskeys.insert(ctx, two);
        int resets = audit(ctx, "PASSKEY_RESET").size();

        Expect.fails(() -> service.issueCode(CLI, false), AdminCode.PASSKEY_ALREADY_REGISTERED);

        assertThat(service.live()).as("a refused code touches no passkey").hasSize(2);
        assertThat(audit(ctx, "PASSKEY_RESET")).as("no reset row without the flag").hasSize(resets);

        IssuedCode removed = service.issueCode(CLI, true);

        assertThat(removed.closedPasskeys()).isEqualTo(2);
        assertThat(service.live()).isEmpty();
        assertThat(audit(ctx, "PASSKEY_RESET")).hasSize(resets + 1).first().isEqualTo(CLI.value() + " passkey closed=2");
        assertThat(audit(ctx, "PASSKEY_CODE_ISSUED")).first().asString().startsWith(CLI.value() + " passkey expires=");
        assertThat(rows(ctx, "owner_passkey", one, two)).as("the credential rows are never deleted").isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8479")
    @Test
    @DisplayName("PSK-SVC-05: a passkey is stored with its fingerprint and audit row; a repeat save keeps immutable metadata intact while advancing signatureCount monotonically")
    void svc05_save(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey stored = passkey(" phone ");

        service.save(stored, WEB);
        service.save(new NewPasskey(stored.credentialId(), USER, stored.publicKey(), 9, 0, 1, 1, "", stored.attestationObject(),
                "renamed"), WEB);
        // A lower or equal non-zero counter must be rejected and never regress the stored monotonic signatureCount
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.save(new NewPasskey(stored.credentialId(),
                USER, stored.publicKey(), 5, 0, 1, 1, "", stored.attestationObject(), "renamed-again"), WEB))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("passkey signature count did not advance");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.save(new NewPasskey(stored.credentialId(),
                USER, stored.publicKey(), 9, 0, 1, 1, "", stored.attestationObject(), "renamed-equal"), WEB))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("passkey signature count did not advance");

        assertThat(service.live()).singleElement().satisfies(live -> {
            assertThat(live.credentialId()).isEqualTo(stored.credentialId());
            assertThat(live.label()).isEqualTo("phone");
            assertThat(live.signatureCount()).isEqualTo(9L);
            assertThat(live.uvInitialized()).isEqualTo(1);
            assertThat(live.transports()).isEqualTo("internal,hybrid");
            assertThat(live.registeredBy()).isEqualTo(WEB.value());
            assertThat(live.fingerprint()).isEqualTo(PasskeyService.fingerprint(stored.publicKey()))
                    .matches("[0-9A-F]{4}(-[0-9A-F]{4}){3}");
        });
        assertThat(service.findLive(stored.credentialId())).isPresent();
        assertThat(audit(ctx, "PASSKEY_REGISTERED")).first()
                .isEqualTo(WEB.value() + " " + PasskeyService.fingerprint(stored.publicKey()) + " label=phone");
        assertThat(audit(ctx, "PASSKEY_REGISTERED").stream()
                .filter(row -> row != null && row.contains("renamed")).count()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8480")
    @Test
    @DisplayName("PSK-SVC-06: the last live passkey is not closed (PASSKEY_LAST_KEY); with two, one closes by a revocation row and the audit row says which; an unknown or closed id is NOT_FOUND")
    void svc06_revoke(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey one = passkey("one");
        NewPasskey two = passkey("two");
        service.save(one, WEB);

        Expect.fails(() -> service.revoke(one.credentialId(), null, WEB), AdminCode.PASSKEY_LAST_KEY);
        LegacyPasskeys.insert(ctx, two);
        service.revoke(one.credentialId(), null, WEB);

        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(two.credentialId()));
        assertThat(service.findLive(one.credentialId())).isEmpty();
        assertThat(ctx.jdbc().sql("SELECT revoked_by FROM owner_passkey_revocation WHERE credential_id = :id")
                .param("id", one.credentialId()).query(String.class).single()).isEqualTo(WEB.value());
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_passkey WHERE credential_id = :id")
                .param("id", one.credentialId()).query(Integer.class).single()).as("the credential row stays").isEqualTo(1);
        assertThat(audit(ctx, "PASSKEY_REVOKED")).first().isEqualTo(WEB.value() + " "
                + PasskeyService.fingerprint(one.publicKey()) + " label=one");
        Expect.fails(() -> service.revoke(one.credentialId(), null, WEB), LookupCode.NOT_FOUND);
        Expect.fails(() -> service.revoke("unknown", null, WEB), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8481")
    @Test
    @DisplayName("PSK-SVC-07: there is one owner entity: the second one is left out, and it is found by its handle")
    void svc07_oneOwner(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        if (service.owner().isEmpty()) {
            service.saveOwner(new PasskeyUser(USER, "owner", "Owner"));
        }
        PasskeyUser first = service.owner().orElseThrow();

        service.saveOwner(new PasskeyUser("b3RoZXI", "second", null));

        assertThat(service.owner()).contains(first);
        assertThat(service.ownerById(first.userId())).contains(first);
        assertThat(service.ownerById("b3RoZXI")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8482")
    @Test
    @DisplayName("PSK-SVC-08: too long a label, credential id or key or a negative signature count is refused and stores nothing; a blank label is passkey")
    void svc08_limits(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey base = passkey("x");

        Expect.refused(() -> service.save(new NewPasskey(base.credentialId(), USER, base.publicKey(), 0, 1, 0, 0, "",
                base.attestationObject(), "l".repeat(OwnerPasskey.LABEL_MAX_LENGTH + 1)), WEB), "label",
                ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(OwnerPasskey.LABEL_MAX_LENGTH));
        Expect.refused(() -> service.save(new NewPasskey(base.credentialId(), USER, base.publicKey(), 0, 1, 0, 0, "",
                base.attestationObject(), "pho\u202Ene"), WEB), "label", ValidationReason.CONTAINS_CONTROL_CHAR, "U+202E");
        Expect.refused(() -> service.save(new NewPasskey("c".repeat(OwnerPasskey.CREDENTIAL_ID_MAX_LENGTH + 1), USER,
                base.publicKey(), 0, 1, 0, 0, "", base.attestationObject(), "x"), WEB), "credentialId",
                ValidationReason.MUST_BE_AT_MOST_CHARS, String.valueOf(OwnerPasskey.CREDENTIAL_ID_MAX_LENGTH));
        Expect.refused(() -> service.save(new NewPasskey(base.credentialId(), USER, base.publicKey(), -1, 1, 0, 0, "",
                base.attestationObject(), "x"), WEB), "signature_count", ValidationReason.MUST_NOT_BE_NEGATIVE);
        assertThat(service.live()).isEmpty();

        service.save(new NewPasskey(base.credentialId(), USER, base.publicKey(), 0, 1, 0, 0, "", base.attestationObject(), "  "),
                WEB);
        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.label()).isEqualTo("passkey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8483")
    @Test
    @DisplayName("PSK-SVC-09: the live passkeys are listed oldest first")
    void svc09_order(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey a = passkey("a");
        NewPasskey b = passkey("b");
        ctx.clock().set(TestClock.START);
        LegacyPasskeys.insert(ctx, a);
        ctx.clock().set(TestClock.START.plusSeconds(5));
        LegacyPasskeys.insert(ctx, b);
        ctx.clock().set(TestClock.START);

        assertThat(service.live()).extracting(OwnerPasskey::label).containsExactly("a", "b");
    }

    /** The rows of these credentials in a table of passkeys. */
    private static int rows(LedgerAppContext ctx, String table, NewPasskey... passkeys) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM " + table + " WHERE credential_id IN (:ids)")
                .param("ids", Arrays.stream(passkeys).map(NewPasskey::credentialId).toList()).query(Integer.class).single();
    }

    private static List<@Nullable String> auditedOperations(LedgerAppContext ctx, OwnerIdentity actor) {
        return ctx.jdbc().sql("SELECT operation FROM owner_audit WHERE actor = ? ORDER BY id").param(actor.value())
                .query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8484")
    @Test
    @DisplayName("PSK-SVC-10: with no live passkey one registers; a second registration is PASSKEY_ALREADY_REGISTERED and adds no row (no credential, counter, revocation or audit row), and the first passkey is as it was")
    void svc10_aSecondRegistrationIsRefused(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey first = passkey("first");
        NewPasskey second = passkey("second");
        OwnerIdentity owner = OwnerIdentity.of("passkey:" + UUID.randomUUID());
        service.save(first, owner);

        Expect.fails(() -> service.save(second, owner), AdminCode.PASSKEY_ALREADY_REGISTERED);

        assertThat(rows(ctx, "owner_passkey", second)).isZero();
        assertThat(rows(ctx, "owner_passkey_counter", second)).isZero();
        assertThat(auditedOperations(ctx, owner)).as("the refusal leaves no audit row").containsExactly("PASSKEY_REGISTERED");
        assertThat(rows(ctx, "owner_passkey_revocation", first, second)).isZero();
        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(first.credentialId()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8485")
    @Test
    @DisplayName("PSK-SVC-11: after the passkey is closed (a reset, or a revocation row) a new one registers; a closed credential id is not accepted again")
    void svc11_aClosedPasskeyMakesRoomForANewOne(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey first = passkey("first");
        service.save(first, WEB);

        service.issueCode(CLI, true);
        NewPasskey second = passkey("second");
        service.save(second, WEB);

        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(second.credentialId()));
        ctx.txVoid(() -> ctx.bean(PasskeyRepository.class).revoke(second.credentialId(), WEB.value(), ctx.clock().instant()));
        assertThat(service.live()).isEmpty();
        NewPasskey third = passkey("third");
        service.save(third, WEB);
        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(third.credentialId()));
        assertThatThrownBy(() -> service.save(first, WEB)).as("a closed credential is not made live by a repeat save")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("passkey signature count did not advance");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8486")
    @Test
    @DisplayName("PSK-SVC-12: a code without the flag is refused while a passkey is live (PASSKEY_ALREADY_REGISTERED) and adds no code row and no audit row; with the flag the code is issued; with none live no flag is needed")
    void svc12_aCodeIsNotIssuedForAnOccupiedSlot(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        OwnerIdentity shell = OwnerIdentity.of("cli:" + UUID.randomUUID());
        IssuedCode open = service.issueCode(shell, false);
        service.save(passkey("only"), WEB);

        Expect.fails(() -> service.issueCode(shell, false), AdminCode.PASSKEY_ALREADY_REGISTERED);

        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_passkey_code WHERE issued_by = ?").param(shell.value())
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(auditedOperations(ctx, shell)).containsExactly("PASSKEY_CODE_ISSUED");
        assertThat(service.live()).hasSize(1);
        service.spendCode(open.code());
        IssuedCode removed = service.issueCode(CLI, true);
        assertThat(removed.closedPasskeys()).isEqualTo(1);
        assertThat(service.live()).isEmpty();
        assertThat(service.issueCode(CLI, false).closedPasskeys()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8487")
    @Test
    @DisplayName("PSK-SVC-13: an installation that holds two live passkeys keeps both (both are found), a new registration is refused, one of the two can be closed, and still no registration while one is live")
    void svc13_anInstallationWithSeveralPasskeysKeepsThem(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        reset(ctx);
        NewPasskey one = passkey("one");
        NewPasskey two = passkey("two");
        LegacyPasskeys.insert(ctx, one);
        LegacyPasskeys.insert(ctx, two);

        assertThat(service.live()).hasSize(2);
        assertThat(service.findLive(one.credentialId())).isPresent();
        assertThat(service.findLive(two.credentialId())).isPresent();
        Expect.fails(() -> service.save(passkey("third"), WEB), AdminCode.PASSKEY_ALREADY_REGISTERED);
        assertThat(service.live()).as("a refusal closes nothing").hasSize(2);

        service.revoke(one.credentialId(), null, WEB);
        Expect.fails(() -> service.save(passkey("fourth"), WEB), AdminCode.PASSKEY_ALREADY_REGISTERED);
        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(two.credentialId()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8488")
    @Test
    @DisplayName("closing a passkey answers whether it closed the caller's own session family: true for a family that signed in with a passkey, false for a family that signed in with the admin token (which stays live), for no family, a blank id and an unknown id")
    void revokeAnswersWhetherTheCallersFamilyIsClosed(LedgerAppContext ctx) {
        PasskeyService service = ctx.bean(PasskeyService.class);
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        reset(ctx);
        List<NewPasskey> keys = List.of(passkey("a"), passkey("b"), passkey("c"), passkey("d"), passkey("e"),
                passkey("f"));
        keys.forEach(key -> LegacyPasskeys.insert(ctx, key));
        String passkeyFamily = sessions.createSession(WEB, "owner", PASSKEY, "Chrome / Windows").familyId();
        String tokenFamily = sessions.createSession(OwnerIdentity.of("token:owner"), "owner", TOKEN,
                "Chrome / Windows").familyId();

        assertThat(service.revoke(keys.get(0).credentialId(), passkeyFamily, WEB))
                .as("the caller's passkey family is closed by the change").isTrue();
        assertThat(service.revoke(keys.get(1).credentialId(), tokenFamily, WEB))
                .as("a token family is not closed by a passkey change").isFalse();
        assertThat(service.revoke(keys.get(2).credentialId(), null, WEB)).isFalse();
        assertThat(service.revoke(keys.get(3).credentialId(), " ", WEB)).isFalse();
        assertThat(service.revoke(keys.get(4).credentialId(), UUID.randomUUID().toString(), WEB)).isFalse();
        assertThat(sessions.hasEnded(passkeyFamily)).isTrue();
        assertThat(sessions.hasEnded(tokenFamily)).as("the token family is still live").isFalse();
        assertThat(service.live()).singleElement().satisfies(live -> assertThat(live.credentialId())
                .isEqualTo(keys.get(5).credentialId()));
    }
}
