// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestFormatException;
import org.veridger.application.tests.ingest.IngestProblem;
import org.veridger.application.tests.ingest.ResultMessage;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestRecord;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseKey;

/**
 * TRR-01 .. TRR-04: the results of a run become the same rows whichever way they are sent. The same results go through the inline
 * path ({@link TestResultsOperation}) and the file path ({@link TestIngestSteps#resolve}) over one catalog; both answer the same
 * rows, and both refuse the same result (each in its own error). The digests keep their bytes, since stored runs and shards hold
 * them.
 */
class TestResultRowsTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AuthorId AUTHOR = AuthorId.of("codex:author-a");

    private static final String A = "ACME-TC-UNIT-0001";
    private static final String B = "ACME-TC-UNIT-0002";
    private static final String D = "ACME-TC-UNIT-0004";
    private static final String E = "ACME-TC-UNIT-0005";
    private static final String OTHER = "OTHER-TC-UNIT-0009";
    private static final String REF_A = "pkg.A.a()";
    private static final String REF_D = "pkg.D.d()";
    private static final String REF_E = "pkg.E.e()";

    /** One result as a person writes it, sent inline or as a line of a file. */
    private record Given(@Nullable String caseId, @Nullable String ref, TestOutcome outcome, boolean flaky,
            int attempts, @Nullable Long durationMs, @Nullable String message) {

        static Given byId(String caseId, TestOutcome outcome) {
            return new Given(caseId, null, outcome, false, 1, null, null);
        }

        static Given byRef(String ref) {
            return new Given(null, ref, TestOutcome.PASS, false, 1, null, null);
        }

        ResultInput inline() {
            return new ResultInput(caseId, ref, outcome.name(), flaky, attempts, durationMs, message);
        }

        TestRecord.ResultLine line(long line) {
            return new TestRecord.ResultLine(ref == null ? null : TestCaseKey.of(ref, "test_ref"), caseId, outcome, flaky,
                    attempts, durationMs, message, line);
        }
    }

    private final TestCaseRepository cases = mock(TestCaseRepository.class);
    private final TestRunRepository runs = mock(TestRunRepository.class);
    private final Rows rows = mock(Rows.class);
    private final IdAllocator ids = mock(IdAllocator.class);
    private final TestMilestones milestones = mock(TestMilestones.class);
    private final TestStandings standings = mock(TestStandings.class);
    private final TestResultRows resultRows = new TestResultRows(cases);

    private final TestResultsOperation inline = new TestResultsOperation(mock(WriteGate.class), mock(ReceiptService.class),
            rows, ids, milestones, cases, runs, mock(TestMilestonePin.class), standings, mock(HistoryWriter.class), CLOCK,
            mock(TestIngestRepository.class), noStore(), TestIngestProperties.defaults(), mock(TestIngestRoom.class),
            mock(WorkRuleAckGate.class), resultRows);

    private final TestIngestSteps file = new TestIngestSteps(mock(WriteGate.class), mock(CiAuthService.class), rows,
            mock(TestIngestRepository.class), runs, resultRows, TestIngestProperties.defaults(), CLOCK);

    private final TestRunRepository.Run openRun = new TestRunRepository.Run("ACME-TR-0001", "P1", "M1", 1, "rk", "sha",
            null, TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, AUTHOR.value(), NOW,
            null, 0L);

    TestResultRowsTest() {
        // the catalog: A by test_ref and B by id are active and linked; D is retired, E is not linked, OTHER is of another
        // project; one call answers every id or hash asked for, as the repository does
        when(cases.casesByRefHash(eq("P1"), any())).thenReturn(Map.of(
                Sha256.ofText(REF_A).hex(), tc(A, "P1", REF_A, TestCaseState.ACTIVE),
                Sha256.ofText(REF_D).hex(), tc(D, "P1", REF_D, TestCaseState.RETIRED),
                Sha256.ofText(REF_E).hex(), tc(E, "P1", REF_E, TestCaseState.ACTIVE)));
        when(cases.cases(any())).thenReturn(Map.of(
                A, tc(A, "P1", REF_A, TestCaseState.ACTIVE),
                B, tc(B, "P1", null, TestCaseState.ACTIVE),
                OTHER, tc(OTHER, "P2", null, TestCaseState.ACTIVE)));
        when(cases.milestoneLinksAmong(eq("P1"), eq("M1"), any())).thenReturn(Map.of(
                A, link(A), B, link(B), D, link(D)));
        when(cases.milestoneLinks("P1", "M1")).thenReturn(Map.of(A, link(A)));
        Project project = mock(Project.class);
        when(project.id()).thenReturn(ProjectId.of("P1"));
        when(project.code()).thenReturn(ProjectCode.of("ACME"));
        when(rows.project(ProjectId.of("P1"))).thenReturn(project);
        when(milestones.activeMilestone("P1", "M1", null)).thenReturn(new TestMilestones.Milestone("M1", "1.0"));
        when(ids.nextTestRunNo(any())).thenReturn(1L);
        when(standings.refreshSummary("P1", "M1")).thenReturn(TestTally.EMPTY);
    }

    private static TestCaseRepository.Case tc(String id, String project, @Nullable String testRef, TestCaseState state) {
        String hash = testRef == null ? null : Sha256.ofText(testRef).hex();
        return new TestCaseRepository.Case(id, project, "UNIT", 1L, 1L, "Title " + id, "Purpose " + id, null, null, null,
                TestCasePriority.P2, testRef, hash, testRef == null ? "title:" + id : hash, "junit5", null, null, null,
                state, 1L, AUTHOR.value(), NOW, AUTHOR.value(), NOW);
    }

    private static TestCaseRepository.MilestoneLink link(String caseId) {
        return new TestCaseRepository.MilestoneLink("P1", caseId, "M1", false, 0L, AUTHOR.value(), NOW);
    }

    private static ObjectProvider<TestIngestStore> noStore() {
        return mock();
    }

    private static WriteContext ctx() {
        return new WriteContext(new GateSession(AUTHOR, Channel.AUTHOR), Reason.of("results of the parity test"),
                OperationKey.parse(UUID.randomUUID().toString()));
    }

    private static TestResultsCommand command(List<Given> given, @Nullable String environment) {
        return new TestResultsCommand("op", "P1", "M1", null, null, environment,
                given.stream().map(Given::inline).toList(), "results of the parity test");
    }

    /** The lines of a file holding {@code given}: the header is line 1, so the results start at line 2. */
    private static List<TestRecord.ResultLine> lines(List<Given> given) {
        return IntStream.range(0, given.size()).mapToObj(i -> given.get(i).line(i + 2L)).toList();
    }

    /** The rows the inline path writes for {@code given}. */
    private List<TestRunRepository.Result> inlineRows(List<Given> given) {
        inline.prepare(command(given, "linux-ci")).execute().apply(ctx());
        ArgumentCaptor<List<TestRunRepository.Result>> written = ArgumentCaptor.captor();
        verify(runs).insertResults(eq("ACME-TR-0001"), written.capture());
        return written.getValue();
    }

    @Test
    @DisplayName("TRR-01: the same results sent inline and as a file become the same rows: by test_ref and by case id, in the order of their case ids, with outcome, flakiness, attempts, duration and message as reported")
    void theSameResultsBecomeTheSameRowsEitherWay() {
        List<Given> given = List.of(
                Given.byId(B, TestOutcome.FAIL),
                new Given(null, REF_A, TestOutcome.PASS, true, 3, 5L, "retried"));

        List<TestRunRepository.Result> fromFile = file.resolve(openRun, lines(given));
        List<TestRunRepository.Result> fromInline = inlineRows(given);

        assertThat(fromFile).containsExactly(
                new TestRunRepository.Result(A, 1, TestOutcome.PASS, true, 3, 5L, "retried"),
                new TestRunRepository.Result(B, 1, TestOutcome.FAIL, false, 1, null, null));
        assertThat(fromInline).isEqualTo(fromFile);
    }

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("a case id of another project", Given.byId(OTHER, TestOutcome.PASS), IngestProblem.NOT_IN_PLAN,
                        ValidationReason.TEST_CASE_NOT_IN_MILESTONE, "results[1]"),
                Arguments.of("a retired case", Given.byRef(REF_D), IngestProblem.NOT_IN_PLAN,
                        ValidationReason.TEST_CASE_NOT_IN_MILESTONE, "results[1]"),
                Arguments.of("a case not linked to the milestone", Given.byRef(REF_E),
                        IngestProblem.NOT_IN_PLAN, ValidationReason.TEST_CASE_NOT_IN_MILESTONE, "results[1]"),
                Arguments.of("a test_ref of no case", Given.byRef("pkg.Z.z()"), IngestProblem.NOT_IN_PLAN,
                        ValidationReason.TEST_CASE_NOT_IN_MILESTONE, "results[1]"),
                Arguments.of("the case of an earlier result, named by id after its test_ref", Given.byId(A, TestOutcome.FAIL),
                        IngestProblem.KEY_TWICE, ValidationReason.LISTED_TWICE, "results"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    @DisplayName("TRR-02: a result that one way refuses the other way refuses too, at the same result: the file with its problem at the line, inline with its reason at its place in results; nothing is written")
    void aResultRefusedOneWayIsRefusedTheOtherWay(String what, Given bad, IngestProblem problem, ValidationReason reason,
            String path) {
        List<Given> given = List.of(Given.byRef(REF_A), bad);

        assertThatThrownBy(() -> file.resolve(openRun, lines(given)))
                .isInstanceOfSatisfying(IngestFormatException.class, refusal -> {
                    assertThat(refusal.problem()).isEqualTo(problem);
                    assertThat(refusal.line()).isEqualTo(3L);
                });
        assertThatThrownBy(() -> inline.prepare(command(given, null)).execute().apply(ctx()))
                .isInstanceOfSatisfying(ValidationException.class, refusal -> {
                    assertThat(refusal.issues().getFirst().reason()).isEqualTo(reason);
                    assertThat(refusal.issues().getFirst().path()).isEqualTo(path);
                });
        verify(runs, never()).insertRun(any());
        verify(runs, never()).insertResults(anyString(), any());
        verify(runs, never()).insertShard(anyString(), anyInt(), anyString(), anyInt(), anyString(), any());
    }

    @Test
    @DisplayName("TRR-03: the digest of an inline run length-prefixes the environment, count, and each result field in order; the run and its one shard carry it")
    void theDigestOfAnInlineRunLengthPrefixesItsFields() {
        List<Given> given = List.of(
                Given.byId(B, TestOutcome.FAIL),
                new Given(null, REF_A, TestOutcome.PASS, true, 3, 5L, "retried"));
        String stored = "e5a24674f5817906ca5e047a631a203b8ef42a309d623a400a253ffc44436754";

        assertThat(TestResultRows.runDigest(List.of(
                new TestResultRows.Reported(B, null, TestOutcome.FAIL, false, 1, null, null),
                new TestResultRows.Reported(null, TestCaseKey.of(REF_A, "test_ref"), TestOutcome.PASS, true, 3, 5L,
                        "retried")), "linux-ci")).isEqualTo(stored);
        assertThat(TestResultRows.runDigest(List.of(new TestResultRows.Reported(null, TestCaseKey.of(REF_A, "test_ref"),
                TestOutcome.SKIP, false, 1, 0L, null)), null))
                .isEqualTo("965dddf412ab11145a426b70707da5c7a4cf71ef10a1ad2ac22a41e7dbccb082");

        inlineRows(given);
        ArgumentCaptor<TestRunRepository.Run> run = ArgumentCaptor.captor();
        verify(runs).insertRun(run.capture());
        assertThat(run.getValue().paramsSha256()).isEqualTo(stored);
        verify(runs).insertShard("ACME-TR-0001", 1, stored, 2, AUTHOR.value(), NOW);
    }

    @Test
    @DisplayName("TRR-04: the digest of a shard of a file length-prefixes its row count and each row field by case id in order, without the environment")
    void theDigestOfAShardLengthPrefixesItsFields() {
        assertThat(TestResultRows.shardDigest(List.of(
                new TestRunRepository.Result(A, 1, TestOutcome.PASS, true, 3, 5L, "retried"),
                new TestRunRepository.Result(B, 1, TestOutcome.FAIL, false, 1, null, null))))
                .isEqualTo("b19115ecf28447ce787c792e4167370ebf6ca190a1856e0a023123585be84b22");
    }

    @Test
    @DisplayName("Two texts that differ only in which half of a surrogate pair stands alone have different run and shard digests")
    void runAndShardDigestsTellLoneSurrogatesApart() {
        TestResultRows.Reported row = new TestResultRows.Reported(A, null, TestOutcome.PASS, false, 1, 2L, "ok");
        assertThat(TestResultRows.runDigest(List.of(row), "ci\ud800"))
                .isNotEqualTo(TestResultRows.runDigest(List.of(row), "ci\ud801"))
                .isNotEqualTo(TestResultRows.runDigest(List.of(row), "ci?"))
                .isNotEqualTo(TestResultRows.runDigest(List.of(row), "ci\ufffd"));
        assertThat(TestResultRows.shardDigest(List.of(
                new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, 2L, "\udc00"))))
                .isNotEqualTo(TestResultRows.shardDigest(List.of(
                        new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, 2L, "\udc01"))));
    }

    @Test
    @DisplayName("An inline message is fitted by the rule of the files: ids masked, clipped to the limit, what cannot be stored replaced; it is never refused")
    void anInlineMessageFollowsTheRuleOfTheFiles() {
        String longMessage = "\u0000see ACME-T-0092 " + "x".repeat(ResultMessage.MAX_CHARS);
        List<Given> given = List.of(new Given(A, null, TestOutcome.FAIL, false, 1, null, longMessage));

        String kept = inlineRows(given).getFirst().message();

        assertThat(kept).isEqualTo(ResultMessage.of(longMessage)).startsWith("\ufffdsee [id] x")
                .hasSize(ResultMessage.MAX_CHARS);
    }

    @Test
    @DisplayName("TRR-05: length-prefixed run and shard digests separate embedded NUL, newline, and null vs empty fields")
    void runAndShardDigestsPreventDelimiterCollisions() {
        TestResultRows.Reported rowA = new TestResultRows.Reported(A, null, TestOutcome.PASS, false, 1, 2L, "ok");
        TestResultRows.Reported rowB = new TestResultRows.Reported(B, null, TestOutcome.FAIL, true, 3, 4L, "bad");
        String forgedEnv = "ci\n" + A + "\u0000PASS\u00000\u00001\u00002\u0000ok";
        assertThat(TestResultRows.runDigest(List.of(rowB), forgedEnv))
                .isNotEqualTo(TestResultRows.runDigest(List.of(rowA, rowB), "ci"));

        TestResultRows.Reported splitMsg = new TestResultRows.Reported(A, null, TestOutcome.PASS, false, 1, 2L,
                "ok\n" + B + "\u0000FAIL\u00001\u00003\u00004\u0000bad");
        assertThat(TestResultRows.runDigest(List.of(splitMsg), "ci"))
                .isNotEqualTo(TestResultRows.runDigest(List.of(rowA, rowB), "ci"));
        assertThat(TestResultRows.runDigest(List.of(rowA), null))
                .isNotEqualTo(TestResultRows.runDigest(List.of(rowA), ""));
        assertThat(TestResultRows.runDigest(
                List.of(new TestResultRows.Reported(A, null, TestOutcome.PASS, false, 1, null, null)), "ci"))
                .isNotEqualTo(TestResultRows.runDigest(
                        List.of(new TestResultRows.Reported(A, null, TestOutcome.PASS, false, 1, null, "")), "ci"));

        TestRunRepository.Result shardA = new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, 2L,
                "ok\n" + B + "\u0000FAIL\u00001\u00003\u00004\u0000bad");
        TestRunRepository.Result shard1 = new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, 2L, "ok");
        TestRunRepository.Result shard2 = new TestRunRepository.Result(B, 1, TestOutcome.FAIL, true, 3, 4L, "bad");
        assertThat(TestResultRows.shardDigest(List.of(shardA)))
                .isNotEqualTo(TestResultRows.shardDigest(List.of(shard1, shard2)));
        assertThat(TestResultRows.shardDigest(
                List.of(new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, null, null))))
                .isNotEqualTo(TestResultRows.shardDigest(
                        List.of(new TestRunRepository.Result(A, 1, TestOutcome.PASS, false, 1, null, ""))));
    }
}
