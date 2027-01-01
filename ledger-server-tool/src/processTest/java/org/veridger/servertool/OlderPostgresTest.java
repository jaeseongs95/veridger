// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildJvm;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.OwnerOnlyFiles;

/**
 * The commands that change the schema on a PostgreSQL server that is too old ({@link OlderPostgresDriver}): one is run as a
 * user runs it, where the exit code and the text are those of the process, and the other in this JVM.
 */
@VeridgerKind("CLI")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class })
class OlderPostgresTest {

    @TempDir
    Path directory;

    private Path root;
    private Path jar;

    private record Run(int exit, String out, String err) {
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

    private List<String> settings() throws Exception {
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        return List.of("--ledger.jdbc.url=jdbc:postgresql://127.0.0.1:1/ledger", "--ledger.jdbc.username=ledger_owner",
                "--ledger.jdbc.driver.jar=" + jar, "--ledger.jdbc.driver.class-name=" + OlderPostgresDriver.class.getName(),
                "--ledger.jdbc.driver.sha256=" + sha256, "--ledger.jdbc.driver.registered-at=2026-11-11T00:00:00Z");
    }

    private Run migrate() throws Exception {
        List<String> line = new ArrayList<>(List.of("migrate", "--app-account=ledger_app"));
        line.addAll(settings());
        ProcessBuilder builder = ChildJvm.of(root, ServerToolApplication.class,
                List.of("-Duser.language=en", "-Duser.country=", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-Dledger.secrets.home=" + root.resolve("no-installation")), line.toArray(String[]::new));
        // the start reads the password of the account from its setting; this server asks for none
        ChildEnvironment.put(builder.environment(), "LEDGER_JDBC_PASSWORD", "unused");
        Path out = root.resolve("out.txt");
        Path err = root.resolve("err.txt");
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder.redirectOutput(out.toFile()).redirectError(err.toFile()));
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
            return new Run(process.exitValue(), Files.readString(out, StandardCharsets.UTF_8),
                    Files.readString(err, StandardCharsets.UTF_8));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1483")
    @Test
    @DisplayName("migrate on a PostgreSQL server older than 18 ends with exit code 1, names both versions and what to do, shows no stack trace, and asks the database for no statement")
    void anOlderServerIsRefused() throws Exception {
        Run refused = migrate();

        assertThat(refused.exit()).as(refused.err()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(refused.out()).as("the log of a failed start is no answer of the command")
                .doesNotContain("DATABASE_VERSION_TOO_OLD", "a statement was asked for");
        assertThat(refused.err()).contains("DATABASE_VERSION_TOO_OLD: The PostgreSQL server is version "
                + OlderPostgresDriver.VERSION + "; the ledger needs PostgreSQL 18 or later.").contains("upgrade the server")
                .doesNotContain("\tat ").doesNotContain("a statement was asked for");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1484")
    @Test
    @DisplayName("setup is refused as migrate is, and the refusal is in Korean when the language of the program is Korean")
    void setupIsRefusedInKorean(Cli cli, CapturedOutput captured) throws Exception {
        StoredSecrets.store(root.resolve("secrets"), "common", "ledger.jdbc.password", "unused");
        List<String> settings = new ArrayList<>(settings());
        settings.add("--ledger.secrets.home=" + root.resolve("no-installation"));
        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            Outcome refused = cli.withArguments(settings.toArray(String[]::new))
                    .run(root.resolve("secrets"), null, new RecordingOutput(), "setup", "--app-account=ledger_app");

            assertThat(refused.failure()).as("the start fails: %s", captured.getAll()).isNotNull();
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        assertThat(captured.getAll()).contains("DATABASE_VERSION_TOO_OLD: PostgreSQL 서버의 버전이 "
                + OlderPostgresDriver.VERSION + "입니다. 장부에는 PostgreSQL 18 이상이 필요합니다.")
                .doesNotContain("a statement was asked for");
    }
}
