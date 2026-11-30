// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.veridger.mcp.catalog.DescriptionVersions;
import org.veridger.mcp.support.ToolNames;

/**
 * S-0010: each tool declares the version of its description in the English message bundle, and the declaration has to be the
 * version of the build. A release moves the version of the build; a tool whose description was not read again keeps the old
 * declaration, and these tests fail for it, with the name of the tool. The tests need no database.
 */
class DescriptionVersionsTest {

    private static final String BUILD = System.getProperty("ledger.test.project-version");

    private static ResourceBundle bundle(String path) throws IOException {
        try (InputStream stream = DescriptionVersionsTest.class.getResourceAsStream(path)) {
            return new PropertyResourceBundle(stream);
        }
    }

    private static DescriptionVersions versionsOf(String serverVersion, String... messages) {
        StaticMessageSource source = new StaticMessageSource();
        for (int i = 0; i < messages.length; i += 2) {
            source.addMessage(messages[i], Locale.ENGLISH, messages[i + 1]);
        }
        McpServerProperties server = new McpServerProperties();
        server.setVersion(serverVersion);
        return new DescriptionVersions(server, new MessageSourceAccessor(source, Locale.ENGLISH));
    }

    static List<String> tools() {
        return ToolNames.all();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tools")
    @DisplayName("S0010-01: the tool declares the version of its description, and it is the version of the build")
    void everyToolDeclaresTheVersionOfTheBuild(String tool) throws IOException {
        ResourceBundle english = bundle("/messages/mcp.properties");

        assertThat(BUILD).as("the version of the build that the test task passes in").isNotBlank();
        assertThat(english.containsKey(tool + DescriptionVersions.KEY_SUFFIX))
                .as("%s declares the version of its description (%s%s)", tool, tool, DescriptionVersions.KEY_SUFFIX).isTrue();
        assertThat(english.getString(tool + DescriptionVersions.KEY_SUFFIX))
                .as("the declared version of %s: read its description again and move the version to the one of the build", tool)
                .isEqualTo(BUILD);
    }

    @Test
    @DisplayName("S0010-02: the declarations are those of the tools of the server only, and live in the English bundle alone")
    void theDeclarationsAreOneForEveryToolAndNothingElse() throws IOException {
        List<String> declared = bundle("/messages/mcp.properties").keySet().stream()
                .filter(key -> key.endsWith(DescriptionVersions.KEY_SUFFIX))
                .map(key -> key.substring(0, key.length() - DescriptionVersions.KEY_SUFFIX.length())).toList();

        assertThat(new TreeSet<>(declared)).isEqualTo(new TreeSet<>(ToolNames.all()));
        assertThat(declared).doesNotHaveDuplicates();
        assertThat(bundle("/messages/mcp_ko.properties").keySet())
                .noneMatch(key -> key.endsWith(DescriptionVersions.KEY_SUFFIX));
    }

    @Test
    @DisplayName("S0010-03: the marker is the product and the declared version in brackets in front of the description; a tool without a declaration shows undeclared")
    void theMarkerStandsInFrontOfTheDescription() {
        DescriptionVersions versions = versionsOf("11.1.0", "ledger_get.descriptionVersion", "11.1.0");

        assertThat(versions.serverVersion()).isEqualTo("11.1.0");
        assertThat(versions.declared("ledger_get")).isEqualTo("11.1.0");
        assertThat(versions.marker("ledger_get")).isEqualTo("[Veridger 11.1.0] ");
        assertThat(versions.stamp("ledger_get", "Read it.")).isEqualTo("[Veridger 11.1.0] Read it.");
        assertThat(versions.stamp("ledger_other", "Read it.")).isEqualTo("[Veridger undeclared] Read it.");
    }
}
