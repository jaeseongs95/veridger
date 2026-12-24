// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.mcp.support.CodeChanges;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.support.ToolNames;
import org.veridger.testing.TestOwners;

/**
 * what a client reads from the running server. Every tool of {@code tools/list} starts its description with the
 * version of the build, the instructions name the same version and say what a different one means, and a registration that
 * the common codes cause again keeps the marker. The tools are those that the server lists (no count is written here).
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = "ledger.test.context=tool-description-version")
@ResourceLock(SharedResources.SERVER_START)
class ToolDescriptionVersionServerTest {

    private static final String BUILD = System.getProperty("ledger.test.project-version");
    private static final String MARKER = "[Veridger " + BUILD + "] ";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0742")
    @Test
    @DisplayName("every tool of tools/list starts its description with the version of the build")
    void everyListedToolShowsTheVersionOfTheBuild(McpSession session) {
        List<Tool> tools = session.tools();

        assertThat(tools).extracting(Tool::name).containsExactlyInAnyOrderElementsOf(ToolNames.all());
        assertThat(tools).allSatisfy(tool -> assertThat(tool.description())
                .as("%s: the description starts with %s", tool.name(), MARKER).startsWith(MARKER)
                .doesNotStartWith(MARKER + MARKER).hasSizeGreaterThan(MARKER.length() + 20));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0741")
    @Test
    @DisplayName("the instructions of the server name its version, the marker of the descriptions and what another version means")
    void theInstructionsNameTheVersionAndTheStaleRule(McpSession session) {
        String instructions = session.client().getCurrentInitializationResult().instructions();

        assertThat(instructions).startsWith("Veridger " + BUILD + ".").contains(MARKER.strip())
                .contains("another version is a stale definition", "connect again or open a new session")
                .doesNotContain("${");
        assertThat(session.client().getCurrentInitializationResult().serverInfo().version()).isEqualTo(BUILD);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0740")
    @Test
    @DisplayName("a registration again after a change of the common codes keeps the marker of every tool")
    void aRefreshAfterACodeChangeKeepsTheMarker(McpSession session, ApplicationContext context) {
        context.getBean(CommonCodeService.class).set(CodeChanges.active(CodeChanges.CATEGORY, "MARKED_AGAIN"),
                TestOwners.OWNER);

        List<Tool> announced = session.awaitListChange();

        assertThat(announced).extracting(Tool::name).containsExactlyInAnyOrderElementsOf(ToolNames.all());
        assertThat(announced).allSatisfy(tool -> assertThat(tool.description()).startsWith(MARKER));
        assertThat(session.tools()).allSatisfy(tool -> assertThat(tool.description()).startsWith(MARKER));
    }
}
