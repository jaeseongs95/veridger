// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.PropertyPlaceholderHelper;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.HostDefaults;
import org.veridger.hookclient.CommandRequest;

/** The settings of a call on the client side. */
@VeridgerKind("UNIT")
class ClientSettingsTest {

    /** The folder of the secret store that is read on a host with this layout, with the options of a command line. */
    private static String folder(boolean windowsLayout, Map<String, String> options) {
        Map<String, Object> values = new HashMap<>(HostDefaults.settingsPlaceholders(windowsLayout));
        values.put(HostDefaults.INSTANCE, "veridger");
        values.putAll(options);
        return new PropertyPlaceholderHelper("${", "}", ":", null, false).replacePlaceholders(
                CallSettings.SECRETS, name -> values.containsKey(name) ? values.get(name).toString() : null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7878")
    @Test
    @DisplayName("the client side reads the folder mcp of the secret store and nothing else: not the folder of the database password or of the admin web, not the secret directory and no settings file of the installation")
    void onlyTheFolderOfTheServerToken(@TempDir Path directory) throws IOException {
        assertThat(folder(false, Map.of())).isEqualTo("/etc/veridger/secrets/mcp");
        assertThat(folder(true, Map.of())).isEqualTo("C:/ProgramData/veridger/etc/secrets/mcp");
        assertThat(folder(false, Map.of(HostDefaults.INSTANCE, "acme-test"))).isEqualTo("/etc/acme-test/secrets/mcp");
        assertThat(folder(true, Map.of("ledger.secrets.home", "D:/given/etc"))).isEqualTo("D:/given/etc/secrets/mcp");
        assertThat(folder(false, Map.of("ledger.secrets.directory", "/given/secrets", "ledger.secrets.home", "/other")))
                .isEqualTo("/given/secrets/mcp");

        for (String secret : List.of("common/ledger.jdbc.password", "admin/ledger.admin.token", "mcp/ledger.mcp.token")) {
            Path file = directory.resolve("secrets").resolve(secret);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "stored\n");
        }
        Files.writeString(directory.resolve("application.yaml"), "ledger.jdbc.url: \"jdbc:none\"\n");
        ConfigurableEnvironment settings = CallSettings.of(new CommandRequest(List.of("mcp-check"),
                Files.createDirectories(directory.resolve("work")).toString(), "en",
                Map.of("LEDGER_SECRETS_HOME", directory.toString()), Map.of(), ""));
        assertThat(settings.getProperty("ledger.mcp.token")).isEqualTo("stored");
        assertThat(Stream.of("ledger.jdbc.password", "ledger.admin.token", "ledger.jdbc.url")).noneMatch(settings::containsProperty);
    }

    private static ConfigurableEnvironment settingsIn(Path folder, Map<String, String> variables, String... options) {
        return CallSettings.of(new CommandRequest(Stream.concat(Stream.of("mcp-check"), Stream.of(options)).toList(), folder.toString(),
                "en", variables, Map.of("ledger.secrets.home", folder.resolve("none").toString()), ""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8148")
    @Test
    @DisplayName("the settings files of a call are those of its folder, or the ones that it names, from its folder on; options and variables come before them, and the settings of the program that runs the call are not among them")
    void theFilesOfTheCall(@TempDir Path folder) throws IOException {
        String token = "ledger.mcp.token";
        Files.writeString(folder.resolve("application.properties"), token + "=of the folder\n");
        Files.writeString(folder.resolve("team.yaml"), "ledger:\n  mcp:\n    token: \"of ${TEAM}\"\n");

        assertThat(settingsIn(folder, Map.of()).getProperty(token)).isEqualTo("of the folder");
        assertThat(settingsIn(folder, Map.of("TEAM", "the team"), "--spring.config.location=team.yaml").getProperty(token))
                .isEqualTo("of the team");
        assertThat(settingsIn(folder, Map.of("TEAM", "the team", "SPRING_CONFIG_ADDITIONAL_LOCATION",
                "file:" + folder.resolve("team.yaml").toString().replace('\\', '/'))).getProperty(token)).isEqualTo("of the team");
        assertThat(settingsIn(folder, Map.of("LEDGER_MCP_TOKEN", "of the variable")).getProperty(token)).isEqualTo("of the variable");
        assertThat(settingsIn(folder, Map.of(), "--spring.config.location=classpath:/application.properties").containsProperty(token))
                .isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8406")
    @Test
    @DisplayName("a settings file on the class path that a call names stays in the folder of the call settings: a name that climbs out of it is a file that is not there")
    void aClassPathNameStaysInTheCallSettings(@TempDir Path folder) {
        assertThatThrownBy(() -> settingsIn(folder, Map.of(), "--spring.config.location=classpath:../outside-call-settings.properties"))
                .isInstanceOf(FailureException.class).hasMessage(ClientErrorCode.SETTINGS_FILE_INVALID.name());
        assertThatThrownBy(() -> settingsIn(folder, Map.of(),
                "--spring.config.location=classpath:/call-settings/../../outside-call-settings.properties"))
                .isInstanceOf(FailureException.class).hasMessage(ClientErrorCode.SETTINGS_FILE_INVALID.name());
    }
}
