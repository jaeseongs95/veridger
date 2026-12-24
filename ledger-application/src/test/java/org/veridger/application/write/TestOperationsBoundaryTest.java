// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;

@VeridgerKind("UNIT")
class TestOperationsBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");
    private static final String SHA = Sha256.ofText("payload").hex();

    private static WriteContext ctx() {
        return new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR), Reason.of("valid boundary test reason"),
                OperationKey.parse(UUID.randomUUID().toString()));
    }

    private static Project project() {
        Project p = mock(Project.class);
        when(p.id()).thenReturn(ProjectId.of("P1"));
        when(p.code()).thenReturn(ProjectCode.of("ACME"));
        return p;
    }

    /** A pass of the case, as an inline call gives it. */
    private static ResultInput pass(String caseId) {
        return new ResultInput(caseId, "PASS", false, 1, 5L, null, null);
    }

    private static void assertValidation(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String path,
            ValidationReason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.issues().getFirst().path()).isEqualTo(path);
            assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1034")
    @Test
    void testResultsOperationCoversUploadEntriesBeginReplayReopenAndPublishIngestErrors() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        java.util.concurrent.atomic.AtomicReference<@Nullable TestIngestStore> storeRef = new java.util.concurrent.atomic.AtomicReference<>();
        ObjectProvider<TestIngestStore> store = new ObjectProvider<>() {
            @Override
            public @Nullable TestIngestStore getIfAvailable() {
                return storeRef.get();
            }

            @Override
            public @Nullable TestIngestStore getIfUnique() {
                return storeRef.get();
            }
        };
        TestIngestRoom room = mock(TestIngestRoom.class);
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);

        TestResultsOperation op = new TestResultsOperation(gate, receipts, rows, ids, milestones, cases, runs,
                milestonePin, standings, history, CLOCK, ingests, store, TestIngestProperties.defaults(), room, ackGate,
                new TestResultRows(cases));

        // Static upload() validation bounds.
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(null, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(0L, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(IngestLimits.MAX_FILE_BYTES + 1, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, null, "JUNIT_XML")),
                "upload.sha256", ValidationReason.REQUIRED);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, "not-sha", "JUNIT_XML")),
                "upload.sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX);

        // source() covers CI, OAUTH, and LOCAL.
        assertThat(TestResultsOperation.source(AuthorId.of("ci:tok-1"))).isEqualTo(TestRunSource.CI);
        assertThat(TestResultsOperation.source(AuthorId.of(AuthorId.OAUTH_PREFIX + "sub-1"))).isEqualTo(TestRunSource.OAUTH);
        assertThat(TestResultsOperation.source(AUTHOR)).isEqualTo(TestRunSource.LOCAL);

        // prepare() entries validation: empty, > MAX_RESULTS, null item (the fields of a result: TestResultRowsTest).
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, List.of(), "r")),
                "results", ValidationReason.MUST_HOLD_ITEMS);
        List<ResultInput> tooMany = Collections.nCopies(TestResultsOperation.MAX_RESULTS + 1, pass("ACME-TC-UNIT-0001"));
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, tooMany, "r")),
                "results", ValidationReason.MUST_HOLD_ITEMS);
        assertValidation(() -> op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null,
                Collections.singletonList(null), "r")),
                "results[0]", ValidationReason.REQUIRED);

        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(runs.ensureSummary("P1", "M1")).thenReturn(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0L, 0L));
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.empty());
        var prepByCaseId = op.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk-1", null,
                List.of(pass("ACME-TC-UNIT-0001"), pass("ACME-TC-UNIT-0002")), "r"));

        // Empty milestone -> TEST_MILESTONE_EMPTY.
        when(cases.milestoneLinks("P1", "M1")).thenReturn(Map.of());
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx()))
                .satisfies(refusal("milestone_id", ValidationReason.TEST_MILESTONE_EMPTY));

        // Non-empty milestone, but reported case not linked -> TEST_CASE_NOT_IN_MILESTONE.
        when(cases.milestoneLinks("P1", "M1")).thenReturn(Map.of("ACME-TC-UNIT-0099",
                new TestCaseRepository.MilestoneLink("P1", "ACME-TC-UNIT-0099", "M1", false, 0L, AUTHOR.value(), NOW)));
        when(cases.casesOfProject(eq("P1"), any())).thenReturn(Map.of());
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(Map.of());
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx()))
                .satisfies(refusal("results[0]", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, "ACME-TC-UNIT-0001"));

        // execute() runKey reused across a different milestone -> TEST_RUN_KEY_REUSED.
        TestRunRepository.Run otherMsRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M2", 1,
                "rk-1", "any", null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.of(otherMsRun));
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx()))
                .satisfies(refusal("run_key", ValidationReason.TEST_RUN_KEY_REUSED, "ACME-TR-0001"));

        // A published run of the same milestone whose stored digest is not the one of these results is a spent run key.
        TestRunRepository.Run otherDigest = new TestRunRepository.Run("ACME-TR-0003", "P1", "M1", 3,
                "rk-1", SHA, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.of(otherDigest));
        assertThatThrownBy(() -> prepByCaseId.execute().apply(ctx()))
                .satisfies(refusal("run_key", ValidationReason.TEST_RUN_KEY_REUSED, "ACME-TR-0003"));

        // begin() edge cases: store available, wrong milestone reuse, PURGED on PUBLISHED replay vs PURGED on OPEN refusal, reopen() race.
        storeRef.set(mock(TestIngestStore.class));
        UploadInput upInput = new UploadInput(20L, SHA, "TEST_NDJSON");
        String upDigest = TestResultsOperation.uploadDigest(new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.TEST_NDJSON), null);
        var prepBegin = op.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk-up", null, null, upInput, null, "r"));

        // Reused runKey on different milestone -> TEST_RUN_KEY_REUSED.
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(otherMsRun));
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx()))
                .satisfies(refusal("run_key", ValidationReason.TEST_RUN_KEY_REUSED, "ACME-TR-0001"));

        // PUBLISHED run with PURGED ingest & sameFile -> replayed cleanly!
        TestRunRepository.Run pubSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 2L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L);
        TestIngestRepository.Ingest purgedFile = new TestIngestRepository.Ingest("ing-p", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.PURGED, null, null, AUTHOR.value(), NOW, NOW);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(pubSame));
        when(ingests.ofRun("P1", "ACME-TR-0002")).thenReturn(Optional.of(purgedFile));
        when(standings.of("P1", "M1")).thenReturn(Map.of());
        when(room.answer(purgedFile)).thenReturn(new WriteResult.TestResultsResult.Upload("ing-p", 20L, SHA,
                "TEST_NDJSON", 20L, "PURGED", null));
        assertThat(prepBegin.execute().apply(ctx()).replayed()).isTrue();

        // OPEN run with PURGED ingest -> refused as TEST_RUN_KEY_REUSED!
        TestRunRepository.Run openSame = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx()))
                .satisfies(refusal("run_key", ValidationReason.TEST_RUN_KEY_REUSED, "ACME-TR-0002"));

        // FAILED_IMPORT with 0 shards where runs.reopen returns false -> IllegalStateException.
        TestRunRepository.Run failedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.FAILED_IMPORT, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(failedRun));
        when(runs.shards("ACME-TR-0002")).thenReturn(0);
        when(runs.reopen(failedRun, upDigest, null)).thenReturn(false);
        assertThatThrownBy(() -> prepBegin.execute().apply(ctx()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the run changed under its project lock: ACME-TR-0002");

        // publishIngest errors: OPEN+STAGED, SEALED+FAILED, SEALED missing shards.
        var prepPub = op.prepare(new TestResultsCommand("op", "P1", "M1", null, null, null, null, null, "ing-pub", "r"));
        TestIngestRepository.Ingest stagedPub = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.STAGED, null, null, AUTHOR.value(), NOW, NOW);
        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx()))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "OPEN"));

        TestRunRepository.Run sealedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 2, TestRunState.SEALED, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        TestIngestRepository.Ingest failedIng = new TestIngestRepository.Ingest("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.FAILED, 1L, "BAD", AUTHOR.value(), NOW, NOW);
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(sealedRun));
        when(ingests.find("ing-pub")).thenReturn(Optional.of(failedIng));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx()))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "FAILED"));

        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.shards("ACME-TR-0002")).thenReturn(1);
        assertThatThrownBy(() -> prepPub.execute().apply(ctx()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a sealed run lacks shards: ACME-TR-0002");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7743")
    @Test
    void testScopeOperationAndTestScopesCoverAllValidationMilestoneAndReductionBranches() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        TestMilestones milestones = mock(TestMilestones.class);
        MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        TestCaseRepository catalog = mock(TestCaseRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestScopes scoping = mock(TestScopes.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestGate testGate = mock(TestGate.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestScopeOperation op = new TestScopeOperation(gate, receipts, rows, milestones, milestoneRows, catalog,
                new TestTags(mock(TestTagRepository.class)), scopes, scoping, runs, milestonePin, standings, testGate, history, CLOCK);

        // prepare() & owner() validation errors.
        record BadScope(TestScopeCommand cmd, String path, ValidationReason reason) {
        }
        List<BadScope> badScopeCmds = List.of(
                new BadScope(new TestScopeCommand("op", "P1", "   ", "ACME-I-0001", "add", null, null, null, "TAG", "a", null, null),
                        "entity", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "   ", "add", null, null, null, "TAG", "a", null, null),
                        "id", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", null, null, null, null, "TAG", "a", null, null),
                        "action", ValidationReason.UNKNOWN_VALUE),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "TAG", "a", 1, null),
                        "selector_no", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, null, "a", null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "   ", "a", null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "PREFIX", "pkg.", null, null),
                        "kind", ValidationReason.UNKNOWN_VALUE),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "CASE", "pkg.A.t1()", null, null),
                        "pattern", ValidationReason.TEST_ID_FORMAT),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "CASE", null, null, null),
                        "pattern", ValidationReason.TEST_ID_FORMAT),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KIND", "unit", null, null),
                        "pattern", ValidationReason.TEST_CASE_KIND_FORMAT),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "TAG", "a".repeat(201), null, null),
                        "pattern", ValidationReason.MUST_BE_AT_MOST_CHARS),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, null, null),
                        "selector_no", ValidationReason.REQUIRED),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, 0, null),
                        "selector_no", ValidationReason.MUST_BE_POSITIVE),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, "p", 1, null),
                        "pattern", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, "TAG", null, 1, null),
                        "kind", ValidationReason.EXISTS_ONLY_FOR),
                new BadScope(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, "INCLUDE", null, null, 1, null),
                        "mode", ValidationReason.EXISTS_ONLY_FOR));
        for (BadScope bad : badScopeCmds) {
            assertValidation(() -> op.prepare(bad.cmd()), bad.path(), bad.reason());
        }

        // Wrong project -> TARGET_IN_OTHER_PROJECT.
        Issue otherProjIssue = mock(Issue.class);
        when(otherProjIssue.projectId()).thenReturn(ProjectId.of("P2"));
        when(gate.elsewhere(any(), any(), any())).thenAnswer(call -> call.getArgument(2));
        when(rows.issue(IssueId.of("ACME-I-0001"))).thenReturn(otherProjIssue);
        var addCmd = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", "M1", null,
                "   ", "CASE", " ACME-TC-UNIT-0001 ", null, null));
        assertThatThrownBy(() -> addCmd.execute().apply(ctx()))
                .satisfies(refusal("id", ValidationReason.TARGET_IN_OTHER_PROJECT, "P1"));

        // Same project, milestone checks: named milestone not accepting work -> MILESTONE_NOT_ACTIVE;
        // mismatched milestone with existing selector -> TEST_SCOPE_MILESTONE.
        Issue sameProjIssue = mock(Issue.class);
        when(sameProjIssue.projectId()).thenReturn(ProjectId.of("P1"));
        when(rows.issue(IssueId.of("ACME-I-0001"))).thenReturn(sameProjIssue);
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0001");
        when(milestones.milestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.CLOSED, 1)));
        when(scopes.selectors(owner)).thenReturn(List.of());
        assertThatThrownBy(() -> addCmd.execute().apply(ctx()))
                .satisfies(failedWith(TransitionCode.MILESTONE_NOT_ACTIVE, "1.0", "CLOSED"));

        // Existing selectors belong to M2 while command names M1 -> TEST_SCOPE_MILESTONE.
        TestScopeRepository.Selector existingSel = new TestScopeRepository.Selector("P1", "ISSUE", "ACME-I-0001", 1,
                "M2", TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT", AUTHOR.value(), NOW);
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.ACTIVE, 1)));
        when(scopes.selectors(owner)).thenReturn(List.of(existingSel));
        assertThatThrownBy(() -> addCmd.execute().apply(ctx()))
                .satisfies(refusal("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, "1.0"));

        // A rule names a case of this project; a scope may have any number of rules.
        when(scopes.selectors(owner)).thenReturn(IntStream.rangeClosed(1, 500).mapToObj(no ->
                new TestScopeRepository.Selector("P1", "ISSUE", "ACME-I-0001", no, "M1", TestSelectorMode.INCLUDE,
                        TestPatternKind.CASE, "ACME-TC-UNIT-1%03d".formatted(no), AUTHOR.value(), NOW)).toList());
        when(scopes.nextSelectorNo(owner)).thenReturn(501);
        when(catalog.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> addCmd.execute().apply(ctx()))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.args()).containsExactly("test_case", "ACME-TC-UNIT-0001"));
        when(catalog.findCase("P1", "ACME-TC-UNIT-0001"))
                .thenReturn(Optional.of(TestCases.active("ACME-TC-UNIT-0001", "P1")));
        addCmd.execute().apply(ctx());
        verify(scopes).insertSelector(new TestScopeRepository.Selector("P1", "ISSUE", "ACME-I-0001", 501, "M1",
                TestSelectorMode.INCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-0001", AUTHOR.value(), NOW));

        // REMOVE nonexistent selector -> NOT_FOUND.
        when(scopes.selectors(owner)).thenReturn(List.of());
        var rmMissing = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "remove", "M1", null,
                null, null, null, 99, null));
        assertThatThrownBy(() -> rmMissing.execute().apply(ctx()))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("test_selector", "ACME-I-0001#99");
                });

        // Neither the item nor the command names a milestone: TEST_SCOPE_MILESTONE with a dash in its place.
        when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of());
        var noMs = op.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null,
                null, "KIND", "UNIT", null, null));
        assertThatThrownBy(() -> noMs.execute().apply(ctx()))
                .satisfies(refusal("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, "-"));

        // TestScopes unit coverage: select empty, matchesSingle, checkMilestoneReduction, checkSingleCaseReduction, updateCaseInMilestone.
        TestCaseRepository realCases = mock(TestCaseRepository.class);
        TestScopeRepository realScopes = mock(TestScopeRepository.class);
        EntityLookupRepository realLookup = mock(EntityLookupRepository.class);
        TestScopes ts = new TestScopes(realCases, mock(TestTagRepository.class), realScopes, realLookup, testGate, standings);

        TestCaseRepository.Case activeC1 = TestCases.active("ACME-TC-UNIT-0001", "P1");
        TestCaseRepository.Case retiredC2 = TestCases.of("ACME-TC-UNIT-0002", "P1", TestCaseState.RETIRED);
        TestSelector unitRule = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        assertThat(ts.select("P1", List.of(), TestCases.candidates(activeC1))).isEmpty();
        assertThat(ts.select("P1", List.of(unitRule), List.of())).isEmpty();
        assertThat(TestScopes.matchesSingle(List.of(unitRule), retiredC2, Set.of())).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(unitRule), activeC1, Set.of())).isTrue();

        TestScopeRepository.Owner closedOwner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0002");
        TestScopeRepository.Owner emptyBeforeOwner = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of(
                closedOwner, List.of(existingSel),
                emptyBeforeOwner, List.of(existingSel)));
        when(realScopes.membersOfMilestone("M1")).thenReturn(Map.of(closedOwner, Set.of("ACME-TC-UNIT-0001")));
        when(realLookup.findAny(any())).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE,
                        new EntityLookupRepository.Found("ACME-I-0002", "P1", "VERIFIED", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("ACME-T-0001", "P1", "ACTIVE", 0L, null)),
                new EntityLookupRepository.TypedFound(HistoryEntity.SPEC,
                        new EntityLookupRepository.Found("ACME-S-0001", "P1", "ACTIVE", 0L, null))));
        assertThat(ts.checkMilestoneReduction("P1", "M1", List.of(), Map.of()).blocks()).isFalse();

        // Open task losing an unmet case blocks checkSingleCaseReduction even when beforeCount >= 2;
        // losing a satisfied (MET) case does not block when beforeCount >= 2, but blocks when beforeCount == 1.
        when(realScopes.ownersOfCaseInMilestone("P1", "M1", "ACME-TC-UNIT-0001")).thenReturn(List.of(emptyBeforeOwner));
        when(realScopes.memberCount(emptyBeforeOwner)).thenReturn(2);
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of(emptyBeforeOwner,
                List.of(new TestScopeRepository.Selector("P1", "TASK", "ACME-T-0001", 1, "M1", TestSelectorMode.INCLUDE,
                        TestPatternKind.TAG, "FAST", "user:a", Instant.EPOCH))));
        TestScopes.ScopeReduction failFromTwo = ts.checkSingleCaseReduction("P1", "M1", activeC1, Set.of(), TestStanding.FAIL);
        assertThat(failFromTwo.blocks()).isTrue();
        assertThat(failFromTwo.unmetLost()).isEqualTo(1);
        assertThat(failFromTwo.beforeSize()).isEqualTo(2);
        assertThat(failFromTwo.afterSize()).isEqualTo(1);
        TestScopes.ScopeReduction notRunFromTwo = ts.checkSingleCaseReduction("P1", "M1", activeC1, Set.of(), TestStanding.NOT_RUN);
        assertThat(notRunFromTwo.blocks()).isTrue();
        assertThat(notRunFromTwo.unmetLost()).isEqualTo(1);
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, Set.of(), TestStanding.MET).blocks()).isFalse();

        when(realScopes.memberCount(emptyBeforeOwner)).thenReturn(1);
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, Set.of(), TestStanding.MET).blocks()).isTrue();
        assertThat(ts.checkSingleCaseReduction("P1", "M1", activeC1, Set.of(), TestStanding.FAIL).blocks()).isTrue();

        // updateCaseInMilestone adds when active & enabled & matching, removes when disabled.
        when(realScopes.selectorsOfMilestone("P1", "M1")).thenReturn(Map.of(emptyBeforeOwner, List.of(existingSel)));
        ts.updateCaseInMilestone("P1", "M1", activeC1, Set.of(), true);
        verify(realScopes).addMember(emptyBeforeOwner, "P1", "M1", "ACME-TC-UNIT-0001");
        ts.updateCaseInMilestone("P1", "M1", activeC1, Set.of(), false);
        verify(realScopes).removeMember(emptyBeforeOwner, "ACME-TC-UNIT-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7744")
    @Test
    void consoleCasesMilestonesAndGateCoverTheirBranches() {
        Rows rows = mock(Rows.class);
        ProjectAttributeService attrSvc = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);

        // 1. ConsoleTestCaseOperation, TestMilestones, TestGate boundaries.
        TestCaseSaveOperation saveOp = mock(TestCaseSaveOperation.class);
        LinkOperation linkOp = mock(LinkOperation.class);
        MilestoneRepository msRepo = mock(MilestoneRepository.class);
        ConsoleTestCaseOperation consoleCases = new ConsoleTestCaseOperation(rows, saveOp, linkOp, milestones,
                cases, runs, milestonePin, scopes, standings, history, CLOCK);
        OwnerIdentity ownerId = OwnerIdentity.of("admin");
        // ConsoleTestCaseOperation.create leaves blank tags out and carryOverCases rejects identical milestones.
        TestCaseSaveResult createdRes = new TestCaseSaveResult(WriteStatus.COMMITTED, "P1", "ACME-TC-MANUAL-0001",
                "MANUAL", "T1", "ACTIVE", 0L, List.of(), 1L, "owner", "owner");
        when(saveOp.runAsConsole(any())).thenReturn(createdRes);
        assertThat(consoleCases.create(ownerId, new CreateCaseCommand("P1", "MANUAL", "T1", "Purpose", null, null, null,
                null, null, null, null, Arrays.asList(" ", null), List.of(), List.of(), "op-create-1")).id())
                .isEqualTo("ACME-TC-MANUAL-0001");
        assertValidation(() -> consoleCases.carryOverCases(ownerId, "P1", "M1", "M1", "op-carry-1"),
                "fromMilestoneId", ValidationReason.MUST_DIFFER_FROM);

        // TestMilestones requires either id or name.
        TestMilestones realMs = new TestMilestones(attrSvc, msRepo);
        assertThatThrownBy(() -> realMs.milestone("P1", "   ", null))
                .satisfies(refusal("milestone_id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> realMs.milestone("P1", null, "   "))
                .satisfies(refusal("milestone_id", ValidationReason.REQUIRED));

        // TestGate: non-issue/task entity -> NOT_REQUIRED; empty members -> TESTS_INCOMPLETE + milestonePin.pin.
        TestScopeRepository gateScopes = mock(TestScopeRepository.class);
        TestMilestonePin gatePin = mock(TestMilestonePin.class);
        TestGate testGate = new TestGate(attrSvc, gateScopes, standings, gatePin, mock(VerificationRepository.class),
                mock(HistoryRepository.class), mock(TestCompletionWaiverRepository.class), CLOCK);
        assertThat(testGate.status(HistoryEntity.SPEC, "ACME-S-0001", ProjectId.of("P1")).required()).isFalse();

        ProjectAttrDef tcDef = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "t", "t", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        ProjectAttrDef tgDef = ProjectAttrDef.of(ProjectAttrDef.TEST_GATE, "g", "g", AttributeFormat.FLAG, null,
                false, false, false, true, 1, "Y", null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        when(attrSvc.of("P1")).thenReturn(new ProjectAttributes("P1", List.of(tcDef, tgDef), List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "Y"))));
        TestScopeRepository.Owner gateOwner = new TestScopeRepository.Owner("ISSUE", "ACME-I-0001");
        when(gateScopes.selectors(gateOwner)).thenReturn(List.of(new TestScopeRepository.Selector("P1", "ISSUE",
                "ACME-I-0001", 1, "M1", TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT", AUTHOR.value(), NOW)));
        when(gateScopes.members(gateOwner)).thenReturn(Set.of());
        WriteContext agent = new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR), new Reason("the work is done"),
                new OperationKey("op-gate"));
        assertThatThrownBy(() -> testGate.waiverOf(agent, HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .satisfies(failedWith(TransitionCode.TESTS_INCOMPLETE, "issue", "ACME-I-0001", "members=0", "M1"));
        verify(gatePin).pin("P1", "M1");

        // Work without a scope blocks too: it names no milestone, so none is locked, and a waiver records none.
        assertThatThrownBy(() -> testGate.waiverOf(agent, HistoryEntity.ISSUE, "ACME-I-0002", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE);
                    assertThat(e.args()).containsExactly("issue", "ACME-I-0002", "members=0", "-");
                    assertThat(e.details()).doesNotContainKey("milestone_id");
                });
        TestGate.Status waived = Objects.requireNonNull(testGate.waiverOf(agent, HistoryEntity.ISSUE, "ACME-I-0002",
                ProjectId.of("P1"), IssueStatus.RESOLVED, "no test covers a text change"));
        assertThat(waived.milestoneId()).isNull();
        verifyNoMoreInteractions(gatePin);

        // A milestone that is gone (the pin finds nothing to lock) fails loudly instead of silently skipping Tier 9 lock.
        LookupException gone = new LookupException(LookupCode.NOT_FOUND, List.of("milestone", "M1"));
        org.mockito.Mockito.doThrow(gone).when(gatePin).pin("P1", "M1");
        assertThatThrownBy(() -> testGate.waiverOf(agent, HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1"),
                IssueStatus.RESOLVED, null))
                .isSameAs(gone);
        org.mockito.Mockito.doNothing().when(gatePin).pin("P1", "M1");

        assertThat(testGate.status(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1")).blocks()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7745")
    @Test
    @DisplayName("a value of a control character is refused for that character in every field of a test scope, a milestone and a staged file, not taken for one that was left out")
    void aControlCharacterIsNoMissingValue() {
        TestMilestones milestones = new TestMilestones(mock(ProjectAttributeService.class), mock(MilestoneRepository.class));
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestScopeOperation scope = new TestScopeOperation(mock(WriteGate.class), mock(ReceiptService.class),
                mock(Rows.class), milestones, mock(MilestoneRepository.class), cases,
                new TestTags(mock(TestTagRepository.class)), mock(TestScopeRepository.class), mock(TestScopes.class), runs,
                mock(TestMilestonePin.class), mock(TestStandings.class), mock(TestGate.class), mock(HistoryWriter.class),
                CLOCK);

        refusedForTab(() -> scope.prepare(new TestScopeCommand("op", "P1", "\t", "ACME-I-0001", "add", null, null, null,
                "KIND", "UNIT", null, null)), "entity");
        refusedForTab(() -> scope.prepare(new TestScopeCommand("op", "P1", "issue", "\t", "add", null, null, null,
                "KIND", "UNIT", null, null)), "id");
        refusedForTab(() -> scope.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, "\t",
                "KIND", "UNIT", null, null)), "mode");
        refusedForTab(() -> scope.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null,
                "\t", "UNIT", null, null)), "kind");
        refusedForTab(() -> scope.prepare(new TestScopeCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null,
                "CASE", "\t", null, null)), "pattern");
        refusedForTab(() -> milestones.milestone("P1", "\t", null), "milestone_id");
        refusedForTab(() -> milestones.milestone("P1", null, "\t"), "milestone");
        refusedForTab(() -> TestResultsOperation.ingestId("\t"), "ingest_id");
        refusedForTab(() -> TestResultsOperation.upload(new UploadInput(10L, "\t", "JUNIT_XML")), "upload.sha256");
        assertThatThrownBy(() -> TestResultsOperation.ingestId(" "))
                .satisfies(refusal("ingest_id", ValidationReason.REQUIRED));
    }

    private static void refusedForTab(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String path) {
        assertThatThrownBy(call).as(path).satisfies(refusal(path, ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7746")
    @Test
    @DisplayName("uploadDigest separates upload fields and null vs empty environment losslessly")
    void uploadDigestPreventsDelimiterCollisions() {
        TestResultsOperation.Upload ndjson = new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.TEST_NDJSON);
        TestResultsOperation.Upload junit = new TestResultsOperation.Upload(20L, Sha256.of(SHA),
                TestIngestFormat.JUNIT_XML);
        assertThat(TestResultsOperation.uploadDigest(ndjson, null))
                .isNotEqualTo(TestResultsOperation.uploadDigest(ndjson, ""));
        assertThat(TestResultsOperation.uploadDigest(ndjson, "ci\u0000extra\nenvironment\u0000v2"))
                .isNotEqualTo(TestResultsOperation.uploadDigest(ndjson, "ci\u0000extra"));
        assertThat(TestResultsOperation.uploadDigest(ndjson, "env"))
                .isNotEqualTo(TestResultsOperation.uploadDigest(junit, "env"));
    }
}
