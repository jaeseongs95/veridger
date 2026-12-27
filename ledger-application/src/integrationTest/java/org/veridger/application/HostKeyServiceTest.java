// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.admin.HostKeyService.PresentedCommand;
import org.veridger.application.admin.HostKeyService.PresentedKey;
import org.veridger.application.admin.HostKeyService.PresentedRegistration;
import org.veridger.application.admin.HostKeyService.Registered;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.value.OwnerIdentity;

/**
 * SVC-HK-01 to SVC-HK-13: the owner's registration, revocation and listing of host keys ({@link HostKeyService}): the label,
 * the idempotent registration, the two uniqueness rules, the audit trail, and what the owner pastes.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HostKeyServiceTest {

    private static final OwnerIdentity CLI = OwnerIdentity.of("cli:tester");

    private static String label() {
        return "pc-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static KeyPair pair() {
        return TestKeyRing.newPair();
    }

    private static String text(KeyPair pair) {
        return PublicKeys.encode(pair.getPublic());
    }

    private static String fingerprint(KeyPair pair) {
        return PublicKeys.fingerprint(pair.getPublic());
    }

    private static HostKeyService.RegisterCommand command(String label, KeyPair pair) {
        return new HostKeyService.RegisterCommand(label, text(pair), null);
    }

    private static long audits(LedgerAppContext ctx, String operation, String subject) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = ? AND subject = ?").param(operation).param(subject).query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8308")
    @Test
    @DisplayName("SVC-HK-01 a key is registered under a label: its row, the fingerprint, who registered it, and one "
            + "HOST_KEY_REGISTERED audit row of the same owner")
    void registersAKey(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        Registered registered = keys.register(new HostKeyService.RegisterCommand(label, text(pair), "my laptop"), CLI);
        assertThat(registered.created()).isTrue();
        assertThat(registered.label()).isEqualTo(label);
        assertThat(registered.fingerprint()).isEqualTo(fingerprint(pair));
        HostKey row = keys.liveKeys().stream().filter(key -> key.label().equals(label)).findFirst().orElseThrow();
        assertThat(row.id()).isEqualTo(registered.id());
        assertThat(row.publicKey()).isEqualTo(text(pair));
        assertThat(row.registeredBy()).isEqualTo("cli:tester");
        assertThat(row.revokedAt()).isNull();
        assertThat(row.note()).isEqualTo("my laptop");
        assertThat(audits(ctx, "HOST_KEY_REGISTERED", label)).isEqualTo(1);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'HOST_KEY_REGISTERED' AND subject = ? "
                + "AND detail = ? AND actor = 'cli:tester'").param(label).param("key=" + fingerprint(pair))
                .query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8309")
    @Test
    @DisplayName("SVC-HK-02 the same key under the same label again is idempotent: the existing row, no second row, no second audit row; the key text may have white space")
    void registeringAgainChangesNothing(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        Registered first = keys.register(command(label, pair), CLI);
        Registered again = keys.register(new HostKeyService.RegisterCommand(label, "  " + text(pair) + "\n", null), CLI);
        assertThat(again.created()).isFalse();
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(keys.liveKeys().stream().filter(key -> key.label().equals(label))).hasSize(1);
        assertThat(audits(ctx, "HOST_KEY_REGISTERED", label)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8310")
    @Test
    @DisplayName("SVC-HK-03 the same key under another label, and another key under a live label, are refused DUPLICATE_KEY; nothing is written or audited")
    void uniquenessRules(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        keys.register(command(label, pair), CLI);
        String otherLabel = label();
        LedgerException sameKey = Expect.failure(() -> keys.register(command(otherLabel, pair), CLI),
                ConflictCode.DUPLICATE_KEY);
        assertThat(sameKey.args()).containsExactly("public_key", fingerprint(pair));
        LedgerException sameLabel = Expect.failure(() -> keys.register(command(label, pair()), CLI),
                ConflictCode.DUPLICATE_KEY);
        assertThat(sameLabel.args()).containsExactly("host_key_label", label);
        assertThat(audits(ctx, "HOST_KEY_REGISTERED", otherLabel)).isZero();
        assertThat(audits(ctx, "HOST_KEY_REGISTERED", label)).isEqualTo(1);
        assertThat(keys.liveKeys().stream().filter(key -> key.label().equals(otherLabel))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8311")
    @Test
    @DisplayName("SVC-HK-04 revoking closes the key by its fingerprint (any letter case) or its label, records HOST_KEY_REVOKED, keeps the row, and frees the label and the key")
    void revokes(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair byFingerprint = pair();
        KeyPair byLabel = pair();
        String firstLabel = label();
        String secondLabel = label();
        keys.register(command(firstLabel, byFingerprint), CLI);
        keys.register(command(secondLabel, byLabel), CLI);

        HostKeyService.Revoked one = keys.revoke(fingerprint(byFingerprint).toUpperCase(Locale.ROOT), CLI);
        assertThat(one.label()).isEqualTo(firstLabel);
        assertThat(one.fingerprint()).isEqualTo(fingerprint(byFingerprint));
        HostKeyService.Revoked two = keys.revoke(secondLabel, CLI);
        assertThat(two.fingerprint()).isEqualTo(fingerprint(byLabel));
        assertThat(keys.liveKeys().stream().map(HostKey::label)).doesNotContain(firstLabel, secondLabel);
        assertThat(audits(ctx, "HOST_KEY_REVOKED", firstLabel)).isEqualTo(1);
        assertThat(audits(ctx, "HOST_KEY_REVOKED", secondLabel)).isEqualTo(1);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM host_key WHERE label IN (?, ?)").param(firstLabel).param(secondLabel).query(Long.class).single()).isEqualTo(2);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM host_key WHERE label = ? AND revoked_at IS NOT NULL AND label_key = "
                + "'revoked:' || CAST(id AS VARCHAR(20))").param(firstLabel).query(Long.class).single()).isEqualTo(1);

        // the label and the key are free again
        Registered label2 = keys.register(command(firstLabel, pair()), CLI);
        Registered key2 = keys.register(command(label(), byFingerprint), CLI);
        assertThat(label2.created()).isTrue();
        assertThat(key2.created()).isTrue();
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM host_key WHERE label = ?").param(firstLabel).query(Long.class).single()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8312")
    @Test
    @DisplayName("SVC-HK-05 revoking a key that is not live (unknown, already revoked, blank) is NOT_FOUND or REQUIRED, and nothing is audited")
    void revokeRefusals(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        String label = label();
        KeyPair pair = pair();
        keys.register(command(label, pair), CLI);
        keys.revoke(label, CLI);
        for (String reference : List.of(label, fingerprint(pair), label(), fingerprint(pair()))) {
            LedgerException failure = Expect.failure(() -> keys.revoke(reference, CLI), LookupCode.NOT_FOUND);
            assertThat(failure.args()).containsExactly("host key", reference);
        }
        for (@Nullable String blank : new @Nullable String[] {null, "", "  "}) {
            LedgerException failure = Expect.failure(() -> keys.revoke(blank, CLI), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(failure).path()).isEqualTo("host_key");
            assertThat(Expect.firstIssue(failure).reason()).isEqualTo(ValidationReason.REQUIRED);
        }
        assertThat(audits(ctx, "HOST_KEY_REVOKED", label)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8313")
    @ParameterizedTest
    @ValueSource(strings = {"-a", ".a", "a b", "a:b", "한글", "revoked:1", "a/b"})
    @DisplayName("SVC-HK-06 a label that has not the format of a label (a letter or digit first, then letters, digits, dot, underscore, hyphen) is VALIDATION_FAILED path label, MUST_MATCH")
    void badLabels(String label, LedgerAppContext ctx) {
        LedgerException failure = Expect.failure(() -> ctx.bean(HostKeyService.class).register(
                command(label, pair()), CLI), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(failure).path()).isEqualTo("label");
        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(Expect.firstIssue(failure).reasonArgs()).containsExactly(HostKey.LABEL_FORMAT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8314")
    @Test
    @DisplayName("SVC-HK-07 a missing label or key, a label of the form of a fingerprint, a key that is not an Ed25519 key: VALIDATION_FAILED; nothing is stored")
    void badInput(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        LedgerException noLabel = Expect.failure(() -> keys.register(new HostKeyService.RegisterCommand(null, text(pair),
                null), CLI), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(noLabel).reason()).isEqualTo(ValidationReason.REQUIRED);
        Expect.refused(() -> keys.register(command(fingerprint(pair), pair), CLI), "label", ValidationReason.MUST_MATCH,
                HostKey.LABEL_FORMAT);
        for (@Nullable String none : new @Nullable String[] {null, ""}) {
            Expect.refused(() -> keys.register(new HostKeyService.RegisterCommand(label(), none, null), CLI), "public_key",
                    ValidationReason.REQUIRED);
        }
        for (String bad : List.of("not a key", "AAAA", "MCowBQYDK2VwAyEA")) {
            Expect.refused(() -> keys.register(new HostKeyService.RegisterCommand(label(), bad, null), CLI), "public_key",
                    ValidationReason.MUST_BE_ED25519_PUBLIC_KEY);
        }
        assertThat(keys.liveKeys().stream().filter(key -> key.fingerprint().equals(fingerprint(pair)))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8315")
    @Test
    @DisplayName("SVC-HK-08 present reads the bare key and the three-line block of the hook command: the canonical key, its fingerprint and the server of the block (null for the bare key)")
    void presentsWhatTheOwnerPasted(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        PresentedKey bare = keys.present(" " + text(pair) + " ");
        assertThat(bare).isEqualTo(new PresentedKey(text(pair), fingerprint(pair), null));
        String block = "server: test.ledger\npublic-key: " + text(pair) + "\nfingerprint: " + fingerprint(pair) + "\n";
        assertThat(keys.present(block)).isEqualTo(new PresentedKey(text(pair), fingerprint(pair), "test.ledger"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8316")
    @Test
    @DisplayName("SVC-HK-09 a block with a missing or extra line (the old four-line block with an author included), a changed fingerprint line, or a bad key is refused with its reason; null is REQUIRED")
    void refusesBadBlocks(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String key = text(pair);
        String fingerprint = fingerprint(pair);
        record Case(String text, ValidationReason reason) {
        }
        for (Case bad : List.of(
                new Case("server: ledger\npublic-key: " + key + "\n", ValidationReason.MUST_BE_HOST_KEY_BLOCK),
                new Case("server: ledger\nauthor: claude:a\npublic-key: " + key + "\nfingerprint: " + fingerprint + "\n",
                        ValidationReason.MUST_BE_HOST_KEY_BLOCK),
                new Case("server: ledger\npublic-key: " + key + "\nfingerprint: " + fingerprint(pair()) + "\n",
                        ValidationReason.KEY_BLOCK_FINGERPRINT_DIFFERS),
                new Case("server: ledger\npublic-key: AAAA\nfingerprint: " + fingerprint + "\n",
                        ValidationReason.MUST_BE_ED25519_PUBLIC_KEY),
                new Case("not a key", ValidationReason.MUST_BE_ED25519_PUBLIC_KEY))) {
            LedgerException failure = Expect.failure(() -> keys.present(bad.text()), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(failure).path()).isEqualTo("public_key");
            assertThat(Expect.firstIssue(failure).reason()).as(bad.text()).isEqualTo(bad.reason());
        }
        LedgerException missing = Expect.failure(() -> keys.present(null), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10203")
    @Test
    @DisplayName("SVC-HK-11 what the owner presents is registered only with the fingerprint of the key (white space and letter case do not matter); another one is refused with the fingerprint of the key, a missing one is REQUIRED, and a block names its server")
    void registersOnlyAfterTheComparison(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        String block = "server: test.ledger\npublic-key: " + text(pair) + "\nfingerprint: " + fingerprint(pair) + "\n";

        Expect.refused(() -> keys.registerPresented(new PresentedCommand(label, block, fingerprint(pair())), CLI),
                "fingerprint", ValidationReason.KEY_FINGERPRINT_DIFFERS, fingerprint(pair));
        for (@Nullable String missing : new @Nullable String[] {null, "", " \n"}) {
            Expect.refused(() -> keys.registerPresented(new PresentedCommand(label, block, missing), CLI), "fingerprint",
                    ValidationReason.REQUIRED);
        }
        Expect.refused(() -> keys.registerPresented(new PresentedCommand(label, block, "ab\u200Bcd"), CLI), "fingerprint",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+200B");
        assertThat(keys.liveKeys()).extracting(HostKey::label).doesNotContain(label);
        assertThat(audits(ctx, "HOST_KEY_REGISTERED", label)).isZero();

        String typed = " " + fingerprint(pair).toUpperCase(Locale.ROOT) + "\n";
        assertThat(keys.registerPresented(new PresentedCommand(label, block, typed), CLI))
                .isEqualTo(new PresentedRegistration(label, fingerprint(pair), true, "test.ledger"));
        assertThat(keys.registerPresented(new PresentedCommand(label, text(pair), typed), CLI))
                .isEqualTo(new PresentedRegistration(label, fingerprint(pair), false, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-1")
    @ParameterizedTest
    @ValueSource(ints = {'\t', 0x0B, '\f', 0x1C, 0x1F})
    @DisplayName("SVC-HK-12 a control character before or after the fingerprint is refused and named, never trimmed away; nothing "
            + "is registered")
    void refusesControlCharactersAroundTheFingerprint(int control, LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        String edge = Character.toString(control);
        for (String typed : List.of(edge + fingerprint(pair), fingerprint(pair) + edge, " " + fingerprint(pair) + edge + "\r\n")) {
            Expect.refused(() -> keys.registerPresented(new PresentedCommand(label, text(pair), typed), CLI), "fingerprint",
                    ValidationReason.CONTAINS_CONTROL_CHAR, "U+%04X".formatted(control));
        }
        assertThat(keys.liveKeys()).extracting(HostKey::label).doesNotContain(label);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-2")
    @Test
    @DisplayName("SVC-HK-13 spaces and line breaks (CR, LF) that a paste leaves around the fingerprint do not matter")
    void acceptsSpacesAndLineBreaksAroundTheFingerprint(LedgerAppContext ctx) {
        HostKeyService keys = ctx.bean(HostKeyService.class);
        KeyPair pair = pair();
        String label = label();
        String typed = "\r\n  " + fingerprint(pair) + " \r\n\n";
        assertThat(keys.registerPresented(new PresentedCommand(label, text(pair), typed), CLI))
                .isEqualTo(new PresentedRegistration(label, fingerprint(pair), true, null));
    }
}
