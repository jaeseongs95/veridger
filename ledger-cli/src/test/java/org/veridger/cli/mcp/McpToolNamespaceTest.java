// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;

class McpToolNamespaceTest {

    private static final List<String> REQUIRED = List.of("artifact_status", "artifact_chunk");

    @Test
    void resolvesDirectAndOnePortalNamespaceWithoutMixingThem() {
        McpToolNamespace direct = McpToolNamespace.require(REQUIRED, REQUIRED, "direct");
        assertThat(direct.prefix()).isEmpty();
        assertThat(direct.tool("artifact_chunk")).isEqualTo("artifact_chunk");

        List<String> portal = REQUIRED.stream().map(name -> "ledger_" + name).toList();
        McpToolNamespace namespaced = McpToolNamespace.require(portal, REQUIRED, "portal");
        assertThat(namespaced.prefix()).isEqualTo("ledger_");
        assertThat(namespaced.tool("artifact_chunk")).isEqualTo("ledger_artifact_chunk");
    }

    @Test
    void prefersACompleteDirectContractButRefusesTwoCompletePortalNamespaces() {
        List<String> directAndPortal = List.of("artifact_status", "artifact_chunk",
                "ledger_artifact_status", "ledger_artifact_chunk");
        assertThat(McpToolNamespace.require(directAndPortal, REQUIRED, "direct").prefix()).isEmpty();

        List<String> ambiguous = List.of("ledger_artifact_status", "ledger_artifact_chunk",
                "other_artifact_status", "other_artifact_chunk");
        assertThatThrownBy(() -> McpToolNamespace.require(ambiguous, REQUIRED, "portal"))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_TOOL_AMBIGUOUS));
    }

    @Test
    void reportsCanonicalMissingNamesFromTheClosestNamespace() {
        assertThatThrownBy(() -> McpToolNamespace.require(List.of("ledger_artifact_status"), REQUIRED, "portal"))
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ErrorCode.MCP_TOOL_MISSING);
                    assertThat(failure.arguments()).contains("artifact_chunk");
                });
    }
}
