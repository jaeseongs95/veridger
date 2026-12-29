// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ReviewGuidelineService;
import org.veridger.application.read.ReviewGuidelineNotices;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * The review guidelines of the owner over MCP: who is told to read them, and who reads them. They are one for the whole server, so
 * no other test runs meanwhile, and each test takes them out of effect again.
 */
@VeridgerKind("INT")
@McpServerTest
@Isolated
class ReviewGuidelinesTest {

    private static final String TOOL = "ledger_review_guidelines";

    private static void save(Scenario scenario, String text) {
        ReviewGuidelineService service = scenario.bean(ReviewGuidelineService.class);
        service.save(text, service.newest().map(ReviewGuidelines::version).orElse(0L), TestOwners.OWNER);
    }

    private static @Nullable String notice(McpSession session, String tool, Map<String, Object> arguments) {
        JsonNode data = session.mapper().valueToTree(session.call(tool, arguments).structuredContent()).path("data");
        return data.has("review_notice") ? data.path("review_notice").asString() : null;
    }

    private static ReadOutputs.ReviewGuidelines part(McpSession session, String actor, int part) {
        return session.ok(TOOL, Map.of("_hostAttestation", actor, "part", part), ReadOutputs.ReviewGuidelines.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10371")
    @Test
    @DisplayName("while there are guidelines, whoami and the reads before a verdict tell a session with a live verify grant to read "
            + "them, also when fields narrows the answer; a session without one is told nothing, and nobody once they are gone")
    void aReviewerIsToldToReadThem(McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        String reviewer = scenario.actorWith("guided-reviewer", "read", "verify");
        String reader = scenario.actorWith("unguided-reader", "read");
        Map<String, Map<String, Object>> reads = Map.of(
                "ledger_issue", Map.of("id", seed.issue()), "ledger_spec", Map.of("id", seed.spec()),
                "ledger_task", Map.of("id", seed.task()), "ledger_get", Map.of("ids", List.of(seed.issue()), "include_details", true));
        save(scenario, "Open every attachment before a verdict.");
        try {
            assertThat(session.ok("ledger_whoami", Calls.Whoami.as(reviewer), WriteOutputs.Whoami.class).reviewNotice())
                    .isEqualTo(ReviewGuidelineNotices.NOTICE);
            assertThat(session.ok("ledger_whoami", Calls.Whoami.as(reader), WriteOutputs.Whoami.class).reviewNotice()).isNull();
            reads.forEach((tool, arguments) -> {
                assertThat(notice(session, tool, with(arguments, reviewer))).as("%s of the reviewer", tool)
                        .isEqualTo(ReviewGuidelineNotices.NOTICE);
                assertThat(notice(session, tool, with(arguments, reader))).as("%s of the reader", tool).isNull();
            });
            Map<String, Object> narrowed = with(Map.of("id", seed.issue(), "fields", List.of("id")), reviewer);
            assertThat(notice(session, "ledger_issue", narrowed)).as("narrowed by fields").isEqualTo(ReviewGuidelineNotices.NOTICE);
        } finally {
            save(scenario, "");
        }
        assertThat(session.ok("ledger_whoami", Calls.Whoami.as(reviewer), WriteOutputs.Whoami.class).reviewNotice()).isNull();
        assertThat(notice(session, "ledger_issue", with(Map.of("id", seed.issue()), reviewer))).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10372")
    @Test
    @DisplayName("a session with live read and verify grants on a project reads the guidelines in parts that joined give the text of "
            + "the owner unchanged; a part past the last is refused, a session without both grants is refused, and without "
            + "guidelines there is no part")
    void aReviewerReadsThemInFull(McpSession session, Scenario scenario) {
        String reviewer = scenario.actorWith("guideline-reader", "read", "verify");
        String author = scenario.actorWith("guideline-author", "read", "issue_create");
        String judgeOnly = scenario.actorWith("guideline-judge", "verify");
        StringBuilder written = new StringBuilder("# Review\n");
        for (int rule = 1; rule <= 1200; rule++) {
            written.append("Rule ").append(rule).append(": open the evidence of the claim and compare it with the record.\n");
        }
        String text = written.toString();
        save(scenario, text);
        try {
            ReadOutputs.ReviewGuidelines first = part(session, reviewer, 1);
            assertThat(first.parts()).isGreaterThan(1);
            StringBuilder joined = new StringBuilder();
            for (int number = 1; number <= first.parts(); number++) {
                ReadOutputs.ReviewGuidelines read = part(session, reviewer, number);
                assertThat(read.part()).isEqualTo(number);
                assertThat(read.version()).isEqualTo(first.version());
                assertThat(read.text().length()).isLessThanOrEqualTo(ReviewGuidelines.PART_LENGTH);
                joined.append(read.text());
            }
            assertThat(joined).hasToString(text);
            assertThat(session.failed(TOOL, Map.of("_hostAttestation", reviewer, "part", first.parts() + 1)).code())
                    .isEqualTo("VALIDATION_FAILED");
            assertThat(session.failed(TOOL, Map.of("_hostAttestation", author)).code()).isEqualTo("SESSION_NOT_GRANTED");
            assertThat(session.failed(TOOL, Map.of("_hostAttestation", judgeOnly)).code()).as("verify without read")
                    .isEqualTo("SESSION_NOT_GRANTED");
            assertThat(session.failed(TOOL, Map.of("_hostAttestation", Scenario.NOGRANT)).code()).isEqualTo("SESSION_NOT_GRANTED");
        } finally {
            save(scenario, "");
        }
        ReadOutputs.ReviewGuidelines none = part(session, reviewer, 1);
        assertThat(none.parts()).isZero();
        assertThat(none.text()).isEmpty();
        assertThat(none.version()).isNull();
    }

    private static Map<String, Object> with(Map<String, ?> arguments, String actor) {
        Map<String, Object> call = new java.util.LinkedHashMap<>(arguments);
        call.put("_hostAttestation", actor);
        return call;
    }
}
