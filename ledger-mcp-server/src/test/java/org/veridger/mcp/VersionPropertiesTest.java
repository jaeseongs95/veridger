// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class VersionPropertiesTest {

    @Test
    @DisplayName("MCP-CFG-01: the packaged MCP server version is the Gradle project version")
    void packagedServerVersionMatchesProjectVersion() throws Exception {
        Properties packaged = new Properties();
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            assertThat(input).isNotNull();
            packaged.load(input);
        }
        assertThat(packaged.getProperty("spring.ai.mcp.server.version"))
                .isEqualTo(System.getProperty("ledger.test.project-version"));
    }
}
