// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.HostDefaults;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.seed.SeedBundle;
import org.veridger.servertool.install.InstallOptions;
import org.veridger.servertool.install.InstallPlan;
import org.veridger.servertool.install.InstallPrompts;

/**
 * the installation that the command line tool works for is found where the installer of the host puts it, without an
 * option. The tool reads its settings below {@code ledger.secrets.home}; its default was the Linux directory {@code /etc/<name>} on
 * every host, so on Windows (where {@code deploy/install.cmd} puts the installation below {@code C:/ProgramData/<name>}) a command
 * given as the README gives it, {@code java -jar ledger-cli.jar project-add ...}, read no settings and no secret.
 */
@VeridgerKind("INT")
class HostDefaultsTest {

    private static final String INSTANCE = "r9d0089";

    @Configuration(proxyBeanMethods = false)
    static class Empty {
    }

    /** The layout of the installer of the host this test runs on, selected from ProgramData / host layout roots. */
    private static DeployLayout installerLayout() {
        return installerLayout(INSTANCE);
    }

    /** The layout of the installer of this host for the instance {@code name}. */
    private static DeployLayout installerLayout(String name) {
        String programData = System.getenv("ProgramData");
        boolean windowsLayout = (programData != null && !programData.isBlank())
                || (Files.isDirectory(Path.of(HostDefaults.WINDOWS_HOME_ROOT)) && !Files.isDirectory(Path.of("/etc")));
        return windowsLayout ? DeployLayout.windows(name, "C:/ProgramData/" + name) : DeployLayout.linux(name);
    }

    private static ConfigurableEnvironment environment(String... arguments) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Empty.class)
                .web(WebApplicationType.NONE).run(arguments)) {
            return context.getEnvironment();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9166")
    @Test
    @DisplayName("without an option the settings directory of the tool is the one of the installer of this host: /etc/<name> on Linux, C:/ProgramData/<name>/etc on Windows; the secret directory, the driver registration and the driver directory follow it")
    void theDefaultHomeIsThatOfTheHost() {
        String etc = installerLayout().etc();

        ConfigurableEnvironment environment = environment("--ledger.secrets.instance=" + INSTANCE);

        assertThat(environment.getProperty("ledger.secrets.home")).isEqualTo(etc);
        assertThat(environment.getProperty("ledger.secrets.directory")).isEqualTo(etc + "/secrets");
        assertThat(environment.getProperty("ledger.cli.driver.file")).isEqualTo(etc + "/driver-state/jdbc-driver.yaml");
        assertThat(environment.getProperty("ledger.cli.driver.directory")).isEqualTo(etc + "/drivers");
        assertThat(environment.getProperty("spring.config.import")).as("the import reads the files of the same directory")
                .contains("optional:file:" + etc + "/application.yaml", "optional:configtree:" + etc + "/secrets/common/");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9721")
    @Test
    @DisplayName("without --ledger.secrets.instance the tool works for the instance of the seed: the post-processor puts the instance name of install-defaults.properties into the environment before the import is resolved, and an option still wins")
    void theDefaultInstanceIsThatOfTheSeed() {
        String name = SeedBundle.packaged().installDefault(InstallDefaults.INSTANCE_NAME);
        String etc = installerLayout(name).etc();

        ConfigurableEnvironment environment = environment();

        assertThat(environment.getProperty(HostDefaults.INSTANCE)).isEqualTo(name);
        assertThat(environment.getProperty("ledger.secrets.home")).isEqualTo(etc);
        assertThat(environment.getProperty("spring.config.import")).as("the import is resolved with the instance of the seed")
                .contains("optional:file:" + etc + "/application.yaml").doesNotContain("${");
        assertThat(environment("--ledger.secrets.instance=" + INSTANCE).getProperty(HostDefaults.INSTANCE)).isEqualTo(INSTANCE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9167")
    @Test
    @DisplayName("both kinds of host, on any host: a Linux layout gives /etc/<name> and a Windows layout gives C:/ProgramData/<name>/etc, the very paths of DeployLayout (where the installers put the installation)")
    void bothKindsOfHostFollowTheLayoutOfTheInstaller() {
        for (boolean windowsLayout : new boolean[] { false, true }) {
            Map<String, Object> placeholders = HostDefaults.settingsPlaceholders(windowsLayout);
            String home = placeholders.get(HostDefaults.SETTINGS_PREFIX) + "name" + placeholders.get(HostDefaults.SETTINGS_SUFFIX);

            assertThat(home).as(windowsLayout ? "windows" : "linux")
                    .isEqualTo(windowsLayout ? DeployLayout.windows("name").etc() : DeployLayout.linux("name").etc());
        }
        assertThat(HostDefaults.settingsPlaceholders(false)).containsEntry(HostDefaults.SETTINGS_PREFIX, "/etc/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "");
        assertThat(HostDefaults.settingsPlaceholders(true)).containsEntry(HostDefaults.SETTINGS_PREFIX, "C:/ProgramData/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "/etc");
        assertThat(HostDefaults.settingsPlaceholders(FileSystems.getDefault(), "C:\\ProgramData"))
                .containsEntry(HostDefaults.SETTINGS_PREFIX, "C:/ProgramData/")
                .containsEntry(HostDefaults.SETTINGS_SUFFIX, "/etc");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9722")
    @Test
    @DisplayName("ledger-cli install places a Windows instance under HostDefaults.WINDOWS_HOME_ROOT/<name> when --home is omitted")
    void theInstallerOfWindowsUsesTheHomeRootOfTheLayout(@TempDir Path tempDir) {
        InstallPlan plan = InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=windows",
                        "--name=" + INSTANCE,
                        "--jars=" + tempDir.resolve("jars"),
                        "--winsw=" + tempDir.resolve("winsw.exe"),
                        "--java=C:/Java/bin/java.exe",
                        "--driver-jar=" + tempDir.resolve("postgresql.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                        "--non-interactive"),
                new InstallOptions.PackagedDefaultsSource(),
                new InstallPrompts(new RecordingOutput(), java.io.InputStream::nullInputStream, () -> false),
                tempDir);

        assertThat(plan.layout().etc()).isEqualTo(DeployLayout.windows(INSTANCE).etc());
        assertThat(plan.options().home()).isEqualTo(HostDefaults.WINDOWS_HOME_ROOT + "/" + INSTANCE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9168")
    @Test
    @DisplayName("a settings directory given on the command line wins over the default of the host")
    void anOptionWins() {
        ConfigurableEnvironment environment = environment("--ledger.secrets.instance=" + INSTANCE,
                "--ledger.secrets.home=/given/place");

        assertThat(environment.getProperty("ledger.secrets.home")).isEqualTo("/given/place");
        assertThat(environment.getProperty("ledger.secrets.directory")).isEqualTo("/given/place/secrets");
    }
}
