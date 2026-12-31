// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import org.veridger.application.tests.RecordItems;
import org.veridger.application.LedgerApplicationConfiguration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.assertArg;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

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
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand.UploadInput;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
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
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
import org.veridger.testformat.IngestLimits;

@VeridgerKind("UNIT")
class TestOperationsBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");
    private static final String SHA = Sha256.ofText("payload").hex();

    private static WriteContext ctx() {
        return WriteContext.of(GateSession.of(AUTHOR, Channel.AUTHOR), Reason.of("valid boundary test reason"),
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
            ValidationReason reason, String... args) {
        assertThatThrownBy(call).satisfies(refusal(path, reason, args));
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
        java.util.concurrent.atomic.AtomicReference<@Nullable TestIngestStore> storeRef =
                new java.util.concurrent.atomic.AtomicReference<>();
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
        TestIngestRoom room = new TestIngestRoom(ingests, store, mock(UploadStagingRepository.class),
                TestIngestProperties.defaults());
        WorkRuleAckGate ackGate = mock(WorkRuleAckGate.class);

        WriteTools tools = new WriteTools(gate, receipts, rows, history, CLOCK);
        TestResultsOperation op = new TestResultsOperation(tools, milestones,
                new CaseMilestones(cases, runs, milestonePin, mock(MilestoneRepository.class), mock(TestScopes.class), standings),
                runs, new TestRuns(tools, ids, runs, standings), room, ackGate, new TestResultRows(cases));

        // Static upload() validation bounds.
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(null, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE, "1", Long.toString(IngestLimits.MAX_FILE_BYTES));
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(0L, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE, "1", Long.toString(IngestLimits.MAX_FILE_BYTES));
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(IngestLimits.MAX_FILE_BYTES + 1, SHA, "JUNIT_XML")),
                "upload.size", ValidationReason.OUT_OF_RANGE, "1", Long.toString(IngestLimits.MAX_FILE_BYTES));
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, null, "JUNIT_XML")),
                "upload.sha256", ValidationReason.REQUIRED);
        assertValidation(() -> TestResultsOperation.upload(new UploadInput(10L, "not-sha", "JUNIT_XML")),
                "upload.sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64");

        // source() covers CI, OAUTH, and LOCAL.
        assertThat(TestRuns.source(AuthorId.of("ci:tok-1"))).isEqualTo(TestRunSource.CI);
        assertThat(TestRuns.source(AuthorId.of(AuthorId.OAUTH_PREFIX + "sub-1"))).isEqualTo(TestRunSource.OAUTH);
        assertThat(TestRuns.source(AUTHOR)).isEqualTo(TestRunSource.LOCAL);

        // prepare() entries validation: empty, null item (the fields of a result: TestResultRowsTest).
        assertValidation(() -> op.prepare(TestResultsCommand.of("op", "P1", "M1", null, null, null, List.of(), "r")),
                "results", ValidationReason.REQUIRED);
        assertValidation(() -> op.prepare(TestResultsCommand.of("op", "P1", "M1", null, null, null,
                Collections.singletonList(null), "r")),
                "results[0]", ValidationReason.REQUIRED);

        Project proj = project();
        when(rows.project(ProjectId.of("P1"))).thenReturn(proj);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(runs.ensureSummary("P1", "M1")).thenReturn(new TestRunRepository.Summary("P1", "M1", 0, 0, 0, 0, 0L, 0L));
        when(runs.runByKey("P1", "rk-1")).thenReturn(Optional.empty());
        var prepByCaseId = op.prepare(TestResultsCommand.of("op", "P1", "M1", null, "rk-1", null,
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
        TestIngestRepository.Ingest purgedFile = TestIngestRepository.Ingest.of("ing-p", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.PURGED, null, null, AUTHOR.value(), NOW, NOW);
        when(runs.runByKey("P1", "rk-up")).thenReturn(Optional.of(pubSame));
        when(ingests.ofRun("P1", "ACME-TR-0002")).thenReturn(Optional.of(purgedFile));
        when(standings.tally("P1", "M1")).thenReturn(TestTally.EMPTY);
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
        TestIngestRepository.Ingest stagedPub = TestIngestRepository.Ingest.of("ing-pub", "P1", "M1", "ACME-TR-0002",
                SHA, 20L, TestIngestFormat.TEST_NDJSON, "2", TestIngestState.STAGED, null, null, AUTHOR.value(), NOW, NOW);
        when(ingests.find("ing-pub")).thenReturn(Optional.of(stagedPub));
        when(runs.run("ACME-TR-0002")).thenReturn(Optional.of(openSame));
        assertThatThrownBy(() -> prepPub.execute().apply(ctx()))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_STATE, "OPEN"));

        TestRunRepository.Run sealedRun = new TestRunRepository.Run("ACME-TR-0002", "P1", "M1", 2,
                "rk-up", upDigest, null, TestRunSource.LOCAL, null, null, null, 2, TestRunState.SEALED, null, 0, 0, 0, 0, 0,
                AUTHOR.value(), NOW, null, 0L);
        TestIngestRepository.Ingest failedIng = TestIngestRepository.Ingest.of("ing-pub", "P1", "M1", "ACME-TR-0002",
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

    /** The operation on test scopes with everything around it replaced; the issue ACME-I-0001 is one of the project P1. */
    private static final class ScopeBench {

        static final TestScopeRepository.Owner OWNER = new TestScopeRepository.Owner("ISSUE", "ACME-I-0001");

        final WriteGate gate = mock(WriteGate.class);
        final Rows rows = mock(Rows.class);
        final TestMilestones milestones = mock(TestMilestones.class);
        final MilestoneRepository milestoneRows = mock(MilestoneRepository.class);
        final TestCaseRepository catalog = mock(TestCaseRepository.class);
        final TestScopeRepository scopes = mock(TestScopeRepository.class);
        final TestLinkOperation operation;

        ScopeBench() {
            TestScopes scoping = mock(TestScopes.class);
            WriteTools tools = new WriteTools(gate, mock(ReceiptService.class), rows, mock(HistoryWriter.class), CLOCK);
            NewLinks newLinks = new NewLinks(tools, catalog, new TestTags(mock(TestTagRepository.class)), scopes);
            LinkSubjects subjects = new LinkSubjects(tools, mock(IssueCaseRepository.class), mock(AdrRepository.class),
                    mock(WorkRuleReadRepository.class), mock(WorkRuleAckGate.class), mock(PurposeRepository.class),
                        new RecordItems(new LedgerApplicationConfiguration().recordItemParser()));
            CaseMilestones caseMilestones = new CaseMilestones(catalog, mock(TestRunRepository.class),
                    mock(TestMilestonePin.class), milestoneRows, scoping, mock(TestStandings.class));
            operation = new TestLinkOperation(tools, milestones, scopes, subjects, newLinks,
                    new ScopeLinkChange(tools, milestones, milestoneRows, scopes, scoping, caseMilestones, newLinks),
                    mock(ItemChecks.class), mock(ScopeMove.class));
            when(milestones.milestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
            when(scopes.links("P1", OWNER)).thenReturn(List.of());
            issueOf("P1");
        }

        void issueOf(String project) {
            Issue issue = mock(Issue.class);
            when(issue.projectId()).thenReturn(ProjectId.of(project));
            when(rows.issue(IssueId.of("ACME-I-0001"))).thenReturn(issue);
        }

        void milestoneOfTheIssue(MilestoneStatus status) {
            when(milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                    new MilestoneRepository.Stored("M1", "1.0", null, status, 1, 0L)));
        }

        void run(TestLinkCommand command) {
            operation.prepare(command).execute().apply(ctx());
        }

        /** Adds the case ACME-TC-UNIT-0001 to the scope of the issue in the milestone M1. */
        void addTheCase() {
            run(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", "M1", null, "   ", "CASE",
                    " ACME-TC-UNIT-0001 ", null, null, null));
        }
    }

    /** A rule of the scope of the issue ACME-I-0001. */
    private static TestScopeRepository.Link rule(int number, String milestone, TestPatternKind kind, String pattern) {
        return new TestScopeRepository.Link("P1", "ISSUE", "ACME-I-0001", number, milestone, TestSelectorMode.INCLUDE, kind,
                pattern, null, null, null, null, AUTHOR.value(), NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7743")
    @Test
    @DisplayName("a test scope command that lacks a value, holds a wrong one or one of the other action is refused with the name of the "
            + "field")
    void wrongScopeCommandsAreRefused() {
        ScopeBench bench = new ScopeBench();
        record BadScope(TestLinkCommand cmd, String path, ValidationReason reason, String... args) {
        }
        List<BadScope> badScopeCmds = List.of(
                new BadScope(new TestLinkCommand("op", "P1", "   ", "ACME-I-0001", "add", null, null, null, "TAG", "a", null, null, null),
                        "entity", ValidationReason.REQUIRED),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "   ", "add", null, null, null, "TAG", "a", null, null, null),
                        "id", ValidationReason.REQUIRED),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", null, null, null, null, "TAG", "a", null, null, null),
                        "action", ValidationReason.UNKNOWN_VALUE, ""),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "TAG", "a", null, 1, null),
                        "link_no", ValidationReason.EXISTS_ONLY_FOR, "remove, carry"),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, null, "a", null, null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "   ", "a", null, null, null),
                        "kind", ValidationReason.REQUIRED),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "PREFIX", "pkg.", null, null,
                        null),
                        "kind", ValidationReason.UNKNOWN_VALUE, "PREFIX"),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "CASE", "pkg.A.t1()", null,
                        null, null),
                        "pattern", ValidationReason.TEST_ID_FORMAT, TestCaseId.FORM),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "CASE", null, null, null,
                        null),
                        "pattern", ValidationReason.TEST_ID_FORMAT, TestCaseId.FORM),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "KIND", "unit", null, null,
                        null),
                        "pattern", ValidationReason.TEST_CASE_KIND_FORMAT),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null, "TAG", "a".repeat(201), null,
                        null, null),
                        "pattern", ValidationReason.MUST_BE_AT_MOST_CHARS, "200"),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, null, null,
                        null),
                        "link_no", ValidationReason.REQUIRED),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, null, null, 0, null),
                        "link_no", ValidationReason.MUST_BE_POSITIVE),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, null, "p", null, 1, null),
                        "pattern", ValidationReason.EXISTS_ONLY_FOR, "add"),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, null, "TAG", null, null, 1,
                        null),
                        "kind", ValidationReason.EXISTS_ONLY_FOR, "add"),
                new BadScope(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", null, null, "INCLUDE", null, null, null, 1,
                        null),
                        "mode", ValidationReason.EXISTS_ONLY_FOR, "add"));
        for (BadScope bad : badScopeCmds) {
            assertValidation(() -> bench.operation.prepare(bad.cmd()), bad.path(), bad.reason(), bad.args());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8302")
    @Test
    @DisplayName("a rule is added only in the project of the issue and in the active milestone that the issue and its rules have")
    void aRuleBelongsToTheProjectAndMilestoneOfItsIssue() {
        ScopeBench bench = new ScopeBench();
        when(bench.gate.elsewhere(any(), any(), any())).thenAnswer(call -> call.getArgument(2));
        bench.issueOf("P2");
        assertThatThrownBy(bench::addTheCase).satisfies(refusal("id", ValidationReason.TARGET_IN_OTHER_PROJECT, "P1"));

        bench.issueOf("P1");
        bench.milestoneOfTheIssue(MilestoneStatus.CLOSED);
        assertThatThrownBy(bench::addTheCase).satisfies(failedWith(TransitionCode.MILESTONE_NOT_ACTIVE, "1.0", "CLOSED"));

        bench.milestoneOfTheIssue(MilestoneStatus.ACTIVE);
        when(bench.scopes.links("P1", ScopeBench.OWNER)).thenReturn(List.of(rule(1, "M2", TestPatternKind.KIND, "UNIT")));
        assertThatThrownBy(bench::addTheCase)
                .satisfies(refusal("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, "1.0"));

        when(bench.scopes.links("P1", ScopeBench.OWNER)).thenReturn(List.of());
        when(bench.milestoneRows.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of());
        assertThatThrownBy(() -> bench.run(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null,
                "KIND", "UNIT", null, null, null)))
                .satisfies(refusal("milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, "-"));
        verify(bench.scopes, never()).insertLink(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8303")
    @Test
    @DisplayName("a rule for a case needs that case to exist, and a scope of 500 rules takes one more")
    void aRuleNamesACaseThatExists() {
        ScopeBench bench = new ScopeBench();
        bench.milestoneOfTheIssue(MilestoneStatus.ACTIVE);
        when(bench.scopes.links("P1", ScopeBench.OWNER)).thenReturn(IntStream.rangeClosed(1, 500)
                .mapToObj(no -> rule(no, "M1", TestPatternKind.CASE, "ACME-TC-UNIT-1%03d".formatted(no))).toList());
        when(bench.scopes.nextLinkNo("P1", ScopeBench.OWNER)).thenReturn(501);
        when(bench.catalog.findCase("P1", "ACME-TC-UNIT-0001")).thenReturn(Optional.empty());
        assertThatThrownBy(bench::addTheCase).isInstanceOfSatisfying(LookupException.class,
                e -> assertThat(e.args()).containsExactly("test_case", "ACME-TC-UNIT-0001"));

        when(bench.catalog.findCase("P1", "ACME-TC-UNIT-0001"))
                .thenReturn(Optional.of(TestCases.active("ACME-TC-UNIT-0001", "P1")));
        bench.addTheCase();
        verify(bench.scopes).insertLink(rule(501, "M1", TestPatternKind.CASE, "ACME-TC-UNIT-0001"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8304")
    @Test
    @DisplayName("removing a rule that the scope does not have is refused with the number of the rule")
    void aRuleThatIsNotThereCannotBeRemoved() {
        ScopeBench bench = new ScopeBench();
        bench.milestoneOfTheIssue(MilestoneStatus.ACTIVE);

        assertThatThrownBy(() -> bench.run(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "remove", "M1", null, null,
                null, null, null, 99, null))).isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("test_link", "ACME-I-0001#99");
                });
    }

    private static TestScopes scopesOn(TestScopeRepository rules) {
        return new TestScopes(mock(TestCaseRepository.class), mock(TestTagRepository.class), rules,
                mock(TestScopeDropRepository.class), mock(EntityLookupRepository.class), mock(TestGate.class),
                mock(TestStandings.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8305")
    @Test
    @DisplayName("a rule chooses active cases only, and without a rule or a case nothing is chosen")
    void aRuleChoosesActiveCasesOnly() {
        TestScopes chosen = scopesOn(mock(TestScopeRepository.class));
        TestCaseRepository.Case active = TestCases.active("ACME-TC-UNIT-0001", "P1");
        TestCaseRepository.Case retired = TestCases.of("ACME-TC-UNIT-0002", "P1", TestCaseState.RETIRED);
        List<TestSelector> unitCases = List.of(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT"));

        assertThat(chosen.select("P1", List.of(), TestCases.candidates(active))).isEmpty();
        assertThat(chosen.select("P1", unitCases, List.of())).isEmpty();
        assertThat(TestScopes.matchesSingle(unitCases, retired, Set.of())).isFalse();
        assertThat(TestScopes.matchesSingle(unitCases, active, Set.of())).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8306")
    @Test
    @DisplayName("a case that is enabled in a milestone enters the scopes whose rules choose it, and leaves them when it is disabled")
    void aCaseEntersAndLeavesTheScopesOfItsMilestone() {
        TestScopeRepository rules = mock(TestScopeRepository.class);
        TestScopes chosen = scopesOn(rules);
        TestCaseRepository.Case active = TestCases.active("ACME-TC-UNIT-0001", "P1");
        TestScopeRepository.Owner task = new TestScopeRepository.Owner("TASK", "ACME-T-0001");
        when(rules.linksOfMilestone("P1", "M1"))
                .thenReturn(Map.of(task, List.of(rule(1, "M1", TestPatternKind.KIND, "UNIT"))));

        chosen.updateCaseInMilestone("P1", "M1", active, Set.of(), true);
        verify(rules).addMember(task, "P1", "M1", "ACME-TC-UNIT-0001");
        when(rules.ownersOfCases("P1", List.of("ACME-TC-UNIT-0001"))).thenReturn(Map.of("ACME-TC-UNIT-0001", List.of(task)));
        chosen.updateCaseInMilestone("P1", "M1", active, Set.of(), false);
        verify(rules).removeMember(task, "ACME-TC-UNIT-0001");
    }

    private static ConsoleTestCaseOperation consoleOn(TestCaseSaveOperation saves) {
        TestCaseRepository cases = mock(TestCaseRepository.class);
        return new ConsoleTestCaseOperation(mock(Rows.class), saves, mock(LinkOperation.class), mock(TestLinkOperation.class),
                mock(TestMilestones.class), cases,
                new CaseMilestones(cases, mock(TestRunRepository.class), mock(TestMilestonePin.class),
                        mock(MilestoneRepository.class), mock(TestScopes.class), mock(TestStandings.class)),
                mock(HistoryWriter.class), CLOCK);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7744")
    @Test
    @DisplayName("cases are not carried over from a milestone to the same milestone")
    void casesAreCarriedOverToAnotherMilestone() {
        assertValidation(() -> consoleOn(mock(TestCaseSaveOperation.class)).carryOverCases(OwnerIdentity.of("admin"), "P1", "M1",
                "M1", "op-carry-1"), "fromMilestoneId", ValidationReason.MUST_DIFFER_FROM, "toMilestoneId");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8307")
    @Test
    @DisplayName("the blank tags of a form do not reach the save of the case")
    void blankTagsOfAFormAreLeftOut() {
        TestCaseSaveOperation saves = mock(TestCaseSaveOperation.class);

        consoleOn(saves).create(OwnerIdentity.of("admin"), new CreateCaseCommand("P1", "MANUAL", "T1", null, "Purpose", null,
                null, null, null, null, null, null, Arrays.asList(" ", null, "SMOKE"), List.of(), "op-create-1"));

        verify(saves).runAsConsole(assertArg(saved -> assertThat(saved.tags()).containsExactly("SMOKE")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8308")
    @Test
    @DisplayName("a milestone is named by its ID or its name, and blanks are neither")
    void aMilestoneIsNamedByIdOrName() {
        TestMilestones milestones = new TestMilestones(mock(ProjectAttributeService.class), mock(MilestoneRepository.class));

        assertThatThrownBy(() -> milestones.milestone("P1", "   ", null))
                .satisfies(refusal("milestone_id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> milestones.milestone("P1", null, "   "))
                .satisfies(refusal("milestone_id", ValidationReason.REQUIRED));
    }

    /** The gate of a project that needs tests, with the issue ACME-I-0001, whose only rule chooses no case, in the milestone M1. */
    private static final class GateBench {

        final TestMilestonePin pin = mock(TestMilestonePin.class);
        final TestGate gate;

        GateBench() {
            ProjectAttributeService attributes = mock(ProjectAttributeService.class);
            when(attributes.of("P1")).thenReturn(new ProjectAttributes("P1",
                    List.of(flag(ProjectAttrDef.TEST_CASES, 1), flag(ProjectAttrDef.TEST_GATE, 2)),
                    List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                            ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "Y"))));
            TestScopeRepository scopes = mock(TestScopeRepository.class);
            when(scopes.links("P1", ScopeBench.OWNER)).thenReturn(List.of(rule(1, "M1", TestPatternKind.KIND, "UNIT")));
            when(scopes.members(ScopeBench.OWNER)).thenReturn(Set.of());
            // the issue is in the milestone that its links read
            MilestoneRepository milestones = mock(MilestoneRepository.class);
            when(milestones.milestonesForItem("P1", HistoryEntity.ISSUE, "ACME-I-0001")).thenReturn(List.of(
                    new MilestoneRepository.Stored("M1", "1.0", null, MilestoneStatus.ACTIVE, 1, 0L)));
            gate = new TestGate(attributes, scopes, mock(TestCaseRepository.class), milestones, mock(TestStandings.class), pin,
                    mock(ReviewReversals.class),
                    mock(TestCaseDemandRepository.class), mock(TestScopeDropRepository.class));
        }

        private static ProjectAttrDef flag(String code, int position) {
            return ProjectAttrDef.of(code, "t", "t", AttributeFormat.FLAG, null, false, false, false, true, 1, "Y", null, position,
                    CodeState.ACTIVE, 1L, AuthorId.OWNER, NOW);
        }

        TestGate.@Nullable Status resolve(String issue, @Nullable String waivedBecause) {
            return gate.waiverOf(ctx(), HistoryEntity.ISSUE, issue, ProjectId.of("P1"), IssueStatus.RESOLVED, waivedBecause);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8309")
    @Test
    @DisplayName("the test gate asks nothing of a specification, and blocks an issue whose scope holds no case after it locked the "
            + "milestone")
    void aScopeWithoutCasesBlocks() {
        GateBench bench = new GateBench();

        assertThat(bench.gate.status(HistoryEntity.SPEC, "ACME-S-0001", ProjectId.of("P1")).required()).isFalse();
        assertThat(bench.gate.status(HistoryEntity.ISSUE, "ACME-I-0001", ProjectId.of("P1")).blocks()).isTrue();
        assertThatThrownBy(() -> bench.resolve("ACME-I-0001", null))
                .satisfies(failedWith(TransitionCode.TESTS_INCOMPLETE, "issue", "ACME-I-0001", "members=0", "M1"));
        verify(bench.pin).pin("P1", "M1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8310")
    @Test
    @DisplayName("an issue without a test scope is blocked, and a waiver of it names no milestone")
    void workWithoutAScopeBlocks() {
        GateBench bench = new GateBench();

        assertThatThrownBy(() -> bench.resolve("ACME-I-0002", null))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE);
                    assertThat(e.args()).containsExactly("issue", "ACME-I-0002", "members=0", "-");
                    assertThat(e.details()).doesNotContainKey("milestone_id");
                });
        TestGate.Status waived = Objects.requireNonNull(bench.resolve("ACME-I-0002", "no test covers a text change"));
        assertThat(waived.milestoneId()).isNull();
        verifyNoInteractions(bench.pin);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8311")
    @Test
    @DisplayName("a milestone that is gone when it is to be locked ends the completion with that error")
    void aMissingMilestoneEndsTheCompletion() {
        GateBench bench = new GateBench();
        LookupException gone = new LookupException(LookupCode.NOT_FOUND, List.of("milestone", "M1"));
        doThrow(gone).when(bench.pin).pin("P1", "M1");

        assertThatThrownBy(() -> bench.resolve("ACME-I-0001", null)).isSameAs(gone);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7745")
    @Test
    @DisplayName("a value of a control character is refused for that character in every field of a test scope, a milestone and a staged "
            + "file, not taken for one that was left out")
    void aControlCharacterIsNoMissingValue() {
        TestMilestones milestones = new TestMilestones(mock(ProjectAttributeService.class), mock(MilestoneRepository.class));
        TestLinkOperation scope = new TestLinkOperation(new WriteTools(mock(WriteGate.class), mock(ReceiptService.class),
                mock(Rows.class), mock(HistoryWriter.class), CLOCK), milestones, mock(TestScopeRepository.class),
                mock(LinkSubjects.class), mock(NewLinks.class), mock(ScopeLinkChange.class),
                mock(ItemChecks.class), mock(ScopeMove.class));

        refusedForTab(() -> scope.prepare(new TestLinkCommand("op", "P1", "\t", "ACME-I-0001", "add", null, null, null,
                "KIND", "UNIT", null, null, null)), "entity");
        refusedForTab(() -> scope.prepare(new TestLinkCommand("op", "P1", "issue", "\t", "add", null, null, null,
                "KIND", "UNIT", null, null, null)), "id");
        refusedForTab(() -> scope.prepare(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, "\t",
                "KIND", "UNIT", null, null, null)), "mode");
        refusedForTab(() -> scope.prepare(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null,
                "\t", "UNIT", null, null, null)), "kind");
        refusedForTab(() -> scope.prepare(new TestLinkCommand("op", "P1", "issue", "ACME-I-0001", "add", null, null, null,
                "CASE", "\t", null, null, null)), "pattern");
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
