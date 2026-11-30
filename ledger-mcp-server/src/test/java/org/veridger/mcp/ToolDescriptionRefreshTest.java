// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.test.context.TestPropertySource;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.mcp.catalog.DescriptionVersions;
import org.veridger.mcp.support.CodeChanges;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.testing.TestOwners;

/**
 * S-0010, criterion 4: {@code ToolCatalog.refreshIfChanged} used to switch only the input schema of a tool it already
 * registered, so a description that changed (the version marker included) stayed as it was registered. Here the declared
 * version of one tool changes while the server runs, then the common codes change; the registration that follows has to show
 * the new description of that tool and leave the descriptions of the others as they are.
 */
@McpServerTest
@TestPropertySource(properties = "ledger.test.context=tool-description-refresh")
@Import(ToolDescriptionRefreshTest.Switchable.class)
class ToolDescriptionRefreshTest {

    private static final Duration NOTIFICATION = Duration.ofSeconds(5);
    private static final String CHANGED = "ledger_get";

    /** A declaration that the test can move while the server runs; the other tools declare what the bundle says. */
    static final class Declared extends DescriptionVersions {

        private volatile String version;

        Declared(McpServerProperties server, MessageSourceAccessor messages) {
            super(server, messages);
        }

        void declare(String moved) {
            this.version = moved;
        }

        @Override
        public String declared(String tool) {
            String moved = version;
            return CHANGED.equals(tool) && moved != null ? moved : super.declared(tool);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Switchable {

        @Bean
        @Primary
        Declared movableDeclarations(McpServerProperties server, MessageSourceAccessor messages) {
            return new Declared(server, messages);
        }
    }

    private static Map<String, String> descriptions(List<Tool> tools) {
        return tools.stream().collect(Collectors.toMap(Tool::name, Tool::description));
    }

    @Test
    @DisplayName("S0010-07: a registration again replaces the description of a tool whose declared version moved, and keeps the others")
    void aRefreshShowsTheNewDescription(McpSession session, ApplicationContext context) {
        Map<String, String> before = descriptions(session.tools());
        context.getBean(Declared.class).declare("0.0.1-moved");

        context.getBean(CommonCodeService.class).set(CodeChanges.active(CodeChanges.CATEGORY, "DESCRIPTION_MOVED"),
                TestOwners.OWNER);
        List<Tool> announced = session.awaitListChange(NOTIFICATION);

        Map<String, String> after = descriptions(announced);
        assertThat(before.get(CHANGED)).startsWith("[Veridger ").doesNotStartWith("[Veridger 0.0.1-moved] ");
        assertThat(after.get(CHANGED)).isEqualTo("[Veridger 0.0.1-moved] "
                + before.get(CHANGED).substring(before.get(CHANGED).indexOf("] ") + 2));
        assertThat(descriptions(session.tools()).get(CHANGED)).isEqualTo(after.get(CHANGED));
        before.forEach((name, description) -> {
            if (!CHANGED.equals(name)) {
                assertThat(after.get(name)).as(name).isEqualTo(description);
            }
        });
    }
}
