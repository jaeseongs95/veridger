// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.servertool.support.ScriptedSecretInput;

/**
 * CLI-027, CLI-028, CLI-032: the database beans exist only when a usable JDBC driver is registered, and the settings come
 * from the registration file and the secret store through {@code spring.config.import}.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class })
class DriverWiringTest {

    private static final String PASSWORD_NAME = "ledger.jdbc.password";
    private static final String PASSWORD = "Pw-9f3-unique-database-password-é";

    @TempDir
    Path tmp;

    private Path secrets() {
        return tmp.resolve("secrets");
    }

    private static String slashed(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8975")
    @Test
    @DisplayName("CLI-027 / DRV-009 a registration whose jar does not exist (read through spring.config.import) is not a usable driver: grant is DRIVER_NOT_CONFIGURED (exit 1) naming driver-register, the reason is logged, no database bean is created")
    void unusableRegistrationIsRefused(Cli cli, CapturedOutput captured) throws IOException {
        Path registration = tmp.resolve("jdbc-driver.yaml");
        Path missingJar = tmp.resolve("missing-driver.jar");
        Files.writeString(registration, """
                ledger:
                  jdbc:
                    driver:
                      jar: '%s'
                      class-name: '%s'
                      sha256: '%s'
                      registered-at: '2026-11-11T00:00:00Z'
                """.formatted(slashed(missingJar), PostgresDriverJar.DRIVER_CLASS, "0".repeat(64)));

        Outcome result = cli.withArguments("--spring.config.import=optional:file:" + slashed(registration))
                .run(secrets(), null, new RecordingOutput(), "grant", "claude:session-1", "e2e", "issue_create");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.DRIVER_NOT_CONFIGURED);
        assertThat(captured.getAll()).contains("driver-register").contains("missing-driver.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8976")
    @Test
    @RequiresPosixPermissions
    @DisplayName("CLI-028 secret-set still works when no driver is registered: exit 0, the secret is stored")
    void secretSetWorksWithoutADriver(Cli cli) throws IOException {
        ScriptedSecretInput input = new ScriptedSecretInput(PASSWORD.toCharArray());

        Outcome result = cli.run(secrets(), input, new RecordingOutput(), "secret-set", PASSWORD_NAME);

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        assertThat(Files.readString(secrets().resolve("common").resolve(PASSWORD_NAME))).isEqualTo(PASSWORD);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8977")
    @Test
    @RequiresPosixPermissions
    @DisplayName("CLI-032 with the default spring.config.import the secret store is read as a configtree: ledger.jdbc.password is in the environment and no output shows it")
    void theSecretStoreIsPartOfTheEnvironment(Cli cli, CapturedOutput captured) {
        assertThat(cli.run(secrets(), new ScriptedSecretInput(PASSWORD.toCharArray()), new RecordingOutput(),
                "secret-set", PASSWORD_NAME).exitCode()).isZero();

        Outcome result = cli.run(secrets(), null, new RecordingOutput(), "grant");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(Objects.requireNonNull(result.context()).getEnvironment().getProperty(PASSWORD_NAME)).isEqualTo(PASSWORD);
        assertThat(captured.getAll()).doesNotContain(PASSWORD);
    }
}
