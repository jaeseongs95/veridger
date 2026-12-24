// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.VerificationItem;
import org.veridger.mcp.tool.VerificationOutputs;
import org.veridger.mcp.tool.VerificationTarget;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * VER-36 to VER-38: the verification tools over MCP: {@code ledger_record_verification}, the batch operation, the reads
 * {@code ledger_verifications} and {@code ledger_verification}, the state in {@code ledger_issue}, {@code verification_required}
 * of {@code ledger_projects}, the refusal {@code VERIFICATION_REQUIRED} with its details, the waiver argument, and the retraction by
 * {@code ledger_correct}.
 */
@VeridgerKind("INT")
@McpServerTest
class VerificationToolsTest {

    private static Args recordArgs(Scenario scenario, String entity, String id, String result, String outcome) {
        return Args.of().with("project_id", scenario.projectId())
                .with("targets", List.of(Map.of("entity", entity, "id", id)))
                .with("method_summary", "Read the change and ran its checks.")
                .with("items", List.of(Map.of("what", "the change", "how", "ran the suite", "expected", "green",
                        "actual", "PASS".equals(outcome) ? "green" : "red", "outcome", outcome)))
                .with("result", result).with("environment", "local bench").with("reason", Scenario.REASON)
                .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR);
    }

    private static String issue(McpSession session, Scenario scenario, String title) {
        return session.ok("ledger_issue_save", Calls.IssueSave.create(scenario.projectId(), title, Scenario.AUTHOR),
                WriteOutputs.Saved.class).id();
    }

    private static Args deliverable(McpSession session, Scenario scenario, String issue) {
        return Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(issue, "rev-ver-0001", Scenario.AUTHOR))
                .with("attachment_id", Ledger.attachmentOf(scenario, Scenario.AUTHOR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0696")
    @Test
    @DisplayName("VER-36: the targets and items on the wire reach the operation as given: a missing list stays missing and a missing entry keeps its place, so the operation refuses it under its path")
    void wireListsKeepWhatIsMissing() {
        assertThat(VerificationTarget.inputs(null)).isNull();
        assertThat(VerificationTarget.inputs(Arrays.asList(null, new VerificationTarget("task", "WEB-T-0001"))))
                .containsExactly(null, new RecordVerificationCommand.TargetInput("task", "WEB-T-0001"));
        assertThat(VerificationItem.inputs(null)).isNull();
        assertThat(VerificationItem.inputs(Arrays.asList(null, new VerificationItem("the layout", "printed", "fits",
                "fits", "PASS", null)))).containsExactly(null,
                        new RecordVerificationCommand.ItemInput("the layout", "printed", "fits", "fits", "PASS"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0697")
    @Test
    @DisplayName("VER-36: without a record a deliverable that completes the issue is refused with VERIFICATION_REQUIRED and its details; after ledger_record_verification it resolves the issue; the reads, the issue state and ledger_projects show the record")
    void recordThenComplete(McpSession session, Scenario scenario) {
        scenario.requireVerification();
        String issue = issue(session, scenario, "needs a check");

        ToolError refused = session.failed("ledger_record_deliverable", deliverable(session, scenario, issue));
        assertThat(refused.code()).isEqualTo("VERIFICATION_REQUIRED");
        assertThat(refused.message()).contains("ledger_record_verification").contains("mark_done=false");
        assertThat(refused.details().values()).anySatisfy(values -> assertThat(values).contains("NONE"));

        WriteOutputs.VerificationRecorded recorded = session.ok("ledger_record_verification",
                recordArgs(scenario, "issue", issue, "PASS", "PASS"), WriteOutputs.VerificationRecorded.class);
        assertThat(recorded.id()).isEqualTo(scenario.code() + "-VER-0001");
        assertThat(recorded.targets()).containsExactly(issue);
        WriteOutputs.DeliverableRecorded resolved = session.ok("ledger_record_deliverable",
                deliverable(session, scenario, issue), WriteOutputs.DeliverableRecorded.class);
        assertThat(resolved.targetState()).isEqualTo("RESOLVED");

        VerificationOutputs.Page list = session.ok("ledger_verifications",
                Args.of().with("project", scenario.projectId()), VerificationOutputs.Page.class);
        assertThat(list.items()).extracting(VerificationOutputs.Row::id).containsExactly(recorded.id());
        assertThat(list.passed()).isEqualTo(1);
        VerificationOutputs.Verification one = session.ok("ledger_verification", Args.of().with("id", recorded.id()),
                VerificationOutputs.Verification.class);
        assertThat(one.items()).extracting(VerificationOutputs.Item::what).containsExactly("the change");
        assertThat(one.environment()).isEqualTo("local bench");
        assertThat(one.retracted()).isFalse();
        ReadOutputs.Issue detail = session.ok("ledger_issue", Args.of().with("id", issue), ReadOutputs.Issue.class);
        VerificationOutputs.State verification = Objects.requireNonNull(detail.verification());
        assertThat(verification.status()).isEqualTo("PASSED");
        assertThat(Objects.requireNonNull(verification.latest()).id()).isEqualTo(recorded.id());
        JsonNode projects = session.ok("ledger_projects", Args.of().with("project", scenario.projectId()), JsonNode.class);
        assertThat(projects.get("items").get(0).get("verification_required").asBoolean()).isTrue();
    }

    private static void assertUnknownArgument(ToolError refused, String path) {
        assertThat(refused.issues()).extracting(ToolError.Issue::path, ToolError.Issue::reason)
                .containsExactly(tuple(path, "is not a known argument"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0694")
    @Test
    @DisplayName("VER-37: a batch records a failed check before a transition of the same task and is refused; no tool takes a reason in place of the check, and the completion that the owner makes for a reason is in the list")
    void batchAndWaiver(McpSession session, Scenario scenario) {
        scenario.requireVerification();
        String task = session.ok("ledger_task_save", Calls.TaskSave.create(scenario.projectId(), "task", Scenario.AUTHOR),
                WriteOutputs.Saved.class).id();
        String attachment = Ledger.attachmentOf(scenario, Scenario.AUTHOR);
        Args record = recordArgs(scenario, "task", task, "FAIL", "FAIL").without("operationKey").without("_hostAttestation").with("op",
                "record_verification");
        Args move = Args.from(session.mapper(), Calls.Transition.of("task", task, 1, "COMPLETED", Scenario.AUTHOR))
                .without("operationKey").without("_hostAttestation").with("op", "transition").with("attachment_id", attachment);

        ToolError refused = session.failed("ledger_batch", Args.of().with("ops", List.of(record, move))
                .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR));
        assertThat(refused.code()).isEqualTo("VERIFICATION_REQUIRED");

        Args single = Args.from(session.mapper(), Calls.Transition.of("task", task, 1, "COMPLETED", Scenario.AUTHOR))
                .with("attachment_id", attachment);
        Args deliverable = Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(task, "rev-reason", Scenario.AUTHOR))
                .with("target_entity", "task")
                .with("attachment_id", attachment);
        for (String reason : List.of("verification_waived_reason", "rules_waived_reason")) {
            assertUnknownArgument(session.failed("ledger_transition", single.with(reason, "No bench this week.")), reason);
            assertUnknownArgument(session.failed("ledger_record_deliverable", deliverable.with(reason, "No bench this week.")),
                    reason);
            assertUnknownArgument(session.failed("ledger_batch", Args.of()
                    .with("ops", List.of(move.with(reason, "No bench this week.")))
                    .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR)),
                    "ops[0]." + reason);
        }

        long completed = scenario.bean(ConsoleTransitionService.class).change(TestOwners.OWNER, UUID.randomUUID().toString(),
                "task", task, 1L, "COMPLETED", "The owner takes the work as it is", "No bench this week.").historyId();
        VerificationOutputs.Page waived = session.ok("ledger_verifications", Args.of().with("project", scenario.projectId())
                .with("show", "WAIVED"), VerificationOutputs.Page.class);
        assertThat(waived.items()).singleElement().satisfies(row -> {
            assertThat(row.kind()).isEqualTo("waiver");
            assertThat(row.reason()).isEqualTo("No bench this week.");
            assertThat(row.historyId()).isEqualTo(completed);
        });
        ReadOutputs.Task detail = session.ok("ledger_task", Args.of().with("id", task), ReadOutputs.Task.class);
        assertThat(Objects.requireNonNull(detail.verification()).waivers()).singleElement().satisfies(waiver -> {
            assertThat(waiver.reason()).isEqualTo("No bench this week.");
            assertThat(waiver.historyId()).isEqualTo(completed);
            assertThat(waiver.toState()).isEqualTo("COMPLETED");
        });

        // a passing record and the completion in one batch complete together; the batch answers the record first
        String other = session.ok("ledger_task_save", Calls.TaskSave.create(scenario.projectId(), "other task",
                Scenario.AUTHOR), WriteOutputs.Saved.class).id();
        Args passing = recordArgs(scenario, "task", other, "PASS", "PASS").without("operationKey").without("_hostAttestation")
                .with("op", "record_verification");
        Args complete = Args.from(session.mapper(), Calls.Transition.of("task", other, 1, "COMPLETED", Scenario.AUTHOR))
                .without("operationKey").without("_hostAttestation").with("op", "transition").with("attachment_id",
                        Ledger.attachmentOf(scenario, Scenario.AUTHOR));
        JsonNode batch = session.ok("ledger_batch", Args.of().with("ops", List.of(passing, complete))
                .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR), JsonNode.class);
        assertThat(batch.get("count").asInt()).isEqualTo(2);
        assertThat(batch.get("author").asString()).isEqualTo(Scenario.AUTHOR);
        JsonNode recorded = batch.get("results").get(0);
        assertThat(recorded.get("id").asString()).startsWith(scenario.code() + "-VER-");
        assertThat(recorded.get("result").asString()).isEqualTo("PASS");
        assertThat(recorded.get("targets").get(0).asString()).isEqualTo(other);
        assertThat(batch.get("results").get(1).get("to").asString()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0693")
    @Test
    @DisplayName("VER-38: ledger_correct on the CREATE row retracts the record; the reads show it retracted and the issue state no longer counts it")
    void retraction(McpSession session, Scenario scenario) {
        scenario.requireVerification();
        String issue = issue(session, scenario, "retracted check");
        WriteOutputs.VerificationRecorded recorded = session.ok("ledger_record_verification",
                recordArgs(scenario, "issue", issue, "PASS", "PASS"), WriteOutputs.VerificationRecorded.class);

        session.ok("ledger_correct", Args.of().with("history_id", recorded.historyId()).with("reason", Scenario.REASON)
                .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR),
                WriteOutputs.Corrected.class);

        VerificationOutputs.Verification one = session.ok("ledger_verification", Args.of().with("id", recorded.id()),
                VerificationOutputs.Verification.class);
        assertThat(one.retracted()).isTrue();
        VerificationOutputs.Page latest = session.ok("ledger_verifications", Args.of().with("project", scenario.projectId())
                .with("latest_only", true), VerificationOutputs.Page.class);
        assertThat(latest.items()).isEmpty();
        assertThat(Objects.requireNonNull(one.retraction()).reason()).isEqualTo(Scenario.REASON);
        ReadOutputs.Issue detail = session.ok("ledger_issue", Args.of().with("id", issue), ReadOutputs.Issue.class);
        VerificationOutputs.State verification = Objects.requireNonNull(detail.verification());
        assertThat(verification.status()).isEqualTo("NONE");
        assertThat(verification.recent()).singleElement()
                .satisfies(summary -> assertThat(summary.retracted()).isTrue());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9936")
    @Test
    @DisplayName("a check that was performed in the future is refused with VALIDATION_FAILED on performed_at, and no record is written: the constraint of the stored record is the only rule that refuses it")
    void aCheckInTheFutureIsRefused(McpSession session, Scenario scenario) {
        String issue = issue(session, scenario, "checked tomorrow");

        ToolError refused = session.failed("ledger_record_verification",
                recordArgs(scenario, "issue", issue, "PASS", "PASS").with("performed_at", "2999-01-01T00:00:00Z"));

        assertThat(refused.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(refused.issues()).extracting(ToolError.Issue::path).containsExactly("performed_at");
        assertThat(session.ok("ledger_verifications", Args.of().with("project", scenario.projectId()),
                VerificationOutputs.Page.class).items()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0695")
    @Test
    @DisplayName("verification tools publish JSON Schema enums on closed sets and reject invalid nested @Choice values")
    void closedSetEnumsAndNestedChoiceValidation(McpSession session, Scenario scenario) {
        SchemaView recordSchema = SchemaView.of(session.mapper(), session.tool("ledger_record_verification").inputSchema());
        assertThat(recordSchema.at("targets[].entity").orElseThrow().allowed()).containsExactly("issue", "spec", "task");
        assertThat(recordSchema.at("items[].outcome").orElseThrow().allowed()).containsExactly("PASS", "FAIL", "NA");
        assertThat(recordSchema.at("result").orElseThrow().allowed()).containsExactly("PASS", "FAIL");

        SchemaView listSchema = SchemaView.of(session.mapper(), session.tool("ledger_verifications").inputSchema());
        assertThat(listSchema.at("target_kind").orElseThrow().allowed()).containsExactly("issue", "spec", "task");

        String issue = issue(session, scenario, "choice check");
        ToolError badEntity = session.failed("ledger_record_verification",
                recordArgs(scenario, "bogus_entity", issue, "PASS", "PASS"));
        assertThat(badEntity.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badEntity.issues()).extracting(ToolError.Issue::path).containsExactly("targets[0].entity");

        ToolError badOutcome = session.failed("ledger_record_verification",
                recordArgs(scenario, "issue", issue, "PASS", "MAYBE"));
        assertThat(badOutcome.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badOutcome.issues()).extracting(ToolError.Issue::path).containsExactly("items[0].outcome");

        Args badBatchOp = recordArgs(scenario, "issue", issue, "UNKNOWN", "PASS")
                .without("operationKey").without("_hostAttestation").with("op", "record_verification");
        ToolError badBatchResult = session.failed("ledger_batch", Args.of().with("ops", List.of(badBatchOp))
                .with("operationKey", UUID.randomUUID().toString()).with("_hostAttestation", Scenario.AUTHOR));
        assertThat(badBatchResult.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badBatchResult.issues()).extracting(ToolError.Issue::path).containsExactly("ops[0].result");

        ToolError badTargetKind = session.failed("ledger_verifications",
                Args.of().with("project", scenario.projectId()).with("target_kind", "bogus"));
        assertThat(badTargetKind.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badTargetKind.issues()).extracting(ToolError.Issue::path).containsExactly("target_kind");
    }
}
