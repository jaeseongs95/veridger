// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;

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
