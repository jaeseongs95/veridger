// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.TestReadService;
import org.veridger.application.tests.CoverageReads;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestTally;

/** Payload records of the read of test cases, {@code ledger_tests}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestOutputs {

    /** Where the milestone stands: enabled linked cases and how many count, by kind. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tally(@JsonProperty("members") int members, @JsonProperty("met") int met,
            @JsonProperty("not_run") int notRun, @JsonProperty("fail") int failed,
            @JsonProperty("error") int errored, @JsonProperty("skip") int skipped, @JsonProperty("unstable") int unstable,
            @JsonProperty("satisfied") boolean satisfied, @JsonProperty("met_later") @Nullable Integer metLater) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Test(@JsonProperty("name") String name, @JsonProperty("suite") String suite,
            @JsonProperty("framework") @Nullable String framework, @JsonProperty("path") @Nullable String path,
            @JsonProperty("disabled") boolean disabled) {
    }

    /** The newest published result of a case, with the run that gave it, the commit of that run and when it was published. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LastResult(@JsonProperty("outcome") String outcome, @JsonProperty("run_id") String runId,
            @JsonProperty("run_no") long runNo, @JsonProperty("commit") @Nullable String commit,
            @JsonProperty("published_at") @Nullable Instant publishedAt) {
    }

    /** The {@link LastResult} of one of the cases that a record names. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseLastResult(@JsonProperty("case_id") String caseId, @JsonProperty("outcome") String outcome,
            @JsonProperty("run_id") String runId, @JsonProperty("run_no") long runNo,
            @JsonProperty("commit") @Nullable String commit, @JsonProperty("published_at") @Nullable Instant publishedAt) {
    }

    /** A test case; {@code test} is the test that checks it, left out when no synced suite has one. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Case(@JsonProperty("id") String id, @JsonProperty("kind") String kind,
            @JsonProperty("title") String title, @JsonProperty("summary") @Nullable String summary,
            @JsonProperty("purpose") String purpose, @JsonProperty("preconditions") @Nullable String preconditions,
            @JsonProperty("inputs") @Nullable String inputs, @JsonProperty("steps") @Nullable String steps,
            @JsonProperty("expected_result") @Nullable String expectedResult,
            @JsonProperty("postconditions") @Nullable String postconditions,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("priority") @Nullable String priority,
            @JsonProperty("tags") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> tags,
            @JsonProperty("prior_id") @Nullable String priorId, @JsonProperty("state") String state,
            @JsonProperty("version") long version, @JsonProperty("test") @Nullable Test test,
            @JsonProperty("milestone_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> milestoneIds,
            @JsonProperty("checks") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<CheckRef> checks,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_by") String updatedBy, @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("indirect_checks") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<CheckRef> indirectChecks,
            @JsonProperty("last_result") @Nullable LastResult lastResult) {
    }

    /** A record that a test case checks: its kind as {@code ledger_batch op=test_link} names it, and its id. */
    public record CheckRef(@JsonProperty("entity") String entity, @JsonProperty("id") String id) {
    }

    /**
     * How much of the code of {@code commit} the tests of a run executed, as counted, and in percent with one decimal, rounded
     * down; the percentage of the branches is left out where there is none.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Coverage(@JsonProperty("commit") String commit, @JsonProperty("lines_total") long linesTotal,
            @JsonProperty("lines_covered") long linesCovered, @JsonProperty("lines_percent") @Nullable BigDecimal linesPercent,
            @JsonProperty("branches_total") long branchesTotal, @JsonProperty("branches_covered") long branchesCovered,
            @JsonProperty("branches_percent") @Nullable BigDecimal branchesPercent) {
    }

    /** The coverage of the nearest earlier milestone that has one, and by how many percentage points this one differs from it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EarlierCoverage(@JsonProperty("milestone_id") String milestoneId, @JsonProperty("milestone") String milestone,
            @JsonProperty("run_id") String runId, @JsonProperty("coverage") Coverage coverage,
            @JsonProperty("lines_change") @Nullable BigDecimal linesChange,
            @JsonProperty("branches_change") @Nullable BigDecimal branchesChange) {
    }

    /** The coverage of a milestone, that of its latest run which reported one, and where it stands against the minimums. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MilestoneCoverage(@JsonProperty("standing") String standing,
            @JsonProperty("lines_minimum") @Nullable Integer linesMinimum,
            @JsonProperty("branches_minimum") @Nullable Integer branchesMinimum, @JsonProperty("run_id") @Nullable String runId,
            @JsonProperty("latest") @Nullable Coverage latest, @JsonProperty("previous") @Nullable EarlierCoverage previous) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Run(@JsonProperty("id") String id, @JsonProperty("run_no") long runNo,
            @JsonProperty("run_key") String runKey, @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("source") String source, @JsonProperty("state") String state,
            @JsonProperty("pass") int pass, @JsonProperty("fail") int fail, @JsonProperty("error") int error,
            @JsonProperty("skip") int skip, @JsonProperty("flaky") int flaky,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("published_at") @Nullable Instant publishedAt,
            @JsonProperty("coverage") @Nullable Coverage coverage) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Part(@JsonProperty("variant") @Nullable String variant, @JsonProperty("name") @Nullable String name,
            @JsonProperty("outcome") String outcome, @JsonProperty("flaky") boolean flaky,
            @JsonProperty("duration_ms") @Nullable Long durationMs, @JsonProperty("message") @Nullable String message) {
    }

    /**
     * One result of a run. {@code part_count} counts all parts of the result; {@code unmet_parts} are the gravest that did not
     * pass, and {@code more_unmet_parts} counts those that are not listed.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(@JsonProperty("case_id") String caseId, @JsonProperty("kind") @Nullable String kind,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("outcome") String outcome, @JsonProperty("flaky") boolean flaky,
            @JsonProperty("attempts") int attempts, @JsonProperty("duration_ms") @Nullable Long durationMs,
            @JsonProperty("message") @Nullable String message, @JsonProperty("part_count") int partCount,
            @JsonProperty("unmet_parts") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Part> unmetParts,
            @JsonProperty("more_unmet_parts") int moreUnmetParts) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Gap(@JsonProperty("case_id") String caseId, @JsonProperty("kind") @Nullable String kind,
            @JsonProperty("title") @Nullable String title, @JsonProperty("without_test") boolean withoutTest,
            @JsonProperty("standing") String standing) {
    }

    /**
     * One link of a record to the cases that check it: its number (which a removal or a carry names), mode, kind and pattern, and the
     * item that its case checks. {@code recheck} tells that the text of the item changed since the link was made, so the case is
     * to be checked again and the link carried ({@code item_text} is then the old text); {@code carried} tells that it was.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Link(@JsonProperty("link_no") int linkNo, @JsonProperty("mode") String mode,
            @JsonProperty("kind") String kind, @JsonProperty("pattern") String pattern,
            @JsonProperty("item_no") @Nullable Integer itemNo, @JsonProperty("item_text") @Nullable String itemText,
            @JsonProperty("carried") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean carried,
            @JsonProperty("recheck") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean recheck,
            @JsonProperty("linked_by") String linkedBy, @JsonProperty("linked_at") Instant linkedAt) {
    }

    /**
     * One item of a specification or a task: its number, its text, the cases that links name as checking it, and where it stands
     * by them (MET, FAILED, NOT_RUN or NO_CASE).
     */
    public record Item(@JsonProperty("no") int no, @JsonProperty("text") String text,
            @JsonProperty("case_ids") List<String> caseIds, @JsonProperty("standing") String standing) {
    }

    /** A record with its links, the milestone that judges an issue or a task, and the items of a specification or a task. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Links(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("links") List<Link> links,
            @JsonProperty("items") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Item> items,
            @JsonProperty("last_results") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<CaseLastResult> lastResults) {
    }

    /** A tag of the project; {@code version} is the version that a change of it needs. */
    public record Tag(@JsonProperty("code") String code, @JsonProperty("name") String name,
            @JsonProperty("state") String state, @JsonProperty("version") long version) {
    }

    /**
     * A test case linked to a purpose: whether it tries a way around it ({@code bypass}), its standing in the milestone (none when
     * the case is not of it), and the commit and time of its latest result; {@code other_commit} tells that this is not the commit
     * of the latest run of the milestone.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PurposeCase(@JsonProperty("case_id") String caseId, @JsonProperty("title") String title,
            @JsonProperty("kind") String kind,
            @JsonProperty("bypass") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean bypass,
            @JsonProperty("standing") @Nullable String standing, @JsonProperty("commit") @Nullable String commit,
            @JsonProperty("at") @Nullable Instant at,
            @JsonProperty("other_commit") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean otherCommit) {
    }

    /**
     * A purpose of the project; {@code proposed_text} is a change an agent proposed for a confirmed purpose (empty: its retirement),
     * waiting for the owner. With a milestone: {@code standing} (NO_TEST, FAILED, NOT_RUN or CHECKED) by the end-to-end cases, and
     * the other linked cases, which do not count.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Purpose(@JsonProperty("id") String id, @JsonProperty("text") String text, @JsonProperty("state") String state,
            @JsonProperty("proposed_text") @Nullable String proposedText, @JsonProperty("version") long version,
            @JsonProperty("standing") @Nullable String standing,
            @JsonProperty("end_to_end") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PurposeCase> endToEnd,
            @JsonProperty("reference") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PurposeCase> reference) {
    }

    /**
     * One record and how its test cases check it: {@code standing} is WAIVED, NO_CASE, FAILED, NOT_RUN, PARTIAL, CONFIRMED or
     * CONFIRMED_UNSPLIT; {@code cases_left_out} counts linked cases that are retired, disabled or not of the milestone;
     * {@code returned_results} counts cases whose latest result is ignored because it came before the record was returned;
     * {@code items_without_case}, {@code recheck} and {@code dropped_items} are why a record is PARTIAL; {@code regression} tells
     * for an issue whether a case is linked to it directly.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RecordRow(@JsonProperty("id") String id, @JsonProperty("title") String title,
            @JsonProperty("state") @JsonInclude(JsonInclude.Include.NON_EMPTY) String state,
            @JsonProperty("standing") String standing, @JsonProperty("cases") int cases,
            @JsonProperty("cases_left_out") @JsonInclude(JsonInclude.Include.NON_DEFAULT) int casesLeftOut,
            @JsonProperty("returned_results") @JsonInclude(JsonInclude.Include.NON_DEFAULT) int returnedResults,
            @JsonProperty("items_without_case") @JsonInclude(JsonInclude.Include.NON_DEFAULT) int itemsWithoutCase,
            @JsonProperty("recheck") @JsonInclude(JsonInclude.Include.NON_DEFAULT) int recheck,
            @JsonProperty("dropped_items") @JsonInclude(JsonInclude.Include.NON_DEFAULT) int droppedItems,
            @JsonProperty("regression") @Nullable Boolean regression,
            @JsonProperty("waiver_reason") @Nullable String waiverReason) {
    }

    /** The records of one kind with how many stand each way, and how many records of the kind were left out. */
    public record RecordKind(@JsonProperty("kind") String kind, @JsonProperty("counts") Map<String, Integer> counts,
            @JsonProperty("left_out") int leftOut, @JsonProperty("returned_results") int returnedResults,
            @JsonProperty("records") List<RecordRow> records) {
    }

    /** The answer of {@code ledger_tests}: the rows of the view asked for, with the cursor of the next page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tests(@JsonProperty("view") String view, @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("tally") @Nullable Tally tally,
            @JsonProperty("test_case") @Nullable Case testCase, @JsonProperty("run") @Nullable Run run,
            @JsonProperty("cases") @Nullable List<Case> cases, @JsonProperty("runs") @Nullable List<Run> runs,
            @JsonProperty("results") @Nullable List<Result> results, @JsonProperty("gaps") @Nullable List<Gap> gaps,
            @JsonProperty("links") @Nullable Links links,
            @JsonProperty("tags") @Nullable List<Tag> tags,
            @JsonProperty("coverage") @Nullable MilestoneCoverage coverage,
            @JsonProperty("purposes") @Nullable List<Purpose> purposes,
            @JsonProperty("record_coverage") @Nullable List<RecordKind> recordCoverage,
            @JsonProperty("truncated") boolean truncated, @JsonProperty("next_cursor") @Nullable String nextCursor) {
    }

    public static Tests of(TestReadService.View v) {
        return new Tests(v.view(), v.projectId(), v.milestoneId(), tally(v.tally(), v.metLater()),
                v.testCase() == null ? null : item(v.testCase()), v.run() == null ? null : run(v.run()),
                v.cases() == null ? null : v.cases().stream().map(TestOutputs::item).toList(),
                v.runs() == null ? null : v.runs().stream().map(TestOutputs::run).toList(),
                v.results() == null ? null : v.results().stream().map(TestOutputs::result).toList(),
                v.gaps() == null ? null : v.gaps().stream().map(g -> new Gap(g.caseId(), g.kind(), g.title(),
                        g.withoutTest(), g.standing())).toList(),
                v.links() == null ? null : new Links(v.links().entity(), v.links().id(), v.links().milestoneId(),
                        v.links().links().stream().map(l -> new Link(l.linkNo(), l.mode(), l.kind(), l.pattern(), l.itemNo(),
                                l.itemText(), l.carried(), l.recheck(), l.linkedBy(), l.linkedAt())).toList(),
                        v.links().items().stream().map(i -> new Item(i.no(), i.text(), i.caseIds(), i.standing().name())).toList(),
                        v.links().lastResults().stream().map(l -> new CaseLastResult(l.caseId(), l.outcome(), l.runId(), l.runNo(),
                                l.commit(), l.publishedAt())).toList()),
                v.tags() == null ? null : v.tags().stream().map(t -> new Tag(t.code(), t.name(), t.state(), t.version()))
                        .toList(),
                coverage(v.coverage()), v.purposes() == null ? null : v.purposes().stream().map(p -> new Purpose(p.id(),
                        p.text(), p.state(), p.proposedText(), p.version(), p.standing(), purposeCases(p.endToEnd()),
                        purposeCases(p.reference()))).toList(),
                v.records() == null ? null : v.records().kinds().stream().map(TestOutputs::recordKind).toList(),
                v.truncated(), v.nextCursor());
    }

    private static RecordKind recordKind(RecordChecks.OfKind k) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        k.counts().forEach((s, n) -> counts.put(s.name(), n));
        List<RecordRow> records = k.rows().stream().map(r -> new RecordRow(r.id(), r.title(), r.state(), r.standing().name(),
                r.cases(), r.casesLeftOut(), r.returnedResults(), r.itemsWithoutCase(), r.recheck(), r.droppedItems(), r.regression(),
                r.waiverReason())).toList();
        return new RecordKind(k.kind().token(), counts, k.leftOut(), k.returnedResults(), records);
    }

    private static List<PurposeCase> purposeCases(List<TestReadService.PurposeCaseRow> rows) {
        return rows.stream().map(c -> new PurposeCase(c.caseId(), c.title(), c.kind(), c.bypass(), c.standing(), c.commit(),
                c.at(), c.otherCommit())).toList();
    }

    private static @Nullable MilestoneCoverage coverage(CoverageReads.@Nullable MilestoneCoverage c) {
        if (c == null) {
            return null;
        }
        CoverageReads.RunCoverage latest = c.latest();
        CoverageReads.RunCoverage previous = c.previous();
        return new MilestoneCoverage(c.standing().token(), c.lineMinimum(), c.branchMinimum(),
                latest == null ? null : latest.runId(), latest == null ? null : coverage(latest.coverage()),
                previous == null ? null : new EarlierCoverage(previous.milestoneId(), previous.milestoneName(), previous.runId(),
                        coverage(previous.coverage()), c.lineChange(), c.branchChange()));
    }

    private static Coverage coverage(CodeCoverage c) {
        return new Coverage(c.commit(), c.lines().total(), c.lines().covered(), c.lines().percent(), c.branches().total(),
                c.branches().covered(), c.branches().percent());
    }

    /** {@code metLater} of the unmet cases were met in a later milestone, which satisfies them for the close of this one. */
    private static @Nullable Tally tally(@Nullable TestTally t, int metLater) {
        return t == null ? null : new Tally(t.members(), t.met(), t.notRun(), t.failed(), t.errored(),
                t.skipped(), t.unstable(), t.members() > 0 && t.unmet() <= metLater, metLater == 0 ? null : metLater);
    }

    private static Case item(TestReadService.CaseRow c) {
        TestReadService.TestRow t = c.test();
        RecordEvidence.LastResult last = c.lastResult();
        return new Case(c.id(), c.kind(), c.title(), c.summary(), c.purpose(), c.preconditions(), c.inputs(), c.steps(),
                c.expectedResult(), c.postconditions(), c.environment(), c.priority(), c.tags(), c.priorId(), c.state(),
                c.version(), t == null ? null : new Test(t.name(), t.suite(), t.framework(), t.path(), t.disabled()),
                c.milestoneIds(), c.checks().stream().map(r -> new CheckRef(r.entity(), r.id())).toList(), c.createdBy(),
                c.createdAt(), c.updatedBy(), c.updatedAt(),
                c.indirect().stream().map(r -> new CheckRef(r.entity(), r.id())).toList(),
                last == null ? null
                        : new LastResult(last.outcome(), last.runId(), last.runNo(), last.commit(), last.publishedAt()));
    }

    private static Result result(TestReadService.ResultRow r) {
        return new Result(r.caseId(), r.kind(), r.title(), r.outcome(), r.flaky(), r.attempts(), r.durationMs(),
                r.message(), r.partCount(), r.unmetParts().stream().map(p -> new Part(p.variant(), p.name(), p.outcome(),
                        p.flaky(), p.durationMs(), p.message())).toList(), r.moreUnmetParts());
    }

    private static Run run(TestReadService.RunRow r) {
        CodeCoverage measured = r.coverage();
        return new Run(r.id(), r.runNo(), r.runKey(), r.environment(), r.source(), r.state(), r.pass(), r.fail(),
                r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt(),
                measured == null ? null : coverage(measured));
    }
}
