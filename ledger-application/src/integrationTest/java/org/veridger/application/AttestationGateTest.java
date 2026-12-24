// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.AttestationVerifier;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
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
import org.veridger.domain.context.ToolScope;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OperationKey;

/**
 * The attestation gate of the services: a plain {@code <vendor>:<session_id>} of a test is signed with the host key of the
 * test PC by the stand-in of the hook ({@code SigningAttestationVerifier}) and checked by the real verifier on every call
 * ({@link AttestationVerifier}); the tokens of the verification itself are in {@code HostKeyAttestationTest}.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AttestationGateTest {

    private static final ToolCall CALL = new ToolCall.Named("ledger_issue_save");

    private static String newOperationKey() {
        return UUID.randomUUID().toString();
    }

    private static SaveCommand create(Scenario s, String operationKey, String title) {
        return new SaveCommand(operationKey, "issue", null, 0L, Fields.of(s.issueFields(title)), Scenario.REASON);
    }

    private static List<BatchOpInput> oneSave(Scenario s) {
        return List.of(new BatchOpInput.Save("issue", Fields.of(s.issueFields("order")), Scenario.REASON, null, null));
    }

    private static long writtenBy(Scenario s, String author) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE author_id = ?").param(author).query(Long.class).single()
                + s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE author_id = ?").param(author).query(Long.class).single()
                + s.issueCountInProject();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8094")
    @Test
    @DisplayName("SVC-GATE-20: a granted author writes with an attestation signed by the host key of its PC")
    void plainAuthorWritesDirectly(Scenario s) {
        String author = s.actorWith("issue");
        String operationKey = newOperationKey();
        SaveResult result = s.bean(SaveService.class).save(author, create(s, operationKey, "direct"));
        assertThat(result.author()).isEqualTo(author);
        assertThat(s.history(HistoryEntity.ISSUE, result.id())).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8095")
    @Test
    @DisplayName("missing attestation is HOST_ATTESTATION_REQUIRED, a malformed author is AUTHOR_ID_FORMAT and a malformed token is ATTESTATION_MALFORMED")
    void missingAndMalformedAttestationsRefused(Scenario s) {
        AttestationVerifier verifier = s.bean(AttestationVerifier.class);
        Expect.fails(() -> verifier.verify(null, CALL, ""), TrustCode.HOST_ATTESTATION_REQUIRED);
        Expect.fails(() -> verifier.verify("   ", CALL, ""), TrustCode.HOST_ATTESTATION_REQUIRED);
        for (String text : List.of("claude", "user:someone", "claude:bad id")) {
            LedgerException failure = Expect.failure(() -> verifier.verify(text, CALL, ""), TrustCode.AUTHOR_ID_FORMAT);
            assertThat(failure.args()).isEmpty();
            assertThat(Expect.message(failure)).doesNotContain(text);
        }
        // a text of the current form that is not a token, and a text of no form of the ledger (an older form names an older
        // client: CLIENT_VERSION_UNSUPPORTED, ClientVersionGateTest)
        for (String text : List.of("ala5.a.b.c.d.e.f", "pgla2.x")) {
            LedgerException failure = Expect.failure(() -> verifier.verify(text, CALL, ""), TrustCode.ATTESTATION_MALFORMED);
            assertThat(failure.args()).isEmpty();
            assertThat(Expect.message(failure)).doesNotContain(text);
        }
        LedgerException ownerRefused = Expect.failure(() -> verifier.verify("user:owner", CALL, ""),
                TrustCode.AUTHOR_ID_FORMAT);
        assertThat(ownerRefused.args()).isEmpty();
        assertThat(verifier.verify("codex:session-1", CALL, "").value()).isEqualTo("codex:session-1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8096")
    @Test
    @DisplayName("an ungranted author and an unknown project are refused SESSION_NOT_GRANTED, and a caller that proves no author learns no more than that")
    void grantAndProjectChecksEnforced(Scenario s) {
        String granted = s.actorWith("issue");
        String ungranted = s.actorWithoutGrants();
        String operationKey = newOperationKey();
        Map<String, String> fields = s.issueFields("t");
        fields.put("project_id", "no-such-project");
        SaveCommand unknownProject = new SaveCommand(operationKey, "issue", null, 0L, Fields.of(fields), Scenario.REASON);

        Expect.fails(() -> s.bean(SaveService.class).save(granted, unknownProject), TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> s.bean(SaveService.class).save(ungranted, create(s, operationKey, "no grant")),
                TrustCode.SESSION_NOT_GRANTED);

        TransitionCommand verify = s.move("issue", s.newIssue("to verify").id(), 1, "VERIFIED", Scenario.EVIDENCE);
        Expect.fails(() -> s.bean(TransitionService.class).transition("garbage", s.withEvidence("garbage", verify)),
                TrustCode.AUTHOR_ID_FORMAT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8097")
    @Test
    @DisplayName("operationKey idempotency and conflict hold with the signed attestation: the same call again is the stored answer and writes nothing")
    void operationKeyIdempotencyAndConflict(Scenario s) {
        String author = s.actorWith("issue");
        String operationKey = newOperationKey();
        SaveResult first = s.bean(SaveService.class).save(author, create(s, operationKey, "original"));
        assertThat(s.bean(SaveService.class).save(author, create(s, operationKey, "original"))).isEqualTo(first);
        Expect.fails(() -> s.bean(SaveService.class).save(author, create(s, operationKey, "different content")),
                ConflictCode.OPERATION_CONFLICT);
        assertThat(s.issueCountInProject()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8098")
    @Test
    @DisplayName("OPK-023: batch writes derive per-op keys from the batch operationKey and validate attestation before ops and key")
    void batchChecksOrderAndDerivation(Scenario s) {
        String author = s.actorWith("issue");
        for (List<BatchOpInput> ops : List.of(oneSave(s), List.<BatchOpInput>of())) {
            Expect.fails(() -> s.bean(BatchService.class).batch(null, "", ops), TrustCode.HOST_ATTESTATION_REQUIRED);
            Expect.fails(() -> s.bean(BatchService.class).batch("claude", "", ops), TrustCode.AUTHOR_ID_FORMAT);
        }
        LedgerException emptyOps = Expect.failure(() -> s.bean(BatchService.class).batch(author, "", List.of()),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptyOps).path()).isEqualTo("ops");
        assertThat(Expect.firstIssue(emptyOps).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(writtenBy(s, author)).isZero();

        String batchId = newOperationKey();
        List<BatchOpInput> ops = List.of(
                new BatchOpInput.Save("issue", Fields.of(s.issueFields("one")), Scenario.REASON, null, null),
                new BatchOpInput.Save("issue", Fields.of(s.issueFields("two")), Scenario.REASON, null, null));
        assertThat(s.bean(BatchService.class).batch(author, batchId, ops).results()).hasSize(2);
        OperationKey batchKey = OperationKey.parse(batchId);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE operation_key = ? AND operation = 'BATCH'").param(batchId).query(Long.class).single()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE operation_key IN (?, ?)").param(batchKey.derive(0).toString()).param(batchKey.derive(1).toString()).query(Long.class).single()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8099")
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    @DisplayName("OPK-023: blank batch operationKey is refused VALIDATION_FAILED after attestation")
    void blankBatchKeyRefused(String operationKey, Scenario s) {
        assertBatchKeyRefused(s, operationKey);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8100")
    @Test
    @DisplayName("OPK-023: 129-character batch operationKey is refused VALIDATION_FAILED")
    void longBatchKeyRefused(Scenario s) {
        assertBatchKeyRefused(s, "k".repeat(129));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9572")
    @Test
    @DisplayName("OPK-023: a batch operationKey with a control character is refused VALIDATION_FAILED, which names the character")
    void controlCharacterInBatchKeyRefused(Scenario s) {
        assertBatchKeyRefused(s, "\t", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
    }

    private static void assertBatchKeyRefused(Scenario s, String operationKey) {
        assertBatchKeyRefused(s, operationKey, ValidationReason.MUST_BE_CHARS_RANGE, "1", "128");
    }

    private static void assertBatchKeyRefused(Scenario s, String operationKey, ValidationReason reason, String... reasonArgs) {
        String author = s.actorWith("issue");
        LedgerException failure = Expect.failure(() -> s.bean(BatchService.class).batch(author, operationKey, oneSave(s)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(failure.args()).containsExactly("operationKey");
        assertThat(Expect.firstIssue(failure).path()).isEqualTo("operationKey");
        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(reason);
        assertThat(Expect.firstIssue(failure).reasonArgs()).containsExactly(reasonArgs);
        assertThat(writtenBy(s, author)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8101")
    @Test
    @DisplayName("whoami and review work with the signed attestation")
    void whoamiAndReview(Scenario s) {
        String author = s.actorWith("issue_create");
        WhoamiService whoami = s.bean(WhoamiService.class);
        assertThat(whoami.whoami(author, Channel.AUTHOR).grants()).hasSize(1);
        assertThat(whoami.whoami(author, Channel.AUTHOR).author()).isEqualTo(author);
        assertThat(whoami.whoami("claude", Channel.AUTHOR).authorFormatOk()).isFalse();
        Expect.fails(() -> whoami.whoami(null, Channel.AUTHOR), TrustCode.HOST_ATTESTATION_REQUIRED);

        String reviewer = s.actorWith("issue");
        SaveResult issue = s.newIssue("to review");
        TransitionCommand move = new TransitionCommand(newOperationKey(), "issue", issue.id(), 1L, "DISPUTED",
                Scenario.REASON, Scenario.EVIDENCE, null, null);
        assertThat(s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer, move)).author()).isEqualTo(reviewer);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8102")
    @Test
    @DisplayName("SVC-GATE-36 (F1) a batch token signed for the arguments digest D is ATTESTATION_BINDING_MISMATCH for the batch run under another digest D' (field arguments, no op_index), outside a tool call and under a tool without a digest: nothing is written and no receipt is left; under D the batch writes once and its replay writes nothing")
    void batchTokenIsBoundToTheDigestOfItsOperations(Scenario s) {
        s.bean(SigningAttestationVerifier.class).enroll();
        TestKeyRing keys = s.ctx().keys();
        String author = s.actorWith("issue");
        String batchId = newOperationKey();
        String signedDigest = "a".repeat(64);
        String otherDigest = "b".repeat(64);
        String token = keys.token(author, "ledger_batch", batchId, signedDigest, s.ctx().clock().instant());
        BatchService batch = s.bean(BatchService.class);
        List<BatchOpInput> ops = oneSave(s);

        LedgerException otherOps = Expect.failure(() -> ScopedValue.where(ToolScope.TOOL_NAME, "ledger_batch")
                .where(ToolScope.ARGUMENTS_DIGEST, otherDigest).run(() -> batch.batch(token, batchId, ops)),
                TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(otherOps.details()).containsEntry("field", List.of("arguments")).doesNotContainKey("op_index");
        LedgerException noDigest = Expect.failure(() -> ScopedValue.where(ToolScope.TOOL_NAME, "ledger_batch")
                .run(() -> batch.batch(token, batchId, ops)), TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(noDigest.details()).containsEntry("field", List.of("arguments")).doesNotContainKey("op_index");
        Expect.fails(() -> batch.batch(token, batchId, ops), TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(writtenBy(s, author)).isZero();
        assertThat(s.requestReceiptCountForKey(batchId)).isZero();

        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_batch").where(ToolScope.ARGUMENTS_DIGEST, signedDigest)
                .run(() -> assertThat(batch.batch(token, batchId, ops).results()).hasSize(1));
        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_batch").where(ToolScope.ARGUMENTS_DIGEST, signedDigest)
                .run(() -> assertThat(batch.batch(token, batchId, ops).results()).hasSize(1));
        assertThat(s.issueCountInProject()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE operation_key = ? AND operation = 'BATCH'").param(batchId).query(Long.class).single()).isEqualTo(1);
    }
}
