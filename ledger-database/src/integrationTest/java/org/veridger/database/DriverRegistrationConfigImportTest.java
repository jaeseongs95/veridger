// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.driver.DriverRegistrationFile.Location;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * DRV-021: the registration file that the admin web and the command line tool write is the file that the server, the admin
 * web and the command line tool read, through {@code spring.config.import} and the binding of Spring Boot (no parser of the
 * product reads it for the start); a malformed one stops the start with the line and column of the error and an incomplete one stops it and names
 * the key (Spring Boot 4.1 does not name the file of a yaml parse error: its loader lets the parser exception pass); it holds no secret.
 * {@code DriverBoundaryTest} starts the data source configuration from such files; the three programs import that one
 * configuration ({@code ProductionDatabaseConfiguration} of the server, {@code ConsoleDatabaseConfiguration} of the admin web,
 * {@code CliDriverDataSourceConfiguration} of the command line tool).
 */
@VeridgerKind("INT")
class DriverRegistrationConfigImportTest {

    private static final DriverRegistration REGISTERED = new DriverRegistration(Path.of("/drivers/postgresql.jar"),
            "org.postgresql.Driver", "a".repeat(64), Instant.parse("2026-11-05T10:00:00Z"));
    private static final Path DRIVER_PACKAGE = Path.of("src", "main", "java", "org", "veridger", "database", "driver");

    @TempDir
    Path temp;

    /** An application of nothing: only its environment, as Spring Boot fills it from {@code spring.config.import}. */
    @Configuration(proxyBeanMethods = false)
    static class Nothing {
    }

    private ConfigurableApplicationContext start(Path yaml) {
        return new SpringApplicationBuilder(Nothing.class).web(WebApplicationType.NONE)
                .properties("spring.config.import=file:" + yaml.toUri().getPath(), "spring.main.banner-mode=off",
                        "logging.level.root=WARN").run();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0120")
    @Test
    @DisplayName("DRV-021: the file written by the owner's tools is read back through spring.config.import into ledger.jdbc.driver.* with the binding of Spring Boot, with every key as it was written")
    void drv021_theWrittenFileIsReadThroughConfigImport() {
        Path yaml = temp.resolve("conf").resolve("jdbc-driver.yaml");
        new DriverRegistrationFile(new Location(yaml)).write(REGISTERED);

        try (ConfigurableApplicationContext context = start(yaml)) {
            DriverRegistration bound = Binder.get(context.getEnvironment())
                    .bind("ledger.jdbc.driver", DriverRegistration.class).get();
            assertThat(bound).isEqualTo(REGISTERED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0122")
    @Test
    @DisplayName("DRV-021: the registration file holds the driver keys only and no secret: no password, secret, token or account")
    void drv021_theFileHoldsNoSecret() throws IOException {
        Path yaml = temp.resolve("jdbc-driver.yaml");
        new DriverRegistrationFile(new Location(yaml)).write(REGISTERED);

        String text = Files.readString(yaml);

        assertThat(text).contains("ledger:", "jdbc:", "driver:", "jar:", "class-name:", "sha256:", "registered-at:");
        assertThat(text.toLowerCase(java.util.Locale.ROOT)).doesNotContain("password", "secret", "token", "username",
                "credential");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0124")
    @Test
    @DisplayName("DRV-021: a malformed yaml file stops the start and the failure carries the line and column of the error in the file (Spring Boot does not name the file)")
    void drv021_aMalformedFileStopsTheStart() throws IOException {
        Path yaml = Files.writeString(temp.resolve("jdbc-driver-malformed.yaml"),
                "ledger:\n  jdbc:\n    driver: [unclosed\n      jar: : :\n");

        Throwable failure = catchThrowable(() -> start(yaml).close());

        assertThat(failure).isNotNull();
        assertThat(failure).hasMessageContaining("while parsing a flow sequence").hasMessageContaining("line 3, column 13")
                .hasMessageContaining("line 4, column 10");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0123")
    @Test
    @DisplayName("DRV-021: an incomplete registration fails fast and names the missing key (jar, class-name or sha256); nothing registered is DRIVER_NOT_CONFIGURED")
    void drv021_anIncompleteRegistrationNamesTheMissingKey() {
        DriverLoader loader = new DriverLoader();
        Path jar = Path.of("/drivers/postgresql.jar");
        String sha = "a".repeat(64);

        InfrastructureException withoutJar = catchThrowableOfInfrastructure(
                () -> loader.load(new DriverRegistration(null, "org.postgresql.Driver", sha, null)).close());
        InfrastructureException withoutClass = catchThrowableOfInfrastructure(
                () -> loader.load(new DriverRegistration(jar, null, sha, null)).close());
        InfrastructureException withoutDigest = catchThrowableOfInfrastructure(
                () -> loader.load(new DriverRegistration(jar, "org.postgresql.Driver", null, null)).close());
        InfrastructureException nothing = catchThrowableOfInfrastructure(
                () -> loader.load(new DriverRegistration(null, null, null, null)).close());

        assertThat(withoutJar.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(withoutJar.args().getFirst()).contains("ledger.jdbc.driver.jar");
        assertThat(withoutClass.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(withoutClass.args().getFirst()).contains("ledger.jdbc.driver.class-name");
        assertThat(withoutDigest.code()).isEqualTo(InfrastructureCode.DRIVER_INVALID);
        assertThat(withoutDigest.args().getFirst()).contains("ledger.jdbc.driver.sha256");
        assertThat(nothing.code()).isEqualTo(InfrastructureCode.DRIVER_NOT_CONFIGURED);
    }

    private static InfrastructureException catchThrowableOfInfrastructure(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Throwable failure = catchThrowable(call);
        assertThat(failure).isInstanceOf(InfrastructureException.class);
        return (InfrastructureException) failure;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0121")
    @Test
    @DisplayName("DRV-021: no part of the product that starts an application reads the registration with a parser of its own: only the registration file class of the owner's tools uses a YAML library")
    void drv021_noParserOfOurOwnOnTheStartPath() throws IOException {
        List<String> users = new java.util.ArrayList<>();
        try (Stream<Path> files = Files.list(DRIVER_PACKAGE)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".java")).toList()) {
                boolean importsYaml = Files.readAllLines(file).stream().filter(line -> line.startsWith("import "))
                        .anyMatch(line -> line.toLowerCase(java.util.Locale.ROOT).contains("yaml"));
                if (importsYaml) {
                    users.add(file.getFileName().toString());
                }
            }
        }
        assertThat(users).containsExactly("DriverRegistrationFile.java");
    }
}
