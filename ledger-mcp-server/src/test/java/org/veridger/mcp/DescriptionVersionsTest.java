// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.Deprecations;
import org.veridger.mcp.catalog.DescriptionVersions;

/**
 * The description gate: the marker {@code [Veridger <version>]} in front of every tool description is the version of
 * the server, so a release that only moves the version of the build changes no line of the message bundles and fails no test
 * of the descriptions. The review of the descriptions is held by the SHA-256 fingerprints alone
 * ({@code ToolDescriptionFingerprintsTest}); the per-tool version declaration that a release used to move by hand for every tool
 * is gone and must not come back. The tests need no database.
 */
@VeridgerKind("UNIT")
class DescriptionVersionsTest {

    /** The end of the bundle key that every tool used to declare (and a release moved by hand). */
    private static final String RETIRED_VERSION_KEY_SUFFIX = ".descriptionVersion";

    private static ResourceBundle bundle(String path) throws IOException {
        try (InputStream stream = DescriptionVersionsTest.class.getResourceAsStream(path)) {
            return new PropertyResourceBundle(Objects.requireNonNull(stream));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6874")
    @Test
    @DisplayName("the marker refuses server settings without a version instead of stamping without one")
    void refusesSettingsWithoutAVersion() {
        McpServerProperties unversioned = mock(McpServerProperties.class);
        MessageSourceAccessor messages = new MessageSourceAccessor(new StaticMessageSource(), Locale.ENGLISH);

        assertThatThrownBy(() -> new DescriptionVersions(unversioned.getVersion(), Deprecations.PRODUCT, messages))
                .isInstanceOf(NullPointerException.class).hasMessage("serverVersion");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6576")
    @Test
    @DisplayName("the marker is the product and the version of the server in brackets in front of the description")
    void theMarkerStandsInFrontOfTheDescription() {
        McpServerProperties server = new McpServerProperties();
        server.setVersion("11.1.0");
        DescriptionVersions versions = new DescriptionVersions(server.getVersion(), Deprecations.PRODUCT,
                new MessageSourceAccessor(new StaticMessageSource(), Locale.ENGLISH));

        assertThat(versions.serverVersion()).isEqualTo("11.1.0");
        assertThat(versions.marker("ledger_get")).isEqualTo("[Veridger 11.1.0] ");
        assertThat(versions.stamp("ledger_get", "Read it.")).isEqualTo("[Veridger 11.1.0] Read it.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6577")
    @Test
    @DisplayName("no message bundle declares a version of a tool description, so a release moves no line per tool")
    void noBundleDeclaresAPerToolVersion() throws IOException {
        for (String path : List.of("/messages/mcp.properties", "/messages/mcp_ko.properties")) {
            assertThat(bundle(path).keySet()).as(path).noneMatch(key -> key.endsWith(RETIRED_VERSION_KEY_SUFFIX));
        }
    }
}
