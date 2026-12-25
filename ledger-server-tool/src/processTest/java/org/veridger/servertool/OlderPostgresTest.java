// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildJvm;
import org.veridger.testing.OwnerOnlyFiles;

/**
 * The commands that change the schema on a PostgreSQL server that is too old ({@link OlderPostgresDriver}), run as a user runs
 * them: the exit code and the text are those of the process.
 */
@VeridgerKind("CLI")
class OlderPostgresTest {

    @TempDir
    Path directory;

    private Path root;
    private Path jar;

    private record Run(int exit, String text) {
    }

    @BeforeEach
    void driverJar() throws IOException {
        root = directory.toRealPath();
        Path built = root.resolve("built.jar");
        String entry = OlderPostgresDriver.class.getName().replace('.', '/') + ".class";
        try (InputStream compiled = OlderPostgresDriver.class.getResourceAsStream("/" + entry);
                JarOutputStream out = new JarOutputStream(Files.newOutputStream(built))) {
            assertThat(compiled).isNotNull();
            out.putNextEntry(new JarEntry(entry));
            compiled.transferTo(out);
            out.closeEntry();
        }
        Path drivers = OwnerOnlyFiles.restrict(Files.createDirectories(root.resolve("drivers")));
        jar = OwnerOnlyFiles.copy(built, drivers.resolve("driver.jar"));
    }

    private Run run(String language, String command) throws Exception {
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        ProcessBuilder builder = ChildJvm.of(root, ServerToolProgram.class,
                List.of("-Duser.language=" + language, "-Duser.country=", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-Dledger.secrets.home=" + root.resolve("no-installation")),
                command, "--app-account=ledger_app", "--ledger.jdbc.url=jdbc:postgresql://127.0.0.1:1/ledger",
                "--ledger.jdbc.username=ledger_owner", "--ledger.jdbc.driver.jar=" + jar,
                "--ledger.jdbc.driver.class-name=" + OlderPostgresDriver.class.getName(), "--ledger.jdbc.driver.sha256=" + sha256,
                "--ledger.jdbc.driver.registered-at=2026-11-11T00:00:00Z");
        // the start reads the password of the account from its setting; this server asks for none
        ChildEnvironment.put(builder.environment(), "LEDGER_JDBC_PASSWORD", "unused");
        Path text = root.resolve("output.txt");
        Process process = builder.redirectErrorStream(true).redirectOutput(text.toFile()).start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
        return new Run(process.exitValue(), Files.readString(text, StandardCharsets.UTF_8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1483")
    @ParameterizedTest
    @ValueSource(strings = {"migrate", "setup"})
    @DisplayName("migrate and setup on a PostgreSQL server older than 18 end with exit code 1, name both versions and what to do, show no stack trace, and ask the database for no statement")
    void anOlderServerIsRefused(String command) throws Exception {
        Run refused = run("en", command);

        assertThat(refused.exit()).as(refused.text()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(refused.text()).contains("DATABASE_VERSION_TOO_OLD: The PostgreSQL server is version "
                + OlderPostgresDriver.VERSION + "; the ledger needs PostgreSQL 18 or later.").contains("upgrade the server")
                .doesNotContain("\tat ").doesNotContain("a statement was asked for");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1484")
    @Test
    @DisplayName("the refusal of an older PostgreSQL server is in Korean when the language of the program is Korean")
    void theRefusalIsInKorean() throws Exception {
        assertThat(run("ko", "migrate").text()).contains("DATABASE_VERSION_TOO_OLD: PostgreSQL 서버의 버전이 "
                + OlderPostgresDriver.VERSION + "입니다. 장부에는 PostgreSQL 18 이상이 필요합니다.");
    }
}
