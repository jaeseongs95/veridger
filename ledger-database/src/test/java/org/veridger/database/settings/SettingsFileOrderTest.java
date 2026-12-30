// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The loaders of this module are registered for the whole program, so what they read must rank as Spring Boot ranks it. */
@VeridgerKind("UNIT")
class SettingsFileOrderTest {

    @TempDir
    private Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWF25")
    @Test
    @DisplayName("in one class path location a .properties file ranks above a .yml file, and a profile file above both")
    void theClassPathKeepsTheOrderOfSpringBoot() {
        assertTheOrderOfSpringBoot("classpath:/settings-order/");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWF26")
    @Test
    @DisplayName("in one folder of the file system a .properties file ranks above a .yml file, and a profile file above both")
    void aFolderKeepsTheOrderOfSpringBoot() throws IOException {
        for (String name : List.of("application.properties", "application.yml", "application-later.properties",
                "application-later.yml")) {
            try (InputStream content = getClass().getResourceAsStream("/settings-order/" + name)) {
                Files.copy(content, folder.resolve(name));
            }
        }

        assertTheOrderOfSpringBoot(folder.toUri().toString());
    }

    private static void assertTheOrderOfSpringBoot(String location) {
        ConfigurableEnvironment plain = settingsOf(location);
        ConfigurableEnvironment profiled = settingsOf(location, "later");

        assertThat(plain.getProperty("both")).isEqualTo("properties");
        assertThat(plain.getProperty("beside")).isEqualTo("properties");
        assertThat(plain.getProperty("yml-only")).isEqualTo("yml");
        assertThat(profiled.getProperty("both")).isEqualTo("profile-properties");
        assertThat(profiled.getProperty("profiled")).isEqualTo("profile-yml");
        assertThat(profiled.getProperty("beside")).isEqualTo("properties");
    }

    private static ConfigurableEnvironment settingsOf(String location, String... profiles) {
        ConfigurableEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of("spring.config.location", location)));
        ConfigDataEnvironmentPostProcessor.applyTo(environment, null, null, profiles);
        return environment;
    }
}
