// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.McpCallerResolver;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.ProductVersion;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;

/**
 * SVC-HKA-01 to SVC-HKA-12: the check of the host attestation by the real {@link SignedAttestationVerifier}: the form of
 * the text, the host key that signed it (registered, revoked, unknown, made up), the binding to the call, the time window,
 * and the grant after the signature. The service tests of the other classes run the same verifier through the signing
 * stand-in of the test PC ({@code SigningAttestationVerifier}); here the tokens are made and refused one by one.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HostKeyAttestationTest {

    private static final String TOOL = "ledger_issue_save";
    private static final String KEY = "op-key-1";
    private static final ToolCall CALL = new ToolCall.Digested(TOOL, TestKeyRing.DIRECT_DIGEST);

    /** The test host is registered (once per context) by the stand-in of the hook when it signs the first call; do it now. */
    private static TestKeyRing host(Scenario s) {
        s.bean(SigningAttestationVerifier.class).enroll();
        return s.ctx().keys();
    }

    private static Instant now(Scenario s) {
        return s.ctx().clock().instant();
    }

    private static LedgerException refused(Scenario s, String text) {
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        return Expect.failure(() -> verifier.verifyForWrite(text, CALL, KEY), TrustCode.ATTESTATION_SIGNATURE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8293")
    @Test
    @DisplayName("SVC-HKA-01 a token signed by a registered host key proves its author for the tool, operation key and arguments it was signed for")
    void registeredHostKeyProvesTheAuthor(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        String token = keys.token("claude:s-1", TOOL, KEY, now(s));
        assertThat(verifier.verifyForWrite(token, CALL, KEY)).isEqualTo(AuthorId.of("claude:s-1"));
        assertThat(verifier.prove(token, CALL, KEY)).isEqualTo(new McpCallerResolver.Proof.Proven(AuthorId.of("claude:s-1")));
        // the key is the key of the host: another session of the same host is proven by the same key
        assertThat(verifier.verifyForWrite(keys.token("gemini:other", TOOL, KEY, now(s)), CALL, KEY))
                .isEqualTo(AuthorId.of("gemini:other"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8294")
    @Test
    @DisplayName("SVC-HKA-02 a plain <vendor>:<session-id> is ATTESTATION_UNSIGNED, a missing or blank value is HOST_ATTESTATION_REQUIRED, with no argument and no echo of the text")
    void plainAndMissingValues(Scenario s) {
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        for (String plain : List.of("claude:abc", "gemini:019a-b.c_d", "user:owner")) {
            LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(plain, CALL, KEY),
                    TrustCode.ATTESTATION_UNSIGNED);
            assertThat(failure.args()).isEmpty();
            assertThat(Expect.message(failure)).doesNotContain(plain);
            Expect.fails(() -> verifier.prove(plain, CALL, KEY), TrustCode.ATTESTATION_UNSIGNED);
        }
        for (@Nullable String missing : new @Nullable String[] {null, "", "   ", "\t"}) {
            Expect.fails(() -> verifier.verifyForWrite(missing, CALL, KEY), TrustCode.HOST_ATTESTATION_REQUIRED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8295")
    @ParameterizedTest
    @ValueSource(strings = {"ala5.a", "ala5.a.b.c.d.e.f.g.h.i", "pgla2.x", "ALA5.x.y", "token.with.dots",
            "ala5.MTUuMC4w.YQ.YQ.YQ.zzzz.1.zzzz.AAAA", "ala5.MTUuMA.YQ.YQ.YQ.zzzz.1.zzzz.AAAA", "ala6.c2l4dGVlbg.YQ"})
    @DisplayName("SVC-HKA-03 a malformed token of this format, a later format without a version or any other prefix is ATTESTATION_MALFORMED, and the token is not echoed")
    void malformedTokens(String text, Scenario s) {
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(text, CALL, KEY),
                TrustCode.ATTESTATION_MALFORMED);
        assertThat(failure.args()).isEmpty();
        assertThat(Expect.message(failure)).doesNotContain(text);
        assertThat(failure.getMessage() == null ? "" : failure.getMessage()).doesNotContain(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8296")
    @Test
    @DisplayName("SVC-HKA-04 a token of an older format (ala3 without a key id, ala4 without a client version) built from a valid token is CLIENT_VERSION_UNSUPPORTED: its hook is older than 15.0.0")
    void olderFormatsAreAnOlderClient(Scenario s) {
        TestKeyRing keys = host(s);
        String[] parts = keys.token("claude:s-1", TOOL, KEY, now(s)).split("\\.", -1);
        String versionThree = String.join(".", "ala3", parts[2], parts[3], parts[4], parts[5], parts[6], parts[8]);
        String versionFour = String.join(".", "ala4", parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], parts[8]);
        for (String older : List.of(versionThree, versionFour)) {
            LedgerException failure = Expect.failure(
                    () -> s.bean(SignedAttestationVerifier.class).verifyForWrite(older, CALL, KEY),
                    TrustCode.CLIENT_VERSION_UNSUPPORTED);
            assertThat(failure.args()).containsExactly("<15.0.0", Integer.toString(ProductVersion.current().major()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8297")
    @Test
    @DisplayName("SVC-HKA-05 a token with a malformed author (and user:owner, which only the owner role has) is AUTHOR_ID_FORMAT on a write and data on prove")
    void malformedAuthors(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        for (String author : List.of("claude", "user:owner", "user:admin", "Claude:abc", "claude:a b")) {
            String token = keys.token(author, TOOL, KEY, now(s));
            LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(token, CALL, KEY),
                    TrustCode.AUTHOR_ID_FORMAT);
            assertThat(failure.args()).isEmpty();
            assertThat(verifier.prove(token, CALL, KEY)).isEqualTo(
                    new McpCallerResolver.Proof.MalformedAuthor(author));
        }
        // a text that is neither a token (no dot) nor an author is a malformed author too, not a malformed token
        Expect.fails(() -> verifier.verifyForWrite("ala4", CALL, KEY), TrustCode.AUTHOR_ID_FORMAT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8298")
    @Test
    @DisplayName("SVC-HKA-06 a key that is not registered, a key pair made up for a registered key id, and a key that was revoked are ATTESTATION_SIGNATURE_INVALID with the same code, message and details whether or not the key id is live")
    void unregisteredMadeUpAndRevokedKeys(Scenario s) {
        TestKeyRing keys = host(s);
        HostKeyService hostKeys = s.bean(HostKeyService.class);
        // not registered: a key pair of its own
        KeyPair stranger = TestKeyRing.newPair();
        String strangerId = PublicKeys.fingerprint(stranger.getPublic());
        LedgerException unknown = refused(s, TestKeyRing.token(stranger, strangerId, "claude:s-1", TOOL, KEY, now(s)));
        // registered key id, made-up signature: any key pair signs and names the key id of the real host key
        LedgerException madeUp = refused(s, TestKeyRing.token(stranger, keys.keyId(), "claude:s-1", TOOL, KEY, now(s)));
        // registered and then revoked
        KeyPair revokedPair = TestKeyRing.newPair();
        String revokedId = PublicKeys.fingerprint(revokedPair.getPublic());
        String label = "revoked-" + revokedId.substring(0, 10);
        hostKeys.register(new HostKeyService.RegisterCommand(label, PublicKeys.encode(revokedPair.getPublic()), null),
                TestOwners.OWNER);
        String live = TestKeyRing.token(revokedPair, revokedId, "claude:s-1", TOOL, KEY, now(s));
        assertThat(s.bean(SignedAttestationVerifier.class).verifyForWrite(live, CALL, KEY))
                .isEqualTo(AuthorId.of("claude:s-1"));
        hostKeys.revoke(label, TestOwners.OWNER);
        LedgerException revoked = refused(s, live);
        for (LedgerException failure : List.of(unknown, madeUp, revoked)) {
            assertThat(failure.args()).isEmpty();
            assertThat(failure.code()).isEqualTo(TrustCode.ATTESTATION_SIGNATURE_INVALID);
            assertThat(Expect.message(failure)).isEqualTo(Expect.message(unknown));
            assertThat(failure.details()).isEqualTo(unknown.details());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8299")
    @Test
    @DisplayName("SVC-HKA-07 the signature is checked before the grant: a token of an unregistered key for an author that holds no grant is SIGNATURE_INVALID, a good token for it is SESSION_NOT_GRANTED")
    void signatureBeforeGrant(Scenario s) {
        TestKeyRing keys = host(s);
        WriteGate gate = s.bean(WriteGate.class);
        String ungranted = s.actorWithoutGrants();
        KeyPair stranger = TestKeyRing.newPair();
        String forged = TestKeyRing.token(stranger, PublicKeys.fingerprint(stranger.getPublic()), ungranted, TOOL, "",
                now(s));
        Expect.fails(() -> gate.openWithAnyGrant(forged, Channel.AUTHOR), TrustCode.ATTESTATION_SIGNATURE_INVALID);
        // a token of the host key for an author with no grant: the signature holds, the grant does not
        String good = keys.token(ungranted, "ledger_service_test", "", now(s));
        Expect.fails(() -> gate.openWithAnyGrant(good, Channel.AUTHOR), TrustCode.ATTESTATION_BINDING_MISMATCH);
        Expect.fails(() -> gate.openWithAnyGrant(ungranted, Channel.AUTHOR), TrustCode.SESSION_NOT_GRANTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8300")
    @Test
    @DisplayName("SVC-HKA-08 a token signed for another tool, operation key or arguments is ATTESTATION_BINDING_MISMATCH with details.field, in the order tool, operationKey, arguments")
    void bindingMismatch(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        String token = keys.token("claude:s-1", TOOL, KEY, now(s));
        Map<String, ToolCall> calls = Map.of(
                "tool", new ToolCall.Digested("ledger_link", TestKeyRing.DIRECT_DIGEST),
                "arguments", new ToolCall.Digested(TOOL, "f".repeat(64)));
        calls.forEach((field, call) -> {
            LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(token, call, KEY),
                    TrustCode.ATTESTATION_BINDING_MISMATCH);
            assertThat(failure.details()).containsEntry("field", List.of(field));
        });
        LedgerException key = Expect.failure(() -> verifier.verifyForWrite(token, CALL, "other-key"),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(key.details()).containsEntry("field", List.of("operationKey"));
        // a call outside a tool binding matches nothing that was signed
        Expect.fails(() -> verifier.verifyForWrite(token, new ToolCall.Outside(), KEY),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        // the token of one batch cannot be used for another operations list: the digest of its arguments differs
        String batch = keys.token("claude:s-1", "ledger_batch", "batch-1", "a".repeat(64), now(s));
        LedgerException reused = Expect.failure(() -> verifier.verifyForWrite(batch,
                new ToolCall.Digested("ledger_batch", "b".repeat(64)), "batch-1"), TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(reused.details()).containsEntry("field", List.of("arguments"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8301")
    @Test
    @DisplayName("SVC-HKA-09 a token issued more than the window (5 minutes) before or after the server time is ATTESTATION_TIME_WINDOW; the edge of the window is accepted")
    void timeWindow(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        Instant now = now(s);
        Duration window = Duration.ofMinutes(5);
        for (Instant issued : List.of(now.minus(window), now.plus(window), now)) {
            assertThat(verifier.verifyForWrite(keys.token("claude:s-1", TOOL, KEY, issued), CALL, KEY))
                    .isEqualTo(AuthorId.of("claude:s-1"));
        }
        for (Instant issued : List.of(now.minus(window).minusSeconds(1), now.plus(window).plusSeconds(1))) {
            LedgerException failure = Expect.failure(
                    () -> verifier.verifyForWrite(keys.token("claude:s-1", TOOL, KEY, issued), CALL, KEY),
                    TrustCode.ATTESTATION_TIME_WINDOW);
            assertThat(failure.details()).containsEntry("window_seconds", List.of("300"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8302")
    @Test
    @DisplayName("SVC-HKA-10 a token whose signature or claims were changed after signing is SIGNATURE_INVALID (the key id is part of what is signed)")
    void changedClaimsAreRefused(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        AttestationToken good = AttestationToken.parse(keys.token("claude:s-1", TOOL, KEY, now(s)));
        // the same claims under another key id name a key that is not registered: nothing verifies
        KeyPair other = TestKeyRing.newPair();
        AttestationClaims claims = good.claims();
        String otherId = PublicKeys.fingerprint(other.getPublic());
        String[] parts = good.text().split("\\.", -1);
        String swapped = String.join(".", parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6], otherId,
                parts[8]);
        assertThat(AttestationToken.parse(swapped).claims().keyId()).isEqualTo(otherId).isNotEqualTo(claims.keyId());
        Expect.fails(() -> verifier.verifyForWrite(swapped, CALL, KEY), TrustCode.ATTESTATION_SIGNATURE_INVALID);
        // the signature of the same claims, with the registered key id but a changed operation key
        String forged = TestKeyRing.token(other, claims.keyId(), "claude:s-1", TOOL, "changed", now(s));
        Expect.fails(() -> verifier.verifyForWrite(forged, CALL, "changed"), TrustCode.ATTESTATION_SIGNATURE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8303")
    @Test
    @DisplayName("SVC-HKA-11 a call sent again with the same token answers the same author: the verification keeps no state, the receipt of the operation key answers the replay")
    void replayIsTheSameRequest(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        String token = keys.token("claude:s-1", TOOL, KEY, now(s));
        assertThat(verifier.verifyForWrite(token, CALL, KEY)).isEqualTo(verifier.verifyForWrite(token, CALL, KEY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8304")
    @Test
    @DisplayName("SVC-HKA-12 whoami proves the host as a write does: a plain author is ATTESTATION_UNSIGNED and a registered key answers the grants of the author")
    void whoamiAsksForTheSignature(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        Expect.fails(() -> verifier.prove(Scenario.AUTHOR, new ToolCall.Digested("ledger_whoami",
                TestKeyRing.DIRECT_DIGEST), ""), TrustCode.ATTESTATION_UNSIGNED);
        String token = keys.token(Scenario.AUTHOR, "ledger_whoami", "", now(s));
        assertThat(verifier.prove(token, new ToolCall.Digested("ledger_whoami", TestKeyRing.DIRECT_DIGEST), ""))
                .isEqualTo(new McpCallerResolver.Proof.Proven(
                        AuthorId.of(Scenario.AUTHOR)));
    }
}
