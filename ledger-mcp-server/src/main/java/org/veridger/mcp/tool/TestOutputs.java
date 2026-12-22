// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.TestReadService;
import org.veridger.domain.rule.TestTally;

/** Payload records of the read of test cases, {@code ledger_tests}. */
public final class TestOutputs {

    private TestOutputs() {
    }

    /** Where the milestone stands: enabled linked cases and how many count, by kind. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tally(@JsonProperty("members") int members, @JsonProperty("met") int met,
            @JsonProperty("waived") int waived, @JsonProperty("not_run") int notRun, @JsonProperty("fail") int failed,
            @JsonProperty("error") int errored, @JsonProperty("skip") int skipped, @JsonProperty("unstable") int unstable,
            @JsonProperty("satisfied") boolean satisfied) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Test(@JsonProperty("name") String name, @JsonProperty("suite") String suite,
            @JsonProperty("framework") @Nullable String framework, @JsonProperty("path") @Nullable String path,
            @JsonProperty("disabled") boolean disabled) {
    }

    /** A test case; {@code test} is the test that checks it, left out when no synced suite has one. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Case(@JsonProperty("id") String id, @JsonProperty("kind") String kind,
            @JsonProperty("title") String title, @JsonProperty("purpose") String purpose,
            @JsonProperty("preconditions") @Nullable String preconditions,
            @JsonProperty("inputs") @Nullable String inputs, @JsonProperty("steps") @Nullable String steps,
            @JsonProperty("expected_result") @Nullable String expectedResult,
            @JsonProperty("postconditions") @Nullable String postconditions,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("priority") @Nullable String priority,
            @JsonProperty("tags") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> tags,
            @JsonProperty("prior_id") @Nullable String priorId, @JsonProperty("state") String state,
            @JsonProperty("version") long version, @JsonProperty("test") @Nullable Test test,
            @JsonProperty("milestone_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> milestoneIds,
            @JsonProperty("spec_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> specIds,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_by") String updatedBy, @JsonProperty("updated_at") Instant updatedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Run(@JsonProperty("id") String id, @JsonProperty("run_no") long runNo,
            @JsonProperty("run_key") String runKey, @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("source") String source, @JsonProperty("state") String state,
            @JsonProperty("pass") int pass, @JsonProperty("fail") int fail, @JsonProperty("error") int error,
            @JsonProperty("skip") int skip, @JsonProperty("flaky") int flaky,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("published_at") @Nullable Instant publishedAt) {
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
            @JsonProperty("standing") String standing, @JsonProperty("waiver_id") @Nullable String waiverId,
            @JsonProperty("waiver_state") @Nullable String waiverState) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Selector(@JsonProperty("selector_no") int selectorNo, @JsonProperty("mode") String mode,
            @JsonProperty("kind") String kind, @JsonProperty("pattern") String pattern,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Scope(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("selectors") List<Selector> selectors) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Waiver(@JsonProperty("id") String id, @JsonProperty("case_id") String caseId,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("kind") String kind, @JsonProperty("state") String state,
            @JsonProperty("reason") String reason, @JsonProperty("requested_by") String requestedBy,
            @JsonProperty("requested_at") Instant requestedAt, @JsonProperty("decided_by") @Nullable String decidedBy,
            @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("decide_reason") @Nullable String decideReason,
            @JsonProperty("version") long version) {
    }

    /** A tag of the project; {@code version} is the version that a change of it needs. */
    public record Tag(@JsonProperty("code") String code, @JsonProperty("name") String name,
            @JsonProperty("state") String state, @JsonProperty("version") long version) {
    }

    /** The answer of {@code ledger_tests}: the rows of the view asked for, with the cursor of the next page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tests(@JsonProperty("view") String view, @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("tally") @Nullable Tally tally,
            @JsonProperty("test_case") @Nullable Case testCase, @JsonProperty("run") @Nullable Run run,
            @JsonProperty("cases") @Nullable List<Case> cases, @JsonProperty("runs") @Nullable List<Run> runs,
            @JsonProperty("results") @Nullable List<Result> results, @JsonProperty("gaps") @Nullable List<Gap> gaps,
            @JsonProperty("scope") @Nullable Scope scope, @JsonProperty("waivers") @Nullable List<Waiver> waivers,
            @JsonProperty("tags") @Nullable List<Tag> tags,
            @JsonProperty("truncated") boolean truncated, @JsonProperty("next_cursor") @Nullable String nextCursor) {
    }

    public static Tests of(TestReadService.View v) {
        return new Tests(v.view(), v.projectId(), v.milestoneId(), tally(v.tally()),
                v.testCase() == null ? null : item(v.testCase()), v.run() == null ? null : run(v.run()),
                v.cases() == null ? null : v.cases().stream().map(TestOutputs::item).toList(),
                v.runs() == null ? null : v.runs().stream().map(TestOutputs::run).toList(),
                v.results() == null ? null : v.results().stream().map(TestOutputs::result).toList(),
                v.gaps() == null ? null : v.gaps().stream().map(g -> new Gap(g.caseId(), g.kind(), g.title(),
                        g.withoutTest(), g.standing(), g.waiverId(), g.waiverState())).toList(),
                v.scope() == null ? null : new Scope(v.scope().entity(), v.scope().id(), v.scope().milestoneId(),
                        v.scope().selectors().stream().map(s -> new Selector(s.selectorNo(), s.mode(), s.kind(),
                                s.pattern(), s.createdBy(), s.createdAt())).toList()),
                v.waivers() == null ? null : v.waivers().stream().map(w -> new Waiver(w.id(), w.caseId(), w.title(),
                        w.kind(), w.state(), w.reason(), w.requestedBy(), w.requestedAt(),
                        w.decidedBy(), w.decidedAt(), w.decideReason(), w.version())).toList(),
                v.tags() == null ? null : v.tags().stream().map(t -> new Tag(t.code(), t.name(), t.state(), t.version()))
                        .toList(),
                v.truncated(), v.nextCursor());
    }

    private static @Nullable Tally tally(@Nullable TestTally t) {
        return t == null ? null : new Tally(t.members(), t.met(), t.waived(), t.notRun(), t.failed(), t.errored(),
                t.skipped(), t.unstable(), t.satisfied());
    }

    private static Case item(TestReadService.CaseRow c) {
        TestReadService.TestRow t = c.test();
        return new Case(c.id(), c.kind(), c.title(), c.purpose(), c.preconditions(), c.inputs(), c.steps(),
                c.expectedResult(), c.postconditions(), c.environment(), c.priority(), c.tags(), c.priorId(), c.state(),
                c.version(), t == null ? null : new Test(t.name(), t.suite(), t.framework(), t.path(), t.disabled()),
                c.milestoneIds(), c.specIds(), c.createdBy(), c.createdAt(), c.updatedBy(), c.updatedAt());
    }

    private static Result result(TestReadService.ResultRow r) {
        return new Result(r.caseId(), r.kind(), r.title(), r.outcome(), r.flaky(), r.attempts(), r.durationMs(),
                r.message(), r.partCount(), r.unmetParts().stream().map(p -> new Part(p.variant(), p.name(), p.outcome(),
                        p.flaky(), p.durationMs(), p.message())).toList(), r.moreUnmetParts());
    }

    private static Run run(TestReadService.RunRow r) {
        return new Run(r.id(), r.runNo(), r.runKey(), r.environment(), r.source(), r.state(), r.pass(), r.fail(),
                r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt());
    }
}
