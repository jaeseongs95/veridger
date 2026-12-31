// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.GetService;
import org.veridger.application.read.GetWithDetailsService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.ListService;
import org.veridger.application.read.Noticed;
import org.veridger.application.read.Page;
import org.veridger.application.read.ReviewGuidelineReadService;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.VerifiedDetailService;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.domain.rule.MilestoneReadinessState;

/**
 * Payload records placed inside {@code data} of the {@code ApiResult.v1} envelope for the read tools.
 * Paginated lists carry {@code items}, {@code truncated}, and {@code next_cursor}; timestamps are UTC ISO-8601.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReadOutputs {

    private static final String JSON_NULL = "null";

    /** One page of a list. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Items<T>(@JsonProperty("items") List<T> items, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") @Nullable String nextCursor) {

        public Items(@Nullable List<T> items, boolean truncated, @Nullable String nextCursor) {
            this.items = items == null ? List.of() : List.copyOf(items);
            this.truncated = truncated;
            this.nextCursor = nextCursor;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GotItem(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("state") String state, @JsonProperty("version") long version,
            @JsonProperty("project_id") String projectId, @JsonProperty("merged_into") @Nullable String mergedInto) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Got(@JsonProperty("items") List<GotItem> items,
            @JsonProperty("not_found") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> notFound,
            @JsonProperty("issue_details") @Nullable List<Issue> issueDetails,
            @JsonProperty("spec_details") @Nullable List<Spec> specDetails,
            @JsonProperty("task_details") @Nullable List<Task> taskDetails,
            @JsonProperty("adr_details") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<AdrOutputs.Adr> adrDetails,
            @JsonProperty("review_notice") @Nullable String reviewNotice) {

        public Got(@Nullable List<GotItem> items, @Nullable List<String> notFound,
                @Nullable List<Issue> issueDetails, @Nullable List<Spec> specDetails,
                @Nullable List<Task> taskDetails,
                @Nullable List<AdrOutputs.Adr> adrDetails, @Nullable String reviewNotice) {
            this.items = items == null ? List.of() : List.copyOf(items);
            this.notFound = notFound == null ? List.of() : List.copyOf(notFound);
            this.issueDetails = issueDetails;
            this.specDetails = specDetails;
            this.taskDetails = taskDetails;
            this.adrDetails = adrDetails;
            this.reviewNotice = reviewNotice;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LastChange(@JsonProperty("at") Instant at, @JsonProperty("author") String author,
            @JsonProperty("login") @Nullable String login, @JsonProperty("assurance") String assurance,
            @JsonProperty("op") String op, @JsonProperty("reason") String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Deliverable(@JsonProperty("id") long id, @JsonProperty("kind") String kind,
            @JsonProperty("deliverable_ref") String deliverableRef,
            @JsonProperty("location") @Nullable String location,
            @JsonProperty("summary") @Nullable String summary, @JsonProperty("check_ref") @Nullable String checkRef,
            @JsonProperty("check_result") @Nullable String checkResult,
            @JsonProperty("checked_at") @Nullable Instant checkedAt,
            @JsonProperty("attachment_id") @Nullable String attachmentId, @JsonProperty("by") String by,
            @JsonProperty("at") Instant at,
            @JsonProperty("evidence_runs") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<EvidenceRun> evidenceRuns) {
    }

    /**
     * A published run of the project made on the commit of a code change, with the results of the test cases of the record in it.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EvidenceRun(@JsonProperty("run_id") String runId, @JsonProperty("run_no") long runNo,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("commit") @Nullable String commit,
            @JsonProperty("published_at") @Nullable Instant publishedAt, @JsonProperty("results") List<CaseOutcome> results) {
    }

    /** The result of one test case in a run. */
    public record CaseOutcome(@JsonProperty("case_id") String caseId, @JsonProperty("outcome") String outcome) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TaskRef(@JsonProperty("task") String task, @JsonProperty("state") String state,
            @JsonProperty("owner") @Nullable String owner) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Case(@JsonProperty("source") String source, @JsonProperty("issue") String issue,
            @JsonProperty("case_id") @Nullable Long caseId, @JsonProperty("observation") String observation,
            @JsonProperty("evidence") @Nullable String evidence,
            @JsonProperty("source_quote") @Nullable String sourceQuote,
            @JsonProperty("observed_at") @Nullable Instant observedAt, @JsonProperty("by") @Nullable String by,
            @JsonProperty("at") Instant at, @JsonProperty("attachment_id") @Nullable String attachmentId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Relation(@JsonProperty("kind") String kind, @JsonProperty("other") String other,
            @JsonProperty("end") String end) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChangeSummary(@JsonProperty("id") long id, @JsonProperty("at") Instant at,
            @JsonProperty("author") String author, @JsonProperty("op") String op,
            @JsonProperty("reason") String reason) {
    }

    /** A test case that an issue or a task lost before it was met, and who took it out, when and why. */
    public record DroppedCase(@JsonProperty("case_id") String caseId, @JsonProperty("title") String title,
            @JsonProperty("by") String by, @JsonProperty("at") Instant at, @JsonProperty("reason") String reason) {
    }

    /** A test case that a reviewer asked back with the return of {@code history_id}; {@code met} is true when it is back and met. */
    public record AskedCase(@JsonProperty("case_id") String caseId, @JsonProperty("title") String title,
            @JsonProperty("by") String by, @JsonProperty("at") Instant at, @JsonProperty("reason") String reason,
            @JsonProperty("history_id") long historyId, @JsonProperty("met") boolean met) {
    }

    /**
     * An item of the acceptance criteria of a specification or the success condition of a task that a save took out
     * ({@code dropped_items}), or that a reviewer asked back with the return of {@code history_id} ({@code items_to_return}, where
     * {@code met} tells that the text has it again with a test case linked to it). {@code key} is what {@code items_to_return} of
     * ledger_review names.
     */
    public record ItemChange(@JsonProperty("key") String key, @JsonProperty("text") String text,
            @JsonProperty("by") String by, @JsonProperty("at") Instant at, @JsonProperty("reason") String reason,
            @JsonProperty("history_id") long historyId,
            @JsonProperty("met") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean met) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Issue(@JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("title") String title, @JsonProperty("category") String category,
            @JsonProperty("severity") String severity, @JsonProperty("status") String status,
            @JsonProperty("merged_into") @Nullable String mergedInto, @JsonProperty("symptom") String symptom,
            @JsonProperty("root_cause") String rootCause,
            @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("version") long version, @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("created_by") String createdBy, @JsonProperty("resolved_by") @Nullable String resolvedBy,
            @JsonProperty("resolved_at") @Nullable Instant resolvedAt,
            @JsonProperty("last_change") @Nullable LastChange lastChange,
            @JsonProperty("deliverables") List<Deliverable> deliverables, @JsonProperty("tasks") List<TaskRef> tasks,
            @JsonProperty("specs") List<String> specs,
            @JsonProperty("cases") List<Case> cases, @JsonProperty("relations") List<Relation> relations,
            @JsonProperty("recent_changes") List<ChangeSummary> recentChanges,
            @JsonProperty("milestones") List<MilestoneRef> milestones,
            @JsonProperty("verification") VerificationOutputs.@Nullable State verification,
            @JsonProperty("dropped_cases") @Nullable List<DroppedCase> droppedCases,
            @JsonProperty("cases_to_return") @Nullable List<AskedCase> casesToReturn,
            @JsonProperty("review_notice") @Nullable String reviewNotice) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Spec(@JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("parent_id") @Nullable String parentId, @JsonProperty("title") String title,
            @JsonProperty("summary") String summary, @JsonProperty("acceptance_criteria") String acceptanceCriteria,
            @JsonProperty("priority") @Nullable String priority, @JsonProperty("status") String status,
            @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("origin_ref") @Nullable String originRef,
            @JsonProperty("origin_quote") @Nullable String originQuote, @JsonProperty("version") long version,
            @JsonProperty("created_at") Instant createdAt, @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("created_by") String createdBy, @JsonProperty("completed_by") @Nullable String completedBy,
            @JsonProperty("last_change") @Nullable LastChange lastChange,
            @JsonProperty("deliverables") List<Deliverable> deliverables,
            @JsonProperty("child_specs") List<String> childSpecs, @JsonProperty("tasks") List<String> tasks,
            @JsonProperty("issues") List<String> issues,
            @JsonProperty("recent_changes") List<ChangeSummary> recentChanges,
            @JsonProperty("milestones") List<MilestoneRef> milestones,
            @JsonProperty("test_cases") List<SpecCase> testCases,
            @JsonProperty("verification") VerificationOutputs.@Nullable State verification,
            @JsonProperty("dropped_items") @Nullable List<ItemChange> droppedItems,
            @JsonProperty("items_to_return") @Nullable List<ItemChange> itemsToReturn,
            @JsonProperty("review_notice") @Nullable String reviewNotice) {
    }

    /**
     * A link of a test case that checks a specification ({@code link_no}, the number that {@code ledger_batch op=test_link} takes).
     * {@code item_no} and {@code item_text} are the item of the acceptance criteria that the case checks, absent for a case that
     * checks the whole specification; {@code recheck} tells that the text of that item changed since the link was made, so the case
     * is to be checked again and the link carried ({@code item_text} is then the old text). {@code standings} has one entry for
     * each milestone in which the case is active and enabled; {@code without_test} tells that no test of a synced suite carries its
     * number.
     */
    public record SpecCase(@JsonProperty("link_no") int linkNo, @JsonProperty("case_id") String caseId,
            @JsonProperty("kind") String kind, @JsonProperty("title") String title, @JsonProperty("state") String state,
            @JsonProperty("without_test") boolean withoutTest,
            @JsonProperty("item_no") @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Integer itemNo,
            @JsonProperty("item_text") @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String itemText,
            @JsonProperty("recheck") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean recheck,
            @JsonProperty("standings") List<CaseStanding> standings) {
    }

    /** Where a test case stands in one milestone: MET, or why it does not count yet. */
    public record CaseStanding(@JsonProperty("milestone_id") String milestoneId, @JsonProperty("milestone") String milestone,
            @JsonProperty("standing") String standing) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Task(@JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("title") String title, @JsonProperty("purpose") String purpose,
            @JsonProperty("success_condition") String successCondition,
            @JsonProperty("origin_ref") @Nullable String originRef,
            @JsonProperty("origin_quote") @Nullable String originQuote,
            @JsonProperty("state") String state, @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("version") long version, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt, @JsonProperty("created_by") String createdBy,
            @JsonProperty("completed_by") @Nullable String completedBy,
            @JsonProperty("deliverables") List<Deliverable> deliverables, @JsonProperty("issues") List<String> issues,
            @JsonProperty("specs") List<String> specs,
            @JsonProperty("milestones") List<MilestoneRef> milestones,
            @JsonProperty("verification") VerificationOutputs.@Nullable State verification,
            @JsonProperty("dropped_cases") @Nullable List<DroppedCase> droppedCases,
            @JsonProperty("cases_to_return") @Nullable List<AskedCase> casesToReturn,
            @JsonProperty("dropped_items") @Nullable List<ItemChange> droppedItems,
            @JsonProperty("items_to_return") @Nullable List<ItemChange> itemsToReturn,
            @JsonProperty("review_notice") @Nullable String reviewNotice) {
    }

    /**
     * One history row. {@code changes} is the object of {@code [before, after]} pairs of the row; {@code before_data}
     * is the full row before the change, present only when asked for ({@code include_before}): then it is the row,
     * or null when the operation has none.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record History(@JsonProperty("id") long id, @JsonProperty("at") Instant at,
            @JsonProperty("author_id") String authorId, @JsonProperty("vendor") @Nullable String vendor,
            @JsonProperty("login") String login, @JsonProperty("actor_assurance") String actorAssurance,
            @JsonProperty("entity") String entity, @JsonProperty("entity_id") String entityId,
            @JsonProperty("op") String op, @JsonProperty("from_state") @Nullable String fromState,
            @JsonProperty("to_state") @Nullable String toState, @JsonRawValue @JsonProperty("changes") Object changes,
            @JsonRawValue @JsonProperty("before_data") @Nullable Object beforeData,
            @JsonProperty("reason") String reason,
            @JsonProperty("evidence_uri") @Nullable String evidenceUri,
            @JsonProperty("corrects_id") @Nullable Long correctsId,
            @JsonProperty("operation_key") String operationKey,
            @JsonProperty("source_ref") @Nullable String sourceRef,
            @JsonProperty("attachment_id") @Nullable String attachmentId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Hit(@JsonProperty("kind") String kind, @JsonProperty("id") String id,
            @JsonProperty("project_id") String projectId, @JsonProperty("title") String title,
            @JsonProperty("state") String state, @JsonProperty("created_at") @Nullable Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IssueRow(@JsonProperty("id") String id, @JsonProperty("title") String title,
            @JsonProperty("category") String category, @JsonProperty("severity") String severity,
            @JsonProperty("status") String status, @JsonProperty("merged_into") @Nullable String mergedInto,
            @JsonProperty("owner") @Nullable String owner, @JsonProperty("version") long version,
            @JsonProperty("created_at") Instant createdAt, @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("milestones") List<String> milestones) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SpecRow(@JsonProperty("id") String id, @JsonProperty("parent_id") @Nullable String parentId,
            @JsonProperty("title") String title, @JsonProperty("status") String status,
            @JsonProperty("priority") @Nullable String priority,
            @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("version") long version, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("milestones") List<String> milestones) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TaskRow(@JsonProperty("id") String id, @JsonProperty("title") String title,
            @JsonProperty("state") String state, @JsonProperty("owner_actor_id") @Nullable String ownerActorId,
            @JsonProperty("version") long version, @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("milestones") List<String> milestones) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttentionRow(@JsonProperty("kind") String kind, @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("project_id") String projectId,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("owner") @Nullable String owner,
            @JsonProperty("updated_at") @Nullable Instant updatedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DayCount(@JsonProperty("day") LocalDate day, @JsonProperty("issues") long issues,
            @JsonProperty("specs") long specs, @JsonProperty("tasks") long tasks) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReadinessSummary(@JsonProperty("milestone_id") String milestoneId, @JsonProperty("name") String name,
            @JsonProperty("description") @Nullable String description,
            @JsonProperty("status") String status, @JsonProperty("open_issues") long openIssues,
            @JsonProperty("total_issues") long totalIssues, @JsonProperty("open_specs") long openSpecs,
            @JsonProperty("total_specs") long totalSpecs, @JsonProperty("open_tasks") long openTasks,
            @JsonProperty("total_tasks") long totalTasks,
            @JsonProperty("closed_without_verification") long closedWithoutVerification,
            @JsonProperty("open_earlier") long openEarlier,
            @JsonProperty("open_earlier_items") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<OpenEarlierItem> openEarlierItems,
            @JsonProperty("readiness_state") MilestoneReadinessState readinessState,
            @JsonProperty("tests_unmet") long testsUnmet, @JsonProperty("unchecked_records") long uncheckedRecords,
            @JsonProperty("unchecked_items") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<UncheckedItem> uncheckedItems) {
    }

    /** One of the records that {@code unchecked_records} counts, with why it is not checked. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UncheckedItem(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("standing") RecordChecks.Standing standing) {
    }

    /** An open item of earlier milestones that was left behind, and the names of the milestones that hold it. */
    public record OpenEarlierItem(@JsonProperty("entity") String entity, @JsonProperty("id") String id,
            @JsonProperty("title") String title, @JsonProperty("state") String state,
            @JsonProperty("milestones") List<String> milestones) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Stats(@JsonProperty("issues_by_status") Map<String, Long> issuesByStatus,
            @JsonProperty("issues_by_severity") Map<String, Long> issuesBySeverity,
            @JsonProperty("specs_by_status") Map<String, Long> specsByStatus,
            @JsonProperty("tasks_by_state") Map<String, Long> tasksByState,
            @JsonProperty("issues") long issues, @JsonProperty("specs") long specs,
            @JsonProperty("tasks") long tasks,
            @JsonProperty("created_per_day") List<DayCount> createdPerDay,
            @JsonProperty("readiness") @Nullable ReadinessSummary readiness,
            @JsonProperty("projects_by_kind") @Nullable Map<String, Long> projectsByKind) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProjectRow(@JsonProperty("id") String id, @JsonProperty("code") String code,
            @JsonProperty("display_name") String displayName,
            @JsonProperty("title") @Nullable String title,
            @JsonProperty("verification_required") boolean verificationRequired,
            @JsonProperty("attributes") @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, List<String>> attributes,
            @JsonProperty("tests_enabled") boolean testsEnabled, @JsonProperty("test_gate") boolean testGate,
            @JsonProperty("rules_rev") long rulesRev,
            @JsonProperty("rules_sha256") @Nullable String rulesSha256,
            @JsonProperty("rules_enforce") String rulesEnforce,
            @JsonProperty("milestones") @Nullable List<MilestoneSummary> milestones) {
    }

    /**
     * One page of history rows and the period it was limited to: {@code at_from} and {@code at_to} as the call gave them, or the
     * start of the default period when it gave none; an open end is absent.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HistoryItems(@JsonProperty("items") List<History> items, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") @Nullable String nextCursor, @JsonProperty("at_from") @Nullable Instant atFrom,
            @JsonProperty("at_to") @Nullable Instant atTo) {

        public HistoryItems {
            items = List.copyOf(items);
        }
    }

    /** One page of the common codes, with the states of the records, which are not common codes. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CodeItems(@JsonProperty("items") List<CodeRow> items, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") @Nullable String nextCursor,
            @JsonProperty("states") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<StateRow> states) {

        public CodeItems(List<CodeRow> items, boolean truncated, @Nullable String nextCursor, List<StateRow> states) {
            this.items = List.copyOf(items);
            this.truncated = truncated;
            this.nextCursor = nextCursor;
            this.states = List.copyOf(states);
        }
    }

    /** One state of a kind of record: whether it is finished, and the states it can move to where a rule says so. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StateRow(@JsonProperty("group") String group, @JsonProperty("code") String code,
            @JsonProperty("name_ko") String nameKo, @JsonProperty("name_en") String nameEn,
            @JsonProperty("description_ko") String descriptionKo, @JsonProperty("description_en") String descriptionEn,
            @JsonProperty("closed") boolean closed, @JsonProperty("next") @Nullable List<String> next) {
    }

    /** One page of projects, with the definitions of the project attributes when they were asked for. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProjectItems(@JsonProperty("items") List<ProjectRow> items, @JsonProperty("truncated") boolean truncated,
            @JsonProperty("next_cursor") @Nullable String nextCursor,
            @JsonProperty("attribute_defs") @Nullable List<AttributeDef> attributeDefs) {

        public ProjectItems(@Nullable List<ProjectRow> items, boolean truncated, @Nullable String nextCursor,
                @Nullable List<AttributeDef> attributeDefs) {
            this.items = items == null ? List.of() : List.copyOf(items);
            this.truncated = truncated;
            this.nextCursor = nextCursor;
            this.attributeDefs = attributeDefs;
        }
    }

    /** The definition of a project attribute: what its values in {@code attributes} of a project mean. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttributeDef(@JsonProperty("name") String name, @JsonProperty("name_ko") String nameKo,
            @JsonProperty("name_en") String nameEn, @JsonProperty("type") String type,
            @JsonProperty("code_group") @Nullable String codeGroup, @JsonProperty("multi") boolean multi,
            @JsonProperty("main") boolean main, @JsonProperty("required") boolean required,
            @JsonProperty("system") boolean system, @JsonProperty("max_count") int maxCount,
            @JsonProperty("default") @Nullable String defaultValue, @JsonProperty("show_when") @Nullable String showWhen,
            @JsonProperty("state") String state) {
    }

    /** A milestone that holds an issue, specification or task: its id (stable across renames) and its current name. */
    public record MilestoneRef(@JsonProperty("milestone_id") String milestoneId, @JsonProperty("name") String name) {
    }

    static List<MilestoneRef> milestoneRefs(List<DetailService.MilestoneRef> refs) {
        return refs.stream().map(ref -> new MilestoneRef(ref.milestoneId(), ref.name())).toList();
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MilestoneSummary(@JsonProperty("milestone_id") String milestoneId, @JsonProperty("name") String name,
            @JsonProperty("version") long version, @JsonProperty("sort_order") long sortOrder,
            @JsonProperty("description") @Nullable String description,
            @JsonProperty("status") String status, @JsonProperty("open_issues") long openIssues,
            @JsonProperty("total_issues") long totalIssues, @JsonProperty("open_specs") long openSpecs,
            @JsonProperty("total_specs") long totalSpecs, @JsonProperty("open_tasks") long openTasks,
            @JsonProperty("total_tasks") long totalTasks,
            @JsonProperty("closed_without_verification") long closedWithoutVerification,
            @JsonProperty("open_earlier") long openEarlier,
            @JsonProperty("readiness_state") MilestoneReadinessState readinessState,
            @JsonProperty("tests_unmet") long testsUnmet, @JsonProperty("unchecked_records") long uncheckedRecords) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CodeRow(@JsonProperty("group") String group, @JsonProperty("code") String code,
            @JsonProperty("name_ko") String nameKo, @JsonProperty("name_en") String nameEn,
            @JsonProperty("description_ko") @Nullable String descriptionKo,
            @JsonProperty("description_en") @Nullable String descriptionEn, @JsonProperty("sort_order") int sortOrder,
            @JsonProperty("state") String state, @JsonProperty("direction") String direction,
            @JsonProperty("attributes") @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> attributes,
            @JsonProperty("attribute_labels") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            Map<String, String> attributeLabels) {
    }

    public static <S, T> Items<T> page(Page<S> page, Function<S, T> view) {
        return new Items<>(page.items().stream().map(view).toList(), page.truncated(), page.nextCursor());
    }

    public static Got got(Noticed<GetWithDetailsService.Detailed> noticed) {
        GetService.Result result = noticed.read().result();
        DetailService.Details details = noticed.read().details();
        List<AdrReadService.AdrDetail> adrs = noticed.read().adrs();
        return new Got(result.items().stream().map(i -> new GotItem(i.entity(), i.id(), i.state(), i.version(),
                i.projectId(), i.mergedInto())).toList(), result.notFound(),
                details == null ? null : details.issues().stream().map(ReadOutputs::issue).toList(),
                details == null ? null : details.specs().stream().map(ReadOutputs::spec).toList(),
                details == null ? null : details.tasks().stream().map(ReadOutputs::task).toList(),
                adrs == null ? null : adrs.stream().map(AdrOutputs::adr).toList(), noticed.reviewNotice());
    }

    /** One part of the review guidelines ({@code ledger_review_guidelines}); all parts joined in order give the text of the owner. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReviewGuidelines(@JsonProperty("version") @Nullable Long version,
            @JsonProperty("saved_at") @Nullable Instant savedAt, @JsonProperty("part") int part,
            @JsonProperty("parts") int parts, @JsonProperty("text") String text) {
    }

    public static ReviewGuidelines reviewGuidelines(ReviewGuidelineReadService.Part read) {
        return new ReviewGuidelines(read.version(), read.savedAt(), read.part(), read.parts(), read.text());
    }

    private static @Nullable LastChange lastChange(DetailService.@Nullable LastChange last) {
        return last == null ? null : new LastChange(last.at(), last.author(), last.login(), last.assurance(),
                last.op(), last.reason());
    }

    private static List<Deliverable> deliverables(List<DetailService.DeliverableView> list,
            Map<Long, List<RecordEvidence.EvidenceRun>> runs) {
        return list.stream().map(d -> new Deliverable(d.id(), d.kind(), d.deliverableRef(), d.location(), d.summary(),
                d.checkRef(), d.checkResult(), d.checkedAt(), d.attachmentId(), d.by(), d.at(),
                runs.getOrDefault(d.id(), List.of()).stream().map(r -> new EvidenceRun(r.runId(), r.runNo(), r.milestoneId(),
                        r.commit(), r.publishedAt(), r.results().stream().map(c -> new CaseOutcome(c.caseId(), c.outcome()))
                                .toList())).toList())).toList();
    }

    private static List<ChangeSummary> changes(List<DetailService.ChangeSummary> list) {
        return list.stream().map(c -> new ChangeSummary(c.id(), c.at(), c.author(), c.op(), c.reason())).toList();
    }

    public static Issue issue(DetailService.IssueDetail d) {
        return issue(d, null, null, null, Map.of(), null);
    }

    /** The issue with its verification state and dropped cases ({@code ledger_issue}); {@code ledger_get} details carry none. */
    private static Issue issue(DetailService.IssueDetail d, VerificationOutputs.@Nullable State verification,
            @Nullable List<DroppedCase> droppedCases, @Nullable List<AskedCase> casesToReturn,
            Map<Long, List<RecordEvidence.EvidenceRun>> runs, @Nullable String reviewNotice) {
        return new Issue(d.id(), d.projectId(), d.title(), d.category(), d.severity(), d.status(), d.mergedInto(),
                d.symptom(), d.rootCause(), d.ownerActorId(), d.version(), d.updatedAt(), d.createdBy(),
                d.resolvedBy(), d.resolvedAt(), lastChange(d.lastChange()), deliverables(d.deliverables(), runs),
                d.tasks().stream().map(t -> new TaskRef(t.task(), t.state(), t.owner())).toList(),
                d.specs(),
                d.cases().stream().map(c -> new Case(c.source(), c.issue(), c.caseId(), c.observation(),
                        c.evidence(), c.sourceQuote(), c.observedAt(), c.by(), c.at(), c.attachmentId())).toList(),
                d.relations().stream().map(r -> new Relation(r.kind(), r.other(), r.end().token())).toList(),
                changes(d.recentChanges()), milestoneRefs(d.milestones()), verification, droppedCases,
                casesToReturn, reviewNotice);
    }

    public static Spec spec(DetailService.SpecDetail s) {
        return spec(s, null, null, null, Map.of(), null);
    }

    /** The specification with its verification state ({@code ledger_spec}). */
    private static Spec spec(DetailService.SpecDetail s, VerificationOutputs.@Nullable State verification,
            @Nullable List<ItemChange> droppedItems, @Nullable List<ItemChange> itemsToReturn,
            Map<Long, List<RecordEvidence.EvidenceRun>> runs, @Nullable String reviewNotice) {
        return new Spec(s.id(), s.projectId(), s.parentId(), s.title(), s.summary(), s.acceptanceCriteria(),
                s.priority(), s.status(), s.ownerActorId(), s.originRef(), s.originQuote(), s.version(),
                s.createdAt(), s.updatedAt(), s.createdBy(), s.completedBy(), lastChange(s.lastChange()),
                deliverables(s.deliverables(), runs), s.childSpecs(), s.tasks(), s.issues(),
                changes(s.recentChanges()), milestoneRefs(s.milestones()),
                s.testCases().stream().map(c -> new SpecCase(c.linkNo(), c.caseId(), c.kind(), c.title(), c.state(),
                        c.withoutTest(), c.itemNo(), c.itemText(), c.recheck(),
                                c.standings().stream().map(t -> new CaseStanding(t.milestoneId(), t.milestone(), t.standing()))
                                .toList())).toList(), verification, droppedItems, itemsToReturn, reviewNotice);
    }

    public static Task task(DetailService.TaskDetail t) {
        return task(t, null, null, null, null, null, Map.of(), null);
    }

    /** The task with its verification state and dropped cases ({@code ledger_task}). */
    private static Task task(DetailService.TaskDetail t, VerificationOutputs.@Nullable State verification,
            @Nullable List<DroppedCase> droppedCases, @Nullable List<AskedCase> casesToReturn,
            @Nullable List<ItemChange> droppedItems, @Nullable List<ItemChange> itemsToReturn,
            Map<Long, List<RecordEvidence.EvidenceRun>> runs, @Nullable String reviewNotice) {
        return new Task(t.id(), t.projectId(), t.title(), t.purpose(), t.successCondition(), t.originRef(),
                t.originQuote(), t.state(), t.ownerActorId(), t.version(), t.createdAt(), t.updatedAt(),
                t.createdBy(), t.completedBy(), deliverables(t.deliverables(), runs), t.issues(), t.specs(),
                milestoneRefs(t.milestones()), verification, droppedCases,
                casesToReturn, droppedItems, itemsToReturn, reviewNotice);
    }

    /** The cases asked back as the tool answers them; null, so left out, when there are none. */
    private static @Nullable List<AskedCase> casesToReturn(List<VerifiedDetailService.AskedCase> list) {
        return list.isEmpty() ? null : list.stream().map(c -> new AskedCase(c.caseId(), c.title(), c.by(), c.at(), c.reason(),
                c.historyId(), c.met())).toList();
    }

    /** The items lost or asked back as the tool answers them; null, so left out, when there are none. */
    private static @Nullable List<ItemChange> itemChanges(List<VerifiedDetailService.ItemChange> list) {
        return list.isEmpty() ? null : list.stream().map(c -> new ItemChange(c.key(), c.text(), c.by(), c.at(), c.reason(),
                c.historyId(), c.met())).toList();
    }

    /** The dropped cases as the tool answers them; null, so left out, when there are none. */
    private static @Nullable List<DroppedCase> droppedCases(List<VerifiedDetailService.DroppedCase> list) {
        return list.isEmpty() ? null
                : list.stream().map(c -> new DroppedCase(c.caseId(), c.title(), c.by(), c.at(), c.reason())).toList();
    }

    public static Issue issue(Noticed<VerifiedDetailService.Issue> noticed) {
        VerifiedDetailService.Issue v = noticed.read();
        return issue(v.detail(), VerificationOutputs.state(v.verification()), droppedCases(v.droppedCases()),
                casesToReturn(v.askedCases()), v.evidenceRuns(), noticed.reviewNotice());
    }

    public static Spec spec(Noticed<VerifiedDetailService.Spec> noticed) {
        VerifiedDetailService.Spec v = noticed.read();
        return spec(v.detail(), VerificationOutputs.state(v.verification()), itemChanges(v.droppedItems()),
                itemChanges(v.askedItems()), v.evidenceRuns(), noticed.reviewNotice());
    }

    public static Task task(Noticed<VerifiedDetailService.Task> noticed) {
        VerifiedDetailService.Task v = noticed.read();
        return task(v.detail(), VerificationOutputs.state(v.verification()), droppedCases(v.droppedCases()),
                casesToReturn(v.askedCases()), itemChanges(v.droppedItems()), itemChanges(v.askedItems()),
                v.evidenceRuns(), noticed.reviewNotice());
    }

    /** @param includeBefore whether the caller asked for {@code before_data}: when not, the key is left out */
    public static History history(HistoryService.HistoryView h, boolean includeBefore) {
        return new History(h.id(), h.at(), h.authorId(), h.vendor(), h.login(), h.actorAssurance(), h.entity(),
                h.entityId(), h.op(), h.fromState(), h.toState(), h.changes().text(),
                beforeData(h, includeBefore), h.reason(), h.evidenceUri(),
                h.correctsId(), h.operationKey(), h.sourceRef(), h.attachmentId());
    }

    /** A page of history rows for a call that asked, or did not ask ({@code null} is not), for {@code before_data}. */
    public static HistoryItems history(HistoryService.HistoryPage found, @Nullable Boolean includeBefore) {
        boolean withBefore = Boolean.TRUE.equals(includeBefore);
        return new HistoryItems(found.items().stream().map(row -> history(row, withBefore)).toList(), found.truncated(),
                found.nextCursor(), found.period().atFrom(), found.period().atTo());
    }

    private static @Nullable String beforeData(HistoryService.HistoryView h, boolean includeBefore) {
        if (!includeBefore) {
            return null;
        }
        return h.beforeData() == null ? JSON_NULL : h.beforeData().text();
    }

    public static Hit hit(SearchService.Hit h) {
        return new Hit(h.entity(), h.id(), h.projectId(), h.title(), h.state(), h.createdAt());
    }

    public static IssueRow issueRow(ListService.IssueItem d) {
        return new IssueRow(d.id(), d.title(), d.category(), d.severity(), d.status(), d.mergedInto(), d.owner(),
                d.version(), d.createdAt(), d.updatedAt(), d.milestones());
    }

    public static SpecRow specRow(ListService.SpecItem s) {
        return new SpecRow(s.id(), s.parentId(), s.title(), s.status(), s.priority(), s.ownerActorId(),
                s.version(), s.createdAt(), s.updatedAt(), s.milestones());
    }

    public static TaskRow taskRow(ListService.TaskItem t) {
        return new TaskRow(t.id(), t.title(), t.state(), t.ownerActorId(), t.version(), t.createdAt(),
                t.updatedAt(), t.milestones());
    }

    public static AttentionRow attentionRow(AttentionService.HydratedItem i) {
        return new AttentionRow(i.kind(), i.entity(), i.id(), i.projectId(), i.title(), i.owner(), i.updatedAt());
    }

    public static Stats stats(StatsService.Stats s) {
        return new Stats(s.issuesByStatus(), s.issuesBySeverity(), s.specsByStatus(), s.tasksByState(),
                s.issues(), s.specs(), s.tasks(),
                s.createdPerDay().stream().map(d -> new DayCount(d.day(), d.issues(), d.specs(), d.tasks())).toList(),
                readiness(s.readiness()), s.projectsByKind());
    }

    private static @Nullable ReadinessSummary readiness(StatsService.@Nullable ReadinessSummary r) {
        return r == null ? null : new ReadinessSummary(r.milestoneId(), r.name(), r.description(), r.status(),
                r.openIssues(), r.totalIssues(), r.openSpecs(), r.totalSpecs(), r.openTasks(), r.totalTasks(),
                r.closedUnverified(), r.openEarlier(),
                r.openEarlierItems().stream().map(i -> new OpenEarlierItem(i.entity(), i.id(), i.title(), i.state(),
                        i.milestones())).toList(),
                r.readinessState(), r.testsUnmet(), r.uncheckedRecords().size(),
                r.uncheckedRecords().stream().map(u -> new UncheckedItem(u.kind().token(), u.id(), u.standing())).toList());
    }

    public static ProjectRow projectRow(CatalogService.ProjectView p,
            @Nullable List<CatalogService.MilestoneView> milestones) {
        String distinctTitle = Objects.equals(p.title(), p.displayName()) ? null : p.title();
        return new ProjectRow(p.id(), p.code(), p.displayName(), distinctTitle, p.verificationRequired(),
                p.attributes(), p.testsEnabled(), p.testGate(), p.rulesRev(), p.rulesSha256(), p.rulesEnforce(),
                milestones == null ? null
                : milestones.stream().map(m -> new MilestoneSummary(m.milestoneId(), m.name(), m.version(), m.sortOrder(),
                        m.description(), m.status(),
                        m.openIssues(), m.totalIssues(), m.openSpecs(), m.totalSpecs(), m.openTasks(),
                        m.totalTasks(), m.closedUnverified(), m.openEarlier(), m.readinessState(), m.testsUnmet(),
                        m.uncheckedRecords())).toList());
    }

    public static ProjectRow projectRow(CatalogService.ProjectListing listing) {
        return projectRow(listing.project(), listing.milestones());
    }

    public static CodeRow codeRow(CatalogService.CodeView c) {
        Map<String, String> labels = new java.util.LinkedHashMap<>();
        for (org.veridger.domain.rule.CodeAttributeSlot slot
                : org.veridger.domain.rule.CodeGroup.valueOf(c.group()).attributeSlots()) {
            labels.put(slot.column(), slot.nameEn() + " (" + slot.format().name() + ")");
        }
        return new CodeRow(c.group(), c.code(), c.nameKo(), c.nameEn(), c.descriptionKo(), c.descriptionEn(),
                c.sortOrder(), c.state().token(), c.direction().token(), c.attributes(), labels);
    }

    /** A page of projects, with the attribute definitions when {@code definitions} is not {@code null}. */
    public static ProjectItems projects(CatalogService.ProjectCatalog catalog) {
        return projects(catalog.page(), catalog.definitions());
    }

    public static ProjectItems projects(Page<CatalogService.ProjectListing> page,
            @Nullable List<org.veridger.domain.model.ProjectAttrDef> definitions) {
        return new ProjectItems(page.items().stream().map(ReadOutputs::projectRow).toList(), page.truncated(),
                page.nextCursor(), definitions == null ? null : definitions.stream()
                        .map(d -> new AttributeDef(d.name(), d.nameKo(), d.nameEn(), d.type().name(),
                                d.codeGroup() == null ? null : d.codeGroup().name(), d.multi(), d.marksMainCode(), d.required(),
                                d.system(), d.maxCount(), d.defaultValue(), d.showWhen(), d.state().name()))
                        .toList());
    }
}
