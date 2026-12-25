// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.util.PropertyPlaceholderHelper;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.HostDefaults;

/** The sources that the client side imports as settings, read from its settings file. */
@VeridgerKind("UNIT")
class ClientSettingsTest {

    /** The value of spring.config.import on a host with this layout, with the options of a command line. */
    private static String imported(boolean windowsLayout, Map<String, String> options) throws IOException {
        Properties settings = PropertiesLoaderUtils.loadProperties(new ClassPathResource("client-tool.properties"));
        Map<String, Object> values = new HashMap<>(HostDefaults.settingsPlaceholders(windowsLayout));
        values.put(HostDefaults.INSTANCE, "veridger");
        values.putAll(options);
        return new PropertyPlaceholderHelper("${", "}", ":", null, false).replacePlaceholders(
                settings.getProperty("spring.config.import"), name -> values.containsKey(name) ? values.get(name).toString() : null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7878")
    @Test
    @DisplayName("the client side imports the folder mcp of the secret store and nothing else: not the folder of the database password or of the admin web, not the secret directory and no settings file of the installation")
    void onlyTheFolderOfTheServerToken() throws IOException {
        assertThat(imported(false, Map.of())).isEqualTo("optional:configtree:/etc/veridger/secrets/mcp/");
        assertThat(imported(true, Map.of())).isEqualTo("optional:configtree:C:/ProgramData/veridger/etc/secrets/mcp/");
        assertThat(imported(false, Map.of(HostDefaults.INSTANCE, "acme-test"))).isEqualTo("optional:configtree:/etc/acme-test/secrets/mcp/");
        assertThat(imported(true, Map.of("ledger.secrets.home", "D:/given/etc"))).isEqualTo("optional:configtree:D:/given/etc/secrets/mcp/");
        assertThat(imported(false, Map.of("ledger.secrets.directory", "/given/secrets", "ledger.secrets.home", "/other")))
                .isEqualTo("optional:configtree:/given/secrets/mcp/");
    }
}
