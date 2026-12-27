// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.TestResultsCommand.PartInput;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestRunRepository.CaseResult;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.ResultMessage;
import org.veridger.testformat.TestNames;
import org.veridger.testformat.TestRecord;

/**
 * TRR-01 to TRR-05: the results of a run become the same rows whichever way they are sent. The same results go through the inline
 * path ({@link TestResultsOperation}) and the file path ({@link TestIngestSteps#resolve}) over one catalog; both answer the same
 * rows, and both refuse the same result (each in its own error). The digests keep their bytes, since stored runs and shards hold
 * them.
 */
@VeridgerKind("UNIT")
class TestResultRowsTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");

    private static final String A = "ACME-TC-UNIT-0001";
    private static final String B = "ACME-TC-UNIT-0002";
    private static final String NOWHERE = "ACME-TC-UNIT-0003";
    private static final String RETIRED = "ACME-TC-UNIT-0004";
    private static final String UNLINKED = "ACME-TC-UNIT-0005";
    private static final String SWITCHED_OFF = "ACME-TC-UNIT-0006";
    private static final String OTHER = "OTHER-TC-UNIT-0009";

    private static final CaseResult PASS_A = new CaseResult(A,
            TestCaseResult.single(null, TestOutcome.PASS, false, 1, 2L, "ok"));

    /** The case whose two sets of values failed and passed, before one that passed on a retry. */
    private static final List<CaseResult> TWO = List.of(
            new CaseResult(B, new TestCaseResult(TestOutcome.FAIL, false, 2, 7L, "wrong", 2, List.of(
                    new TestResultPart("ubuntu", "t(int)[1]", TestOutcome.FAIL, false, 4L, "wrong"),
                    new TestResultPart("ubuntu", "t(int)[2]", TestOutcome.PASS, false, 3L, null)))),
            new CaseResult(A, TestCaseResult.single(null, TestOutcome.PASS, true, 3, 5L, "retried")));

    private final TestCaseRepository cases = mock(TestCaseRepository.class);
    private final TestRunRepository runs = mock(TestRunRepository.class);
    private final Rows rows = mock(Rows.class);
    private final IdAllocator ids = mock(IdAllocator.class);
    private final TestMilestones milestones = mock(TestMilestones.class);
    private final TestStandings standings = mock(TestStandings.class);
    private final TestResultRows resultRows = new TestResultRows(cases);

    private final WriteTools tools = new WriteTools(mock(WriteGate.class), mock(ReceiptService.class), rows,
            mock(HistoryWriter.class), CLOCK);
    private final TestResultsOperation inline = new TestResultsOperation(tools, milestones,
            new CaseMilestones(cases, runs, mock(TestMilestonePin.class), mock(MilestoneRepository.class),
                    mock(TestScopes.class), standings),
            runs, new TestRuns(tools, ids, runs, standings),
            new TestIngestRoom(mock(TestIngestRepository.class), noStore(), mock(UploadStagingRepository.class),
                    TestIngestProperties.defaults()), mock(WorkRuleAckGate.class), resultRows);

    private final TestIngestSteps file = new TestIngestSteps(mock(WriteGate.class), mock(CiAuthService.class), rows,
            mock(TestIngestRepository.class), runs, resultRows, TestIngestProperties.defaults(), CLOCK);

    /** The run after its shard was added, which moved its version on. */
    private final TestRunRepository.Run openRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk", "sha",
            null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, AUTHOR.value(), NOW,
            null, 1L);

    TestResultRowsTest() {
        // the repository answers the case of another project as no case of this one
        when(cases.casesOfProject(eq("P1"), any())).thenReturn(TestCases.byId(TestCases.active(A, "P1"),
                TestCases.active(B, "P1"), TestCases.of(RETIRED, "P1", TestCaseState.RETIRED),
                TestCases.active(UNLINKED, "P1"), TestCases.active(SWITCHED_OFF, "P1")));
        Map<String, TestCaseRepository.MilestoneLink> links = TestCases.links("P1", "M1", List.of(A, B, RETIRED));
        links.put(SWITCHED_OFF, new TestCaseRepository.MilestoneLink("P1", SWITCHED_OFF, "M1", true, 0L, AUTHOR.value(), NOW));
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(links);
        when(cases.milestoneLinks("P1", "M1")).thenReturn(links);
        Project project = mock(Project.class);
        when(project.id()).thenReturn(ProjectId.of("P1"));
        when(project.code()).thenReturn(ProjectCode.of("ACME"));
        when(rows.project(ProjectId.of("P1"))).thenReturn(project);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(ids.nextTestRunNo(any())).thenReturn(1L);
        when(runs.run("ACME-TR-0001")).thenReturn(Optional.of(openRun));
        when(standings.refreshSummary("P1", "M1")).thenReturn(TestTally.EMPTY);
    }

    private static ObjectProvider<TestIngestStore> noStore() {
        return mock();
    }

    private static WriteContext ctx() {
        return new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR), Reason.of("results of the parity test"),
                OperationKey.parse(UUID.randomUUID().toString()));
    }

    private static CaseResult pass(String caseId) {
        return new CaseResult(caseId, TestCaseResult.single(null, TestOutcome.PASS, false, 1, null, null));
    }

    /** The result as an inline call gives it; the parts of a single test are left out, as a caller does. */
    private static ResultInput input(CaseResult row) {
        TestCaseResult result = row.result();
        List<PartInput> parts = result.partCount() == 1 ? List.of() : result.parts().stream()
                .map(part -> new PartInput(part.variant(), part.name(), part.outcome().name(), part.flaky(),
                        part.durationMs(), part.message())).toList();
        return new ResultInput(row.caseId(), result.outcome().name(), result.flaky(), result.attempts(),
                result.durationMs(), result.message(), parts);
    }

    private static TestResultsCommand command(List<ResultInput> results, @Nullable String environment) {
        return new TestResultsCommand("op", "P1", "M1", null, null, environment, results, "results of the parity test");
    }

    /** The lines of a file holding {@code given}: the header is line 1, so the results start at line 2. */
    private static List<TestRecord.ResultLine> lines(List<CaseResult> given) {
        return IntStream.range(0, given.size())
                .mapToObj(i -> new TestRecord.ResultLine(given.get(i).caseId(), given.get(i).result(), i + 2L)).toList();
    }

    /** The rows the inline path writes for {@code results}. */
    private List<CaseResult> inlineRows(List<ResultInput> results) {
        inline.prepare(command(results, "linux-ci")).execute().apply(ctx());
        ArgumentCaptor<List<CaseResult>> written = ArgumentCaptor.captor();
        verify(runs).addShard(eq("ACME-TR-0001"), any(), written.capture(), eq(AUTHOR.value()), eq(NOW));
        return written.getValue();
    }

    private void refusedInline(ResultInput bad, String path, ValidationReason reason, String... args) {
        List<ResultInput> results = List.of(input(pass(A)), bad);
        assertThatThrownBy(() -> inline.prepare(command(results, null)).execute().apply(ctx()))
                .satisfies(refusal(path, reason, args));
        verify(runs, never()).insertRun(any());
        verify(runs, never()).addShard(anyString(), any(), any(), anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7747")
    @Test
    @DisplayName("TRR-01: the same results sent inline and as a file become the same rows, in the order of their case ids, with the outcome, flakiness, attempts, duration, message and parts as reported")
    void theSameResultsBecomeTheSameRowsEitherWay() {
        List<CaseResult> fromFile = file.resolve(openRun, lines(TWO));
        List<CaseResult> fromInline = inlineRows(TWO.stream().map(TestResultRowsTest::input).toList());

        assertThat(fromFile).containsExactly(TWO.getLast(), TWO.getFirst());
        assertThat(fromInline).isEqualTo(fromFile);
    }

    static Stream<Arguments> refused() {
        ValidationReason notInMilestone = ValidationReason.TEST_CASE_NOT_IN_MILESTONE;
        return Stream.of(
                Arguments.of("a case of another project", OTHER, IngestProblem.NOT_IN_PLAN, notInMilestone, "results[1]"),
                Arguments.of("a retired case", RETIRED, IngestProblem.NOT_IN_PLAN, notInMilestone, "results[1]"),
                Arguments.of("a case not linked to the milestone", UNLINKED, IngestProblem.NOT_IN_PLAN, notInMilestone,
                        "results[1]"),
                Arguments.of("a case switched off in the milestone", SWITCHED_OFF, IngestProblem.NOT_IN_PLAN, notInMilestone,
                        "results[1]"),
                Arguments.of("a number of no case", NOWHERE, IngestProblem.NOT_IN_PLAN, notInMilestone, "results[1]"),
                Arguments.of("the case of an earlier result", A, IngestProblem.KEY_TWICE, ValidationReason.LISTED_TWICE,
                        "results"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7748")
    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    @DisplayName("TRR-02: a result that one way refuses the other way refuses too, at the same result: the file with its problem at the line, inline with its reason at its place in results; nothing is written")
    void aResultRefusedOneWayIsRefusedTheOtherWay(String what, String caseId, IngestProblem problem, ValidationReason reason,
            String path) {
        List<TestRecord.ResultLine> lines = lines(List.of(pass(A), pass(caseId)));
        assertThatThrownBy(() -> file.resolve(openRun, lines)).as(what)
                .isInstanceOfSatisfying(IngestFormatException.class, refused -> {
                    assertThat(refused.problem()).isEqualTo(problem);
                    assertThat(refused.line()).isEqualTo(3L);
                });
        refusedInline(input(pass(caseId)), path, reason, caseId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7749")
    @Test
    @DisplayName("TRR-03: the digest of an inline run length-prefixes the environment, the count and each field of a result and of its parts, in order; the run and its one shard carry it")
    void theDigestOfAnInlineRunLengthPrefixesItsFields() {
        String stored = "e0162bd506b54e3c2dc99d757c124fdc207bf65d5c5ed105026971fe0d59e1ee";
        assertThat(TestResultRows.runDigest(TWO, "linux-ci")).isEqualTo(stored);
        assertThat(TestResultRows.runDigest(List.of(new CaseResult(A,
                TestCaseResult.single(null, TestOutcome.SKIP, false, 1, 0L, null))), null))
                .isEqualTo("186d1edee88157a8f6d31bef1be564fa76808d84855703c782b6d1f9775f991f");

        inline.prepare(command(TWO.stream().map(TestResultRowsTest::input).toList(), "linux-ci")).execute().apply(ctx());

        ArgumentCaptor<TestRunRepository.Run> run = ArgumentCaptor.captor();
        verify(runs).insertRun(run.capture());
        assertThat(run.getValue().paramsSha256()).isEqualTo(stored);
        verify(runs).addShard(eq("ACME-TR-0001"), eq(new TestRunRepository.Shard(1, stored, 2)), any(), eq(AUTHOR.value()),
                eq(NOW));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7750")
    @Test
    @DisplayName("the run is published as it stands after its results were added, not as it was inserted")
    void theRunIsPublishedAsItStandsAfterItsShard() {
        inline.prepare(command(TWO.stream().map(TestResultRowsTest::input).toList(), null)).execute().apply(ctx());

        verify(runs).publish(eq(openRun), anyLong(), eq(1), eq(1), eq(0), eq(0), eq(1), eq(NOW));
        verify(runs).applyRun(eq("P1"), eq("M1"), eq(openRun), anyLong(), eq(NOW));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7751")
    @Test
    @DisplayName("TRR-04: the digest of a shard of a file length-prefixes its row count and each field of a row and of its parts in order, without the environment")
    void theDigestOfAShardLengthPrefixesItsFields() {
        assertThat(TestResultRows.shardDigest(TWO))
                .isEqualTo("d6728cff447e1768c7a17b4e8565b680d67e35f464b1e7afe46477702e4d793e");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7752")
    @Test
    @DisplayName("Two texts that differ only in which half of a surrogate pair stands alone have different run and shard digests")
    void runAndShardDigestsTellLoneSurrogatesApart() {
        List<CaseResult> rows = List.of(PASS_A);
        assertThat(TestResultRows.runDigest(rows, "ci\ud800"))
                .isNotEqualTo(TestResultRows.runDigest(rows, "ci\ud801"))
                .isNotEqualTo(TestResultRows.runDigest(rows, "ci?"))
                .isNotEqualTo(TestResultRows.runDigest(rows, "ci\ufffd"));
        assertThat(TestResultRows.shardDigest(List.of(message("\udc00"))))
                .isNotEqualTo(TestResultRows.shardDigest(List.of(message("\udc01"))));
    }

    private static CaseResult message(@Nullable String message) {
        return new CaseResult(A, TestCaseResult.single(null, TestOutcome.PASS, false, 1, null, message));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7753")
    @Test
    @DisplayName("An inline message is fitted by the rule of the files: ids masked, clipped to the limit of a result or of a part, what cannot be stored replaced; it is never refused")
    void anInlineMessageFollowsTheRuleOfTheFiles() {
        String longMessage = "\u0000see ACME-T-0092 " + "x".repeat(ResultMessage.MAX_CHARS);
        TestCaseResult kept = inlineRows(List.of(new ResultInput(A, "FAIL", false, 1, null, longMessage,
                List.of(new PartInput(null, "one", "FAIL", null, null, longMessage))))).getFirst().result();

        assertThat(kept.message()).isEqualTo(ResultMessage.of(longMessage)).startsWith("\ufffdsee [id] x")
                .hasSize(ResultMessage.MAX_CHARS);
        assertThat(kept.parts().getFirst().message()).startsWith("\ufffdsee [id] x").hasSize(ResultMessage.MAX_PART_CHARS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7754")
    @Test
    @DisplayName("TRR-05: the digests tell apart what a text without lengths would join: a message or an environment that imitates another row, a missing text and an empty one, and the parts of two results")
    void runAndShardDigestsPreventDelimiterCollisions() {
        CaseResult failB = new CaseResult(B, TestCaseResult.single(null, TestOutcome.FAIL, false, 3, 4L, "bad"));
        String forged = "\n" + A + "\u0000PASS\u00000\u00001\u00002\u0000ok";
        assertThat(TestResultRows.runDigest(List.of(failB), "ci" + forged))
                .isNotEqualTo(TestResultRows.runDigest(List.of(PASS_A, failB), "ci"));
        CaseResult imitating = message("ok" + forged);
        assertThat(TestResultRows.runDigest(List.of(imitating), "ci"))
                .isNotEqualTo(TestResultRows.runDigest(List.of(message("ok"), PASS_A), "ci"));
        assertThat(TestResultRows.shardDigest(List.of(imitating)))
                .isNotEqualTo(TestResultRows.shardDigest(List.of(message("ok"), PASS_A)));
        assertThat(TestResultRows.runDigest(List.of(PASS_A), null))
                .isNotEqualTo(TestResultRows.runDigest(List.of(PASS_A), ""));
        assertThat(TestResultRows.shardDigest(List.of(message(null))))
                .isNotEqualTo(TestResultRows.shardDigest(List.of(message(""))));
        assertThat(TestResultRows.shardDigest(List.of(part("a", null)))).isNotEqualTo(
                TestResultRows.shardDigest(List.of(part(null, "a"))));
    }

    /** A pass of one part of that environment and with that name. */
    private static CaseResult part(@Nullable String variant, @Nullable String name) {
        return new CaseResult(A, new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 1,
                List.of(new TestResultPart(variant, name, TestOutcome.PASS, false, null, null))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7755")
    @Test
    @DisplayName("an inline result with a wrong field is refused at its place: no case number, a wrong one, a flaky failure, attempts and times out of range")
    void aWrongInlineResultIsRefusedAtItsPlace() {
        String at = "results[1]";
        refusedInline(new ResultInput(" ", "PASS", null, null, null, null, null), at + ".case_id", ValidationReason.REQUIRED);
        refusedInline(new ResultInput(B, "FAIL", true, null, null, null, null), at + ".flaky",
                ValidationReason.EXISTS_ONLY_FOR, "PASS");
        refusedInline(new ResultInput(B, "PASS", true, 1, null, null, null), at + ".attempts",
                ValidationReason.OUT_OF_RANGE, "2", Integer.toString(TestCaseResult.MAX_ATTEMPTS));
        refusedInline(new ResultInput(B, "PASS", null, TestCaseResult.MAX_ATTEMPTS + 1, null, null, null), at + ".attempts",
                ValidationReason.OUT_OF_RANGE, "1", Integer.toString(TestCaseResult.MAX_ATTEMPTS));
        refusedInline(new ResultInput(B, "PASS", null, null, -1L, null, null), at + ".duration_ms",
                ValidationReason.OUT_OF_RANGE, "0", Long.toString(Long.MAX_VALUE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7756")
    @Test
    @DisplayName("the parts of an inline result are refused at their place: a wrong environment, a flaky failure, one given twice, one graver than the result, and more than a result may have")
    void wrongPartsOfAnInlineResultAreRefusedAtTheirPlace() {
        String at = "results[1].parts";
        PartInput one = new PartInput(null, "one", "PASS", null, null, null);
        refusedParts("PASS", List.of(new PartInput("-x", null, "PASS", null, null, null)), at + "[0].variant",
                ValidationReason.MUST_MATCH, TestNames.LABEL_FORMAT);
        refusedParts("FAIL", List.of(one, new PartInput(null, "two", "FAIL", true, null, null)), at + "[1].flaky",
                ValidationReason.EXISTS_ONLY_FOR, "PASS");
        refusedParts("PASS", List.of(one, one), at, ValidationReason.TEST_PARTS_DIFFER);
        refusedParts("PASS", List.of(new PartInput(null, "one", "FAIL", null, null, null)), at,
                ValidationReason.TEST_PARTS_DIFFER);
        refusedParts("PASS", IntStream.rangeClosed(0, TestCaseResult.MAX_PARTS)
                .mapToObj(i -> new PartInput(null, "p" + i, "PASS", null, null, null)).toList(), at,
                ValidationReason.MUST_HOLD_ITEMS, "0", Integer.toString(TestCaseResult.MAX_PARTS));
    }

    private void refusedParts(String outcome, List<PartInput> parts, String path, ValidationReason reason, String... args) {
        refusedInline(new ResultInput(B, outcome, null, null, null, null, parts), path, reason, args);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7788")
    @Test
    @DisplayName("results sent again under the run key of a run that release 17 stored are refused as another run, since the digest is made in another way now; nothing is written")
    void aRunOfTheEarlierDigestIsNotTheSameRun() {
        String earlier = Sha256.ofText("environment\u0000ci\n" + A + "\u0000PASS\u00000\u00001\u00002\u0000ok\n").hex();
        when(runs.runByKey("P1", "rk")).thenReturn(Optional.of(new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk",
                earlier, "ci", TestRunSource.LOCAL, null, null, null, 1, TestRunState.PUBLISHED, 1L, 1, 0, 0, 0, 0,
                AUTHOR.value(), NOW, NOW, 1L)));
        assertThatThrownBy(() -> inline.prepare(new TestResultsCommand("op", "P1", "M1", null, "rk", "ci",
                List.of(input(PASS_A)), "results of the parity test")).execute().apply(ctx()))
                .satisfies(refusal("run_key", ValidationReason.TEST_RUN_KEY_REUSED, "ACME-TR-0001"));
        verify(runs, never()).insertRun(any());
        verify(runs, never()).addShard(anyString(), any(), any(), anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7789")
    @Test
    @DisplayName("a run key, a milestone, a case number or a variant of a control character is refused for that character, not taken for one that was left out")
    void aControlCharacterIsNoMissingField() {
        List<ResultInput> one = List.of(input(PASS_A));
        assertThatThrownBy(() -> inline.prepare(new TestResultsCommand("op", "P1", "M1", null, "\t", null, one, "r")))
                .satisfies(refusal("run_key", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> inline.prepare(new TestResultsCommand("op", "P1", "M1", "a\uD800", null, null, one, "r")))
                .satisfies(refusal("milestone", ValidationReason.CONTAINS_CONTROL_CHAR, "U+D800"));
        refusedInline(new ResultInput("\t", "PASS", null, null, null, null, null), "results[1].case_id",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refusedParts("PASS", List.of(new PartInput("\t", null, "PASS", null, null, null)), "results[1].parts[0].variant",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
    }
}
