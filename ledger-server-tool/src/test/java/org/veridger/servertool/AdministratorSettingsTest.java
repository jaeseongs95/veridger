// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.HostDefaultsEnvironmentPostProcessor;

/** Which commands read the driver registration that the account of the admin web writes. */
@VeridgerKind("UNIT")
class AdministratorSettingsTest {

    @TempDir
    Path home;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS212")
    @Test
    @DisplayName("a command that an administrator's step runs takes nothing from the driver registration folder, and a command "
            + "that an operator types reads it")
    void onlyTypedCommandsReadTheDriverRegistration() throws IOException {
        Path file = Files.createDirectories(home.resolve("driver-state")).resolve("jdbc-driver.yaml");
        Files.writeString(file, "marker: written\n");

        for (ServerCommand command : new ServerCommand[] {ServerCommand.INSTALL, ServerCommand.PREPARE_HOST,
                ServerCommand.RENDER_DEPLOY, ServerCommand.HOST_UPDATE}) {
            assertThat(marker(command)).as(command.name()).isNull();
        }
        assertThat(marker(ServerCommand.SETUP)).isEqualTo("written");
        assertThat(marker(ServerCommand.MIGRATE)).isEqualTo("written");
    }

    private @Nullable String marker(ServerCommand command) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(
                new MapPropertySource("line", Map.of("ledger.secrets.home", home.toString().replace('\\', '/'))));
        environment.getPropertySources().addLast(
                new MapPropertySource("defaults", ServerToolApplication.defaultProperties(command)));
        HostDefaultsEnvironmentPostProcessor.addTo(environment);
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment.getProperty("marker");
    }
}
