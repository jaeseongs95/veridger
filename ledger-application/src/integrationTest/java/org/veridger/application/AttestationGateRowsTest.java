// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LogCapture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.context.ToolScope;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.TestOwners;

/**
 * SVC-GATE-27 to SVC-GATE-39: the attestation gate of the writes, asserted through the services with tokens that the test
 * makes one by one (the signing stand-in of the other service tests is not used for them). A call is made "as a tool" the
 * way the tool binding of the MCP server makes it: the tool name and the digest of the arguments are bound around the call.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AttestationGateRowsTest {

    private static final String SAVE_TOOL = "ledger_issue_save";
    private static final String WHOAMI = "ledger_whoami";
    private static final String DIGEST = TestKeyRing.DIRECT_DIGEST;
    private static final String KEY = "op-key-rows";
    private static final ToolCall SAVE_CALL = new ToolCall.Digested(SAVE_TOOL, DIGEST);

    /** A host key pair that the owner registered under a label of its own (so it can be revoked without the test host). */
    private record Host(KeyPair pair, String keyId, String label) {

        String saveToken(String author, String operationKey, Instant issuedAt) {
            return TestKeyRing.token(pair, keyId, author, SAVE_TOOL, operationKey, DIGEST, issuedAt);
        }
    }

    private static Host register(Scenario s) {
        KeyPair pair = TestKeyRing.newPair();
        String keyId = PublicKeys.fingerprint(pair.getPublic());
        String label = "gate-" + keyId.substring(0, 10);
        s.bean(HostKeyService.class).register(
                new HostKeyService.RegisterCommand(label, PublicKeys.encode(pair.getPublic()), null), TestOwners.OWNER);
        return new Host(pair, keyId, label);
    }

    private static TestKeyRing host(Scenario s) {
        s.bean(SigningAttestationVerifier.class).enroll();
        return s.ctx().keys();
    }

    private static Instant now(Scenario s) {
        return s.ctx().clock().instant();
    }

    private static <T> T asTool(String tool, String digest, Supplier<T> call) {
        return ScopedValue.where(ToolScope.TOOL_NAME, tool).where(ToolScope.ARGUMENTS_DIGEST, digest).call(call::get);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static SaveCommand create(Scenario s, String operationKey, String title) {
        return new SaveCommand(operationKey, "issue", null, 0L, Fields.of(s.issueFields(title)), Scenario.REASON);
    }

    private static SaveCommand createInUnknownProject(Scenario s, String operationKey) {
        Map<String, String> fields = s.issueFields("nowhere");
        fields.put("project_id", "no-such-project");
        return new SaveCommand(operationKey, "issue", null, 0L, Fields.of(fields), Scenario.REASON);
    }

    private static SaveResult save(Scenario s, String token, String digest, SaveCommand command) {
        return asTool(SAVE_TOOL, digest, () -> s.bean(SaveService.class).save(token, command));
    }

    private static List<BatchOpInput> oneSave(Scenario s) {
        return List.of(new BatchOpInput.Save("issue", Fields.of(s.issueFields("order")), Scenario.REASON, null, null));
    }

    private static long issues(Scenario s) {
        return s.issueCountInProject();
    }

    private static long receipts(Scenario s, String operationKey) {
        return s.requestReceiptCountForKey(operationKey);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8083")
    @Test
    @DisplayName("SVC-GATE-27: an issue time 0, 1, 299 and 300 seconds either side of the server clock is accepted, 301 seconds, 1 hour and 1 day either side is ATTESTATION_TIME_WINDOW (arg 300), and the server clock decides when it moves after the token was made")
    void gate27_serverClockDecidesTheWindow(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        Instant now = now(s);
        AuthorId author = AuthorId.of("claude:s-27");

        for (long inside : new long[] {0, 1, 299, 300}) {
            for (long direction : new long[] {-1, 1}) {
                String token = keys.token(author.value(), SAVE_TOOL, KEY, now.plusSeconds(direction * inside));
                assertThat(verifier.verifyForWrite(token, SAVE_CALL, KEY)).isEqualTo(author);
            }
        }
        for (long outside : new long[] {301, 3_600, 86_400}) {
            for (long direction : new long[] {-1, 1}) {
                String token = keys.token(author.value(), SAVE_TOOL, KEY, now.plusSeconds(direction * outside));
                LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(token, SAVE_CALL, KEY),
                        TrustCode.ATTESTATION_TIME_WINDOW);
                assertThat(failure.args()).containsExactly("300");
                assertThat(failure.details()).containsEntry("window_seconds", List.of("300"));
            }
        }

        // the token is made now; the clock of the server moves afterward and decides
        String token = keys.token(author.value(), SAVE_TOOL, KEY, now);
        s.ctx().clock().set(now.plusSeconds(300));
        assertThat(verifier.verifyForWrite(token, SAVE_CALL, KEY)).isEqualTo(author);
        s.ctx().clock().set(now.minusSeconds(300));
        assertThat(verifier.verifyForWrite(token, SAVE_CALL, KEY)).isEqualTo(author);
        for (Instant moved : List.of(now.plusSeconds(301), now.minusSeconds(301), now.plusSeconds(86_400))) {
            s.ctx().clock().set(moved);
            Expect.fails(() -> verifier.verifyForWrite(token, SAVE_CALL, KEY), TrustCode.ATTESTATION_TIME_WINDOW);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8084")
    @Test
    @DisplayName("SVC-GATE-29: after a host key is revoked a save with it is ATTESTATION_SIGNATURE_INVALID and writes nothing; after another key is registered the old key is still refused and the new key writes")
    void gate29_revokedKeyThenAnotherKey(Scenario s) {
        Host old = register(s);
        String author = s.actorWith("issue");

        String firstKey = newKey();
        SaveResult first = save(s, old.saveToken(author, firstKey, now(s)), DIGEST,
                create(s, firstKey, "written while the key is live"));
        assertThat(first.author()).isEqualTo(author);
        assertThat(issues(s)).isEqualTo(1);

        s.bean(HostKeyService.class).revoke(old.label(), TestOwners.OWNER);
        String revokedKey = newKey();
        String revokedToken = old.saveToken(author, revokedKey, now(s));
        Expect.fails(() -> save(s, revokedToken, DIGEST, create(s, revokedKey, "revoked")),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);
        assertThat(issues(s)).isEqualTo(1);
        assertThat(receipts(s, revokedKey)).isZero();

        Host fresh = register(s);
        Expect.fails(() -> save(s, revokedToken, DIGEST, create(s, revokedKey, "old key again")),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);
        assertThat(issues(s)).isEqualTo(1);
        String newKey = newKey();
        SaveResult written = save(s, fresh.saveToken(author, newKey, now(s)), DIGEST,
                create(s, newKey, "written with the new key"));
        assertThat(written.author()).isEqualTo(author);
        assertThat(issues(s)).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8085")
    @Test
    @DisplayName("SVC-GATE-30: after a signed save succeeded, the same call again is the stored answer, the same key with other content is OPERATION_CONFLICT, and the same token with another operation key is ATTESTATION_BINDING_MISMATCH; one issue in total")
    void gate30_capturedSignatureWritesNothingNew(Scenario s) {
        TestKeyRing keys = host(s);
        String author = s.actorWith("issue");
        String key = newKey();
        String token = keys.token(author, SAVE_TOOL, key, DIGEST, now(s));
        SaveCommand original = create(s, key, "original");

        SaveResult first = save(s, token, DIGEST, original);
        assertThat(save(s, token, DIGEST, original)).isEqualTo(first);
        Expect.fails(() -> save(s, token, DIGEST, create(s, key, "different content")),
                ConflictCode.OPERATION_CONFLICT);
        String otherKey = newKey();
        LedgerException other = Expect.failure(
                () -> save(s, token, DIGEST, create(s, otherKey, "another key")),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(other.details()).containsEntry("field", List.of("operationKey"));

        assertThat(issues(s)).isEqualTo(1);
        assertThat(receipts(s, otherKey)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8086")
    @Test
    @DisplayName("SVC-GATE-31: when several checks fail at once the gate answers in the order signature, binding (tool, operation key, arguments), window, grant, an unknown project is refused as one without a grant, and a verification through the author channel with a garbage attestation is refused for the attestation")
    void gate31_pairsOfSimultaneousFailures(Scenario s) {
        TestKeyRing keys = host(s);
        String granted = s.actorWith("issue");
        String ungranted = s.actorWithoutGrants();
        Instant stale = now(s).minusSeconds(3_600);
        KeyPair stranger = TestKeyRing.newPair();
        String strangerId = PublicKeys.fingerprint(stranger.getPublic());

        // forged signature + unknown project + no grant
        String k1 = newKey();
        String forged = TestKeyRing.token(stranger, keys.keyId(), ungranted, SAVE_TOOL, k1, DIGEST, now(s));
        Expect.fails(() -> save(s, forged, DIGEST, createInUnknownProject(s, k1)),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);

        // unregistered key + wrong tool + stale time
        String k2 = newKey();
        String unregistered = TestKeyRing.token(stranger, strangerId, granted, "ledger_link", k2, DIGEST, stale);
        Expect.fails(() -> save(s, unregistered, DIGEST, create(s, k2, "unregistered")),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);

        // wrong arguments digest + stale time: the digest is checked before the window
        String k3 = newKey();
        String wrongDigest = keys.token(granted, SAVE_TOOL, k3, "a".repeat(64), stale);
        LedgerException digest = Expect.failure(() -> save(s, wrongDigest, DIGEST, create(s, k3, "digest")),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(digest.details()).containsEntry("field", List.of("arguments"));

        // wrong tool + stale time
        String k4 = newKey();
        String wrongTool = keys.token(granted, "ledger_link", k4, DIGEST, stale);
        LedgerException tool = Expect.failure(() -> save(s, wrongTool, DIGEST, create(s, k4, "tool")),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(tool.details()).containsEntry("field", List.of("tool"));

        // stale time + unknown project
        String k5 = newKey();
        String staleToken = keys.token(granted, SAVE_TOOL, k5, DIGEST, stale);
        Expect.fails(() -> save(s, staleToken, DIGEST, createInUnknownProject(s, k5)),
                TrustCode.ATTESTATION_TIME_WINDOW);

        // valid attestation + unknown project
        String k6 = newKey();
        String valid = keys.token(granted, SAVE_TOOL, k6, DIGEST, now(s));
        Expect.fails(() -> save(s, valid, DIGEST, createInUnknownProject(s, k6)), TrustCode.SESSION_NOT_GRANTED);

        // valid attestation + no grant
        String k7 = newKey();
        String noGrant = keys.token(ungranted, SAVE_TOOL, k7, DIGEST, now(s));
        Expect.fails(() -> save(s, noGrant, DIGEST, create(s, k7, "no grant")),
                TrustCode.SESSION_NOT_GRANTED);

        // verification through the author channel + garbage attestation
        TransitionCommand verify = s.move("issue", s.newIssue("to verify").id(), 1, "VERIFIED", Scenario.EVIDENCE);
        Expect.fails(() -> s.bean(TransitionService.class).transition("garbage", s.withEvidence("garbage", verify)),
                TrustCode.AUTHOR_ID_FORMAT);

        // none of the refused calls wrote anything (the issue of the verification case is the only one)
        assertThat(issues(s)).isEqualTo(1);
        for (String key : List.of(k1, k2, k3, k4, k5, k6, k7)) {
            assertThat(receipts(s, key)).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8087")
    @Test
    @DisplayName("SVC-GATE-32: a batch token signed for another operation key or for another tool is ATTESTATION_BINDING_MISMATCH with no op_index, and nothing is written")
    void gate32_batchTokenForAnotherKeyOrTool(Scenario s) {
        TestKeyRing keys = host(s);
        String author = s.actorWith("issue");
        String batchId = newKey();
        List<BatchOpInput> ops = oneSave(s);
        BatchService batch = s.bean(BatchService.class);

        String forAnotherKey = keys.token(author, "ledger_batch", newKey(), DIGEST, now(s));
        LedgerException key = Expect.failure(
                () -> asTool("ledger_batch", DIGEST, () -> batch.batch(forAnotherKey, batchId, ops)),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(key.details()).containsEntry("field", List.of("operationKey")).doesNotContainKey("op_index");

        String forAnotherTool = keys.token(author, SAVE_TOOL, batchId, DIGEST, now(s));
        LedgerException tool = Expect.failure(
                () -> asTool("ledger_batch", DIGEST, () -> batch.batch(forAnotherTool, batchId, ops)),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(tool.details()).containsEntry("field", List.of("tool")).doesNotContainKey("op_index");

        assertThat(issues(s)).isZero();
        assertThat(receipts(s, batchId)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8088")
    @Test
    @DisplayName("SVC-GATE-33: whoami lists the grants of the proven author; a token for another tool, outside a tool call, with a wrong key or an unregistered key is its trust code, a malformed author is still answered (author_format_ok=false), null is HOST_ATTESTATION_REQUIRED, and a review is signed for the tool ledger_review, not for ledger_transition")
    void gate33_whoamiAndReviewBindings(Scenario s) {
        TestKeyRing keys = host(s);
        String author = s.actorWith("issue_create");
        WhoamiService whoami = s.bean(WhoamiService.class);
        Supplier<String> signed = () -> keys.token(author, WHOAMI, "", DIGEST, now(s));

        WhoamiService.Whoami proven = asTool(WHOAMI, DIGEST, () -> whoami.whoami(signed.get(), Channel.AUTHOR));
        assertThat(proven.author()).isEqualTo(author);
        assertThat(proven.authorFormatOk()).isTrue();
        assertThat(proven.grants()).hasSize(1);

        // a value without the author format is still answered, as data
        for (String malformed : List.of("claude", "", "Claude:abc")) {
            String token = keys.token(malformed, WHOAMI, "", DIGEST, now(s));
            WhoamiService.Whoami answer = asTool(WHOAMI, DIGEST, () -> whoami.whoami(token, Channel.AUTHOR));
            assertThat(answer.authorFormatOk()).isFalse();
            assertThat(answer.grants()).isEmpty();
        }

        // a token signed for another tool, and a call outside a tool call
        String forWhoami = signed.get();
        LedgerException otherTool = Expect.failure(
                () -> asTool("ledger_link", DIGEST, () -> whoami.whoami(forWhoami, Channel.AUTHOR)),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(otherTool.details()).containsEntry("field", List.of("tool"));
        Expect.fails(() -> whoami.whoami(forWhoami, Channel.AUTHOR), TrustCode.ATTESTATION_BINDING_MISMATCH);

        // a wrong key (a made-up signature under the key id of the host) and a key that is not registered
        KeyPair stranger = TestKeyRing.newPair();
        String wrongKey = TestKeyRing.token(stranger, keys.keyId(), author, WHOAMI, "", DIGEST, now(s));
        Expect.fails(() -> asTool(WHOAMI, DIGEST, () -> whoami.whoami(wrongKey, Channel.AUTHOR)),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);
        String unregistered = TestKeyRing.token(stranger, PublicKeys.fingerprint(stranger.getPublic()), author, WHOAMI,
                "", DIGEST, now(s));
        Expect.fails(() -> asTool(WHOAMI, DIGEST, () -> whoami.whoami(unregistered, Channel.AUTHOR)),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);
        Expect.fails(() -> whoami.whoami(null, Channel.AUTHOR), TrustCode.HOST_ATTESTATION_REQUIRED);

        // the reviewer channel is the tool ledger_review: a token for it is refused under ledger_transition
        String reviewer = s.actorWith("issue");
        SaveResult issue = s.newIssue("to review");
        TransitionCommand move = s.withEvidence(reviewer, new TransitionCommand(newKey(), "issue", issue.id(), 1L,
                "DISPUTED", Scenario.REASON, Scenario.EVIDENCE, null, null));
        String reviewToken = keys.token(reviewer, "ledger_review", move.operationKey(), DIGEST, now(s));
        LedgerException wrongTool = Expect.failure(() -> asTool("ledger_transition", DIGEST,
                () -> s.bean(ReviewService.class).review(reviewToken, move)), TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(wrongTool.details()).containsEntry("field", List.of("tool"));
        assertThat(s.issue(issue.id()).version()).isEqualTo(1);
        assertThat(asTool("ledger_review", DIGEST, () -> s.bean(ReviewService.class).review(reviewToken, move))
                .author()).isEqualTo(reviewer);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8089")
    @Test
    @DisplayName("SVC-GATE-35: the signature and time-window failures carry no token, no signature and no private key in their message, args, details or toString")
    void gate35_failuresDoNotEchoTheToken(Scenario s) {
        TestKeyRing keys = host(s);
        SignedAttestationVerifier verifier = s.bean(SignedAttestationVerifier.class);
        KeyPair stranger = TestKeyRing.newPair();
        String author = "claude:s-35";
        Instant now = now(s);
        record Case(String token, KeyPair signer, TrustCode code) {
        }
        List<Case> cases = List.of(
                new Case(TestKeyRing.token(stranger, keys.keyId(), author, SAVE_TOOL, KEY, now), stranger,
                        TrustCode.ATTESTATION_SIGNATURE_INVALID),
                new Case(TestKeyRing.token(stranger, PublicKeys.fingerprint(stranger.getPublic()), author, SAVE_TOOL, KEY,
                        now), stranger, TrustCode.ATTESTATION_SIGNATURE_INVALID),
                new Case(keys.token(author, SAVE_TOOL, KEY, now.minusSeconds(3_600)), keys.host(),
                        TrustCode.ATTESTATION_TIME_WINDOW),
                new Case(keys.token(author, SAVE_TOOL, KEY, now.plusSeconds(86_400)), keys.host(),
                        TrustCode.ATTESTATION_TIME_WINDOW));

        for (Case c : cases) {
            LedgerException failure = Expect.failure(() -> verifier.verifyForWrite(c.token(), SAVE_CALL, KEY),
                    c.code());
            String signature = c.token().substring(c.token().lastIndexOf('.') + 1);
            byte[] privateKey = c.signer().getPrivate().getEncoded();
            List<String> secrets = List.of(c.token(), signature, Base64.getEncoder().encodeToString(privateKey),
                    Base64.getUrlEncoder().withoutPadding().encodeToString(privateKey));
            List<String> surfaces = List.of(Expect.message(failure), String.valueOf(failure.getMessage()),
                    failure.args().toString(), failure.details().toString(), failure.toString());
            for (String surface : surfaces) {
                for (String secret : secrets) {
                    assertThat(surface).doesNotContain(secret);
                }
            }
        }
    }

    private static final String SIGNED_DIGEST = "a".repeat(64);
    private static final String OTHER_DIGEST = "b".repeat(64);

    /** A save of an author with a grant, signed for its operation key and {@link #SIGNED_DIGEST}. */
    private record SignedSave(String author, String key, String token) {

        static SignedSave create(Scenario s) {
            String author = s.actorWith("issue");
            String key = newKey();
            return new SignedSave(author, key, host(s).token(author, SAVE_TOOL, key, SIGNED_DIGEST, now(s)));
        }

        /** The same token under another digest is refused at the arguments. */
        void assertRefusedUnderAnotherDigest(Scenario s, SaveCommand command) {
            LedgerException refused = Expect.failure(() -> save(s, token, OTHER_DIGEST, command),
                    TrustCode.ATTESTATION_BINDING_MISMATCH);
            assertThat(refused.details()).containsEntry("field", List.of("arguments"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8090")
    @Test
    @DisplayName("SVC-GATE-37: a signed save (key R, digest D) under the digest D' is ATTESTATION_BINDING_MISMATCH arguments with no receipt, before and after the legitimate call, and the legitimate call under D still succeeds")
    void gate37_otherPayloadCannotWinTheRaceForTheKey(Scenario s) {
        SignedSave signed = SignedSave.create(s);
        String key = signed.key();
        SaveCommand command = create(s, key, "legitimate");

        signed.assertRefusedUnderAnotherDigest(s, command);
        assertThat(receipts(s, key)).isZero();
        assertThat(issues(s)).isZero();

        SaveResult written = save(s, signed.token(), SIGNED_DIGEST, command);
        assertThat(written.author()).isEqualTo(signed.author());
        assertThat(receipts(s, key)).isEqualTo(1);

        signed.assertRefusedUnderAnotherDigest(s, create(s, key, "another payload"));
        assertThat(issues(s)).isEqualTo(1);
        assertThat(receipts(s, key)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8091")
    @Test
    @DisplayName("SVC-GATE-38: a signed save (R, D) whose business rule fails leaves no receipt; the captured token under D' is ATTESTATION_BINDING_MISMATCH arguments, and only the call with D can be retried with it")
    void gate38_failedSaveLeavesTheTokenBoundToItsDigest(Scenario s) {
        SignedSave signed = SignedSave.create(s);
        String key = signed.key();
        Map<String, String> fields = s.issueFields("no such category");
        fields.put("category", "NO_SUCH_CATEGORY");
        SaveCommand failing = new SaveCommand(key, "issue", null, 0L, Fields.of(fields), Scenario.REASON);

        Expect.fails(() -> save(s, signed.token(), SIGNED_DIGEST, failing), ValidationCode.CODE_INVALID);
        assertThat(receipts(s, key)).isZero();

        signed.assertRefusedUnderAnotherDigest(s, create(s, key, "other"));
        assertThat(receipts(s, key)).isZero();
        assertThat(issues(s)).isZero();

        // the call with D is the only one that gets further: it is the same refusal of the business rule again
        Expect.fails(() -> save(s, signed.token(), SIGNED_DIGEST, failing), ValidationCode.CODE_INVALID);
        assertThat(receipts(s, key)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8092")
    @Test
    @DisplayName("SVC-GATE-39: no key for an author, a key made up for a registered key id, a zero signature and a signature of another key pair are one answer, ATTESTATION_SIGNATURE_INVALID, for save and whoami (the same code, args, message and details, the author text in none of them); only the server log tells no live key from a wrong signature")
    void gate39_oneAnswerWhateverTheReason(Scenario s) {
        TestKeyRing keys = host(s);
        String authorWithoutKey = s.actorWithoutGrants();
        String authorWithKey = s.actorWith("issue");
        KeyPair stranger = TestKeyRing.newPair();
        String strangerId = PublicKeys.fingerprint(stranger.getPublic());
        String zeroSignature = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]);

        try (LogCapture log = LogCapture.of(SignedAttestationVerifier.class)) {
            record Case(String author, String unsigned, String expectedLog) {
            }
            // author A: a key id that no host key has; author B: the key id of the registered host key
            List<Case> cases = List.of(
                    new Case(authorWithoutKey, "zero", "no live host key"),
                    new Case(authorWithoutKey, "pair", "no live host key"),
                    new Case(authorWithKey, "zero", "signature does not match"),
                    new Case(authorWithKey, "pair", "signature does not match"));
            LedgerException reference = null;
            for (Case c : cases) {
                String keyId = Objects.equals(c.author(), authorWithoutKey) ? strangerId : keys.keyId();
                for (String tool : List.of(SAVE_TOOL, WHOAMI)) {
                    String operationKey = SAVE_TOOL.equals(tool) ? newKey() : "";
                    String token = TestKeyRing.token(stranger, keyId, c.author(), tool, operationKey, DIGEST, now(s));
                    if ("zero".equals(c.unsigned())) {
                        token = token.substring(0, token.lastIndexOf('.') + 1) + zeroSignature;
                    }
                    String presented = token;
                    log.clear();
                    LedgerException failure = SAVE_TOOL.equals(tool)
                            ? Expect.failure(() -> save(s, presented, DIGEST, create(s, operationKey, "x")),
                                    TrustCode.ATTESTATION_SIGNATURE_INVALID)
                            : Expect.failure(() -> asTool(WHOAMI, DIGEST,
                                    () -> s.bean(WhoamiService.class).whoami(presented, Channel.AUTHOR)),
                                    TrustCode.ATTESTATION_SIGNATURE_INVALID);
                    if (reference == null) {
                        reference = failure;
                    }
                    assertThat(failure.args()).isEmpty();
                    assertThat(Expect.message(failure)).isEqualTo(Expect.message(reference));
                    assertThat(failure.details()).isEqualTo(reference.details());
                    for (String surface : List.of(Expect.message(failure), failure.details().toString(),
                            failure.toString())) {
                        assertThat(surface).doesNotContain(c.author());
                    }
                    assertThat(log.lines()).as("the server log has the line of the refusal").isNotEmpty()
                            .allSatisfy(line -> assertThat(line).contains(c.expectedLog()));
                }
            }
        }
        assertThat(issues(s)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8093")
    @Test
    @DisplayName("OPK-010: a token signed for the operation key A under the key B is ATTESTATION_BINDING_MISMATCH with details.field=operationKey and nothing written; the save with the key A and the same token is written once")
    void opk010_aTokenOfOneKeyCannotCarryAnother(Scenario s) {
        TestKeyRing keys = host(s);
        String author = s.actorWith("issue");
        String keyA = newKey();
        String keyB = newKey();
        String token = keys.token(author, SAVE_TOOL, keyA, DIGEST, now(s));

        LedgerException withB = Expect.failure(() -> save(s, token, DIGEST, create(s, keyB, "under the key B")),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(withB.details()).containsEntry("field", List.of("operationKey"));
        assertThat(issues(s)).isZero();
        assertThat(receipts(s, keyB)).isZero();
        assertThat(receipts(s, keyA)).isZero();

        SaveResult written = save(s, token, DIGEST, create(s, keyA, "under the key A"));
        assertThat(written.author()).isEqualTo(author);
        assertThat(issues(s)).isEqualTo(1);
        assertThat(receipts(s, keyA)).isEqualTo(1);
        assertThat(receipts(s, keyB)).isZero();
    }
}
