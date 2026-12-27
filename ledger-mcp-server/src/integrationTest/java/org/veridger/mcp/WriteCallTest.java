// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.tool.WriteOutputs.ProjectGrant;
import org.veridger.mcp.tool.WriteOutputs.Whoami;

/** MCW cases about calling the write tools: attestation, arguments, forms, results, errors, channels. */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class WriteCallTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0709")
    @Test
    @DisplayName("E-06 / MCW-010: whoami of a granted attestation: session_user, author, author_format_ok, can_verify_login, "
            + "grants")
    void whoamiOfAGrantedAuthor(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("issue-only", "issue_create");

        Whoami who = session.ok("ledger_whoami", Calls.Whoami.as(author), Whoami.class);

        assertThat(who).isEqualTo(new Whoami("ledger_author", author, true, false,
                List.of(new ProjectGrant(scenario.projectId(), List.of("issue_create"), Map.of())), null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0718")
    @Test
    @DisplayName("MCW-010b: whoami of an attestation with live verify grant reports can_verify_login=true and ledger_reviewer")
    void whoamiOfAVerifyGrantedReviewer(McpSession session, Scenario scenario) {
        String reviewer = scenario.actorWith("verify-only", "verify");

        Whoami who = session.ok("ledger_whoami", Calls.Whoami.as(reviewer), Whoami.class);

        // the notice depends on the guidelines of the whole server, which other tests may set meanwhile: ReviewGuidelinesTest has it
        assertThat(who).usingRecursiveComparison().ignoringFields("reviewNotice").isEqualTo(new Whoami("ledger_reviewer", reviewer,
                true, true, List.of(new ProjectGrant(scenario.projectId(), List.of("verify"), Map.of())), null));
        assertThat(session.tool("ledger_whoami").description()).contains("single MCP connection", "can_verify_login");
        assertThat(session.tool("ledger_review").description()).contains("single MCP connection", "verify");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0726")
    @Test
    @DisplayName("MCW-011: whoami of an author without grants has none")
    void whoamiOfAnUngrantedAuthor(McpSession session) {
        Whoami who = session.ok("ledger_whoami", Calls.Whoami.as(Scenario.NOGRANT), Whoami.class);

        assertThat(who).isEqualTo(new Whoami("ledger_author", Scenario.NOGRANT, true, false, List.of(), null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0713")
    @Test
    @DisplayName("MCW-011: whoami of a malformed attestation says the format is wrong")
    void whoamiOfAMalformedAttestation(McpSession session) {
        Whoami who = session.ok("ledger_whoami", Calls.Whoami.as("claude"), Whoami.class);

        assertThat(who).isEqualTo(new Whoami("ledger_author", "claude", false, false, List.of(), null));
    }

    /** A call that fails with the token. */
    private record Failure(String name, String tool, String token, Function<Seed, Object> call) {

        @Override
        public String toString() {
            return token + " " + name;
        }
    }

    static Stream<Failure> failures() {
        return Stream.of(
                new Failure("no attestation", "ledger_issue_save", "HOST_ATTESTATION_REQUIRED",
                        seed -> Calls.IssueSave.create(seed.project(), "t", null)),
                new Failure("unknown argument", "ledger_whoami", "VALIDATION_FAILED",
                        _ -> Args.of().with("bogus", 1)),
                new Failure("no grant", "ledger_issue_save", "SESSION_NOT_GRANTED",
                        seed -> Calls.IssueSave.create(seed.project(), "t", Scenario.NOGRANT)),
                new Failure("old version", "ledger_issue_save", "VERSION_CONFLICT",
                        seed -> Calls.IssueSave.editTitle(seed.issue(), 9, "new", seed.actors().author())),
                new Failure("unknown id", "ledger_transition", "NOT_FOUND",
                        seed -> Calls.Transition.of("issue", seed.issue().replace("0001", "0099"), 1, "DISPUTED",
                                seed.actors().author()).withEvidence(Scenario.EVIDENCE)),
                new Failure("unknown category", "ledger_issue_save", "CODE_INVALID",
                        seed -> Calls.IssueSave.create(seed.project(), "t", seed.actors().author()).withCategory("ZZZ")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1145")
    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    @DisplayName("MCW-013: a failed call is isError with the token as code and as the start of the text, in English, "
            + "without SQL, class names or stack traces")
    void aFailureIsTheErrorOfTheResult(Failure failure, McpSession session, SharedSeed shared) {
        CallToolResult result = session.call(failure.tool(), failure.call().apply(shared.data()));
        ToolError error = session.error(result);

        assertThat(result.isError()).isTrue();
        assertThat(error.code()).isEqualTo(failure.token());
        assertThat(error.message()).isNotBlank();
        assertThat(McpSession.text(result)).isEqualTo(failure.token() + ": " + error.message());
        assertThat(McpSession.text(result)).doesNotContainIgnoringCase("select ").doesNotContainIgnoringCase("sql")
                .doesNotContain("Exception").doesNotContain("org.").doesNotContain("java.").doesNotContain("\tat ")
                .doesNotContain("jdbc");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0711")
    @Test
    @DisplayName("MCW-015: ledger_review with only a source reference requires attachment_id")
    void reviewNeedsEvidence(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();

        ToolError error = session.failed("ledger_review",
                Calls.Review.of("issue", seed.resolved(), 2, "VERIFIED", seed.actors().reviewer()));

        assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(error.issues()).containsExactly(new ToolError.Issue("attachment_id", "is required", List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0715")
    @Test
    @DisplayName("MCW-019: a verification in a batch is refused by the schema, as in the single tool, and changes nothing")
    void batchCannotVerify(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();

        session.refused("ledger_batch",
                Calls.Batch.of(seed.actors().reviewer(), Calls.Op.transition("issue", seed.resolved(), 2, "VERIFIED")),
                "ops[0].to", "unknown value VERIFIED");
        assertThat(Ledger.get(session, seed.resolved()).items()).extracting(ReadOutputs.GotItem::state)
                .containsExactly("RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0708")
    @Test
    void issueAndVerifyGrantsCanReturnACompletedTaskForRework(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        session.ok("ledger_transition",
                Ledger.withAttachment(session, Calls.Transition.of("task", seed.task(), 1, "COMPLETED", Scenario.AUTHOR)
                        .withEvidence(Scenario.EVIDENCE), seed.authorAttachment()),
                WriteOutputs.Transitioned.class);
        String reviewer = scenario.actorWith("return-reviewer", "issue", "verify");
        assertThat(session.failed("ledger_transition",
                Calls.Transition.of("task", seed.task(), 2, "ACTIVE", reviewer)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        var request = Ledger.withAttachment(session, Calls.Review.of("task", seed.task(), 2, "ACTIVE", reviewer), Ledger.attachmentOf(scenario, reviewer));
        var returned = session.ok("ledger_review", request, WriteOutputs.Transitioned.class);
        assertThat(returned.from()).isEqualTo("COMPLETED");
        assertThat(returned.to()).isEqualTo("ACTIVE");
        assertThat(returned.login()).isEqualTo("ledger_reviewer");
        assertThat(session.ok("ledger_review", request, WriteOutputs.Transitioned.class)).isEqualTo(returned);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0723")
    @Test
    @DisplayName("MCW-019: ledger_correct refuses a verification row, ledger_review_correct corrects it")
    void correctionOfAVerificationRow(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);

        ToolError refused = session.failed("ledger_correct", Calls.Correct.of(seed.verificationRow(), Scenario.AUTHOR));
        WriteOutputs.Corrected corrected = session.ok("ledger_review_correct",
                Calls.Correct.of(seed.verificationRow(), Scenario.REVIEWER), WriteOutputs.Corrected.class);

        assertThat(refused.code()).isEqualTo("VERIFY_NEEDS_REVIEWER_LOGIN");
        assertThat(corrected.corrects()).isEqualTo(seed.verificationRow());
        assertThat(corrected.login()).isEqualTo("ledger_reviewer");
    }
}
