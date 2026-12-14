// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.ToolNames;

/** MCC-001: the 43 tools of the server and their standard MCP ToolAnnotations. */
@McpServerTest
class CatalogTest {

    private static final Set<String> READ_ONLY = Stream.concat(
            ToolContract.READ.stream(),
            Stream.of("ledger_whoami", "ledger_rule_drafts", "artifact_status", "artifact_read", "artifact_download_chunk"))
            .collect(Collectors.toUnmodifiableSet());

    @Test
    @DisplayName("E-01 / E-32 / MCC-001 / CLI-041: tools/list (no tool grants anything) holds exactly the 49 tools (22 write/signed, 5 snake_case attachment, 1 download, 21 read) with accurate ToolAnnotations")
    void theServerHasFortyToolsWithAnnotations(McpSession session) {
        assertThat(session.tools()).extracting(Tool::name).hasSize(49)
                .containsExactlyInAnyOrderElementsOf(ToolNames.all());
        for (Tool tool : session.tools()) {
            ToolAnnotations annotations = tool.annotations();
            assertThat(annotations).as("annotations of %s", tool.name()).isNotNull();
            assertThat(annotations.readOnlyHint()).as("readOnlyHint of %s", tool.name())
                    .isEqualTo(READ_ONLY.contains(tool.name()));
            assertThat(annotations.destructiveHint()).as("destructiveHint of %s", tool.name()).isFalse();
            assertThat(annotations.idempotentHint()).as("idempotentHint of %s", tool.name()).isTrue();
            assertThat(annotations.openWorldHint()).as("openWorldHint of %s", tool.name()).isFalse();
        }
    }
}
