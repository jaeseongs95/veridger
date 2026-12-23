// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.modelcontextprotocol.server.McpSyncServer;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.context.support.MessageSourceAccessor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.mcp.catalog.DescriptionVersions;
import org.veridger.mcp.catalog.ToolCatalog;
import org.veridger.mcp.error.ToolResults;
import org.veridger.mcp.reflection.ToolBindings;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleNoticeEnricher;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies the runtime single-tool adapter contract enforced by {@link ToolCatalog}: each {@link ToolAdapter}
 * bean must declare a non-null {@link ToolAdapter#toolName()} and exactly one {@code @McpTool} method whose
 * explicit name matches {@code toolName()}, with no duplicate tool names across adapters.
 */
@VeridgerKind("UNIT")
class ToolCatalogAdapterValidationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static ToolCatalog catalogOf(List<ToolAdapter> adapters) {
        return new ToolCatalog(mock(McpSyncServer.class), adapters, new ToolBindings(MAPPER),
                mock(CommonCodeService.class), mock(ToolResults.class), mock(MessageSourceAccessor.class),
                mock(DescriptionVersions.class), MAPPER, mock(WorkRuleNoticeEnricher.class));
    }

    static final class ZeroToolAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "empty_tool";
        }
    }

    static final class TwoToolAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "first_tool";
        }

        @McpTool(name = "first_tool", description = "first")
        public String first(String text) {
            return text;
        }

        @McpTool(name = "second_tool", description = "second")
        public String second(String text) {
            return text;
        }
    }

    static final class MismatchedNameAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "declared_name";
        }

        @McpTool(name = "different_name", description = "mismatch")
        public String run(String text) {
            return text;
        }
    }

    static final class BlankMcpToolNameAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "run";
        }

        @McpTool(description = "omitted explicit name")
        public String run(String text) {
            return text;
        }
    }

    static final class ValidDuplicateA implements ToolAdapter {
        @Override
        public String toolName() {
            return "dup_tool";
        }

        @McpTool(name = "dup_tool", description = "a")
        public String run(String text) {
            return text;
        }
    }

    static final class ValidDuplicateB implements ToolAdapter {
        @Override
        public String toolName() {
            return "dup_tool";
        }

        @McpTool(name = "dup_tool", description = "b")
        public String run(String text) {
            return text;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6592")
    @Test
    @DisplayName("ToolCatalog refuses a ToolAdapter whose toolName() is null even when multiple adapters are sorted")
    void refusesNullToolName() {
        // a mock answers null for a name that nobody gave it, as an adapter that breaks the contract of toolName() does
        ToolCatalog catalog = catalogOf(List.of(new ValidDuplicateA(), mock(ToolAdapter.class)));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("toolName of")
                .hasMessageContaining(ToolAdapter.class.getSimpleName());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6593")
    @Test
    @DisplayName("ToolCatalog refuses a ToolAdapter declaring zero @McpTool methods")
    void refusesAdapterWithZeroTools() {
        ToolCatalog catalog = catalogOf(List.of(new ZeroToolAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly one @McpTool method")
                .hasMessageContaining("found 0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6594")
    @Test
    @DisplayName("ToolCatalog refuses a ToolAdapter declaring multiple @McpTool methods")
    void refusesAdapterWithMultipleTools() {
        ToolCatalog catalog = catalogOf(List.of(new TwoToolAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly one @McpTool method")
                .hasMessageContaining("found 2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6595")
    @Test
    @DisplayName("ToolCatalog refuses a ToolAdapter whose toolName() differs from @McpTool(name)")
    void refusesMismatchedToolName() {
        ToolCatalog catalog = catalogOf(List.of(new MismatchedNameAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("declared_name")
                .hasMessageContaining("different_name");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6596")
    @Test
    @DisplayName("ToolCatalog refuses a ToolAdapter whose @McpTool omits explicit name (binding mismatch)")
    void refusesBlankMcpToolName() {
        ToolCatalog catalog = catalogOf(List.of(new BlankMcpToolNameAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bound unexpected tool name")
                .hasMessageContaining("run");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6597")
    @Test
    @DisplayName("ToolCatalog refuses duplicate toolName() across two ToolAdapter beans")
    void refusesDuplicateToolName() {
        ToolCatalog catalog = catalogOf(List.of(new ValidDuplicateA(), new ValidDuplicateB()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate MCP tool adapter")
                .hasMessageContaining("dup_tool");
    }
}
