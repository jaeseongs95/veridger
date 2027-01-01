// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.veridger.domain.rule.Deprecations;
import org.veridger.mcp.catalog.DescriptionVersions;
import org.veridger.mcp.tool.ToolAdapter;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.support.MessageSourceAccessor;

/** What the server of {@link McpCatalogServerTest} has besides the tools of the product: the probes, and a marker that can move. */
@TestConfiguration(proxyBeanMethods = false)
public class CatalogServer {

    /** The probe whose version marker {@link Declared#move()} moves; the last tool in the order of the names. */
    public static final String MOVABLE = "probe_ping";
    public static final String MOVED_MARKER = "[Veridger 0.0.1-moved] ";

    /** A marker that the test can move for one tool while the server runs; the other tools keep the version of the server. */
    public static final class Declared extends DescriptionVersions {

        private volatile boolean moved;

        Declared(McpServerProperties server, MessageSourceAccessor modelMessages) {
            super(server.getVersion(), Deprecations.PRODUCT, modelMessages);
        }

        public void move() {
            this.moved = true;
        }

        public void moveBack() {
            this.moved = false;
        }

        @Override
        public String marker(String tool) {
            return MOVABLE.equals(tool) && moved ? MOVED_MARKER : super.marker(tool);
        }
    }

    @Bean
    @Primary
    Declared movableDeclarations(McpServerProperties server, MessageSourceAccessor modelMessages) {
        return new Declared(server, modelMessages);
    }

    @Bean
    ToolAdapter workingProbe() {
        return new ProbeTools.Working();
    }

    @Bean
    ToolAdapter defectiveProbe() {
        return new ProbeTools.Defective();
    }

    @Bean
    ToolAdapter violatingProbe() {
        return new ProbeTools.Violating();
    }
}
