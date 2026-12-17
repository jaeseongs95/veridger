// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Typed MCP tool argument records for the 2.0 universal ledger tests.
 */
public final class Calls {

    private Calls() {
    }

    public static String freshKey() {
        return UUID.randomUUID().toString();
    }

    /** {@code fields} object used inside {@code save} operations of {@code ledger_batch}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Fields(String projectId, String parentId, String title, String category, String severity,
            String symptom, String rootCause, String summary, String acceptanceCriteria, String priority,
            String ownerActorId, String purpose, String successCondition, String originRef, String originQuote,
            String milestone, String goalLabel, String code, String criterionText) {

        public static Fields issue(String projectId, String title) {
            return new Fields(projectId, null, title, "ARC", "P2", "symptom of " + title, "cause of " + title,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }

        public static Fields spec(String projectId, String title) {
            return new Fields(projectId, null, title, null, null, null, null, "summary of " + title,
                    "criteria of " + title, "P1", null, null, null, null, null, null, null, null, null);
        }

        public static Fields task(String projectId, String title) {
            return new Fields(projectId, null, title, null, null, null, null, null, null, null, null,
                    "purpose of " + title, "success of " + title, null, null, null, null, null, null);
        }

        public static Fields criterion(String projectId, String milestone, String code) {
            return new Fields(projectId, null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, milestone, null, code, "criterion " + code);
        }

        public static Fields titled(String title) {
            return new Fields(null, null, title, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record IssueSave(String projectId, String title, String category, String severity, String symptom,
            String rootCause, String ownerActorId, String id, Long expectedVersion, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static IssueSave create(String projectId, String title, String author) {
            return new IssueSave(projectId, title, "ARC", "P2", "symptom of " + title, "cause of " + title,
                    null, null, null, Scenario.REASON, freshKey(), author);
        }

        public static IssueSave editTitle(String id, long version, String title, String author) {
            return new IssueSave(null, title, null, null, null, null, null, id, version, Scenario.REASON, freshKey(),
                    author);
        }

        public IssueSave withOperationKey(String newKey) {
            return new IssueSave(projectId, title, category, severity, symptom, rootCause, ownerActorId, id,
                    expectedVersion, reason, newKey, hostAttestation);
        }

        public IssueSave withCategory(String newCategory) {
            return new IssueSave(projectId, title, newCategory, severity, symptom, rootCause, ownerActorId, id,
                    expectedVersion, reason, operationKey, hostAttestation);
        }

        public IssueSave withOwner(String newOwner) {
            return new IssueSave(projectId, title, category, severity, symptom, rootCause, newOwner, id,
                    expectedVersion, reason, operationKey, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SpecSave(String projectId, String parentId, String title, String summary, String acceptanceCriteria,
            String priority, String ownerActorId, String originRef, String originQuote, String id,
            Long expectedVersion, String reason, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static SpecSave create(String projectId, String title, String author) {
            return new SpecSave(projectId, null, title, "summary of " + title, "criteria of " + title, "P1", null,
                    null, null, null, null, Scenario.REASON, freshKey(), author);
        }

        public static SpecSave editTitle(String id, long version, String title, String author) {
            return new SpecSave(null, null, title, null, null, null, null, null, null, id, version, Scenario.REASON,
                    freshKey(), author);
        }

        public SpecSave withId(String newId) {
            return new SpecSave(projectId, parentId, title, summary, acceptanceCriteria, priority, ownerActorId,
                    originRef, originQuote, newId, expectedVersion, reason, operationKey, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TaskSave(String projectId, String title, String purpose, String successCondition,
            String ownerActorId, String originRef, String originQuote, String id, Long expectedVersion, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static TaskSave create(String projectId, String title, String author) {
            return new TaskSave(projectId, title, "purpose of " + title, "success of " + title, null, null, null,
                    null, null, Scenario.REASON, freshKey(), author);
        }

        public static TaskSave editTitle(String id, long version, String title, String author) {
            return new TaskSave(null, title, null, null, null, null, null, id, version, Scenario.REASON, freshKey(),
                    author);
        }

        public TaskSave withId(String newId) {
            return new TaskSave(projectId, title, purpose, successCondition, ownerActorId, originRef, originQuote,
                    newId, expectedVersion, reason, operationKey, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CriterionSave(String projectId, String id, String milestone, String goalLabel, String code,
            String criterionText, Long expectedVersion, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static CriterionSave create(String projectId, String id, String milestone, String code,
                String author) {
            return new CriterionSave(projectId, id, milestone, null, code, "criterion " + code, null,
                    Scenario.REASON, freshKey(), author);
        }

        public static CriterionSave editText(String id, long version, String text, String author) {
            return new CriterionSave(null, id, null, null, null, text, version, Scenario.REASON, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Transition(String entity, String id, Long expectedVersion, String to, String reason,
            String evidenceUri, String evidenceSha256, String mergedInto,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static Transition of(String entity, String id, long version, String to, String author) {
            return new Transition(entity, id, version, to, Scenario.REASON, null, null, null, freshKey(), author);
        }

        public Transition withEvidence(String uri) {
            return new Transition(entity, id, expectedVersion, to, reason, uri, evidenceSha256, mergedInto,
                    operationKey, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RecordDeliverable(String targetEntity, String targetId, String kind, String deliverableRef,
            String summary, String reason, String location, String checkRef, String checkResult, String checkedAt,
            Boolean markDone, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RecordDeliverable ofIssue(String issueId, String deliverableRef, String author) {
            return new RecordDeliverable("issue", issueId, "document", deliverableRef,
                    "deliverable summary for " + issueId, Scenario.REASON, "vault/docs", null, null, null, null,
                    freshKey(), author);
        }

        public static RecordDeliverable ofSpec(String specId, String deliverableRef, String author) {
            return new RecordDeliverable("spec", specId, "specification", deliverableRef,
                    "completed specification deliverable for " + specId, Scenario.REASON, "vault/specs", null, null,
                    null, true, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RecordCase(String issueId, String observation, String reason, String evidence, String sourceQuote,
            String observedAt, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RecordCase of(String issueId, String observation, String author) {
            return new RecordCase(issueId, observation, Scenario.REASON, null, null, null, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Link(String kind, String a, String b, String reason, Boolean remove,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static Link of(String kind, String a, String b, String author) {
            return new Link(kind, a, b, Scenario.REASON, null, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Correct(Long historyId, String reason, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static Correct of(long historyId, String author) {
            return new Correct(historyId, Scenario.REASON, freshKey(), author);
        }
    }

    /** One operation inside {@code ledger_batch}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Op(String op, String entity, String id, Long expectedVersion, String to, String reason,
            Fields fields, String evidenceUri, String targetEntity, String targetId, String deliverableRef,
            String summary, String location, String issueId, String observation, String kind, String a, String b,
            Long historyId) {

        public static Op save(String entity, Fields fields) {
            return new Op("save", entity, null, null, null, Scenario.REASON, fields, null, null, null, null, null,
                    null, null, null, null, null, null, null);
        }

        public static Op saveWithId(String entity, String id, Fields fields) {
            return new Op("save", entity, id, null, null, Scenario.REASON, fields, null, null, null, null, null,
                    null, null, null, null, null, null, null);
        }

        public static Op transition(String entity, String id, long version, String to) {
            return new Op("transition", entity, id, version, to, Scenario.REASON, null, null, null, null, null, null,
                    null, null, null, null, null, null, null);
        }

        public static Op recordDeliverable(String issueId, String deliverableRef) {
            return new Op("record_deliverable", null, null, null, null, Scenario.REASON, null, null, "issue",
                    issueId, deliverableRef, "deliverable " + deliverableRef, "vault/docs", null, null, "document",
                    null, null, null);
        }

        public static Op recordCase(String issueId, String observation) {
            return new Op("record_case", null, null, null, null, Scenario.REASON, null, null, null, null, null, null,
                    null, issueId, observation, null, null, null, null);
        }

        public static Op link(String kind, String a, String b) {
            return new Op("link", null, null, null, null, Scenario.REASON, null, null, null, null, null, null, null,
                    null, null, kind, a, b, null);
        }

        public static Op correct(long historyId) {
            return new Op("correct", null, null, null, null, Scenario.REASON, null, null, null, null, null, null,
                    null, null, null, null, null, null, historyId);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Batch(List<Op> ops, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static Batch of(String author, Op... ops) {
            return new Batch(List.of(ops), freshKey(), author);
        }

        public Batch withOperationKey(String newKey) {
            return new Batch(ops, newKey, hostAttestation);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TextBatch(String ops, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Review(String entity, String id, Long expectedVersion, String to, String reason,
            String evidenceUri, String evidenceSha256, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static Review of(String entity, String id, long version, String to, String author) {
            return new Review(entity, id, version, to, Scenario.REASON, Scenario.EVIDENCE, null, freshKey(), author);
        }

        public Review withoutEvidence() {
            return new Review(entity, id, expectedVersion, to, reason, null, evidenceSha256, operationKey,
                    hostAttestation);
        }
    }

    /** A verification record ({@code ledger_record_verification}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RecordVerification(String projectId, List<java.util.Map<String, Object>> targets,
            String methodSummary, List<java.util.Map<String, Object>> items, String result, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RecordVerification of(String projectId, String entity, String targetId, String author) {
            return new RecordVerification(projectId,
                    List.of(java.util.Map.of("entity", entity, "id", targetId)),
                    "Checked the seeded record.",
                    List.of(java.util.Map.of("what", "seed check", "how", "contract call", "expected", "ok",
                            "actual", "ok", "outcome", "PASS")),
                    "PASS", Scenario.REASON, freshKey(), author);
        }
    }

    /** A proposed architecture decision record of a project ({@code ledger_adr_save}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AdrSave(String projectId, String title, String context, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static AdrSave create(String projectId, String title, String author) {
            return new AdrSave(projectId, title, "context of " + title, Scenario.REASON, freshKey(), author);
        }
    }

    /** A single project-owned test case ({@code ledger_test_case_save}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TestCaseSave(String projectId, String id, Long expectedVersion, String kind, String title,
            String purpose, String preconditions, String steps, String expectedResult, String priority, String testRef,
            String framework, String sourcePath, List<String> tags, String state, List<String> milestoneIds,
            List<String> milestones, String reason, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static TestCaseSave create(String projectId, String kind, String title, String purpose, String author) {
            return new TestCaseSave(projectId, null, null, kind, title, purpose, null, null, null, null, null, null,
                    null, null, null, null, null, Scenario.REASON, freshKey(), author);
        }
    }

    /** Automated test cases synced into a project catalog ({@code ledger_test_sync}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TestSync(String projectId, String milestone, List<java.util.Map<String, Object>> cases,
            String reason, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static TestSync of(String projectId, String milestone, List<String> refs, String author) {
            return new TestSync(projectId, milestone,
                    refs.stream().map(ref -> java.util.Map.<String, Object>of(
                            "kind", "UNIT",
                            "test_ref", ref,
                            "title", "Test " + ref,
                            "purpose", "Verify " + ref,
                            "framework", "junit")).toList(),
                    Scenario.REASON, freshKey(), author);
        }
    }

    /** The results of one test run of a milestone ({@code ledger_test_results}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TestResults(String projectId, String milestone, List<java.util.Map<String, Object>> results,
            String reason, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static TestResults pass(String projectId, String milestone, String testRef, String author) {
            return new TestResults(projectId, milestone,
                    List.of(java.util.Map.<String, Object>of("test_ref", testRef, "outcome", "PASS")), Scenario.REASON,
                    freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Whoami(@JsonProperty("_hostAttestation") String hostAttestation) {

        public static Whoami as(String author) {
            return new Whoami(author);
        }

        public static Whoami withoutAttestation() {
            return new Whoami(null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RulePropose(String projectId, String setCode, String action, String targetRuleId, String title,
            String body, String level, List<String> phases, String role, String kind, String adrRef,
            String sourceQuote, String overridesRuleId, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RulePropose add(String projectId, String setCode, String title, String author) {
            return new RulePropose(projectId, setCode, "ADD", null, title, "Body for " + title, "SHOULD",
                    List.of("GENERAL"), "ALL", "PROCESS", null, null, null, Scenario.REASON, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RulesAck(String projectId, Long rulesRev, String rulesSha256,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RulesAck of(String projectId, long rev, String sha256, String author) {
            return new RulesAck(projectId, rev, sha256, freshKey(), author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RuleDrafts(String projectId, @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RuleDrafts of(String projectId, String author) {
            return new RuleDrafts(projectId, author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RuleDecide(String projectId, String proposalId, String decision, String reason,
            Long expectedVersion, @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RuleDecide reject(String projectId, String proposalId, long expectedVersion, String author) {
            return new RuleDecide(projectId, proposalId, "REJECT", Scenario.REASON, expectedVersion, freshKey(),
                    author);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RulesPublish(String projectId, Long expectedDraftRev, String reason,
            @JsonProperty("operationKey") String operationKey,
            @JsonProperty("_hostAttestation") String hostAttestation) {

        public static RulesPublish of(String projectId, long expectedDraftRev, String author) {
            return new RulesPublish(projectId, expectedDraftRev, Scenario.REASON, freshKey(), author);
        }
    }

    // ---------------------------------------------------------------------------------------------------- reads

    public record Nothing() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Ids(List<String> ids) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IdOnly(String id) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProjectOnly(String project) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Codes(String group, Boolean includeInactive, Integer maxRows) {

        public static Codes of(String group) {
            return new Codes(group, null, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record History(String project, Boolean includeBefore, Integer maxRows) {

        public static History of(String project) {
            return new History(project, null, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Search(List<String> keywords) {
    }
}
