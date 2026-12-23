// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.Page;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.workrule.WorkRuleText;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.error.ToolErrorMapper;

/**
 * Boundary tests for {@link WriteOutputs}, {@link ReadOutputs}, {@link AdrOutputs}, and {@link ToolErrorMapper}
 * covering every write result variant, rules_notice enrichment, attribute definition projections, and trust detail
 * preservation.
 */
@VeridgerKind("UNIT")
class WriteAndReadOutputsBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6770")
    @Test
    @DisplayName("WriteOutputs and AdrOutputs attach rules_notice on every Noticeable write payload")
    void noticeablePayloadsAttachRulesNotice() {
        List<WorkRuleOutputs.RuleNotice> notices = List.of(new WorkRuleOutputs.RuleNotice("P1", 3L, 1L));

        WriteResult.TestCaseSaveResult caseRes = new WriteResult.TestCaseSaveResult(
                WriteStatus.COMMITTED, "P1", "P1-TC-UNIT-0001", "UNIT", "Title", "ACTIVE", 0L,
                List.of("m-1"), 100L, "claude:s1", "author");
        WriteOutputs.TestCaseSaved caseSaved = WriteOutputs.testCaseSaved(caseRes);
        assertThat(caseSaved.milestoneIds()).containsExactly("m-1");
        assertThat(caseSaved.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteResult.TestSyncResult syncRes = new WriteResult.TestSyncResult(
                WriteStatus.COMMITTED, "P1", "backend", List.of("m-1"), 10, 9, 1, List.of(), 0, List.of(), 2, 0, 101L,
                "claude:s1", "author", null);
        WriteOutputs.TestSynced synced = WriteOutputs.testSynced(syncRes);
        assertThat(synced.upload()).isNull();
        assertThat(synced.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteResult.TestResultsResult runRes = new WriteResult.TestResultsResult(
                WriteStatus.COMMITTED, "P1", "m-1", "run-1", "rk-1", false,
                8, 1, 0, 1, 0, 10, 8, 2, 102L, "claude:s1", "author", "PUBLISHED", null);
        WriteOutputs.TestResultsRecorded recorded = WriteOutputs.testResultsRecorded(runRes);
        assertThat(recorded.upload()).isNull();
        assertThat(recorded.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.VerificationRecorded verRec = WriteOutputs.verificationRecorded(
                new WriteResult.RecordVerificationResult(WriteStatus.COMMITTED, "V-1", "P1", "PASSED",
                        List.of("P1-I-1"), 103L, "claude:s1", "reviewer"));
        assertThat(verRec.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.Saved saved = WriteOutputs.saved(
                new WriteResult.SaveResult(WriteStatus.COMMITTED, "issue", "P1-I-1", 1L, 104L, "claude:s1", "author"));
        assertThat(saved.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.Transitioned trans = WriteOutputs.transitioned(
                new WriteResult.TransitionResult(WriteStatus.COMMITTED, "issue", "P1-I-1", "OPEN", "RESOLVED",
                        2L, 105L, "claude:s1", "author", null));
        assertThat(trans.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.DeliverableRecorded deliv = WriteOutputs.deliverableRecorded(
                new WriteResult.RecordDeliverableResult(WriteStatus.COMMITTED, "issue", "P1-I-1", 5L, "RESOLVED",
                        "claude:s1", 2L, 106L, 107L, "claude:s1", "author"));
        assertThat(deliv.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.CaseRecorded caseRec = WriteOutputs.caseRecorded(
                new WriteResult.RecordCaseResult(WriteStatus.COMMITTED, "issue_case", "P1-I-1|1", 1L, "P1-I-1",
                        108L, "claude:s1", "author"));
        assertThat(caseRec.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.Linked linked = WriteOutputs.linked(
                new WriteResult.LinkResult(WriteStatus.COMMITTED, "issue_task", "P1-I-1|P1-T-1", false,
                        109L, "claude:s1", "author"));
        assertThat(linked.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        WriteOutputs.Corrected corrected = WriteOutputs.corrected(
                new WriteResult.CorrectResult(WriteStatus.COMMITTED, 104L, 110L, "claude:s1", "author"));
        assertThat(corrected.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);

        AdrOutputs.AdrSaved adrSaved = AdrOutputs.saved(
                new WriteResult.AdrResult(WriteStatus.COMMITTED, "adr", "ADR-0001", "P1", 1L, "ACCEPTED",
                        List.of(), 111L, "claude:s1", "author"));
        assertThat(adrSaved.withRulesNotice(notices).rulesNotice()).isEqualTo(notices);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6771")
    @Test
    @DisplayName("WriteOutputs.of(BatchResult) maps test-management and work-rule WriteResult variants with hoisted author and login")
    void batchedWriteOutputsCoversAllTestAndWorkRuleVariants() {
        WriteResult.TestCaseSaveResult caseRes = new WriteResult.TestCaseSaveResult(
                WriteStatus.COMMITTED, "P1", "P1-TC-UNIT-0001", "UNIT", "Title", "ACTIVE", 0L,
                List.of("m-1"), 200L, "claude:case", "author");
        WriteOutputs.Batched caseBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(caseRes)));
        assertThat(caseBatch.author()).isEqualTo("claude:case");
        assertThat(caseBatch.login()).isEqualTo("author");
        assertThat(caseBatch.results()).singleElement().isInstanceOf(WriteOutputs.TestCaseSaved.class);

        WriteResult.TestSyncResult syncRes = new WriteResult.TestSyncResult(
                WriteStatus.COMMITTED, "P1", "backend", List.of("m-1"), 5, 5, 0, List.of(), 0, List.of(), 5, 0, 201L,
                "claude:sync", "author", null);
        WriteOutputs.Batched syncBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(syncRes)));
        assertThat(syncBatch.author()).isEqualTo("claude:sync");
        assertThat(syncBatch.login()).isEqualTo("author");
        assertThat(syncBatch.results()).singleElement().isInstanceOf(WriteOutputs.TestSynced.class);

        WriteResult.TestResultsResult runRes = new WriteResult.TestResultsResult(
                WriteStatus.COMMITTED, "P1", "m-1", "run-1", "rk-1", false,
                5, 0, 0, 0, 0, 5, 5, 0, 202L, "claude:run", "author", "PUBLISHED", null);
        WriteOutputs.Batched runBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(runRes)));
        assertThat(runBatch.author()).isEqualTo("claude:run");
        assertThat(runBatch.login()).isEqualTo("author");
        assertThat(runBatch.results()).singleElement().isInstanceOf(WriteOutputs.TestResultsRecorded.class);

        WriteResult.TestWaiverResult waiverRes = new WriteResult.TestWaiverResult(
                WriteStatus.COMMITTED, "P1", "m-1", "w-1", "tc-1", "REQUESTED", 1L, 203L, "claude:waiver", "author");
        WriteOutputs.Batched waiverBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(waiverRes)));
        assertThat(waiverBatch.author()).isEqualTo("claude:waiver");
        assertThat(waiverBatch.login()).isEqualTo("author");
        assertThat(waiverBatch.results()).singleElement().isInstanceOf(WriteOutputs.TestWaiverChanged.class);

        WriteResult.RuleProposeResult proposeRes = new WriteResult.RuleProposeResult(
                WriteStatus.COMMITTED, "prop-1", "P1", "P1", "ADD", 204L, "claude:prop", "author");
        WriteOutputs.Batched proposeBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(proposeRes)));
        assertThat(proposeBatch.author()).isEqualTo("claude:prop");
        assertThat(proposeBatch.login()).isEqualTo("author");
        assertThat(proposeBatch.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.Saved.class, s -> {
            assertThat(s.entity()).isEqualTo("rule_proposal");
            assertThat(s.id()).isEqualTo("prop-1");
            assertThat(s.historyId()).isEqualTo(204L);
        });

        WriteResult.RulesAckResult ackWithHist = new WriteResult.RulesAckResult(
                WriteStatus.COMMITTED, "P1", 2L, "a".repeat(64), true, 205L, "claude:ack1", "author");
        WriteOutputs.Batched ackHistBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(ackWithHist)));
        assertThat(ackHistBatch.author()).isEqualTo("claude:ack1");
        assertThat(ackHistBatch.login()).isEqualTo("author");
        assertThat(ackHistBatch.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.Saved.class, s -> {
            assertThat(s.entity()).isEqualTo("rule_ack");
            assertThat(s.historyId()).isEqualTo(205L);
        });

        WriteResult.RulesAckResult ackNoHist = new WriteResult.RulesAckResult(
                WriteStatus.COMMITTED, "P1", 2L, "a".repeat(64), false, null, "claude:ack2", "author");
        WriteOutputs.Batched ackNoHistBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(ackNoHist)));
        assertThat(ackNoHistBatch.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.Saved.class, s ->
                assertThat(s.historyId()).isZero());

        WriteResult.RuleDecideResult decideRes = new WriteResult.RuleDecideResult(
                WriteStatus.COMMITTED, "prop-1", "P1", "P1", "ACCEPTED", 3L, 206L, "claude:decide", "reviewer");
        WriteOutputs.Batched decideBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(decideRes)));
        assertThat(decideBatch.author()).isEqualTo("claude:decide");
        assertThat(decideBatch.login()).isEqualTo("reviewer");
        assertThat(decideBatch.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.Saved.class, s -> {
            assertThat(s.entity()).isEqualTo("rule_proposal");
            assertThat(s.historyId()).isEqualTo(206L);
        });

        // Also exercises WriteResult.RulesPublishResult null newVersions normalization
        WriteResult.RulesPublishResult publishRes = new WriteResult.RulesPublishResult(
                WriteStatus.COMMITTED, "P1", "P1", 4L, "b".repeat(64), 4L, "c".repeat(64), null,
                "claude:pub", "reviewer");
        assertThat(publishRes.newVersions()).isEmpty();
        WriteOutputs.Batched publishBatch = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(publishRes)));
        assertThat(publishBatch.author()).isEqualTo("claude:pub");
        assertThat(publishBatch.login()).isEqualTo("reviewer");
        assertThat(publishBatch.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.Saved.class, s -> {
            assertThat(s.entity()).isEqualTo("rule");
            assertThat(s.id()).isEqualTo("P1");
            assertThat(s.version()).isEqualTo(4L);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6772")
    @Test
    @DisplayName("ReadOutputs.ProjectItems normalizes null items and ReadOutputs.projects maps CODE and non-CODE attribute definitions")
    void readOutputsProjectsMapsNullAndAttributeDefs() {
        ReadOutputs.ProjectItems emptyItems = new ReadOutputs.ProjectItems(null, false, null, null);
        assertThat(emptyItems.items()).isEmpty();

        CatalogService.ProjectView view = new CatalogService.ProjectView(
                "P1", "P1", "Project One", "Project One", true, 1L, true, Map.of(), false, false);
        Page<CatalogService.ProjectListing> page = new Page<>(
                List.of(new CatalogService.ProjectListing(view, null)), false, null);

        ReadOutputs.ProjectItems withoutDefs = ReadOutputs.projects(page, null);
        assertThat(withoutDefs.attributeDefs()).isNull();
        assertThat(withoutDefs.items()).hasSize(1);

        ProjectAttrDef codeDef = ProjectAttrDef.of(
                "kind", "종류", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, true, false, true, 5, "SOFTWARE", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, T0);
        ProjectAttrDef flagDef = ProjectAttrDef.of(
                "test_cases", "테스트", "Tests", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "N", null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER, T0);

        ReadOutputs.ProjectItems withDefs = ReadOutputs.projects(page, List.of(codeDef, flagDef));
        assertThat(withDefs.attributeDefs()).hasSize(2);
        assertThat(withDefs.attributeDefs().get(0).codeGroup()).isEqualTo("PROJECT_KIND");
        assertThat(withDefs.attributeDefs().get(1).codeGroup()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6773")
    @Test
    @DisplayName("ToolErrorMapper preserves an explicit min_hook_version detail on HOST_ATTESTATION_REQUIRED")
    void toolErrorMapperPreservesExplicitMinHookVersion() {
        StaticMessageSource source = new StaticMessageSource();
        source.addMessage(TrustCode.HOST_ATTESTATION_REQUIRED.messageKey(), Locale.ENGLISH, "Attestation required");
        ToolErrorMapper mapper = new ToolErrorMapper(new MessageSourceAccessor(source, Locale.ENGLISH));

        ToolError enriched = mapper.map(new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of()));
        assertThat(enriched.details()).containsEntry("min_hook_version", List.of(WorkRuleText.MIN_HOOK_VERSION));

        ToolError preserved = mapper.map(new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of(),
                Map.of("min_hook_version", List.of("99.0.0"))));
        assertThat(preserved.details().get("min_hook_version")).containsExactly("99.0.0");

        // Field-level round-trip mapping for WriteOutputs.TestSynced and WriteOutputs.ofBatchItem(TestCaseSaved)
        var syncResult = new WriteResult.TestSyncResult(WriteStatus.COMMITTED, "P1",
                "backend", List.of("M1", "M2"), 11, 22, 33,
                List.of(new WriteResult.TestSyncResult.UnnumberedTest("demo.A.listed()", "INT")), 44,
                List.of(new WriteResult.TestSyncResult.CaseWithoutTest("P1-TC-UNIT-0001", "demo.A.gone()")), 55, 66, 88L,
                "claude:s", "author", null);
        WriteOutputs.TestSynced syncedOut = WriteOutputs.testSynced(syncResult, null);
        assertThat(syncedOut.status()).isEqualTo(WriteStatus.COMMITTED);
        assertThat(syncedOut.projectId()).isEqualTo("P1");
        assertThat(syncedOut.suite()).isEqualTo("backend");
        assertThat(syncedOut.milestoneIds()).containsExactly("M1", "M2");
        assertThat(syncedOut.tests()).isEqualTo(11);
        assertThat(syncedOut.linkedCases()).isEqualTo(22);
        assertThat(syncedOut.unnumbered()).isEqualTo(33);
        assertThat(syncedOut.unnumberedTests()).containsExactly(new WriteOutputs.UnnumberedTest("demo.A.listed()", "INT"));
        assertThat(syncedOut.unlinkedCases()).isEqualTo(44);
        assertThat(syncedOut.casesWithoutTest())
                .containsExactly(new WriteOutputs.CaseWithoutTest("P1-TC-UNIT-0001", "demo.A.gone()"));
        assertThat(syncedOut.milestoneLinked()).isEqualTo(55);
        assertThat(syncedOut.milestoneDisabled()).isEqualTo(66);
        assertThat(syncedOut.historyId()).isEqualTo(88L);

        var savedCase = new WriteResult.TestCaseSaveResult(WriteStatus.COMMITTED, "P1",
                "P1-TC-SEC-0007", "SEC", "Guard Title", "ACTIVE", 3L, List.of("M1", "M2"), 99L, "claude:s", "author");
        WriteOutputs.Batched batchedCase = WriteOutputs.of(new BatchResult(WriteStatus.COMMITTED, 1, List.of(savedCase)));
        assertThat(batchedCase.results()).singleElement().isInstanceOfSatisfying(WriteOutputs.TestCaseSaved.class, s -> {
            assertThat(s.projectId()).isEqualTo("P1");
            assertThat(s.id()).isEqualTo("P1-TC-SEC-0007");
            assertThat(s.kind()).isEqualTo("SEC");
            assertThat(s.title()).isEqualTo("Guard Title");
            assertThat(s.state()).isEqualTo("ACTIVE");
            assertThat(s.version()).isEqualTo(3L);
            assertThat(s.milestoneIds()).containsExactly("M1", "M2");
            assertThat(s.historyId()).isEqualTo(99L);
        });
    }
}
