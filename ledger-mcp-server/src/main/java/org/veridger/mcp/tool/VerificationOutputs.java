// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.VerificationReadService;

/**
 * Payload records of the verification reads: {@code ledger_verification} (one record), {@code ledger_verifications} (the list of
 * records and waived completions with the count of each kind), and the {@code verification} state that {@code ledger_issue},
 * {@code ledger_spec} and {@code ledger_task} carry.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VerificationOutputs {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Target(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("title") @Nullable String title, @JsonProperty("state") @Nullable String state,
            @JsonProperty("found") boolean found,
            @JsonProperty("last_results") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<LastResult> lastResults) {
    }

    /**
     * The last result of a test case of a target published up to the time the record was made: the outcome, the run, and the
     * commit it was made on.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LastResult(@JsonProperty("case_id") String caseId, @JsonProperty("outcome") String outcome,
            @JsonProperty("run_id") String runId, @JsonProperty("run_no") long runNo,
            @JsonProperty("commit") @Nullable String commit, @JsonProperty("published_at") @Nullable Instant publishedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(@JsonProperty("no") int no, @JsonProperty("what") String what,
            @JsonProperty("how") @Nullable String how,
            @JsonProperty("expected") @Nullable String expected, @JsonProperty("actual") @Nullable String actual,
            @JsonProperty("outcome") String outcome, @JsonProperty("rule_id") @Nullable String ruleId,
            @JsonProperty("rule_ver_no") @Nullable Long ruleVerNo) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Retraction(@JsonProperty("history_id") long historyId, @JsonProperty("reason") String reason,
            @JsonProperty("retracted_by") String retractedBy, @JsonProperty("retracted_at") Instant retractedAt) {
    }

    /** One record in full. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Verification(@JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("result") String result, @JsonProperty("retracted") boolean retracted,
            @JsonProperty("method_summary") String methodSummary,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("performed_at") Instant performedAt, @JsonProperty("recorded_at") Instant recordedAt,
            @JsonProperty("performed_by") String performedBy, @JsonProperty("targets") List<Target> targets,
            @JsonProperty("items") List<Item> items, @JsonProperty("attachment_ids") List<String> attachmentIds,
            @JsonProperty("retraction") @Nullable Retraction retraction,
            @JsonProperty("history_id") @Nullable Long historyId,
            @JsonProperty("rule_checks") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<WorkRuleOutputs.RuleCheck> ruleChecks) {
    }

    /** One record in short. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Summary(@JsonProperty("id") String id, @JsonProperty("result") String result,
            @JsonProperty("retracted") boolean retracted, @JsonProperty("performed_at") Instant performedAt,
            @JsonProperty("recorded_at") Instant recordedAt, @JsonProperty("performed_by") String performedBy,
            @JsonProperty("items") int items, @JsonProperty("failed_items") int failed) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Waiver(@JsonProperty("history_id") long historyId, @JsonProperty("to_state") String toState,
            @JsonProperty("reason") String reason, @JsonProperty("waived_by") String waivedBy,
            @JsonProperty("waived_at") Instant waivedAt) {
    }

    /**
     * The verification state of an issue, specification or task: {@code status} is {@code PASSED}, {@code NONE},
     * {@code LATEST_FAILED} or {@code STALE_AFTER_RETURN}; {@code enforced} is false for a specification.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record State(@JsonProperty("required") boolean required, @JsonProperty("enforced") boolean enforced,
            @JsonProperty("status") String status, @JsonProperty("latest") @Nullable Summary latest,
            @JsonProperty("recent") List<Summary> recent, @JsonProperty("total") long total,
            @JsonProperty("waivers") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Waiver> waivers,
            @JsonProperty("rule_checks") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<WorkRuleOutputs.RuleCheck> ruleChecks) {
    }

    /** One row of the list: a record ({@code kind} verification) or a waived completion ({@code kind} waiver). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Row(@JsonProperty("kind") String kind, @JsonProperty("at") Instant at,
            @JsonProperty("id") @Nullable String id,
            @JsonProperty("history_id") @Nullable Long historyId, @JsonProperty("project_id") String projectId,
            @JsonProperty("result") @Nullable String result, @JsonProperty("retracted") @Nullable Boolean retracted,
            @JsonProperty("actor") String actor, @JsonProperty("items") @Nullable Integer items,
            @JsonProperty("failed_items") @Nullable Integer failed, @JsonProperty("evidence") @Nullable Integer evidence,
            @JsonProperty("targets") List<Target> targets, @JsonProperty("to_state") @Nullable String toState,
            @JsonProperty("reason") @Nullable String reason) {
    }

    /** A page of the list with the counts of each kind for the same filters. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page(@JsonProperty("items") List<Row> items, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") @Nullable String nextCursor, @JsonProperty("passed") long passed,
            @JsonProperty("failed") long failed, @JsonProperty("retracted") long retracted,
            @JsonProperty("waived") long waived) {
    }

    private static Target target(VerificationReadService.TargetView t) {
        return new Target(t.entity(), t.id(), t.title(), t.state(), t.found(), t.lastResults().stream()
                .map(r -> new LastResult(r.caseId(), r.outcome(), r.runId(), r.runNo(), r.commit(), r.publishedAt())).toList());
    }

    public static Verification verification(VerificationReadService.Detail d) {
        return new Verification(d.id(), d.projectId(), d.result(), d.retraction() != null, d.methodSummary(), d.environment(),
                d.performedAt(), d.recordedAt(), d.performedBy(), d.targets().stream().map(VerificationOutputs::target).toList(),
                d.items().stream().map(i -> new Item(i.no(), i.what(), i.how(), i.expected(), i.actual(), i.outcome(),
                        i.ruleId(), i.ruleVerNo())).toList(),
                d.attachmentIds(), d.retraction() == null ? null : new Retraction(d.retraction().historyId(),
                        d.retraction().reason(), d.retraction().retractedBy(), d.retraction().retractedAt()),
                d.historyId(), WorkRuleOutputs.ruleChecks(d.ruleChecks()));
    }

    private static Summary summary(VerificationReadService.Summary s) {
        return new Summary(s.id(), s.result(), s.retracted(), s.performedAt(), s.recordedAt(),
                s.performedBy(), s.items(), s.failed());
    }

    public static State state(VerificationReadService.ForTarget f) {
        VerificationReadService.Summary latest = f.latest();
        return new State(f.required(), f.enforced(), f.status(), latest == null ? null : summary(latest),
                f.recent().stream().map(VerificationOutputs::summary).toList(), f.total(),
                f.waivers().stream().map(w -> new Waiver(w.historyId(), w.toState(), w.reason(), w.waivedBy(), w.waivedAt()))
                        .toList(), WorkRuleOutputs.ruleChecks(f.ruleChecks()));
    }

    public static Page page(VerificationReadService.ListPage p) {
        return new Page(p.rows().stream().map(VerificationOutputs::row).toList(), p.truncated(), p.nextCursor(), p.passed(),
                p.failed(), p.retracted(), p.waived());
    }

    private static Row row(VerificationReadService.Row r) {
        boolean waiver = r.isWaiver();
        return new Row(r.kind(), r.at(), r.id(), r.historyId(), r.projectId(), r.result(), waiver ? null : r.retracted(),
                r.actor(), waiver ? null : r.items(), waiver ? null : r.failed(), waiver ? null : r.evidence(),
                r.targets().stream().map(VerificationOutputs::target).toList(), r.toState(), r.reason());
    }
}
