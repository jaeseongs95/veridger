// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationContext;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Actors;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/**
 * ATA-012 & ATA-020: archived evidence on the six record tools and four batch operations. The calls of a test that are all refused
 * go to the {@link SharedSeed}, which must be unchanged after it. The tests that upload a file do so as an author of their own: the
 * server lets one author have a few open uploads only, and the tests of this class run at the same time.
 */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class AttachmentRecordWireTest {

    private static final String RECORD_TOOLS_WITH_ID = "the six record tools and the four batch operations";
    private static final String NOT_FOUND = "ARTIFACT_NOT_FOUND";

    private interface Build {
        Args args(McpSession session, Seed seed, @Nullable String attachmentId, String operationKey);
    }

    private record Case(String name, String tool, Function<Actors, String> actor, Function<Actors, String> stranger,
            String entity, String op, Build build) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static Args withAttachment(Args args, @Nullable String attachmentId) {
        return attachmentId == null ? args : args.with("attachment_id", attachmentId);
    }

    private static Args single(McpSession session, Object call, @Nullable String attachmentId, String operationKey) {
        Args args = call instanceof Args prepared ? prepared : Args.from(session.mapper(), call);
        return withAttachment(args, attachmentId).with("operationKey", operationKey);
    }

    private static Args batch(McpSession session, Seed seed, Args operation, @Nullable String attachmentId,
            String operationKey) {
        return Args.from(session.mapper(), Calls.Batch.of(seed.actors().author(), Calls.Op.recordCase("I", "x")))
                .with("ops", List.of(withAttachment(operation, attachmentId))).with("operationKey", operationKey);
    }

    static Stream<Case> cases() {
        Function<Actors, String> author = Actors::author;
        Function<Actors, String> reviewer = Actors::reviewer;
        return Stream.of(
                new Case("ledger_transition", "ledger_transition", author, reviewer, "issue", "TRANSITION",
                        (session, seed, att, key) -> single(session, Calls.Transition.of("issue", seed.issue(), 1,
                                "DISPUTED", seed.actors().author()).withEvidence(Scenario.EVIDENCE), att, key)),
                new Case("ledger_review", "ledger_review", reviewer, author, "issue", "TRANSITION",
                        (session, seed, att, key) -> single(session,
                                Calls.Review.of("issue", seed.resolved(), 2, "VERIFIED", seed.actors().reviewer()),
                                att, key)),
                new Case("ledger_review_correct", "ledger_review_correct", reviewer, author, "issue", "CORRECT",
                        (session, seed, att, key) -> single(session, Calls.Correct.of(seed.verificationRow(),
                                seed.actors().reviewer()), att, key)),
                new Case("ledger_correct", "ledger_correct", author, reviewer, "issue", "CORRECT",
                        (session, seed, att, key) -> single(session, Calls.Correct.of(seed.issueHistoryId(),
                                seed.actors().author()), att, key)),
                new Case("ledger_record_deliverable", "ledger_record_deliverable", author, reviewer, "deliverable",
                        "CREATE",
                        (session, seed, att, key) -> single(session,
                                Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(seed.issue(), "rev-att-1",
                                        seed.actors().author())).with("location", "D:/reports/verification"), att, key)),
                new Case("ledger_record_case", "ledger_record_case", author, reviewer, "issue_case", "CREATE",
                        (session, seed, att, key) -> single(session, Calls.RecordCase.of(seed.issue(), "seen",
                                seed.actors().author()), att, key)),
                new Case("ledger_batch: transition", "ledger_batch", author, reviewer, "issue", "TRANSITION",
                        (session, seed, att, key) -> batch(session, seed, Args.from(session.mapper(),
                                Calls.Op.transition("issue", seed.issue(), 1, "DISPUTED"))
                                .with("evidence_uri", Scenario.EVIDENCE), att, key)),
                new Case("ledger_batch: record_deliverable", "ledger_batch", author, reviewer, "deliverable", "CREATE",
                        (session, seed, att, key) -> batch(session, seed, Args.from(session.mapper(),
                                Calls.Op.recordDeliverable(seed.issue(), "rev-att-2"))
                                .with("location", "repo@f3171aa; D:/reports/verification"), att, key)),
                new Case("ledger_batch: record_case", "ledger_batch", author, reviewer, "issue_case", "CREATE",
                        (session, seed, att, key) -> batch(session, seed, Args.from(session.mapper(),
                                Calls.Op.recordCase(seed.issue(), "seen")), att, key)),
                new Case("ledger_batch: correct", "ledger_batch", author, reviewer, "issue", "CORRECT",
                        (session, seed, att, key) -> batch(session, seed, Args.from(session.mapper(),
                                Calls.Op.correct(seed.issueHistoryId())), att, key)));
    }

    private static List<ReadOutputs.History> carrying(McpSession session, Seed seed, String attachmentId) {
        return Ledger.history(session, seed.project()).stream()
                .filter(row -> Objects.equals(row.attachmentId(), attachmentId)).toList();
    }

    private static CallToolResult succeeded(McpSession session, Case c, Args call) {
        CallToolResult result = session.call(c.tool(), call);
        assertThat(result.isError()).as("%s failed: %s", c.name(), result.content()).isFalse();
        return result;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1129")
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("ATA-012: " + RECORD_TOOLS_WITH_ID + " accept attachment_id of the attesting author; the history read returns it on the row of the operation's entity, and null on the others")
    void roundTrip(Case c, McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String attachment = Ledger.attachmentOf(scenario, c.actor().apply(seed.actors()));
        Args call = c.build().args(session, seed, attachment, UUID.randomUUID().toString());
        List<ReadOutputs.History> before = Ledger.history(session, seed.project());

        succeeded(session, c, call);

        List<ReadOutputs.History> rows = carrying(session, seed, attachment);
        assertThat(rows).as("only the main row of the operation carries the id").hasSize(1);
        assertThat(rows.getFirst().entity()).isEqualTo(c.entity());
        assertThat(rows.getFirst().op()).isEqualTo(c.op());
        List<ReadOutputs.History> all = Ledger.history(session, seed.project());
        assertThat(all.size()).isGreaterThan(before.size());
        assertThat(all.stream().filter(row -> row.attachmentId() != null && !before.contains(row))).hasSize(1);
    }

    static Stream<Case> deliverableCalls() {
        return cases().filter(c -> "deliverable".equals(c.entity()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1124")
    @ParameterizedTest(name = "{0}")
    @MethodSource("deliverableCalls")
    void acceptsOnlyUploadedDeliverables(Case c, McpSession session, ApplicationContext context) {
        Scenario scenario = Scenario.withOwnActors(context);
        Seed seed = Seed.onDemand(session, scenario);
        String author = seed.actors().author();
        String key = UUID.randomUUID().toString();
        Args withoutFile = c.build().args(session, seed, null, key);
        var before = Ledger.history(session, seed.project());

        var error = session.failed(c.tool(), withoutFile);
        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.issues()).extracting(ToolError.Issue::path).anyMatch(path -> path.endsWith("attachment_id"));
        assertThat(Ledger.history(session, seed.project())).isEqualTo(before);
        assertThat(Ledger.receipts(scenario, key)).isZero();

        byte[] bytes = "Test output".getBytes(StandardCharsets.UTF_8);
        var upload = session.ok("artifact_begin", AttachmentCalls.Begin.of(UUID.randomUUID().toString(),
                "checks.txt", "text/plain", bytes, author), AttachmentOutputs.Begun.class);
        var request = c.build().args(session, seed, upload.attachmentId(), key);
        assertThat(session.failed(c.tool(), request).code()).isEqualTo(NOT_FOUND);
        assertThat(Ledger.history(session, seed.project())).isEqualTo(before);
        assertThat(Ledger.receipts(scenario, key)).isZero();

        session.ok("artifact_chunk", AttachmentCalls.Chunk.of(upload.files().getFirst().uploadId(), 0, bytes,
                author), AttachmentOutputs.Received.class);
        session.ok("artifact_finish", new AttachmentCalls.Finish(upload.attachmentId(), author),
                AttachmentOutputs.Finished.class);
        succeeded(session, c, request);
        assertThat(carrying(session, seed, upload.attachmentId())).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0801")
    @Test
    void failedBatchDoesNotKeepAnEarlierOperation(McpSession session, SharedSeed shared, ApplicationContext context) {
        Seed seed = shared.data();
        String key = UUID.randomUUID().toString();
        var batch = Calls.Batch.of(seed.actors().author(), Calls.Op.recordCase(seed.issue(), "Earlier observation"),
                Calls.Op.recordDeliverable(seed.issue(), "missing-attachment"));

        var error = session.failed("ledger_batch", Args.from(session.mapper(), batch).with("operationKey", key));
        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(Ledger.receipts(context, key)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0812")
    @Test
    void reviewAcceptsArchivedEvidenceWithoutALocation(McpSession session, ApplicationContext context) {
        Scenario scenario = Scenario.withOwnActors(context);
        Seed seed = Seed.onDemand(session, scenario);
        String reviewer = seed.actors().reviewer();
        var review = Args.from(session.mapper(), Calls.Review.of("issue", seed.resolved(), 2, "VERIFIED",
                reviewer));
        var before = Ledger.history(session, seed.project());
        var denied = session.failed("ledger_review", review.with("evidence_uri", "D:/reports/verification.txt"));
        assertThat(denied.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(Ledger.history(session, seed.project())).isEqualTo(before);

        String uploaded = Ledger.uploadEvidence(session, reviewer);
        session.ok("ledger_review", review.without("evidence_uri").with("attachment_id", uploaded),
                WriteOutputs.Transitioned.class);
        assertThat(carrying(session, seed, uploaded)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0808")
    @Test
    void caseEvidenceIsReadableFromTheIssueByAProjectPeer(McpSession session, ApplicationContext context) {
        Scenario scenario = Scenario.withOwnActors(context);
        Seed seed = Seed.onDemand(session, scenario);
        String author = seed.actors().author();
        String reader = scenario.actorWith("evidence-reader", "read", "verify");
        String verifyOnly = scenario.actorWith("evidence-verify-only", "verify");
        String outsider = scenario.anotherProject().actorWith("other-project-reader", "read", "verify");
        String attachment = Ledger.uploadEvidence(session, author);
        var call = Args.from(session.mapper(), Calls.RecordCase.of(seed.issue(), "observed", author))
                .with("evidence", "D:/reports/trace.txt");
        assertThat(session.failed("ledger_record_case", call).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("artifact_read", AttachmentCalls.Read.of(attachment, reader)).code())
                .isEqualTo(NOT_FOUND);

        session.ok("ledger_record_case", call.with("attachment_id", attachment), WriteOutputs.CaseRecorded.class);
        var issue = session.ok("ledger_issue", Args.of().with("id", seed.issue()), ReadOutputs.Issue.class);
        assertThat(issue.cases()).singleElement().extracting(ReadOutputs.Case::attachmentId).isEqualTo(attachment);
        var contents = session.ok("artifact_read", AttachmentCalls.Read.of(attachment, reader),
                AttachmentOutputs.Download.class);
        assertThat(contents.fileName()).isEqualTo("evidence.txt");
        assertThat(session.failed("artifact_read", AttachmentCalls.Read.of(attachment, verifyOnly)).code())
                .isEqualTo(NOT_FOUND);
        assertThat(session.failed("artifact_read", AttachmentCalls.Read.of(attachment, outsider)).code())
                .isEqualTo(NOT_FOUND);
        assertThat(session.failed("artifact_status", AttachmentCalls.Status.ofAttachment(attachment, outsider)).code())
                .isEqualTo(NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0802")
    @ParameterizedTest(name = "{0}")
    @EnumSource(DeliverableTarget.class)
    @DisplayName("Deliverable files and later check evidence follow the exact target project")
    void deliverableEvidenceUsesTheStoredTarget(DeliverableTarget kind, McpSession session, ApplicationContext context) {
        Scenario scenario = Scenario.withOwnActors(context);
        Seed seed = Seed.onDemand(session, scenario);
        String author = seed.actors().author();
        Scenario other = scenario.anotherProject();
        String reader = scenario.actorWith("deliverable-reader", "read", "verify");
        String verifyOnly = scenario.actorWith("deliverable-verify-only", "verify");
        String outsider = other.actorWith("outside-reader", "read", "verify");
        String targetId = switch (kind) {
            case ISSUE -> seed.issue();
            case SPEC -> seed.spec();
            case TASK -> seed.task();
        };
        session.ok("ledger_task_save", Calls.TaskSave.create(other.projectId(), "unrelated task", Scenario.AUTHOR)
                .withId(kind.token() + ":" + targetId), WriteOutputs.Saved.class);

        String archived = Ledger.uploadEvidence(session, author);
        Args deliverable = Ledger.withAttachment(session,
                Calls.RecordDeliverable.ofIssue(targetId, "archived", author), archived)
                .with("target_entity", kind.token())
                .with("mark_done", false).without("expected_version");
        session.ok("ledger_record_deliverable", deliverable, WriteOutputs.DeliverableRecorded.class);
        String report = Ledger.uploadEvidence(session, author);
        session.ok("ledger_record_deliverable", deliverable.with("operationKey", Calls.freshKey())
                .with("check_ref", "CI report").with("check_result", "passed").with("attachment_id", report)
                .with("expected_version", session.ok("ledger_get", Map.of("ids", List.of(targetId)), ReadOutputs.Got.class)
                        .items().getFirst().version()),
                WriteOutputs.DeliverableRecorded.class);

        for (String id : List.of(archived, report)) {
            assertThat(session.ok("artifact_read", AttachmentCalls.Read.of(id, reader),
                    AttachmentOutputs.Download.class).fileName()).isEqualTo("evidence.txt");
            assertThat(session.ok("artifact_status", AttachmentCalls.Status.ofAttachment(id, reader),
                    AttachmentOutputs.Status.class).attachmentId()).isEqualTo(id);
            assertThat(session.failed("artifact_read", AttachmentCalls.Read.of(id, verifyOnly)).code())
                    .isEqualTo(NOT_FOUND);
            assertThat(session.failed("artifact_read", AttachmentCalls.Read.of(id, outsider)).code())
                    .isEqualTo(NOT_FOUND);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0810")
    @Test
    @DisplayName("ATA-012: the history output omits attachment_id when absent and includes it when attached")
    void readOutputHoldsTheKey(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String attachment = Ledger.attachmentOf(scenario, Scenario.AUTHOR);
        session.ok("ledger_record_case", Args.from(session.mapper(), Calls.RecordCase.of(seed.issue(), "seen",
                Scenario.AUTHOR)).with("attachment_id", attachment), Object.class);

        JsonNode items = session.mapper().valueToTree(session.call("ledger_history",
                Calls.History.of(seed.project())).structuredContent()).path("data").get("items");

        assertThat(items.size()).isPositive();
        assertThat(items.get(0).has("attachment_id")).isFalse();
        assertThat(items.get(items.size() - 1).get("attachment_id").asString()).isEqualTo(attachment);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1126")
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("ATA-012: an id that does not exist is ARTIFACT_NOT_FOUND and nothing is written, no receipt either")
    void missingAttachment(Case c, McpSession session, SharedSeed shared, ApplicationContext context) {
        String operationKey = UUID.randomUUID().toString();

        ToolError error = session.failed(c.tool(),
                c.build().args(session, shared.data(), UUID.randomUUID().toString(), operationKey));

        assertThat(error.code()).isEqualTo(NOT_FOUND);
        assertThat(Ledger.receipts(context, operationKey)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1125")
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("ATA-012: the attachment of another author is ARTIFACT_NOT_FOUND and nothing is written")
    void attachmentOfAnotherAuthor(Case c, McpSession session, SharedSeed shared, ApplicationContext context) {
        Seed seed = shared.data();
        String foreign = Ledger.attachmentOf(context, c.stranger().apply(seed.actors()));
        String operationKey = UUID.randomUUID().toString();

        ToolError error = session.failed(c.tool(), c.build().args(session, seed, foreign, operationKey));

        assertThat(error.code()).isEqualTo(NOT_FOUND);
        assertThat(carrying(session, seed, foreign)).isEmpty();
        assertThat(Ledger.receipts(context, operationKey)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1127")
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("ATA-012: an id that is not a UUID is VALIDATION_FAILED naming attachment_id, and nothing is written")
    void notAUuid(Case c, McpSession session, SharedSeed shared) {
        ToolError error = session.failed(c.tool(),
                c.build().args(session, shared.data(), "not-a-uuid", UUID.randomUUID().toString()));

        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.issues()).extracting(ToolError.Issue::path).anyMatch(path -> path.endsWith("attachment_id"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1128")
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("ATA-012: the same operation key with the same attachment returns the stored response; with another attachment, or without one, it is OPERATION_CONFLICT")
    void replay(Case c, McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String author = c.actor().apply(seed.actors());
        String attachment = Ledger.attachmentOf(scenario, author);
        String other = Ledger.attachmentOf(scenario, author);
        String operationKey = UUID.randomUUID().toString();
        CallToolResult first = succeeded(session, c, c.build().args(session, seed, attachment, operationKey));
        int rows = Ledger.history(session, seed.project()).size();

        CallToolResult again = succeeded(session, c, c.build().args(session, seed, attachment, operationKey));

        assertThat(again.structuredContent()).isEqualTo(first.structuredContent());
        assertThat(Ledger.history(session, seed.project())).as("a replay writes nothing").hasSize(rows);
        assertThat(session.failed(c.tool(), c.build().args(session, seed, other, operationKey)).code())
                .isEqualTo("OPERATION_CONFLICT");
        assertThat(session.failed(c.tool(), c.build().args(session, seed, null, operationKey)).code())
                .isEqualTo("OPERATION_CONFLICT");
        assertThat(carrying(session, seed, other)).isEmpty();
    }

    private static final List<String> TOOLS_WITH_ID = List.of("ledger_transition", "ledger_review",
            "ledger_review_correct", "ledger_correct", "ledger_record_deliverable", "ledger_record_case");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0805")
    @Test
    @DisplayName("The six record tools accept attachment_id; review source metadata is optional and save/link have no attachment")
    void theSchemaDeclaresAttachmentId(McpSession session) {
        Map<String, SchemaView> inputs = session.inputs();
        for (String tool : TOOLS_WITH_ID) {
            SchemaView schema = inputs.get(tool);
            SchemaView property = schema.properties().get("attachment_id");
            assertThat(property).as("attachment_id of %s", tool).isNotNull();
            assertThat(property.type()).isEqualTo("string");
            assertThat(schema.required()).doesNotContain("attachment_id");
            assertThat(property.description()).contains("attachment").doesNotStartWith("param.");
        }
        assertThat(inputs.get("ledger_review").required()).doesNotContain("evidence_uri");
        for (String tool : List.of("ledger_issue_save", "ledger_spec_save", "ledger_task_save", "ledger_criterion_save",
                "ledger_link")) {
            assertThat(inputs.get(tool).properties()).doesNotContainKey("attachment_id");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0806")
    @Test
    @DisplayName("ATA-020: the operations transition, record_deliverable, record_case and correct of ledger_batch list attachment_id; save and link do not")
    void theBatchSchemaListsAttachmentIdOnFourOperations(McpSession session) {
        SchemaView batch = SchemaView.of(session.mapper(), session.tool("ledger_batch").inputSchema());

        List<SchemaView> withId = batch.objects().filter(node -> node.properties().containsKey("attachment_id")).toList();

        assertThat(withId).hasSizeGreaterThanOrEqualTo(4);
        assertThat(withId).allSatisfy(node -> assertThat(node.properties()).doesNotContainKeys("fields", "remove"));
        assertThat(withId).anySatisfy(node -> assertThat(node.properties()).containsKey("history_id"));
        assertThat(withId).anySatisfy(node -> assertThat(node.properties()).containsKey("deliverable_ref"));
        assertThat(withId).anySatisfy(node -> assertThat(node.properties()).containsKey("observation"));
        assertThat(withId).anySatisfy(node -> assertThat(node.properties()).containsKey("to"));
    }
}
