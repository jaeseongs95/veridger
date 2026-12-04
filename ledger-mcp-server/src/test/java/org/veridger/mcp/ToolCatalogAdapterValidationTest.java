// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.veridger.mcp.catalog.ToolCatalog;
import org.veridger.mcp.reflection.ToolBindings;
import org.veridger.mcp.tool.ToolAdapter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies the runtime single-tool adapter contract enforced by {@link ToolCatalog}: each {@link ToolAdapter}
 * bean must declare a non-null {@link ToolAdapter#toolName()} and exactly one {@code @McpTool} method whose
 * explicit name matches {@code toolName()}, with no duplicate tool names across adapters.
 */
class ToolCatalogAdapterValidationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static ToolCatalog catalogOf(List<ToolAdapter> adapters) {
        return new ToolCatalog(null, adapters, new ToolBindings(MAPPER), null, null, null, null, MAPPER);
    }

    static final class NullNameAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return null;
        }

        @McpTool(name = "null_tool", description = "null")
        public String run() {
            return "x";
        }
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
        public String first() {
            return "1";
        }

        @McpTool(name = "second_tool", description = "second")
        public String second() {
            return "2";
        }
    }

    static final class MismatchedNameAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "declared_name";
        }

        @McpTool(name = "different_name", description = "mismatch")
        public String run() {
            return "ok";
        }
    }

    static final class BlankMcpToolNameAdapter implements ToolAdapter {
        @Override
        public String toolName() {
            return "run";
        }

        @McpTool(description = "omitted explicit name")
        public String run() {
            return "ok";
        }
    }

    static final class ValidDuplicateA implements ToolAdapter {
        @Override
        public String toolName() {
            return "dup_tool";
        }

        @McpTool(name = "dup_tool", description = "a")
        public String run() {
            return "a";
        }
    }

    static final class ValidDuplicateB implements ToolAdapter {
        @Override
        public String toolName() {
            return "dup_tool";
        }

        @McpTool(name = "dup_tool", description = "b")
        public String run() {
            return "b";
        }
    }

    @Test
    @DisplayName("T0074-06: ToolCatalog refuses a ToolAdapter whose toolName() is null even when multiple adapters are sorted")
    void refusesNullToolName() {
        ToolCatalog catalog = catalogOf(List.of(new ValidDuplicateA(), new NullNameAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("toolName of")
                .hasMessageContaining("NullNameAdapter");
    }

    @Test
    @DisplayName("T0074-07: ToolCatalog refuses a ToolAdapter declaring zero @McpTool methods")
    void refusesAdapterWithZeroTools() {
        ToolCatalog catalog = catalogOf(List.of(new ZeroToolAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly one @McpTool method")
                .hasMessageContaining("found 0");
    }

    @Test
    @DisplayName("T0074-08: ToolCatalog refuses a ToolAdapter declaring multiple @McpTool methods")
    void refusesAdapterWithMultipleTools() {
        ToolCatalog catalog = catalogOf(List.of(new TwoToolAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly one @McpTool method")
                .hasMessageContaining("found 2");
    }

    @Test
    @DisplayName("T0074-09: ToolCatalog refuses a ToolAdapter whose toolName() differs from @McpTool(name)")
    void refusesMismatchedToolName() {
        ToolCatalog catalog = catalogOf(List.of(new MismatchedNameAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("declared_name")
                .hasMessageContaining("different_name");
    }

    @Test
    @DisplayName("T0074-10: ToolCatalog refuses a ToolAdapter whose @McpTool omits explicit name (binding mismatch)")
    void refusesBlankMcpToolName() {
        ToolCatalog catalog = catalogOf(List.of(new BlankMcpToolNameAdapter()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bound unexpected tool name")
                .hasMessageContaining("run");
    }

    @Test
    @DisplayName("T0074-11: ToolCatalog refuses duplicate toolName() across two ToolAdapter beans")
    void refusesDuplicateToolName() {
        ToolCatalog catalog = catalogOf(List.of(new ValidDuplicateA(), new ValidDuplicateB()));

        assertThatThrownBy(catalog::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate MCP tool adapter")
                .hasMessageContaining("dup_tool");
    }
}
