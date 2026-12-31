// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.RequiresOwnerOnlyStorage;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.settings.UnreadableSettingsException;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.Waits;

/** Boundary, tampered-credential, empty-schema migration, and interrupt tests for {@link HostDatabaseUpdate}. */
@VeridgerKind("INT")
@ExtendWith(OutputCaptureExtension.class)
@RequiresOwnerOnlyStorage
class HostDatabaseUpdateBoundaryTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1/ledger";
    private static final String APP = "ledger_app";
    private static final String OWNER = "ledger_owner";
    /** The service account of Windows; on a file system with POSIX permissions no case of this class comes to look it up. */
    private static final String SERVICE_ACCOUNT = "NT AUTHORITY\\LocalService";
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9136")
    @Test
    @DisplayName("refuses a provision command line without its required options (a usage error) and missing or directory pg_dump paths")
    void refusesShortProvisionArgsAndInvalidPgDumpPaths(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));

        assertThat(HostUpdateRun.run(HostUpdateRun.line("provision", "lib", installed))).isEqualTo(ExitStatus.USAGE.code());
        assertThat(privateDirectory).doesNotExist();

        Path missingDump = temp.resolve("missing-pg_dump");
        assertThat(provision(missingDump, "secret-value")).isOne();
        assertThat(output.getErr()).contains("absolute path to an executable PostgreSQL pg_dump");

        Path dirDump = Files.createDirectory(temp.resolve("dir-pg_dump"));
        assertThat(provision(dirDump, "secret-value")).isOne();
        assertThat(output.getErr()).contains("absolute path to an executable PostgreSQL pg_dump");
        assertThat(privateDirectory).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10315")
    @Test
    @DisplayName("refuses a driver path that names no file, such as the root of a volume, before anything on the host changes")
    void refusesADriverPathWithoutAFileName(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path marker = Files.createFile(installed.resolve(MARKER));

        assertThat(provision(dumpProgram("exit 0", "exit /b 0"), "secret-value", temp.toAbsolutePath().getRoot())).isOne();

        assertThat(output.getErr()).contains("the JDBC driver is not a file");
        assertThat(marker).exists();
        assertThat(privateDirectory).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9137")
    @Test
    @DisplayName("refuses tampered stored owner account names when loading host migration credentials")
    void refusesTamperedOwnerAccountInStoredSettings(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));

        Path propertiesFile = privateDirectory.resolve("settings.properties");
        String original = Files.readString(propertiesFile);

        Files.writeString(propertiesFile, original.replace("owner=" + OWNER, "owner=bad owner name"));
        assertThat(backup(installed, temp.resolve("backup-bad-owner"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");

        Files.writeString(propertiesFile, original.replace("owner=" + OWNER, "owner=LEDGER_APP"));
        assertThat(backup(installed, temp.resolve("backup-same-owner"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9138")
    @Test
    @DisplayName("migrate with settings that name no schema starts the jar of the candidate with migrate and "
            + "--ledger.schema.name=ledger, and reports a candidate that cannot start")
    void migrateWithoutASchemaNamePassesTheDefaultSchema(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));

        Path candidate = Files.createDirectory(temp.resolve("candidate"));
        Path backup = Files.createDirectory(temp.resolve("backup"));

        assertThat(migrate(installed, candidate, backup)).as("a candidate without its jar").isOne();
        assertThat(output.getErr()).contains("Database migration failed");
        assertThat(backup.resolve("migration.log")).content().contains("Unable to access jarfile");

        RecordingCandidate.writeJar(candidate.resolve(DeployLayout.CLI_JAR));
        assertThat(migrate(installed, candidate, backup)).as("a candidate that starts").isZero();
        assertThat(Files.readAllLines(privateDirectory.resolve(RecordingCandidate.ARGUMENTS)))
                .contains("migrate", "--ledger.schema.name=ledger");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9139")
    @Test
    @DisplayName("accepts an empty application yaml when local yaml provides the database settings")
    void acceptsEmptyApplicationYamlWithLocalOverride() throws IOException {
        Files.writeString(settings.resolve("application.yaml"), "");
        writeSettings(settings.resolve("local.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");

        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        assertThat(privateDirectory.resolve("settings.properties")).content()
                .contains("appAccount=" + APP, "owner=" + OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9140")
    @Test
    @DisplayName("WCL-07 interrupting backup restores interrupt status, returns exit code 1, and removes temporary passfile: the backup program runs until it is ended, so the interrupt always finds it running")
    void backupInterruptRestoresInterruptFlagAndCleansPassfile() throws Exception {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("echo started\nwhile :; do sleep 1; done",
                "@echo started\r\n:wait\r\ngoto wait");
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));
        Path backupDir = temp.resolve("interrupted-backup");
        Path logFile = backupDir.resolve("backup.log");

        AtomicInteger exitCode = new AtomicInteger(-1);
        AtomicReference<@Nullable Boolean> wasInterrupted = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            exitCode.set(backup(installed, backupDir));
            wasInterrupted.set(Thread.currentThread().isInterrupted());
        });
        worker.start();

        // the log is made when the backup program starts; the bounds only keep a broken update from hanging the build
        Waits.untilOrFail("the log of the backup program", STALL_GUARD, () -> Files.exists(logFile));
        worker.interrupt();
        worker.join(STALL_GUARD.toMillis());

        assertThat(worker.isAlive()).isFalse();
        assertThat(exitCode).hasValue(1);
        assertThat(wasInterrupted.get()).isTrue();
        Waits.until(STALL_GUARD, () -> {
            try {
                Files.deleteIfExists(logFile);
                return true;
            } catch (FileSystemException busy) {
                return false;
            }
        });
        assertThat(logFile).doesNotExist();
        try (Stream<Path> files = Files.list(privateDirectory)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList())
                    .containsExactlyInAnyOrder("postgresql.jar", "owner-password", "settings.properties");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9141")
    @Test
    @DisplayName("refuses a symbolic link or NTFS junction at or above the private update directory")
    void refusesJunctionOrSymlinkAtPrivateUpdateDirectory(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        Path outside = Files.createDirectory(temp.resolve("outside"));

        createDirectoryLink(privateDirectory, outside);
        try {
            assertThat(provision(dump, UUID.randomUUID().toString())).isOne();
            assertThat(output.getErr()).contains("Refused a link");
            assertThat(outside).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(privateDirectory);
        }

        Files.delete(installed);
        createDirectoryLink(installed, outside);
        try {
            assertThat(provision(dump, UUID.randomUUID().toString())).isOne();
            assertThat(output.getErr()).contains("Refused a link");
            assertThat(outside).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(installed);
        }

        // Grandparent (2-level) link/junction above the private update directory is also refused
        Path realGrandparent = Files.createDirectory(temp.resolve("real-grandparent"));
        Files.createDirectory(realGrandparent.resolve("nested-lib"));
        Path linkedGrandparent = temp.resolve("linked-grandparent");
        createDirectoryLink(linkedGrandparent, realGrandparent);
        try {
            Path nestedLib = linkedGrandparent.resolve("nested-lib");
            String[] args = HostUpdateRun.with(HostUpdateRun.line("provision", "lib", nestedLib, "etc", settings,
                    "driver-jar", PostgresDriverJar.path(), "pg-dump", dump, "owner-account", OWNER, "jdbc-url", URL,
                    "app-account", APP), "--stdin");
            assertThat(HostUpdateRun.run(() -> new ByteArrayInputStream((UUID.randomUUID() + "\n").getBytes(UTF_8)), args))
                    .isOne();
            assertThat(output.getErr()).contains("Refused a link");
            assertThat(realGrandparent.resolve("nested-lib")).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(linkedGrandparent);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9142")
    @Test
    @DisplayName("load refuses symbolic links and directory junctions at lib ancestors, schema-update, settings, and credentials")
    void loadRefusesLinksAtAncestorsPrivateDirSettingsAndSecret(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));

        // 1. Grandparent link above lib
        Path realBase = Files.createDirectory(temp.resolve("load-real-base"));
        Path realNestedLib = Files.createDirectory(realBase.resolve("nested-lib"));
        Files.createFile(realNestedLib.resolve(MARKER));
        Path linkedBase = temp.resolve("load-linked-base");
        createDirectoryLink(linkedBase, realBase);
        try {
            assertThat(backup(linkedBase.resolve("nested-lib"), temp.resolve("bk-gp"))).isOne();
            assertThat(output.getErr()).contains("symbolic link ancestor");
        } finally {
            Files.deleteIfExists(linkedBase);
        }

        // 2. Direct link at lib
        Path linkedLib = temp.resolve("linked-lib");
        createDirectoryLink(linkedLib, installed);
        try {
            assertThat(backup(linkedLib, temp.resolve("bk-lib"))).isOne();
            assertThat(output.getErr()).contains("Refused a link");
        } finally {
            Files.deleteIfExists(linkedLib);
        }

        // 2b. A path that the one rule of a given path refuses (a device name) is refused before anything is read
        String deviceLib = installed.toAbsolutePath() + "/CON";
        assertThat(HostUpdateRun.run(HostUpdateRun.line("backup", "lib", deviceLib, "backup", temp.resolve("bk-dev"))))
                .as("a usage error (ExitStatus.USAGE), not a failure of the backup").isEqualTo(2);
        assertThat(temp.resolve("bk-dev")).doesNotExist();

        // 3. Link at schema-update (PRIVATE_DIR)
        Path libWithLinkedPrivate = Files.createDirectory(temp.resolve("lib-linked-private"));
        Files.createFile(libWithLinkedPrivate.resolve(MARKER));
        Path linkedPrivate = libWithLinkedPrivate.resolve("schema-update");
        createDirectoryLink(linkedPrivate, privateDirectory);
        try {
            assertThat(backup(libWithLinkedPrivate, temp.resolve("bk-priv"))).isOne();
            assertThat(output.getErr()).contains("path: symbolic link or reparse point");
        } finally {
            Files.deleteIfExists(linkedPrivate);
        }

        // 4. Link at settings.properties
        Path settingsFile = privateDirectory.resolve("settings.properties");
        byte[] savedSettings = Files.readAllBytes(settingsFile);
        Files.delete(settingsFile);
        Path decoyDir = Files.createDirectory(temp.resolve("decoy-settings"));
        createDirectoryLink(settingsFile, decoyDir);
        try {
            assertThat(backup(installed, temp.resolve("bk-settings-link"))).isOne();
            assertThat(output.getErr()).contains("unsafe host migration settings file");
        } finally {
            Files.deleteIfExists(settingsFile);
            Files.write(settingsFile, savedSettings);
        }

        // 5. Link at owner-password
        Path secretFile = privateDirectory.resolve("owner-password");
        byte[] savedSecret = Files.readAllBytes(secretFile);
        Files.delete(secretFile);
        Path decoySecret = Files.createDirectory(temp.resolve("decoy-secret"));
        createDirectoryLink(secretFile, decoySecret);
        try {
            assertThat(backup(installed, temp.resolve("bk-secret-link"))).isOne();
            assertThat(output.getErr()).contains("Refused a link");
        } finally {
            Files.deleteIfExists(secretFile);
            Files.write(secretFile, savedSecret);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9143")
    @Test
    @DisplayName("backup handles trailing LF, CRLF, or missing newline safely and rejects empty or multiline passwords")
    void backupHandlesNewlineVariantsAndRejectsMultilinePasswords(CapturedOutput output) throws IOException {
        assertThat(HostDatabaseUpdate.stripSingleTrailingNewline("pw\n")).isEqualTo("pw");
        assertThat(HostDatabaseUpdate.stripSingleTrailingNewline("pw\r\n")).isEqualTo("pw");
        assertThat(HostDatabaseUpdate.stripSingleTrailingNewline("pw")).isEqualTo("pw");
        assertThat(HostDatabaseUpdate.stripSingleTrailingNewline("pw\n\n")).isEqualTo("pw\n");
        assertThat(HostDatabaseUpdate.stripSingleTrailingNewline("")).isEmpty();
        assertThat(HostDatabaseUpdate.escapePgpass("a:b\\c")).isEqualTo("a\\:b\\\\c");
        assertThatThrownBy(() -> HostDatabaseUpdate.escapePgpass("a\nb")).isInstanceOf(IOException.class)
                .hasMessageContaining("line breaks");
        assertThatThrownBy(() -> HostDatabaseUpdate.escapePgpass("a\rb")).isInstanceOf(IOException.class)
                .hasMessageContaining("line breaks");

        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("""
                cat "$PGPASSFILE"
                printf 'ok' > "${3#--file=}"
                """, """
                @type "%PGPASSFILE%"
                @echo ok>"%~dp0bk-nl\\database.dump"
                @exit /b 0
                """);
        assertThat(provision(dump, "initial-secret")).isZero();
        Files.createFile(installed.resolve(MARKER));
        Path secretFile = privateDirectory.resolve("owner-password");

        // No trailing newline: must NOT truncate last character
        Files.writeString(secretFile, "no-trailing-nl");
        Path backupNoNl = temp.resolve("bk-nl");
        assertThat(backup(installed, backupNoNl)).isZero();
        assertThat(Files.readAllLines(backupNoNl.resolve("backup.log")))
                .containsExactly("127.0.0.1:5432:ledger:" + OWNER + ":no-trailing-nl");

        // CRLF trailing newline: stripped cleanly without leaving CR
        Files.writeString(secretFile, "crlf-secret\r\n");
        Path dumpCrlf = dumpProgram("""
                cat "$PGPASSFILE"
                printf 'ok' > "${3#--file=}"
                """, """
                @type "%PGPASSFILE%"
                @echo ok>"%~dp0bk-crlf\\database.dump"
                @exit /b 0
                """);
        assertThat(provision(dumpCrlf, "tmp")).isZero();
        Files.createFile(installed.resolve(MARKER));
        Files.writeString(secretFile, "crlf-secret\r\n");
        Path backupCrlf = temp.resolve("bk-crlf");
        assertThat(backup(installed, backupCrlf)).isZero();
        assertThat(Files.readAllLines(backupCrlf.resolve("backup.log")))
                .containsExactly("127.0.0.1:5432:ledger:" + OWNER + ":crlf-secret");

        // Empty secret fails cleanly
        Files.writeString(secretFile, "");
        assertThat(backup(installed, temp.resolve("bk-empty"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");

        // Embedded LF / CR rejected
        Files.writeString(secretFile, "line1\nline2\n");
        assertThat(backup(installed, temp.resolve("bk-lf"))).isOne();
        assertThat(output.getErr()).contains("line breaks");

        Files.writeString(secretFile, "line1\rline2\n");
        assertThat(backup(installed, temp.resolve("bk-cr"))).isOne();
        assertThat(output.getErr()).contains("line breaks");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10312")
    @Test
    @DisplayName("an owner password whose stored bytes are no UTF-8 is refused before the backup program starts, not handed on with other characters")
    void aDamagedOwnerPasswordIsRefused(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        assertThat(provision(dumpProgram("exit 0", "exit /b 0"), "initial-secret")).isZero();
        Files.createFile(installed.resolve(MARKER));
        Files.write(privateDirectory.resolve("owner-password"), new byte[] {'p', 'w', (byte) 0xE9, '\n'});
        Path backup = temp.resolve("bk-damaged");

        assertThat(backup(installed, backup)).isOne();

        assertThat(output.getErr()).contains("Refused unsafe host migration credentials");
        assertThat(backup.resolve("backup.log")).as("the log of the program").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9715")
    @Test
    @DisplayName("init-attachment-key checks both folders as the settings write them: a step back over a link, or a key folder "
            + "inside the attachment folder that a link leads to, makes no key")
    void initAttachmentKeyChecksTheFoldersAsWritten() throws IOException {
        Path attachments = Files.createDirectory(temp.resolve("attachments"));
        Path keys = Files.createDirectory(settings.resolve("attachment-keys"));
        Path keysInside = Files.createDirectory(attachments.resolve("keys"));
        Path elsewhere = Files.createDirectories(temp.resolve("elsewhere").resolve("deep"));
        Path link = temp.resolve("link");
        createDirectoryLink(link, elsewhere);
        Path linkedAttachments = temp.resolve("linked-attachments");
        createDirectoryLink(linkedAttachments, attachments);

        record Refused(String directory, String keyDirectory, String reason) {
        }
        String backOverLink = "steps back over a link";
        for (Refused refused : List.of(
                new Refused(link + "/../attachments", keys.toString(), backOverLink),
                new Refused(linkedAttachments.toString(), keysInside.toString(),
                        "must not be inside the attachment directory"),
                new Refused(attachments.toString(), link + "/../settings/attachment-keys", backOverLink))) {
            Files.writeString(settings.resolve("application.yaml"), """
                    ledger:
                      attachments:
                        directory: '%s'
                        key-directory: '%s'
                    """.formatted(refused.directory().replace('\\', '/'), refused.keyDirectory().replace('\\', '/')));
            assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(
                    settings, SERVICE_ACCOUNT, false, null, null, () -> "key-fixed")).as("%s", refused)
                    .isInstanceOf(IOException.class).hasMessageContaining(refused.reason());
            assertThat(keys).isEmptyDirectory();
            assertThat(keysInside).isEmptyDirectory();
            assertThat(settings.resolve("local.yaml")).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10503")
    @Test
    @DisplayName("init-attachment-key makes no key in a folder that allowed-directories names, directly or behind a link, "
            + "nor when the attachment folder cannot be followed")
    void initAttachmentKeyKeepsTheKeyOutOfSelectableFolders() throws IOException {
        Path attachments = Files.createDirectory(temp.resolve("attachments"));
        Path selectable = Files.createDirectory(temp.resolve("selectable"));
        Path keys = Files.createDirectory(selectable.resolve("keys"));
        Path linked = temp.resolve("linked-selectable");
        createDirectoryLink(linked, selectable);
        Path gone = Files.createDirectory(temp.resolve("gone"));
        Path dangling = temp.resolve("dangling");
        createDirectoryLink(dangling, gone);
        Files.delete(gone);

        for (Path allowed : List.of(selectable, linked)) {
            writeKeySettings(attachments, keys, "allowed-directories: ['" + allowed.toString().replace('\\', '/') + "']");
            assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(
                    settings, SERVICE_ACCOUNT, false, null, null, () -> "key-fixed")).as("%s", allowed)
                    .isInstanceOf(IOException.class).hasMessageContaining("allowed-directories");
        }
        Path plainKeys = Files.createDirectory(temp.resolve("plain-keys"));
        writeKeySettings(dangling, plainKeys, "allowed-directories: []");
        assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(
                settings, SERVICE_ACCOUNT, false, null, null, () -> "key-fixed")).isInstanceOf(IOException.class);

        assertThat(keys).isEmptyDirectory();
        assertThat(plainKeys).isEmptyDirectory();
        assertThat(settings.resolve("local.yaml")).doesNotExist();
    }

    private void writeKeySettings(Path attachments, Path keys, String more) throws IOException {
        Files.writeString(settings.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                    %s
                """.formatted(attachments.toString().replace('\\', '/'), keys.toString().replace('\\', '/'), more));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9144")
    @Test
    @DisplayName("init-attachment-key refuses a symbolic link or NTFS junction at the settings or attachment key directory")
    void initAttachmentKeyRefusesJunctionOrSymlinkAtSettingsOrKeyDirectory(CapturedOutput output) throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("att-junction-data"));
        Path realKeys = Files.createDirectory(temp.resolve("outside-keys"));
        Path linkedKeys = settings.resolve("attachment-keys");
        Files.writeString(settings.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attDir.toString().replace('\\', '/'), linkedKeys.toString().replace('\\', '/')));

        createDirectoryLink(linkedKeys, realKeys);
        try {
            assertThat(initKey(settings)).isOne();
            assertThat(realKeys).isEmptyDirectory();
            assertThat(settings.resolve("local.yaml")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedKeys);
        }

        Path realEtc = Files.createDirectory(temp.resolve("real-etc"));
        Path realEtcKeys = Files.createDirectory(realEtc.resolve("attachment-keys"));
        Files.writeString(realEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attDir.toString().replace('\\', '/'), realEtcKeys.toString().replace('\\', '/')));
        Path linkedEtc = temp.resolve("linked-etc");
        createDirectoryLink(linkedEtc, realEtc);
        try {
            assertThat(initKey(linkedEtc)).isOne();
            assertThat(realEtcKeys).isEmptyDirectory();
            assertThat(realEtc.resolve("local.yaml")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedEtc);
        }

        // Ancestor link above settings directory is also refused
        Path realParent = Files.createDirectory(temp.resolve("real-parent"));
        Path childEtc = Files.createDirectory(realParent.resolve("etc"));
        Path childKeys = Files.createDirectory(childEtc.resolve("attachment-keys"));
        Files.writeString(childEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attDir.toString().replace('\\', '/'), childKeys.toString().replace('\\', '/')));
        Path linkedParent = temp.resolve("linked-parent");
        createDirectoryLink(linkedParent, realParent);
        try {
            assertThat(initKey(linkedParent.resolve("etc"))).isOne();
            assertThat(output.getErr()).contains("Refused settings path: symbolic link or reparse point");
            assertThat(childKeys).isEmptyDirectory();
            assertThat(childEtc.resolve("local.yaml")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedParent);
        }

        // Link at local.yaml and oversized local.yaml are both refused before creating any key
        Path localLinkEtc = Files.createDirectory(temp.resolve("local-link-etc"));
        Path localLinkKeys = Files.createDirectory(localLinkEtc.resolve("attachment-keys"));
        Files.writeString(localLinkEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attDir.toString().replace('\\', '/'), localLinkKeys.toString().replace('\\', '/')));
        Path localTargetDir = Files.createDirectory(temp.resolve("local-target-dir"));
        Path localLink = localLinkEtc.resolve("local.yaml");
        createDirectoryLink(localLink, localTargetDir);
        try {
            assertThat(initKey(localLinkEtc)).isOne();
            assertThat(localLinkKeys).isEmptyDirectory();
        } finally {
            Files.deleteIfExists(localLink);
        }

        Files.write(localLink, new byte[1024 * 1024 + 1]);
        assertThat(initKey(localLinkEtc)).isOne();
        assertThat(localLinkKeys).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9145")
    @Test
    @DisplayName("WindowsAccess.requireTrustedOwner refuses links, junctions, and untrusted owners")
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
                    .hasMessageContaining("symbolic link or reparse point");
        } finally {
            Files.deleteIfExists(link);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9146")
    @Test
    @DisplayName("provision refuses passwords with carriage returns and a regular file at schema-update, and load refuses unsafe markers, settings, and secrets")
    void provisionAndLoadRefuseMalformedPasswordsRegularFilePrivateDirAndIncompleteArtifacts(CapturedOutput output)
            throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");

        // Embedded CR in stdin password is rejected before creating private directory
        assertThat(provision(dump, "part1\rpart2")).isOne();
        assertThat(output.getErr()).contains("must not contain line breaks");
        assertThat(privateDirectory).doesNotExist();

        // Regular file occupying schema-update path is refused by protect()
        Files.writeString(privateDirectory, "not a directory", UTF_8);
        assertThat(provision(dump, UUID.randomUUID().toString())).isOne();
        assertThat(output.getErr()).contains("Refused a link at the private update directory");
        Files.delete(privateDirectory);

        // Provision valid baseline
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();

        // Marker as directory link/junction is refused
        Path marker = installed.resolve(MARKER);
        Path decoyDir = Files.createDirectory(temp.resolve("marker-decoy"));
        createDirectoryLink(marker, decoyDir);
        try {
            assertThat(backup(installed, temp.resolve("bk-marker-link"))).isOne();
            assertThat(output.getErr()).contains("Refused a link at the schema migration marker");
        } finally {
            Files.deleteIfExists(marker);
        }

        // Marker as plain directory is treated as not configured
        Files.createDirectory(marker);
        assertThat(backup(installed, temp.resolve("bk-marker-dir"))).isOne();
        assertThat(output.getErr()).contains("Automatic schema migration is not configured");
        Files.delete(marker);

        // Create valid marker file for subsequent load checks
        Files.createFile(marker);

        // settings.properties missing, directory, and oversized (> 1 MiB) are all refused
        Path settingsFile = privateDirectory.resolve("settings.properties");
        byte[] savedSettings = Files.readAllBytes(settingsFile);
        Files.delete(settingsFile);
        assertThat(backup(installed, temp.resolve("bk-settings-missing"))).isOne();
        assertThat(output.getErr()).contains("unsafe host migration settings file");

        Files.createDirectory(settingsFile);
        assertThat(backup(installed, temp.resolve("bk-settings-dir"))).isOne();
        assertThat(output.getErr()).contains("unsafe host migration settings file");
        Files.delete(settingsFile);

        Files.write(settingsFile, new byte[1024 * 1024 + 1]);
        assertThat(backup(installed, temp.resolve("bk-settings-oversized"))).isOne();
        assertThat(output.getErr()).contains("unsafe host migration settings file");
        Files.write(settingsFile, savedSettings);

        // owner-password missing and directory are both refused as incomplete credentials
        Path secretFile = privateDirectory.resolve("owner-password");
        byte[] savedSecret = Files.readAllBytes(secretFile);
        Files.delete(secretFile);
        assertThat(backup(installed, temp.resolve("bk-secret-missing"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");

        Files.createDirectory(secretFile);
        assertThat(backup(installed, temp.resolve("bk-secret-dir"))).isOne();
        assertThat(output.getErr()).contains("credentials are incomplete");
        Files.delete(secretFile);
        Files.write(secretFile, savedSecret);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9147")
    @Test
    @DisplayName("initAttachmentKey validates a blank account, partial attachment settings, blank active key, existing key targets, and local.yaml variants")
    void initAttachmentKeyBoundaryCases() throws IOException {
        Path attDir = Files.createDirectory(temp.resolve("att-boundary-data"));
        Path keyDir = Files.createDirectory(temp.resolve("att-boundary-keys"));

        // Blank serviceAccount -> IllegalArgumentException
        assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(settings, " ", false, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Service account name is required");

        // Only directory set without key-directory -> returns null
        Path dirOnlyEtc = Files.createDirectory(temp.resolve("dir-only-etc"));
        Files.writeString(dirOnlyEtc.resolve("application.yaml"),
                "ledger.attachments.directory: '" + attDir.toString().replace('\\', '/') + "'\n");
        assertThat(HostUpdateRun.database().initAttachmentKey(dirOnlyEtc, SERVICE_ACCOUNT, false, null, null)).isNull();

        // Directory set with blank key-directory -> returns null
        Files.writeString(dirOnlyEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '   '
                """.formatted(attDir.toString().replace('\\', '/')));
        assertThat(HostUpdateRun.database().initAttachmentKey(dirOnlyEtc, SERVICE_ACCOUNT, false, null, null)).isNull();

        // Blank directory with key-directory set -> returns null
        Files.writeString(dirOnlyEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '   '
                    key-directory: '%s'
                """.formatted(keyDir.toString().replace('\\', '/')));
        assertThat(HostUpdateRun.database().initAttachmentKey(dirOnlyEtc, SERVICE_ACCOUNT, false, null, null)).isNull();

        // Existing target file or link at generated key id is refused before modifying local.yaml
        Path collisionEtc = Files.createDirectory(temp.resolve("collision-etc"));
        Files.writeString(collisionEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                    active-key-id: '   '
                """.formatted(attDir.toString().replace('\\', '/'), keyDir.toString().replace('\\', '/')));
        Path existingKey = Files.writeString(keyDir.resolve("key-fixed0000000001"), "occupied", UTF_8);
        assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(collisionEtc, SERVICE_ACCOUNT, false, null, null,
                () -> "key-fixed0000000001"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("already exists");
        assertThat(collisionEtc.resolve("local.yaml")).doesNotExist();
        assertThat(existingKey).content().isEqualTo("occupied");
        Files.delete(existingKey);

        Path linkedKeyTarget = keyDir.resolve("key-fixed0000000002");
        Path outsideKey = Files.createDirectory(temp.resolve("outside-key-dir"));
        createDirectoryLink(linkedKeyTarget, outsideKey);
        try {
            assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(collisionEtc, SERVICE_ACCOUNT, false, null, null,
                    () -> "key-fixed0000000002"))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("already exists");
            assertThat(collisionEtc.resolve("local.yaml")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedKeyTarget);
        }

        // Blank active-key-id with empty local.yaml creates key and writes without leading blank line
        Files.writeString(collisionEtc.resolve("local.yaml"), "", UTF_8);
        String createdEmpty = HostUpdateRun.database().initAttachmentKey(collisionEtc, SERVICE_ACCOUNT, false, null, null,
                () -> "key-fixed0000000003");
        assertThat(createdEmpty).isEqualTo("key-fixed0000000003");
        assertThat(Files.readString(collisionEtc.resolve("local.yaml"), UTF_8))
                .startsWith("# Added by setup:")
                .contains("ledger.attachments.active-key-id: 'key-fixed0000000003'\n");

        // Existing local.yaml without trailing newline gets a newline separator before appended key
        Path noNewlineEtc = Files.createDirectory(temp.resolve("no-nl-etc"));
        Files.writeString(noNewlineEtc.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attDir.toString().replace('\\', '/'), keyDir.toString().replace('\\', '/')));
        Files.writeString(noNewlineEtc.resolve("local.yaml"), "ledger.admin.sign-in: token", UTF_8);
        String createdNoNl = HostUpdateRun.database().initAttachmentKey(noNewlineEtc, SERVICE_ACCOUNT, false, null, null,
                () -> "key-fixed0000000004");
        assertThat(createdNoNl).isEqualTo("key-fixed0000000004");
        assertThat(Files.readString(noNewlineEtc.resolve("local.yaml"), UTF_8))
                .startsWith("ledger.admin.sign-in: token\n---\n# Added by setup:")
                .contains("ledger.attachments.active-key-id: 'key-fixed0000000004'\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9148")
    @Test
    @DisplayName("plan accepts unconditional multi-document local.yaml and refuses conditional activation or duplicate target keys")
    void planHandlesMultiDocumentYamlBoundaries(CapturedOutput output) throws IOException {
        Path candidate = provisionedWithCandidate("candidate-multidoc");

        // 1. Multi-document local.yaml with attachment key + OAuth config (no DB keys) -> plan succeeds with MIGRATE
        Files.writeString(settings.resolve("local.yaml"), """
                ledger.attachments.active-key-id: 'key-0123456789abcdef'
                ---
                ledger:
                  mcp:
                    oauth:
                      enabled: true
                  admin:
                    oauth:
                      enabled: true
                """);
        assertThat(plan(installed, candidate, settings)).isZero();
        assertThat(output.getOut()).contains("MIGRATE");

        // 2. Multi-document local.yaml with non-conflicting DB key in doc 2 -> plan reads it accurately
        Files.writeString(settings.resolve("local.yaml"), """
                ledger.attachments.active-key-id: 'key-0123456789abcdef'
                ---
                ledger.jdbc.username: ledger_app
                """);
        assertThat(plan(installed, candidate, settings)).isZero();

        // 3. Duplicate target key across documents in local.yaml -> refused with file name and key
        Files.writeString(settings.resolve("local.yaml"), """
                ledger.jdbc.username: ledger_app
                ---
                ledger.jdbc.username: other_app
                """);
        assertThat(plan(installed, candidate, settings)).isOne();
        assertThat(output.getErr())
                .contains("Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml")
                .contains("one document per YAML settings file");

        // 4. Duplicate target key where second document sets null -> still refused
        Files.writeString(settings.resolve("local.yaml"), """
                ledger.jdbc.username: ledger_app
                ---
                ledger.jdbc.username: null
                """);
        assertThat(plan(installed, candidate, settings)).isOne();
        assertThat(output.getErr())
                .contains("Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml");

        // 5. Conditional activation keys in multi-document YAML -> all refused
        List<String> conditionalYamls = List.of(
                "a: 1\n---\nspring.config.activate: true\nb: 2\n",
                "a: 1\n---\nspring:\n  config:\n    activate:\n      - prod\nb: 2\n",
                "a: 1\n---\nspring.config.activate.on-profile: prod\nb: 2\n",
                "a: 1\n---\nspring:\n  config:\n    activate:\n      on-cloud-platform: kubernetes\nb: 2\n",
                "a: 1\n---\nspring.profiles: prod\nb: 2\n",
                "a: 1\n---\nspring:\n  profiles:\n    - prod\nb: 2\n",
                "a: 1\n---\nspring.profiles.active: prod\nb: 2\n");
        for (String yaml : conditionalYamls) {
            Files.writeString(settings.resolve("local.yaml"), yaml);
            assertThat(plan(installed, candidate, settings)).as("yaml:\n%s", yaml).isOne();
            assertThat(output.getErr())
                    .contains("Refused multi-document YAML with conditional activation in local.yaml")
                    .contains("one document per YAML settings file");
        }

        // 6. Single-document application.yaml with spring.profiles.active is unaffected (not multi-document)
        Files.delete(settings.resolve("local.yaml"));
        Files.writeString(settings.resolve("application.yaml"), """
                spring.profiles.active: prod
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                """.formatted(URL, APP));
        assertThat(plan(installed, candidate, settings)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9149")
    @Test
    @DisplayName("plan refuses single-document spring.config.activate and redacts raw lines on malformed YAML")
    void planRefusesSingleDocActivateAndRedactsMalformedYaml(CapturedOutput output) throws IOException {
        Path candidate = provisionedWithCandidate("candidate-single-doc");

        // Single-document conditional activation must still be refused
        Files.writeString(settings.resolve("local.yaml"),
                "spring.config.activate.on-profile: never\nledger.jdbc.username: ledger_app\n");
        assertThat(plan(installed, candidate, settings)).isOne();
        assertThat(output.getErr()).contains("Refused YAML with conditional activation in local.yaml");

        // Malformed YAML in 0640 local.yaml must not leak raw lines/secrets to stderr
        String secretSentinel = "super-secret-0640-sentinel-value";
        Files.writeString(settings.resolve("local.yaml"),
                "ledger:\n  secret: " + secretSentinel + "\n  broken: [unclosed\n");
        assertThat(plan(installed, candidate, settings)).isOne();
        assertThat(output.getErr())
                .contains("Invalid YAML syntax in local.yaml")
                .doesNotContain(secretSentinel);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9151")
    @Test
    @DisplayName("initAttachmentKey starts a new YAML document after a document marker that carries a comment")
    void initAttachmentKeyStartsANewDocumentAfterCommentedMarkers() throws IOException {
        Path attachmentDir = Files.createDirectory(temp.resolve("att-marker"));
        Path keyDir = Files.createDirectory(temp.resolve("key-marker"));
        Files.writeString(settings.resolve("application.yaml"),
                "ledger.attachments.directory: '" + attachmentDir.toString().replace("'", "''") + "'\n"
                        + "ledger.attachments.key-directory: '" + keyDir.toString().replace("'", "''") + "'\n");
        List<String> withMarkers = List.of(
                "ledger.admin.sign-in: token\n--- # second document\nledger.admin.note: one\n",
                "ledger.admin.sign-in: token\n... # end of the document\n");
        int round = 0;
        for (String current : withMarkers) {
            round++;
            Files.writeString(settings.resolve("local.yaml"), current);
            String created = "key-marker000000" + round + "0";
            assertThat(HostUpdateRun.database().initAttachmentKey(settings, SERVICE_ACCOUNT, false, null, null, () -> created))
                    .as("local.yaml:%n%s", current).isEqualTo(created);
            assertThat(Files.readString(settings.resolve("local.yaml")))
                    .startsWith(current)
                    .contains("\n---\n# Added by setup:");
            assertThat(HostUpdateRun.database().initAttachmentKey(settings, SERVICE_ACCOUNT, false, null, null,
                    () -> "key-marker00000099")).as("the key is read back").isEqualTo(created);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9152")
    @Test
    @DisplayName("initAttachmentKey names the line of an invalid local.yaml and keeps no text of the file in the failure")
    void initAttachmentKeyKeepsNoTextOfAnInvalidLocalYaml() throws IOException {
        Files.writeString(settings.resolve("local.yaml"), "ledger:\n  attachments: [unterminated\n");
        assertThatThrownBy(() -> HostUpdateRun.database().initAttachmentKey(settings, SERVICE_ACCOUNT, false,
                null, null, () -> "key-bad000000001"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Invalid YAML syntax in local.yaml, line 3")
                .hasCauseInstanceOf(UnreadableSettingsException.class)
                .extracting(failure -> failure.getCause().getMessage(), InstanceOfAssertFactories.STRING)
                .doesNotContain("unterminated");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10086")
    @Test
    @DisplayName("init-attachment-key makes the local settings and the attachment key readable for the service account on a file "
            + "system with ACLs, and lets it change neither")
    void theServiceAccountReadsTheNewKeyAndTheSettings() throws IOException {
        assumeThat(FileKind.of(temp)).isEqualTo(FileKind.ACL);
        Path attachments = Files.createDirectory(temp.resolve("attachments"));
        Path keys = Files.createDirectory(settings.resolve("attachment-keys"));
        UserPrincipal installer = ProcessAccount.principal(temp.getFileSystem());
        UserPrincipal service = ServicePrincipalAcl.principal(temp.getFileSystem());
        // the settings folder of an installation: what is made in it can be read by the service account, and not changed
        AclAccess.set(settings, ServicePrincipalAcl.ownerAndService(installer, service, true));
        Files.writeString(settings.resolve("application.yaml"), """
                ledger:
                  attachments:
                    directory: '%s'
                    key-directory: '%s'
                """.formatted(attachments.toString().replace('\\', '/'), keys.toString().replace('\\', '/')));

        String keyId = HostUpdateRun.database().initAttachmentKey(settings, SERVICE_ACCOUNT, false, null, null, () -> "key-fixed");

        assertThat(keyId).isEqualTo("key-fixed");
        for (Path file : List.of(settings.resolve("local.yaml"), keys.resolve("key-fixed"))) {
            assertThat(AclAccess.read(file).stream()
                    .filter(entry -> entry.type() == AclEntryType.ALLOW && Objects.equals(entry.principal(), service))
                    .flatMap(entry -> entry.permissions().stream())).as("rights of the service account on %s", file)
                    .contains(AclEntryPermission.READ_DATA)
                    .doesNotContain(AclEntryPermission.WRITE_DATA, AclEntryPermission.DELETE, AclEntryPermission.WRITE_ACL);
        }
    }

    private static void writeMigrationJar(Path target, String... migrations) throws IOException {
        Map<String, String> contents = new LinkedHashMap<>();
        contents.put(GrantTemplate.LOCATION, "GRANT SELECT ON v1 TO ${dml_account};");
        for (int i = 0; i < migrations.length; i++) {
            contents.put("db/V" + (i + 1) + "__example.sql", migrations[i]);
        }
        ByteArrayOutputStream library = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(library)) {
            for (var entry : contents.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            zip.putNextEntry(new ZipEntry("BOOT-INF/lib/ledger-database-5.0.0.jar"));
            zip.write(library.toByteArray());
            zip.closeEntry();
        }
    }

    private static void createDirectoryLink(Path link, Path target) throws IOException {
        DirectoryLinks.createDirectoryLink(link, target);
    }

    private Path dumpProgram(String shell, String batch) throws IOException {
        if (FileKind.of(temp) == FileKind.POSIX) {
            Path program = Files.writeString(temp.resolve("pg_dump"), "#!/bin/sh\nset -eu\n" + shell + "\n");
            FileModes.apply(program, FileModes.PRIVATE_DIRECTORY);
            return program;
        }
        return Files.writeString(temp.resolve("pg_dump.cmd"), "@echo off\r\n" + batch + "\r\n");
    }

    /**
     * An installed release (marker and a CLI jar with one migration) provisioned on the test database, and a candidate
     * directory of the given name whose three jars add a second migration.
     */
    private Path provisionedWithCandidate(String candidateName) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        assertThat(provision(dump, UUID.randomUUID().toString())).isZero();
        Files.createFile(installed.resolve(MARKER));
        writeMigrationJar(installed.resolve(DeployLayout.CLI_JAR), "CREATE TABLE v1 (id BIGINT);");
        Path candidate = Files.createDirectory(temp.resolve(candidateName));
        for (String jarName : List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR)) {
            writeMigrationJar(candidate.resolve(jarName), "CREATE TABLE v1 (id BIGINT);", "CREATE TABLE v2 (id BIGINT);");
        }
        return candidate;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10313")
    @Test
    @DisplayName("provision reads no driver through a link: neither a folder above it nor the file itself may be one, and nothing is stored of what the link leads to")
    void provisionReadsNoDriverThroughALink(CapturedOutput output) throws IOException {
        writeSettings(settings.resolve("application.yaml"));
        Path dump = dumpProgram("exit 0", "exit /b 0");
        Path drivers = Files.createDirectory(temp.resolve("drivers"));
        Files.copy(PostgresDriverJar.path(), drivers.resolve("driver.jar"));
        Path linkedFolder = temp.resolve("linked-drivers");
        createDirectoryLink(linkedFolder, drivers);
        Path linkedFile = drivers.resolve("linked.jar");
        createDirectoryLink(linkedFile, drivers);

        for (Path driver : List.of(linkedFolder.resolve("driver.jar"), linkedFile)) {
            assertThat(provision(dump, UUID.randomUUID().toString(), driver)).as("%s: %s", driver, output.getErr()).isOne();
            assertThat(privateDirectory.resolve("postgresql.jar")).as("%s", driver).doesNotExist();
        }
        assertThat(provision(dump, UUID.randomUUID().toString(), drivers.resolve("driver.jar"))).isZero();
        assertThat(privateDirectory.resolve("postgresql.jar")).hasSameBinaryContentAs(PostgresDriverJar.path());
    }

    private int provision(Path dump, String secret) {
        return provision(dump, secret, PostgresDriverJar.path());
    }

    private int provision(Path dump, String secret, Path driver) {
        String[] args = HostUpdateRun.with(HostUpdateRun.line("provision", "lib", installed, "etc", settings,
                "driver-jar", driver, "pg-dump", dump, "owner-account", OWNER, "jdbc-url", URL,
                "app-account", APP), "--stdin");
        return HostUpdateRun.run(() -> new ByteArrayInputStream((secret + "\n").getBytes(UTF_8)), args);
    }

    private static int plan(Path lib, Path candidate, Path etc) {
        return HostUpdateRun.run(HostUpdateRun.line("plan", "lib", lib, "candidate", candidate, "etc", etc));
    }

    private static int backup(Path lib, Path backup) {
        return HostUpdateRun.run(HostUpdateRun.line("backup", "lib", lib, "backup", backup));
    }

    private static int migrate(Path lib, Path candidate, Path backup) {
        return HostUpdateRun.run(HostUpdateRun.line("migrate", "lib", lib, "candidate", candidate, "backup", backup));
    }

    private static int initKey(Path etc) {
        return HostUpdateRun.run(HostUpdateRun.line("init-attachment-key", "etc", etc, "service-account", SERVICE_ACCOUNT));
    }

    private static void writeSettings(Path path) throws IOException {
        Files.writeString(path, """
                ledger.jdbc.url: '%s'
                ledger.jdbc.username: '%s'
                """.formatted(URL, APP));
    }
}
