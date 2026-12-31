// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.mcp.support.CodeChanges;
import org.veridger.mcp.support.CatalogServer;
import org.veridger.mcp.support.McpCatalogServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.testing.TestOwners;

/**
 * {@code ToolCatalog.refreshIfChanged} used to switch only the input schema of a tool it already registered, so a
 * description that changed (the version marker included) stayed as it was registered. Here the marker of
 * one tool changes while the server runs, then the common codes change; the registration that follows has to show the new
 * description of that tool and leave the descriptions of the others as they are.
 */
@VeridgerKind("INT")
@McpCatalogServerTest
class ToolDescriptionRefreshTest {

    private static final String CHANGED = CatalogServer.MOVABLE;
    private static final String MOVED_MARKER = CatalogServer.MOVED_MARKER;

    private static Map<String, String> descriptions(List<Tool> tools) {
        return tools.stream().collect(Collectors.toMap(Tool::name, Tool::description));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0558")
    @Test
    @DisplayName("a registration again replaces the description of a tool whose marker moved, and keeps the others")
    void aRefreshShowsTheNewDescription(McpSession session, ApplicationContext context) {
        Map<String, String> before = descriptions(session.tools());
        CatalogServer.Declared declared = context.getBean(CatalogServer.Declared.class);
        CommonCodeService codes = context.getBean(CommonCodeService.class);
        declared.move();
        try {
            codes.set(CodeChanges.active(CodeChanges.CATEGORY, "DESCRIPTION_MOVED"), TestOwners.OWNER);
            List<Tool> announced = session.awaitListChange();

            Map<String, String> after = descriptions(announced);
            assertThat(before.get(CHANGED)).startsWith("[Veridger ").doesNotStartWith(MOVED_MARKER);
            assertThat(after.get(CHANGED)).isEqualTo(MOVED_MARKER
                    + before.get(CHANGED).substring(before.get(CHANGED).indexOf("] ") + 2));
            assertThat(descriptions(session.tools()).get(CHANGED)).isEqualTo(after.get(CHANGED));
            before.forEach((name, description) -> {
                if (!CHANGED.equals(name)) {
                    assertThat(after.get(name)).as(name).isEqualTo(description);
                }
            });
        } finally {
            // the server is shared: the other tests see the descriptions that it was started with
            declared.moveBack();
            codes.set(CodeChanges.inactive(CodeChanges.CATEGORY, "DESCRIPTION_MOVED"), TestOwners.OWNER);
            session.awaitListChange();
        }
    }
}
