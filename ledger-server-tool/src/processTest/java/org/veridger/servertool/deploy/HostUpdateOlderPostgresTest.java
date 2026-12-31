// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RequiresOwnerOnlyStorage;
import org.veridger.database.driver.DatabaseVersionFailureAnalyzer;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.servertool.OlderPostgresDriver;

/** The plan of a host update whose database server is too old: the updater plans before it stops the services. */
@VeridgerKind("CLI")
@RequiresOwnerOnlyStorage
class HostUpdateOlderPostgresTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1:1/ledger";

    /** The JAR of the driver, which is the same for each test. */
    @TempDir
    static Path driver;

    @TempDir
    Path directory;

    @BeforeAll
    static void compileTheDriver() throws IOException {
        driverJar(driver);
    }

    private Path lib;
    private Path etc;

    @BeforeEach
    void provisionedHost() throws IOException {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        Path root = directory.toRealPath();
        lib = Files.createDirectory(root.resolve("lib"));
        etc = Files.createDirectory(root.resolve("etc"));
        Files.writeString(etc.resolve("application.yaml"), "ledger.jdbc.url: " + URL + "\nledger.jdbc.username: ledger_app\n");
        Path program = Path.of(ProcessHandle.current().info().command().orElseThrow());
        database().provision(lib, etc, driver.toRealPath().resolve("driver.jar"), program, "ledger_owner", URL, "ledger_app",
                _ -> "unused".toCharArray());
        Files.createFile(lib.resolve(".schema-updates"));
        writeApplication(lib.resolve(DeployLayout.CLI_JAR), "db/V1__init.sql");
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1517")
    @Test
    @DisplayName("an update that has to migrate a PostgreSQL server older than 18 is refused in the plan, with the text of migrate")
    void aMigrationIsRefusedInThePlan() throws IOException {
        Path candidate = candidate("db/V1__init.sql", "db/V2__next.sql");

        assertThatThrownBy(() -> database().plan(lib, candidate, etc))
                .isInstanceOf(IOException.class)
                .hasMessageStartingWith("DATABASE_VERSION_TOO_OLD: The PostgreSQL server is version " + OlderPostgresDriver.VERSION
                        + "; the ledger needs PostgreSQL 18 or later.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1518")
    @Test
    @DisplayName("an update of the JARs alone does not ask the database server")
    void anUpdateWithoutMigrationIsPlanned() throws IOException {
        assertThat(database().plan(lib, candidate("db/V1__init.sql"), etc))
                .isEqualTo(HostUpdateDatabaseOperations.Plan.JARS_ONLY);
    }

    private Path candidate(String... migrations) throws IOException {
        Path candidate = Files.createDirectory(lib.resolveSibling("candidate"));
        for (String jar : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            writeApplication(candidate.resolve(jar), migrations);
        }
        return candidate;
    }

    /** An application JAR with a database module that has these schema files. */
    private static void writeApplication(Path target, String... migrations) throws IOException {
        ByteArrayOutputStream module = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(module)) {
            for (String entry : Stream.concat(Stream.of(migrations), Stream.of(GrantTemplate.LOCATION)).toList()) {
                out.putNextEntry(new JarEntry(entry));
                out.write(entry.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(target))) {
            out.putNextEntry(new JarEntry("BOOT-INF/lib/ledger-database.jar"));
            out.write(module.toByteArray());
            out.closeEntry();
        }
    }

    /** {@link OlderPostgresDriver} under the class name of the PostgreSQL driver, which is the one the host update loads. */
    private static void driverJar(Path root) throws IOException {
        Path classes = Files.createDirectory(root.resolve("classes"));
        Path source = Files.writeString(root.resolve("Driver.java"),
                "package org.postgresql; public class Driver extends " + OlderPostgresDriver.class.getName() + " { }");
        String older = OlderPostgresDriver.class.getName().replace('.', '/') + ".class";
        Path olderFile = classes.resolve(older);
        Files.createDirectories(olderFile.getParent());
        try (var compiled = Objects.requireNonNull(OlderPostgresDriver.class.getResourceAsStream("/" + older))) {
            Files.copy(compiled, olderFile);
        }
        int status = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "tests require a JDK with javac")
                .run(null, null, null, "-proc:none", "-cp", classes.toString(), "-d", classes.toString(), source.toString());
        assertThat(status).as("the driver compiles").isZero();
        Path jar = root.resolve("driver.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String entry : List.of(older, "org/postgresql/Driver.class")) {
                out.putNextEntry(new JarEntry(entry));
                Files.copy(classes.resolve(entry), out);
                out.closeEntry();
            }
        }
    }

    private static HostDatabaseUpdate database() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(DriverLoader.class,
                DatabaseVersionFailureAnalyzer.class, HostDatabaseUpdate.class)) {
            return context.getBean(HostDatabaseUpdate.class);
        }
    }
}
