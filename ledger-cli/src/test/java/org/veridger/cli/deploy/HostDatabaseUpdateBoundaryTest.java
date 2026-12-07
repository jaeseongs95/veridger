// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.cli.support.PostgresDriverJar;
import org.veridger.cli.support.RequiresOwnerOnlyStorage;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;

/** Boundary, tampered-credential, empty-schema migration, and interrupt tests for {@link HostDatabaseUpdate}. */
@ExtendWith(OutputCaptureExtension.class)
@RequiresOwnerOnlyStorage
class HostDatabaseUpdateBoundaryTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1/ledger";
    private static final String APP = "ledger_app";
    private static final String OWNER = "ledger_owner";
    private static final String MARKER = ".schema-updates";
    /** Only keeps a broken update from hanging the build: no case waits for it to pass. */
    private static final Duration STALL_GUARD = Duration.ofSeconds(60);

    @TempDir
    Path temp;

    private Path installed;
    private Path settings;
    private Path privateDirectory;

    @BeforeEach
    void prepareDirectories() throws IOException {
        installed = Files.createDirectory(temp.resolve("installed"));
        settings = Files.createDirectory(temp.resolve("settings"));
        privateDirectory = installed.resolve("schema-update");
    }

    @Test
    @DisplayName("refuses short provision arguments and missing or directory pg_dump paths")
    void refusesShortProvisionArgsAndInvalidPgDumpPaths(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"), URL, APP, "");

        assertThat(HostDatabaseUpdate.run(new String[] {"host-update", "provision", installed.toString()})).isOne();
        assertThat(output.getErr()).contains("Invalid host-update provision arguments");

        Path missingDump = temp.resolve("missing-pg_dump");
        assertThat(provision(missingDump, OWNER, URL, APP, "secret-value")).isOne();
        assertThat(output.getErr()).contains("absolute path to an executable PostgreSQL pg_dump");

        Path dirDump = Files.createDirectory(temp.resolve("dir-pg_dump"));
        assertThat(provision(dirDump, OWNER, URL, APP, "secret-value")).isOne();
        assertThat(output.getErr()).contains("absolute path to an executable PostgreSQL pg_dump");
        assertThat(privateDirectory).doesNotExist();
    }

    @Test
    @DisplayName("refuses tampered stored owner account names when loading host migration credentials")
    void refusesTamperedOwnerAccountInStoredSettings(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"), URL, APP, "");
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));

        Path propertiesFile = privateDirectory.resolve("settings.properties");
        String original = Files.readString(propertiesFile);

        Files.writeString(propertiesFile, original.replace("owner=" + OWNER, "owner=bad owner name"));
        assertThat(run("backup", installed, temp.resolve("backup-bad-owner"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");

        Files.writeString(propertiesFile, original.replace("owner=" + OWNER, "owner=LEDGER_APP"));
        assertThat(run("backup", installed, temp.resolve("backup-same-owner"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");
    }

    @Test
    @DisplayName("migrate with empty schema omits schema flag and reports candidate failure")
    void migrateWithEmptySchemaReportsCandidateFailure(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"), URL, APP, "");
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));

        Path candidate = Files.createDirectory(temp.resolve("candidate"));
        Path backup = Files.createDirectory(temp.resolve("backup"));

        assertThat(run("migrate", installed, candidate, backup)).isOne();
        assertThat(output.getErr()).contains("Database migration failed");
        assertThat(backup.resolve("migration.log")).content().contains("Unable to access jarfile");
    }

    @Test
    @DisplayName("accepts an empty application yaml when local yaml provides the database settings")
    void acceptsEmptyApplicationYamlWithLocalOverride() throws IOException {
        Files.writeString(settings.resolve("application.yaml"), "");
        writeSettings(settings.resolve("local.yaml"), URL, APP, "");
        Path dump = dumpProgram("exit 0", "exit /b 0");

        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        assertThat(privateDirectory.resolve("settings.properties")).content()
                .contains("appAccount=" + APP, "owner=" + OWNER);
    }

    @Test
    @DisplayName("WCL-07 interrupting backup restores interrupt status, returns exit code 1, and removes temporary passfile: the backup program runs until it is ended, so the interrupt always finds it running")
    void backupInterruptRestoresInterruptFlagAndCleansPassfile() throws Exception {
        writeSettings(settings.resolve("application.yaml"), URL, APP, "");
        Path dump = dumpProgram("echo started\nwhile :; do sleep 1; done",
                "@echo started\r\n:wait\r\ngoto wait");
        assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));
        Path backupDir = temp.resolve("interrupted-backup");
        Path logFile = backupDir.resolve("backup.log");

        AtomicInteger exitCode = new AtomicInteger(-1);
        AtomicReference<Boolean> wasInterrupted = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            exitCode.set(run("backup", installed, backupDir));
            wasInterrupted.set(Thread.currentThread().isInterrupted());
        });
        worker.start();

        // the log is made when the backup program starts; the bounds only keep a broken update from hanging the build
        long deadline = System.nanoTime() + STALL_GUARD.toNanos();
        while (!Files.exists(logFile) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(logFile).exists();
        worker.interrupt();
        worker.join(STALL_GUARD.toMillis());

        assertThat(worker.isAlive()).isFalse();
        assertThat(exitCode).hasValue(1);
        assertThat(wasInterrupted.get()).isTrue();
        long releaseDeadline = System.nanoTime() + STALL_GUARD.toNanos();
        while (Files.exists(logFile) && System.nanoTime() < releaseDeadline) {
            try {
                Files.deleteIfExists(logFile);
            } catch (FileSystemException busy) {
                Thread.sleep(25);
            }
        }
        assertThat(logFile).doesNotExist();
        try (Stream<Path> files = Files.list(privateDirectory)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList())
                    .containsExactlyInAnyOrder("postgresql.jar", "owner-password", "settings.properties");
        }
    }

    @Test
    @DisplayName("I0145: refuses a symbolic link or NTFS junction at or above the private update directory")
    void refusesJunctionOrSymlinkAtPrivateUpdateDirectory(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"), URL, APP, "");
        Path dump = dumpProgram("exit 0", "exit /b 0");
        Path outside = Files.createDirectory(temp.resolve("outside"));

        createDirectoryLink(privateDirectory, outside);
        try {
            assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isOne();
            assertThat(output.getErr()).contains("Refused a link");
            assertThat(outside).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(privateDirectory);
        }

        Files.delete(installed);
        createDirectoryLink(installed, outside);
        try {
            assertThat(provision(dump, OWNER, URL, APP, UUID.randomUUID().toString())).isOne();
            assertThat(output.getErr()).contains("Refused a link");
            assertThat(outside).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(installed);
        }
    }

    @Test
    @DisplayName("I0145: WindowsAccess.requireTrustedOwner refuses links, junctions, and untrusted owners")
    void windowsAccessRequireTrustedOwnerRefusesLinksAndUntrustedOwners() throws IOException {
        WindowsAccess access = new WindowsAccess();
        Path real = Files.createDirectory(temp.resolve("trusted-dir"));
        UserPrincipal owner = Files.getOwner(real);
        access.requireTrustedOwner(real, Set.of(owner));

        assertThatThrownBy(() -> access.requireTrustedOwner(real, Set.of()))
                .isInstanceOf(FileSystemException.class)
                .hasMessageContaining("untrusted owner");

        Path link = temp.resolve("dir-link");
        createDirectoryLink(link, real);
        try {
            assertThatThrownBy(() -> access.requireTrustedOwner(link, Set.of(owner)))
                    .isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("symbolic link or junction");
        } finally {
            Files.deleteIfExists(link);
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            if (FileKind.of(link.getFileSystem()) != FileKind.ACL) {
                throw unavailable;
            }
            Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            try {
                String output;
                try (var reader = process.inputReader(UTF_8)) {
                    output = reader.lines().collect(Collectors.joining("\n"));
                }
                int exit = process.waitFor();
                if (exit != 0) {
                    throw new IOException("mklink /J failed (" + exit + "): " + output, unavailable);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Interrupted while creating directory junction", interrupted);
            }
        }
    }

    private Path dumpProgram(String shell, String batch) throws IOException {
        if (FileKind.of(temp.getFileSystem()) == FileKind.POSIX) {
            Path program = Files.writeString(temp.resolve("pg_dump"), "#!/bin/sh\nset -eu\n" + shell + "\n");
            FileModes.apply(program, FileModes.PRIVATE_DIRECTORY);
            return program;
        }
        return Files.writeString(temp.resolve("pg_dump.cmd"), "@echo off\r\n" + batch + "\r\n");
    }

    private int provision(Path dump, String owner, String url, String app, String secret) {
        String[] args = arguments("provision", installed, settings, PostgresDriverJar.path(), dump, owner, url, app,
                "--stdin");
        return HostDatabaseUpdate.run(args, () -> new ByteArrayInputStream((secret + "\n").getBytes(UTF_8)));
    }

    private static int run(String operation, Object... args) {
        return HostDatabaseUpdate.run(arguments(operation, args));
    }

    private static String[] arguments(String operation, Object... args) {
        return Stream.concat(Stream.of("host-update", operation), Arrays.stream(args).map(Object::toString))
                .toArray(String[]::new);
    }

    private static void writeSettings(Path path, String url, String app, String schema) throws IOException {
        Files.writeString(path, """
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                ledger.schema.name: '%s'
                """.formatted(url, app, schema));
    }
}
