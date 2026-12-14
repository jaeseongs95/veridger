// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import org.veridger.application.read.TestReadService;
import org.veridger.domain.rule.TestTally;

/** Payload records of the read of test cases, {@code ledger_tests}. */
public final class TestOutputs {

    private TestOutputs() {
    }

    /** Where the milestone stands: the enabled cases of the head and how many count, by kind. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tally(@JsonProperty("members") int members, @JsonProperty("met") int met,
            @JsonProperty("waived") int waived, @JsonProperty("not_run") int notRun, @JsonProperty("fail") int failed,
            @JsonProperty("error") int errored, @JsonProperty("skip") int skipped, @JsonProperty("unstable") int unstable,
            @JsonProperty("satisfied") boolean satisfied) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Case(@JsonProperty("id") String id, @JsonProperty("key") String key,
            @JsonProperty("framework") String framework, @JsonProperty("name") String name,
            @JsonProperty("path") String path, @JsonProperty("tags") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<String> tags, @JsonProperty("state") String state, @JsonProperty("first_revision_id") String firstRevisionId,
            @JsonProperty("created_at") Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Revision(@JsonProperty("id") String id, @JsonProperty("rev_no") long revNo,
            @JsonProperty("parent_id") String parentId, @JsonProperty("state") String state,
            @JsonProperty("held_reason") String heldReason, @JsonProperty("members") int members,
            @JsonProperty("added") int added, @JsonProperty("removed") int removed, @JsonProperty("renamed") int renamed,
            @JsonProperty("disabled") int disabled, @JsonProperty("source_ref") String sourceRef,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("head") boolean head) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Diff(@JsonProperty("case_id") String caseId, @JsonProperty("key") String key,
            @JsonProperty("change") String change) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Run(@JsonProperty("id") String id, @JsonProperty("run_no") long runNo,
            @JsonProperty("revision_id") String revisionId, @JsonProperty("run_key") String runKey,
            @JsonProperty("environment") String environment, @JsonProperty("source") String source,
            @JsonProperty("state") String state, @JsonProperty("pass") int pass, @JsonProperty("fail") int fail,
            @JsonProperty("error") int error, @JsonProperty("skip") int skip, @JsonProperty("flaky") int flaky,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("published_at") Instant publishedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(@JsonProperty("case_id") String caseId, @JsonProperty("key") String key,
            @JsonProperty("outcome") String outcome, @JsonProperty("flaky") boolean flaky,
            @JsonProperty("attempts") int attempts, @JsonProperty("duration_ms") Long durationMs,
            @JsonProperty("message") String message) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Gap(@JsonProperty("case_id") String caseId, @JsonProperty("key") String key,
            @JsonProperty("standing") String standing, @JsonProperty("waiver_id") String waiverId,
            @JsonProperty("waiver_state") String waiverState) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Selector(@JsonProperty("selector_no") int selectorNo, @JsonProperty("mode") String mode,
            @JsonProperty("kind") String kind, @JsonProperty("pattern") String pattern,
            @JsonProperty("created_by") String createdBy, @JsonProperty("created_at") Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Scope(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("selectors") List<Selector> selectors) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Waiver(@JsonProperty("id") String id, @JsonProperty("case_id") String caseId,
            @JsonProperty("key") String key, @JsonProperty("kind") String kind, @JsonProperty("state") String state,
            @JsonProperty("reason") String reason, @JsonProperty("plan_revision_id") String planRevisionId,
            @JsonProperty("requested_by") String requestedBy, @JsonProperty("requested_at") Instant requestedAt,
            @JsonProperty("decided_by") String decidedBy, @JsonProperty("decided_at") Instant decidedAt,
            @JsonProperty("decide_reason") String decideReason, @JsonProperty("version") long version) {
    }

    /** The answer of {@code ledger_tests}: the rows of the view asked for, with the cursor of the next page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tests(@JsonProperty("view") String view, @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("head_revision_id") String headRevisionId,
            @JsonProperty("tally") Tally tally, @JsonProperty("revision") Revision revision, @JsonProperty("run") Run run,
            @JsonProperty("cases") List<Case> cases, @JsonProperty("diffs") List<Diff> diffs,
            @JsonProperty("runs") List<Run> runs, @JsonProperty("results") List<Result> results,
            @JsonProperty("gaps") List<Gap> gaps, @JsonProperty("scope") Scope scope,
            @JsonProperty("waivers") List<Waiver> waivers, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") String nextCursor) {
    }

    public static Tests of(TestReadService.View v) {
        return new Tests(v.view(), v.projectId(), v.milestoneId(), v.headRevisionId(), tally(v.tally()),
                v.revision() == null ? null : revision(v.revision()), v.run() == null ? null : run(v.run()),
                v.cases() == null ? null : v.cases().stream().map(TestOutputs::item).toList(),
                v.diffs() == null ? null : v.diffs().stream().map(d -> new Diff(d.caseId(), d.key(), d.change())).toList(),
                v.runs() == null ? null : v.runs().stream().map(TestOutputs::run).toList(),
                v.results() == null ? null : v.results().stream().map(r -> new Result(r.caseId(), r.key(), r.outcome(),
                        r.flaky(), r.attempts(), r.durationMs(), r.message())).toList(),
                v.gaps() == null ? null : v.gaps().stream().map(g -> new Gap(g.caseId(), g.key(), g.standing(),
                        g.waiverId(), g.waiverState())).toList(),
                v.scope() == null ? null : new Scope(v.scope().entity(), v.scope().id(), v.scope().milestoneId(),
                        v.scope().selectors().stream().map(s -> new Selector(s.selectorNo(), s.mode(), s.kind(),
                                s.pattern(), s.createdBy(), s.createdAt())).toList()),
                v.waivers() == null ? null : v.waivers().stream().map(w -> new Waiver(w.id(), w.caseId(), w.key(),
                        w.kind(), w.state(), w.reason(), w.planRevisionId(), w.requestedBy(), w.requestedAt(),
                        w.decidedBy(), w.decidedAt(), w.decideReason(), w.version())).toList(),
                v.truncated(), v.nextCursor());
    }

    private static Tally tally(TestTally t) {
        return t == null ? null : new Tally(t.members(), t.met(), t.waived(), t.notRun(), t.failed(), t.errored(),
                t.skipped(), t.unstable(), t.satisfied());
    }

    private static Case item(TestReadService.CaseRow c) {
        return new Case(c.id(), c.key(), c.framework(), c.name(), c.path(), c.tags(), c.state(), c.firstRevisionId(),
                c.createdAt());
    }

    private static Revision revision(TestReadService.RevisionRow r) {
        return new Revision(r.id(), r.revNo(), r.parentId(), r.state(), r.heldReason(), r.members(), r.added(), r.removed(),
                r.renamed(), r.disabled(), r.sourceRef(), r.createdBy(), r.createdAt(), r.head());
    }

    private static Run run(TestReadService.RunRow r) {
        return new Run(r.id(), r.runNo(), r.revisionId(), r.runKey(), r.environment(), r.source(), r.state(), r.pass(),
                r.fail(), r.error(), r.skip(), r.flaky(), r.createdBy(), r.createdAt(), r.publishedAt());
    }
}
