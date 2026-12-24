// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.mcp.catalog.DescriptionVersions;
import org.veridger.mcp.support.CodeChanges;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.SharedResources;
import org.veridger.testing.TestOwners;

/**
 * {@code ToolCatalog.refreshIfChanged} used to switch only the input schema of a tool it already registered, so a
 * description that changed (the version marker included) stayed as it was registered. Here the marker of
 * one tool changes while the server runs, then the common codes change; the registration that follows has to show the new
 * description of that tool and leave the descriptions of the others as they are.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = "ledger.test.context=tool-description-refresh")
@Import(ToolDescriptionRefreshTest.Switchable.class)
@ResourceLock(SharedResources.SERVER_START)
class ToolDescriptionRefreshTest {

    private static final String CHANGED = "ledger_get";
    private static final String MOVED_MARKER = "[Veridger 0.0.1-moved] ";

    /** A marker that the test can move for one tool while the server runs; the other tools keep the version of the server. */
    static final class Declared extends DescriptionVersions {

        private volatile boolean moved;

        Declared(McpServerProperties server, MessageSourceAccessor modelMessages) {
            super(server, modelMessages);
        }

        void move() {
            this.moved = true;
        }

        @Override
        public String marker(String tool) {
            return CHANGED.equals(tool) && moved ? MOVED_MARKER : super.marker(tool);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Switchable {

        @Bean
        @Primary
        Declared movableDeclarations(McpServerProperties server, MessageSourceAccessor modelMessages) {
            return new Declared(server, modelMessages);
        }
    }

    private static Map<String, String> descriptions(List<Tool> tools) {
        return tools.stream().collect(Collectors.toMap(Tool::name, Tool::description));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0558")
    @Test
    @DisplayName("a registration again replaces the description of a tool whose marker moved, and keeps the others")
    void aRefreshShowsTheNewDescription(McpSession session, ApplicationContext context) {
        Map<String, String> before = descriptions(session.tools());
        context.getBean(Declared.class).move();

        context.getBean(CommonCodeService.class).set(CodeChanges.active(CodeChanges.CATEGORY, "DESCRIPTION_MOVED"),
                TestOwners.OWNER);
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
    }
}
