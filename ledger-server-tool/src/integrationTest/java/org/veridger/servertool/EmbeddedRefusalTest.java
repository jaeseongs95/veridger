// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.database.driver.EmbeddedDatabaseRefusal;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.testing.OwnerOnlyFiles;
import org.veridger.testing.database.TestDatabaseSettings;

/**
 * SET-031: {@code driver-register} refuses the embedded database H2 as the ledger database (user: 「dbms 설치가 전제라니까?」),
 * through the check the admin web shares ({@code DriverRegistrar}): a JDBC URL {@code jdbc:h2:} or a driver class of the H2
 * package is {@code DRIVER_INVALID} with the one reason, and the registration file is not written. That the same
 * command accepts the driver and the URL of the test database is a test of {@link DriverRegisterTest}.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class EmbeddedRefusalTest {

    @TempDir
    Path directory;

    private Path root;
    private Path drivers;
    private Path file;
    private Path jar;

    @BeforeEach
    void layout() throws Exception {
        root = directory.toRealPath();
        drivers = OwnerOnlyFiles.restrict(Files.createDirectories(root.resolve("drivers"))).toRealPath();
        file = root.resolve("config").resolve("jdbc-driver.yaml");
        jar = OwnerOnlyFiles.copy(PostgresDriverJar.path(), drivers.resolve("postgresql.jar")).toRealPath();
        // the password is a secret of the store (the folder common), never an option of the command line
        StoredSecrets.store(root.resolve("secrets"), "common", "ledger.jdbc.password", "unused");
    }

    private static String slashed(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    private Outcome register(Cli cli, String url, String className) {
        return cli.withArguments("--ledger.cli.driver.file=" + slashed(file), "--ledger.cli.driver.directory=" + slashed(drivers),
                "--ledger.jdbc.url=" + url).asProcessUser("alice").run(root.resolve("secrets"), null,
                        new RecordingOutput(), "driver-register", "--jar=" + jar, "--class=" + className);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8978")
    @ParameterizedTest
    @ValueSource(strings = { "jdbc:h2:mem:ledger", "JDBC:H2:file:/tmp/ledger", "jdbc:h2:tcp://localhost/ledger;MODE=PostgreSQL" })
    @DisplayName("SET-031 a JDBC URL of H2, in any case and with any mode, is refused (DRIVER_INVALID, exit 1, the one reason) and no registration is written")
    void anH2UrlIsRefused(String url, Cli cli) {
        Outcome result = register(cli, url, PostgresDriverJar.DRIVER_CLASS);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.DRIVER_INVALID);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly(EmbeddedDatabaseRefusal.REASON);
        assertThat(file).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8979")
    @ParameterizedTest
    @ValueSource(strings = { "org.h2.Driver", "org.h2.jdbcx.JdbcDataSource" })
    @DisplayName("SET-031 a driver class of the H2 package is refused before the jar is opened (DRIVER_INVALID, exit 1, the one reason) and no registration is written")
    void anH2ClassIsRefused(String className, Cli cli) {
        Outcome result = register(cli, TestDatabaseSettings.fromSystemProperties().url(), className);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.DRIVER_INVALID);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly(EmbeddedDatabaseRefusal.REASON);
        assertThat(file).doesNotExist();
    }
}
