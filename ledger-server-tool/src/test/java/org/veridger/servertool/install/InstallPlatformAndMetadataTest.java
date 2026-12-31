// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.veridger.commandline.CommandLines;
import org.veridger.commandline.testing.RequiresNonPosixFileSystem;
import org.veridger.files.AclAccess;
import org.veridger.files.WindowsServiceAccount;
import org.veridger.files.InstalledServices;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.commandline.testing.SwappedFile;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PosixAccess;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServiceFileText;
import org.veridger.servertool.FolderRemoval;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.deploy.ServiceAccess;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.HealthPolling;
import org.veridger.servertool.deploy.HostCommands;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;
import org.veridger.servertool.deploy.HostUpdateHealthProbe;
import org.veridger.servertool.secret.SecretInput;
import org.veridger.testing.DirectoryLinks;
import org.w3c.dom.Document;

@VeridgerKind("UNIT")
@ResourceLock("the log of org.veridger.servertool.install.SystemInstallPlatform")
class InstallPlatformAndMetadataTest {

    /** For a run that changes no account: nothing is given to another one. */
    private static final ServiceAccess NO_ACCESS = (_, _, _) -> () -> {
    };

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7492")
    @Test
    @DisplayName("formats systemd updater service/path units with escaping and resolved ports")
    void formatsSystemdUpdaterUnits() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk%25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9765, 9865, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, false, true));

        String service = SystemInstallPlatform.formatSystemdServiceUnit(plan);
        String pathUnit = SystemInstallPlatform.formatSystemdPathUnit(plan);

        assertThat(service).contains("TimeoutStartSec=7h")
                .contains("--name=acme " + ServiceFileText.systemdWord("--lib=" + plan.lib())
                        + " " + ServiceFileText.systemdWord("--etc=" + plan.etc())
                        + " --mcp-port=9765 --admin-port=9865 --repo=jaeseongs95/veridger")
                .contains("\"--java=/opt/jdk%%25/bin/java\"");
        assertThat(pathUnit).contains("PathExists=/etc/acme/update/request.properties")
                .contains("Unit=acme-updater.service");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7493")
    @Test
    @DisplayName("writes Windows updater metadata (.updater-java and .installed-version) and rejects bad versions")
    void writesWindowsUpdaterMetadataAndRejectsBadVersion() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "veridger", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/veridger",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/veridger", null,
                8765, 8865, null, null, null, "jaeseongs95/veridger", null, null, null, root, false, true));

        SystemInstallPlatform platform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS, _ -> new CommandResult(0, "", "", false),
                tempDir.resolve("sys32"), List.of(), NO_ACCESS);
        platform.writeUpdaterMetadata(plan, "17.0.2");
        platform.writeSchemaUpdatesMarker(plan);

        assertThat(Files.readString(plan.lib().resolve(".updater-java"), StandardCharsets.UTF_8))
                .isEqualTo("C:/Program Files/jdk-25/bin/java.exe");
        assertThat(Files.readString(plan.lib().resolve(".installed-version"), StandardCharsets.UTF_8))
                .isEqualTo("17.0.2\n");
        assertThat(Files.exists(plan.lib().resolve(".schema-updates"))).isTrue();
        assertThat(Files.size(plan.lib().resolve(".schema-updates"))).isZero();

        assertThatThrownBy(() -> platform.writeUpdaterMetadata(plan, "17.0"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("failed to write updater metadata");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7494")
    @Test
    @DisplayName("registers Windows updater scheduled task with resolved instance, ports, and repo")
    void registersWindowsUpdaterTaskWithResolvedPorts() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        Path updater = createFile(jars.resolve("veridger-updater.cmd"), "@echo off\n");
        Path sys32 = Files.createDirectory(tempDir.resolve("sys32"));
        createFile(sys32.resolve("sc.exe"), "sc");
        createFile(sys32.resolve("schtasks.exe"), "schtasks");

        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, updater, null, root, false, true));

        List<CommandSpec> calls = new ArrayList<>();
        List<Path> seenTaskXmlFiles = new ArrayList<>();
        List<byte[]> capturedXmlBytes = new ArrayList<>();
        SystemInstallPlatform platform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS,
                spec -> {
                    calls.add(spec);
                    int xmlIndex = spec.arguments().indexOf("/xml");
                    if (xmlIndex >= 0 && xmlIndex + 1 < spec.arguments().size()) {
                        Path xmlPath = Path.of(spec.arguments().get(xmlIndex + 1));
                        seenTaskXmlFiles.add(xmlPath);
                        capturedXmlBytes.add(Files.readAllBytes(xmlPath));
                    }
                    return new CommandResult(0, "", "", false);
                },
                sys32, List.of(), NO_ACCESS);

        platform.installUpdater(plan, updater);

        assertThat(calls).singleElement().satisfies(spec -> assertThat(spec.arguments())
                .contains("/create", "/f", "/tn", "VeridgerUpdater-acme", "/xml")
                .doesNotContain("/tr", "/ru"));
        assertThat(seenTaskXmlFiles).singleElement().satisfies(xmlFile -> assertThat(Files.exists(xmlFile)).isFalse());
        try (Stream<Path> remaining = Files.list(plan.lib())) {
            assertThat(remaining.map(p -> p.getFileName().toString()).toList())
                    .noneMatch(name -> name.startsWith(".veridger-task-"));
        }
        byte[] xmlBytes = capturedXmlBytes.getFirst();
        assertThat(xmlBytes).startsWith((byte) 0xFF, (byte) 0xFE);
        Document doc = parseSecureXml(xmlBytes);
        assertThat(doc.getDocumentElement().getAttribute("version")).isEqualTo("1.2");
        assertThat(elementText(doc, "ExecutionTimeLimit")).isEqualTo("PT7H");
        assertThat(elementText(doc, "Interval")).isEqualTo("PT1M");
        assertThat(elementText(doc, "StopAtDurationEnd")).isEqualTo("false");
        assertThat(elementText(doc, "UserId")).isEqualTo("S-1-5-18");
        assertThat(elementText(doc, "RunLevel")).isEqualTo("HighestAvailable");
        assertThat(elementText(doc, "MultipleInstancesPolicy")).isEqualTo("IgnoreNew");
        assertThat(elementText(doc, "DisallowStartIfOnBatteries")).isEqualTo("false");
        assertThat(elementText(doc, "StopIfGoingOnBatteries")).isEqualTo("false");
        assertThat(elementText(doc, "Command"))
                .isEqualTo(plan.lib().resolve("veridger-updater.cmd").toString().replace('/', '\\'));
        assertThat(elementText(doc, "Arguments")).isEqualTo("--name=acme"
                + " \"--lib=" + windowsForm(plan.lib()) + "\""
                + " \"--etc=" + windowsForm(plan.etc()) + "\""
                + " --mcp-port=9123 --admin-port=9223 --repo=jaeseongs95/veridger");
        assertThat(elementText(doc, "WorkingDirectory")).isEqualTo(windowsForm(plan.lib()));
        assertThat(Files.exists(plan.lib().resolve("veridger-updater.cmd"))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7495")
    @Test
    @DisplayName("a folder that the updater script would refuse at run time is refused before the script is copied and the task "
            + "is registered")
    void refusesAFolderThatTheUpdaterScriptRefuses() throws IOException {
        Path updater = createFile(tempDir.resolve("veridger-updater.cmd"), "@echo off\n");
        createFile(tempDir.resolve("sys32").resolve("schtasks.exe"), "schtasks");
        List<CommandSpec> calls = new ArrayList<>();
        SystemInstallPlatform platform = windowsPlatform(spec -> {
            calls.add(spec);
            return ok("");
        });
        // the characters of this list that a folder of Windows can have too
        for (String character : List.of("&", "^", "%", "!", ";", "`", "'")) {
            Path root = Files.createDirectory(tempDir.resolve("a" + character + "b"));
            InstallPlan plan = windowsPlan(root);

            assertThatThrownBy(() -> platform.installUpdater(plan, updater)).as(character)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("the updater script refuses the --lib path " + windowsForm(plan.lib()));
            assertThat(plan.lib().resolve("veridger-updater.cmd")).as(character).doesNotExist();
        }
        assertThat(calls).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8357")
    @Test
    @DisplayName("a value that a unit of the Linux updater refuses is refused before the updater script is copied")
    void refusesAValueThatAUnitRefusesBeforeTheCopy() throws IOException {
        Path updater = createFile(tempDir.resolve("veridger-updater.sh"), "#!/bin/sh\n");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk\u0001/bin/java",
                Files.createDirectories(tempDir.resolve("jars")), null, createFile(tempDir.resolve("pg.jar"), "drv"),
                "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9123, 9223, null, null,
                null, "jaeseongs95/veridger", null, null, null,
                Files.createDirectories(tempDir.resolve("root")), false, true));
        Files.createDirectories(plan.etc());

        assertThatThrownBy(() -> linuxPlatform(_ -> ok("")).installUpdater(plan, updater))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a value of a service file must not contain a control character or half of a surrogate pair");
        assertThat(plan.lib().resolve("veridger-updater.sh")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8358")
    @Test
    @DisplayName("updater metadata in a folder that the system lets nothing be written into is a failure with its cause, and the "
            + "earlier files stay")
    void reportsAFolderThatRefusesToBeWritten() throws IOException {
        InstallPlan plan = windowsPlan();
        SystemInstallPlatform platform = windowsPlatform(_ -> ok(""));
        Files.createDirectories(plan.lib());
        platform.writeUpdaterMetadata(plan, "18.0.0");

        try (Closeable _ = refusingWrites(plan.lib())) {
            assumeFalse(Files.isWritable(plan.lib()), "the process writes there anyway (a privileged user)");

            assertThatThrownBy(() -> platform.writeUpdaterMetadata(plan, "18.0.1")).isInstanceOf(IOException.class)
                    .hasMessage("failed to write updater metadata (.updater-java / .installed-version)")
                    .cause().isInstanceOf(IOException.class);
        }
        assertThat(plan.lib().resolve(".installed-version")).hasContent("18.0.0\n");
    }

    /** Takes the right to create files in the folder away, by its POSIX mode or else its ACL, until closed. */
    private static Closeable refusingWrites(Path folder) throws IOException {
        if (FileKind.of(folder) == FileKind.POSIX) {
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(folder);
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
            return () -> Files.setPosixFilePermissions(folder, before);
        }
        AclFileAttributeView acl = Objects.requireNonNull(Files.getFileAttributeView(folder, AclFileAttributeView.class));
        List<AclEntry> before = acl.getAcl();
        List<AclEntry> denied = new ArrayList<>(before);
        denied.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY)
                .setPrincipal(ProcessAccount.principal(folder.getFileSystem()))
                .setPermissions(AclEntryPermission.ADD_FILE, AclEntryPermission.ADD_SUBDIRECTORY).build());
        acl.setAcl(denied);
        return () -> acl.setAcl(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7496")
    @Test
    @DisplayName("updater metadata that the file system refuses to write is a failure with its cause: a folder in the place of a file, a file in the place of the folder")
    void reportsMetadataThatCannotBeWritten() throws IOException {
        InstallPlan plan = windowsPlan();
        SystemInstallPlatform platform = windowsPlatform(_ -> ok(""));
        for (String name : List.of(".updater-java", ".installed-version")) {
            Path taken = Files.createDirectories(plan.lib().resolve(name));
            createFile(taken.resolve("kept"), "kept");
            assertMetadataFails(platform, plan);
            assertThat(taken.resolve("kept")).hasContent("kept");
            Files.delete(taken.resolve("kept"));
            Files.delete(taken);
        }
        Files.delete(plan.lib().resolve(".updater-java"));
        Files.delete(plan.lib());
        createFile(plan.lib(), "a file");
        assertMetadataFails(platform, plan);
        assertThat(plan.lib()).hasContent("a file");
    }

    private static void assertMetadataFails(SystemInstallPlatform platform, InstallPlan plan) {
        assertThatThrownBy(() -> platform.writeUpdaterMetadata(plan, "18.0.0")).isInstanceOf(IOException.class)
                .hasMessage("failed to write updater metadata (.updater-java / .installed-version)")
                .cause().isInstanceOf(IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7497")
    @Test
    @DisplayName("a service that ran before is registered again under its account and started; a step that fails or hangs is reported and nothing is started")
    void restoresWindowsServicesStepByStep() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        String wrapper = createFile(plan.lib().resolve("acme.exe"), "wrapper").toString();
        String sc = tempDir.resolve("sys32").resolve("sc.exe").toString();
        // the account of the settings in place: they name none here, which is the account of an installation before virtual ones
        List<String> config = List.of(sc, "config", "acme", "obj=", DeployLayout.WINDOWS_SERVICE_ACCOUNT);
        List<List<String>> calls = new ArrayList<>();
        windowsPlatform(spec -> {
            calls.add(spec.arguments());
            return failed(spec.arguments().contains("uninstall") ? 1 : 0);
        }).restoreServices(plan, Set.of("acme"));
        assertThat(calls).containsExactly(List.of(wrapper, "uninstall"), List.of(wrapper, "install"), config,
                List.of(wrapper, "start"));

        for (String step : List.of("install", "config")) {
            String name = "install".equals(step) ? "acme.exe install" : "sc.exe config acme";
            assertRestoreStops(plan, step, new CommandResult(5, "access denied", "", false), name + " failed (exit 5):\naccess denied");
            assertRestoreStops(plan, step, new CommandResult(-1, "", "", true), name + " timed out");
        }
        Files.delete(Path.of(wrapper));
        assertRestoreStops(plan, "install", ok(""), "the service acme ran before, but its wrapper is missing: " + wrapper);
    }

    private void assertRestoreStops(InstallPlan plan, String step, CommandResult result, String message) throws IOException {
        List<String> started = new ArrayList<>();
        SystemInstallPlatform platform = windowsPlatform(spec -> {
            if (spec.arguments().contains("start")) {
                started.add(spec.arguments().getFirst());
            }
            return spec.arguments().contains(step) ? result : ok("");
        });
        assertThatThrownBy(() -> platform.restoreServices(plan, Set.of("acme"))).isInstanceOf(IOException.class).hasMessage(message);
        assertThat(started).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7498")
    @Test
    @DisplayName("a Linux restore that systemd refuses to reload is reported before a service is started")
    void reportsAFailedReloadOfARestore() throws IOException {
        InstallPlan plan = linuxPlan();
        List<String> steps = new ArrayList<>();
        SystemInstallPlatform platform = linuxPlatform(spec -> {
            steps.add(spec.arguments().get(1));
            return new CommandResult(1, "", "Access denied\n", false);
        });

        assertThatThrownBy(() -> platform.restoreServices(plan, Set.of("acme"))).isInstanceOf(IOException.class)
                .hasMessage("systemctl daemon-reload (restore) failed (exit 1):\nAccess denied");
        assertThat(steps).containsExactly("daemon-reload");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7499")
    @Test
    @DisplayName("a command of the installation that fails tells why with the end of its error output, and never with its standard output, which can hold a new token")
    void tellsWhyACommandFailed() throws IOException {
        InstallPlan plan = windowsPlan();
        String log = "line\n".repeat(StepOutput.MAX_LINES) + "\nDATABASE_VERSION_TOO_OLD: the server is PostgreSQL 16\u001B[0m\r\n";
        HostCommands commands = _ -> new CommandResult(1, "token: vdt_secret", log, false);
        SystemInstallStepRunner runner = stepRunner(commands, windowsPlatform(commands));

        assertThatThrownBy(() -> runner.tokenGenerateMcp(plan)).isInstanceOf(IOException.class)
                .hasMessage("token-generate ledger.mcp.token failed (exit 1):\n" + "line\n".repeat(StepOutput.MAX_LINES - 1)
                        + "DATABASE_VERSION_TOO_OLD: the server is PostgreSQL 16");
    }

    private static String windowsForm(Path path) {
        return path.toString().replace('/', '\\');
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7500")
    @Test
    @DisplayName("escapes XML special characters in Windows updater task XML and removes temp XML on failure")
    void escapesXmlAndCleansUpTaskXmlOnFailure() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        Path updater = createFile(jars.resolve("veridger-updater.cmd"), "@echo off\n");
        Path sys32 = Files.createDirectory(tempDir.resolve("sys32"));
        createFile(sys32.resolve("sc.exe"), "sc");
        createFile(sys32.resolve("schtasks.exe"), "schtasks");

        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, updater, null, root, false, true));

        List<Path> seenTaskXmlFiles = new ArrayList<>();
        List<byte[]> capturedXmlBytes = new ArrayList<>();
        SystemInstallPlatform platform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS,
                spec -> {
                    int xmlIndex = spec.arguments().indexOf("/xml");
                    Path xmlPath = Path.of(spec.arguments().get(xmlIndex + 1));
                    seenTaskXmlFiles.add(xmlPath);
                    capturedXmlBytes.add(Files.readAllBytes(xmlPath));
                    return new CommandResult(5, "", "access denied", false);
                },
                sys32, List.of(), NO_ACCESS);

        assertThatThrownBy(() -> platform.installUpdater(plan, updater))
                .isInstanceOf(IOException.class)
                .hasMessage("schtasks.exe /create VeridgerUpdater-acme failed (exit 5):\naccess denied");
        assertThat(seenTaskXmlFiles).singleElement().satisfies(xmlFile -> assertThat(Files.exists(xmlFile)).isFalse());
        byte[] xmlBytes = capturedXmlBytes.getFirst();
        String rawXml = StandardCharsets.UTF_16LE.decode(ByteBuffer.wrap(xmlBytes, 2, xmlBytes.length - 2)).toString();
        assertThat(rawXml).contains("&quot;--lib=");
        Document doc = parseSecureXml(xmlBytes);
        assertThat(elementText(doc, "ExecutionTimeLimit")).isEqualTo("PT7H");
        assertThat(elementText(doc, "Command"))
                .isEqualTo(plan.lib().resolve("veridger-updater.cmd").toString().replace('/', '\\'));
        assertThat(elementText(doc, "WorkingDirectory")).isEqualTo(plan.lib().toString().replace('/', '\\'));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7501")
    @Test
    @DisplayName("queries Windows running services via sc.exe STATE 4 and builds mcp-check hints")
    void queriesWindowsRunningServicesAndFormatsHints() throws IOException, InterruptedException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        Path sys32 = Files.createDirectory(tempDir.resolve("sys32"));
        createFile(sys32.resolve("sc.exe"), "sc");

        InstallPlan winPlan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Java/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, null, null, root, false, true));

        SystemInstallPlatform winPlatform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS,
                spec -> spec.arguments().contains("acme")
                        ? new CommandResult(0, "SERVICE_NAME: acme\n        STATE              : 4  RUNNING\n", "", false)
                        : new CommandResult(0, "SERVICE_NAME: acme-admin\n        STATE              : 1  STOPPED\n", "", false),
                sys32, List.of(), NO_ACCESS);

        Set<String> running = winPlatform.queryRunningServices(winPlan);
        assertThat(running).containsExactly("acme");
        assertThat(winPlatform.mcpCheckHint(winPlan))
                .contains(" \"--ledger.secrets.home=C:/ProgramData/acme/etc\" ")
                .contains("mcp-check --url=http://127.0.0.1:9123/mcp");

        InstallPlan linuxPlan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9123, 9223, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, false, true));
        SystemInstallPlatform linuxPlatform = new SystemInstallPlatform(
                InstallPlatform.Kind.LINUX, _ -> new CommandResult(0, "", "", false), null, List.of(), NO_ACCESS);
        assertThat(linuxPlatform.mcpCheckHint(linuxPlan))
                .contains("runuser -u acme -- /opt/jdk-25/bin/java", " -Duser.home=/var/lib/acme -jar ")
                .contains("--ledger.secrets.instance=acme mcp-check --url=http://127.0.0.1:9123/mcp");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7502")
    @Test
    @DisplayName("the state of a Windows service is read in any language of the system, an absent service is not running, and an unreadable state is a failure")
    void readsTheStateOfAWindowsServiceInAnyLanguage() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        String korean = """
                SERVICE_NAME: acme
                        종류               : 10  WIN32_OWN_PROCESS
                        상태               : 4  RUNNING
                                                (STOPPABLE, NOT_PAUSABLE)
                        WIN32_EXIT_CODE    : 0  (0x0)
                """.replace("\n", "\r\n");

        assertThat(windowsPlatform(spec -> isFor(spec, "acme") ? ok(korean) : failed(1060)).queryRunningServices(plan))
                .containsExactly("acme");
        assertThat(windowsPlatform(_ -> failed(1060)).queryRunningServices(plan)).isEmpty();

        SystemInstallPlatform refused = windowsPlatform(_ -> failed(5));
        SystemInstallPlatform slow = windowsPlatform(_ -> new CommandResult(-1, "", "", true));
        SystemInstallPlatform silent = windowsPlatform(_ -> ok("SERVICE_NAME: acme\r\n"));
        assertThatThrownBy(() -> refused.queryRunningServices(plan))
                .isInstanceOf(IOException.class).hasMessage("sc.exe query acme failed (exit 5)");
        assertThatThrownBy(() -> slow.queryRunningServices(plan))
                .isInstanceOf(IOException.class).hasMessage("sc.exe query acme timed out");
        assertThatThrownBy(() -> silent.queryRunningServices(plan))
                .isInstanceOf(IOException.class).hasMessage("sc.exe query acme names no state of the service");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8836")
    @Test
    @DisplayName("the installer stops the two Windows services side by side, and starts them side by side")
    void stopsAndStartsWindowsServicesSideBySide() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        createFile(plan.lib().resolve("acme.exe"), "wrapper");
        createFile(plan.lib().resolve("acme-admin.exe"), "wrapper");
        CountDownLatch stops = new CountDownLatch(2);

        windowsPlatform(spec -> {
            if (spec.arguments().contains("query")) {
                return ok("        STATE : 4  RUNNING\r\n");
            }
            stops.countDown();
            return stops.await(1, TimeUnit.MINUTES) ? ok("") : failed(1);
        }).stopServices(plan);

        assertThat(stops.getCount()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7503")
    @Test
    @DisplayName("Windows services that run or are between states are stopped, a failure of the stop is reported, and one without its wrapper is not passed over")
    void stopsWindowsServicesAndReportsFailures() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        Path wrapper = createFile(plan.lib().resolve("acme.exe"), "wrapper");
        List<List<String>> stops = new ArrayList<>();
        windowsPlatform(spec -> {
            if (!spec.arguments().contains("query")) {
                stops.add(spec.arguments());
                return ok("");
            }
            return ok(isFor(spec, "acme") ? "        STATE : 2  START_PENDING\r\n" : "        STATE : 1  STOPPED\r\n");
        }).stopServices(plan);
        assertThat(stops).containsExactly(List.of(wrapper.toString(), "stop", "/stopwait"));

        SystemInstallPlatform failing = windowsPlatform(spec -> spec.arguments().contains("query")
                ? ok("        STATE : 4  RUNNING\r\n") : failed(3));
        SystemInstallPlatform withoutWrapper = windowsPlatform(spec -> isFor(spec, "acme-admin")
                ? ok("        STATE : 4  RUNNING\r\n") : failed(1060));
        assertThatThrownBy(() -> failing.stopServices(plan))
                .isInstanceOf(IOException.class).hasMessage("acme.exe stop failed (exit 3)");
        assertThatThrownBy(() -> withoutWrapper.stopServices(plan))
                .isInstanceOf(IOException.class).hasMessageStartingWith("the service acme-admin runs, but its wrapper is missing: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7504")
    @Test
    @DisplayName("a service in a pending or paused state does not count as running and is stopped, and a word that is no state is a failure")
    void takesPendingAndPausedServicesForNeitherRunningNorStopped() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        createFile(plan.lib().resolve("acme.exe"), "wrapper");
        for (String word : List.of("START_PENDING", "STOP_PENDING", "CONTINUE_PENDING", "PAUSE_PENDING", "PAUSED")) {
            List<String> stopped = new ArrayList<>();
            SystemInstallPlatform platform = windowsPlatform(spec -> {
                if (!spec.arguments().contains("query")) {
                    stopped.add(spec.arguments().get(1));
                    return ok("");
                }
                return isFor(spec, "acme") ? ok("        STATE : 7  " + word + "\r\n") : failed(1060);
            });

            assertThat(platform.queryRunningServices(plan)).as(word).isEmpty();
            platform.stopServices(plan);
            assertThat(stopped).as(word).containsExactly("stop");
        }
        for (String word : List.of("ABSENT", "BETWEEN", "HALTED", "running")) {
            SystemInstallPlatform platform = windowsPlatform(_ -> ok("        STATE : 4  " + word + "\r\n"));
            assertThatThrownBy(() -> platform.queryRunningServices(plan))
                    .as(word).isInstanceOf(IOException.class).hasMessage("sc.exe query acme names no state of the service");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7505")
    @Test
    @DisplayName("each Linux service is stopped on its own: one that is not installed is passed over, any other failure is reported")
    void stopsLinuxServicesAndReportsFailures() throws IOException, InterruptedException {
        InstallPlan plan = linuxPlan();
        List<String> stopped = new ArrayList<>();
        linuxPlatform(spec -> {
            stopped.add(spec.arguments().getLast());
            return failed(isFor(spec, "acme") ? 5 : 0);
        }).stopServices(plan);
        assertThat(stopped).containsExactly("acme", "acme-admin");

        SystemInstallPlatform failing = linuxPlatform(spec -> failed(isFor(spec, "acme") ? 0 : 1));
        SystemInstallPlatform slow = linuxPlatform(_ -> new CommandResult(-1, "", "", true));
        assertThatThrownBy(() -> failing.stopServices(plan))
                .isInstanceOf(IOException.class).hasMessage("systemctl stop acme-admin failed (exit 1)");
        assertThatThrownBy(() -> slow.stopServices(plan))
                .isInstanceOf(IOException.class).hasMessage("systemctl stop acme timed out");
        assertThatThrownBy(() -> slow.queryRunningServices(plan))
                .isInstanceOf(IOException.class).hasMessage("systemctl is-active acme timed out");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7506")
    @Test
    @DisplayName("the Windows tools are those below SystemRoot, which must be an absolute path; Linux reads no such setting")
    void takesTheWindowsToolsFromSystemRoot() throws IOException {
        Path windows = Files.createDirectory(tempDir.resolve("Win dows"));
        Path sc = createFile(windows.resolve("System32").resolve("sc.exe"), "sc");
        MockEnvironment environment = new MockEnvironment().withProperty("SystemRoot", windows.toString());
        assertThat(SystemInstallPlatform.ofHost(InstallPlatform.Kind.WINDOWS, _ -> ok(""), environment, NO_ACCESS)
                .requireWindowsTool("sc.exe")).isEqualTo(sc);

        MockEnvironment missing = new MockEnvironment();
        assertThat(SystemInstallPlatform.ofHost(InstallPlatform.Kind.LINUX, _ -> ok(""), missing, NO_ACCESS).requiresServiceUser())
                .isTrue();
        for (String refused : List.of("", " ", "Windows", "..\\Windows")) {
            assertSystemRootRefused(new MockEnvironment().withProperty("SystemRoot", refused));
        }
        assertSystemRootRefused(missing);
    }

    private static void assertSystemRootRefused(MockEnvironment environment) {
        assertThatThrownBy(() -> SystemInstallPlatform.ofHost(InstallPlatform.Kind.WINDOWS, _ -> ok(""), environment, NO_ACCESS))
                .isInstanceOfSatisfying(FailureException.class,
                        refused -> assertThat(refused.arguments().getFirst()).contains("SystemRoot"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7507")
    @Test
    @DisplayName("a value of the Linux check command is quoted for the shell only when a character of it needs it")
    void quotesTheLinuxCheckCommand() {
        assertThat(SystemInstallPlatform.shellWord("/opt/jdk-25/bin/java")).isEqualTo("/opt/jdk-25/bin/java");
        assertThat(SystemInstallPlatform.shellWord("/opt/my jdk (25)/java")).isEqualTo("'/opt/my jdk (25)/java'");
        assertThat(SystemInstallPlatform.shellWord("a'b")).isEqualTo("'a'\\''b'");
        assertThat(SystemInstallPlatform.shellWord("")).isEqualTo("''");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8104")
    @Test
    @DisplayName("a temporary secret and its folder are neither overwritten nor deleted behind a link that has taken the place of the folder "
            + "above them")
    void cleansUpNothingBehindALink() throws IOException {
        Path outside = Files.createDirectories(tempDir.resolve("outside").resolve("private"));
        Path foreign = Files.writeString(outside.resolve("secret.tmp"), "foreign");
        Path link = tempDir.resolve("lib");
        DirectoryLinks.createDirectoryLink(link, tempDir.resolve("outside"));
        Path folder = link.resolve("private");

        assertThatThrownBy(() -> InstallFiles.wipeAndDelete(folder.resolve("secret.tmp"))).isInstanceOf(IOException.class)
                .hasMessageContaining("symbolic link or reparse point");
        assertThatThrownBy(() -> FolderRemoval.remove(folder)).isInstanceOf(IOException.class)
                .hasMessageContaining("symbolic link or reparse point");

        assertThat(foreign).hasContent("foreign");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7508")
    @Test
    @DisplayName("a file is never written below a linked folder, and no folder is made behind the link")
    void createsNoFolderBehindALink() throws IOException {
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Path link = tempDir.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);

        assertThatThrownBy(() -> createFile(link.resolve("new").resolve("file"), "x")).isInstanceOf(IOException.class);

        assertThat(outside).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7509")
    @Test
    @DisplayName("another file that takes the path of the new one before it gets the name is never installed")
    void aSwappedFileIsNeverInstalled() throws IOException {
        Path source = Files.writeString(tempDir.resolve("source.jar"), "jar");
        SwappedFile.assertNeverInstalled(tempDir, folder -> InstallFiles.writeAtomic(folder.resolve("written"),
                "text".getBytes(StandardCharsets.UTF_8)),
                () -> assertThat(tempDir.resolve("written")).hasContent("text"));
        SwappedFile.assertNeverInstalled(tempDir, folder -> InstallFiles.copyAtomic(source, folder.resolve("copied"),
                NewFileMode.WORLD_READABLE), () -> assertThat(tempDir.resolve("copied")).hasContent("jar"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7510")
    @Test
    @DisplayName("the backup gives an installed file its owner, its group and its mode back together with its content")
    void restoresAFileWithItsOwnerAndMode() throws IOException {
        InstallPlan plan = linuxPlan();
        createFile(plan.installedCliJar(), "previous");
        List<NewFile> copies = new ArrayList<>();
        IOException failure = new IOException("setup failed");
        try (InstallBackup backup = InstallBackup.capture(plan, (source, target, file) -> {
            copies.add(file);
            InstallFiles.copyAtomic(source, target, file);
        })) {
            createFile(plan.installedCliJar(), "next");
            backup.restore(failure);
        }
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(plan.installedCliJar()).hasContent("previous");
        NewFile expected = FileKind.of(tempDir) == FileKind.POSIX ? NewFile.like(PosixAccess.read(plan.installedCliJar()))
                : NewFile.of(NewFileMode.WORLD_READABLE);
        assertThat(copies).containsExactly(NewFile.of(NewFileMode.PRIVATE), expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7933")
    @Test
    @DisplayName("the server tool that a failed installation brought is taken away again, and the commands of the installation run from it only while it is there")
    void aFailedInstallationLeavesNoServerTool() throws IOException {
        InstallPlan plan = linuxPlan();
        createFile(plan.installedCliJar(), "previous");
        createFile(plan.stagedCliJar(), "next");
        IOException failure = new IOException("setup failed");
        try (InstallBackup backup = InstallBackup.capture(plan)) {
            Path tool = createFile(plan.lib().resolve(DeployLayout.SERVER_TOOL_JAR), "tool");
            assertThat(plan.installedServerCommands()).isEqualTo(tool);
            backup.restore(failure);
        }
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(plan.lib().resolve(DeployLayout.SERVER_TOOL_JAR)).doesNotExist();
        assertThat(plan.installedServerCommands()).isEqualTo(plan.installedCliJar());
        assertThat(plan.stagedServerCommands()).isEqualTo(plan.stagedCliJar());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8359")
    @Test
    @DisplayName("a folder or a link where the database password is stored is refused, and no command runs")
    void onlyARegularFileIsAStoredPassword() throws IOException {
        InstallPlan plan = windowsPlan();
        Files.createDirectories(plan.jdbcPasswordSecretFile());
        List<CommandSpec> calls = new ArrayList<>();
        HostCommands commands = spec -> {
            calls.add(spec);
            return ok("");
        };
        SystemInstallStepRunner runner = stepRunner(commands, windowsPlatform(commands));

        assertThatThrownBy(() -> runner.secretSetJdbcPassword(plan)).isInstanceOf(IOException.class)
                .hasMessageStartingWith("the stored secret is not a regular file: ");

        Files.delete(plan.jdbcPasswordSecretFile());
        DirectoryLinks.createDirectoryLink(plan.jdbcPasswordSecretFile(), Files.createDirectory(tempDir.resolve("other")));
        assertThatThrownBy(() -> runner.secretSetJdbcPassword(plan)).isInstanceOf(IOException.class);
        assertThat(calls).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8360")
    @Test
    @DisplayName("a step that fails or times out while the updater registration is removed is logged, and the next one still runs")
    void aFailedRemovalOfTheUpdaterIsLogged() throws IOException, InterruptedException {
        List<CommandSpec> calls = new ArrayList<>();
        SystemInstallPlatform linux = linuxPlatform(spec -> {
            calls.add(spec);
            return calls.size() == 1 ? failed(1) : new CommandResult(-1, "", "", true);
        });

        Logger logger = (Logger) LoggerFactory.getLogger(SystemInstallPlatform.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            linux.removeUpdaterRegistration(linuxPlan());
        } finally {
            logger.detachAppender(logged);
        }

        assertThat(calls).hasSize(2);
        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage).satisfiesExactly(
                first -> assertThat(first).contains("systemctl disable --now acme-updater.path failed (exit 1)"),
                second -> assertThat(second).contains("systemctl daemon-reload timed out"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8732")
    @Test
    @DisplayName("a first Windows installation registers both services without starting them under their virtual accounts, and "
            + "taking that back removes them")
    void virtualAccountsAreRegisteredBeforeTheFilesAreGiven() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        List<String> calls = new ArrayList<>();
        Set<String> registered = new HashSet<>();
        SystemInstallPlatform platform = windowsPlatform(serviceManager(calls, registered));

        AttachmentKeyRelocation.Reversal accounts = platform.ensureServiceUser(plan);

        assertThat(calls).filteredOn(call -> call.startsWith("create")).satisfiesExactly(
                mcp -> assertThat(mcp).startsWith("create acme ").endsWith("start= demand obj= NT SERVICE\\acme"),
                admin -> assertThat(admin).startsWith("create acme-admin ").endsWith("obj= NT SERVICE\\acme-admin"));
        accounts.run();
        assertThat(registered).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8733")
    @Test
    @DisplayName("the change of an installation to virtual accounts gives the files to them, and taking it back returns the "
            + "registered services to LocalService")
    void aChangeOfAccountsIsTakenBack() throws IOException, InterruptedException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        InstallPlan first = windowsPlan(root);
        Files.createDirectories(first.etc());
        Files.writeString(first.etc().resolve("application.yaml"),
                "# Rendered by `ledger-server-tool render-deploy` (deploy/install.sh).\n");
        InstallPlan plan = InstallOptions.buildPlan(windowsOptions(root, "virtual"));
        List<String> calls = new ArrayList<>();
        Set<String> registered = new HashSet<>(List.of("acme", "acme-admin"));
        List<InstalledServices> former = new ArrayList<>();
        SystemInstallPlatform platform = windowsPlatform(serviceManager(calls, registered), (_, _, accounts) -> {
            former.add(accounts);
            return () -> calls.add("access back");
        });

        platform.ensureServiceUser(plan).run();

        assertThat(former).extracting(InstalledServices::account).containsExactly(WindowsServiceAccount.LOCAL_SERVICE);
        assertThat(calls).filteredOn(call -> !call.startsWith("query")).containsExactly("access back",
                "config acme obj= NT AUTHORITY\\LocalService", "config acme-admin obj= NT AUTHORITY\\LocalService");
        assertThat(registered).containsExactlyInAnyOrder("acme", "acme-admin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8802")
    @Test
    @DisplayName("when taking the change of accounts back fails, the failure names the path that stayed as it was")
    void aFailedReversalNamesThePath() throws IOException, InterruptedException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        InstallPlan first = windowsPlan(root);
        Files.createDirectories(first.etc());
        Files.writeString(first.etc().resolve("application.yaml"),
                "# Rendered by `ledger-server-tool render-deploy` (deploy/install.sh).\n");
        InstallPlan plan = InstallOptions.buildPlan(windowsOptions(root, "virtual"));
        SystemInstallPlatform platform = windowsPlatform(serviceManager(new ArrayList<>(), new HashSet<>()),
                (_, _, _) -> () -> {
                    throw new IOException("not put back: C:/keys");
                });
        AttachmentKeyRelocation.Reversal reversal = platform.ensureServiceUser(plan);

        assertThatThrownBy(reversal::run).isInstanceOf(IOException.class).hasMessageContaining("not put back: C:/keys");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8734")
    @Test
    @DisplayName("without --service-account a new Windows installation gets virtual accounts and an installed one keeps its own")
    void theAccountWithoutTheOptionIsThatOfTheInstallation() throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        InstallPlan first = windowsPlan(root);
        assertThat(first.serviceAccount()).isEqualTo("virtual");
        assertThat(first.renderArguments()).contains("--service-account=virtual");
        Files.createDirectories(first.etc());
        Files.writeString(first.etc().resolve("application.yaml"),
                "# Rendered by `ledger-server-tool render-deploy` (deploy/install.sh).\n");

        assertThat(windowsPlan(root).serviceAccount()).isEqualTo("NT AUTHORITY\\LocalService");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8735")
    @Test
    @DisplayName("a second service that cannot be registered leaves the first one unregistered again")
    void aRegistrationThatFailsIsTakenBack() throws IOException {
        InstallPlan plan = windowsPlan();
        Set<String> registered = new HashSet<>();
        HostCommands manager = serviceManager(new ArrayList<>(), registered);
        SystemInstallPlatform platform = windowsPlatform(spec -> spec.arguments().contains("create")
                && spec.arguments().contains("acme-admin") ? new CommandResult(5, "", "denied", false) : manager.run(spec));

        assertThatThrownBy(() -> platform.ensureServiceUser(plan)).isInstanceOf(IOException.class)
                .hasMessageContaining("acme-admin");
        assertThat(registered).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8768")
    @Test
    @DisplayName("an interrupt while the services are registered leaves none that this run registered, and is passed on")
    void anInterruptedRegistrationIsTakenBack() throws IOException {
        InstallPlan plan = windowsPlan();
        Set<String> registered = new HashSet<>();
        HostCommands manager = serviceManager(new ArrayList<>(), registered);
        SystemInstallPlatform platform = windowsPlatform(spec -> {
            CommandResult result = manager.run(spec);
            // the interrupt arrives after the service was registered, before its tool is seen to end
            if (spec.arguments().contains("create") && spec.arguments().contains("acme-admin")) {
                throw new InterruptedException("stopped");
            }
            return result;
        });

        assertThatThrownBy(() -> platform.ensureServiceUser(plan)).isInstanceOf(InterruptedException.class);
        assertThat(registered).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8769")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("a change to virtual accounts that stopped before the settings said so is finished by a run without the option")
    void anUnfinishedChangeOfAccountsIsFinished() throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        // the virtual account of a service that every Windows has stands for the one of the MCP server
        InstallOptions options = windowsOptions(root, null, "trustedinstaller");
        Path home = root.resolve("C/ProgramData/trustedinstaller");
        Path etc = Files.createDirectories(home.resolve("etc"));
        Path lib = Files.createDirectories(home.resolve("lib"));
        Files.writeString(etc.resolve("application.yaml"),
                "# Rendered by `ledger-server-tool render-deploy` (deploy/install.sh).\n");
        assertThat(InstallOptions.buildPlan(options).serviceAccount()).isEqualTo("NT AUTHORITY\\LocalService");
        List<AclEntry> acl = new ArrayList<>(AclAccess.read(lib));
        acl.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPermissions(AclEntryPermission.READ_DATA)
                .setPrincipal(lib.getFileSystem().getUserPrincipalLookupService()
                        .lookupPrincipalByName("NT SERVICE\\TrustedInstaller"))
                .build());
        AclAccess.set(lib, acl);

        assertThat(InstallOptions.buildPlan(options).serviceAccount()).isEqualTo("virtual");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8771")
    @Test
    @DisplayName("an installation whose settings lost the line that says the installer wrote them keeps its account")
    void settingsWithoutTheMarkOfTheInstallerKeepTheAccount() throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("root"));
        Path etc = Files.createDirectories(windowsPlan(root).etc());
        Files.writeString(etc.resolve("application.yaml"), "ledger:\n  jdbc:\n    pool-size: 4\n");

        assertThat(windowsPlan(root).serviceAccount()).isEqualTo("NT AUTHORITY\\LocalService");
    }

    /** A service manager that knows the services of {@code registered}; every change of it is recorded. */
    private static HostCommands serviceManager(List<String> calls, Set<String> registered) {
        return spec -> {
            List<String> arguments = spec.arguments().subList(1, spec.arguments().size());
            calls.add(String.join(" ", arguments));
            String service = arguments.get(1);
            return switch (arguments.getFirst()) {
                case "query" -> registered.contains(service) ? ok("        STATE              : 1  STOPPED")
                        : new CommandResult(1060, "", "", false);
                case "create" -> {
                    registered.add(service);
                    yield ok("");
                }
                case "delete" -> {
                    registered.remove(service);
                    yield ok("");
                }
                default -> ok("");
            };
        };
    }

    private InstallPlan windowsPlan() throws IOException {
        return windowsPlan(Files.createDirectories(tempDir.resolve("root")));
    }

    private InstallPlan windowsPlan(Path root) throws IOException {
        return InstallOptions.buildPlan(windowsOptions(root, null));
    }

    private InstallOptions windowsOptions(Path root, @Nullable String serviceAccount) throws IOException {
        return windowsOptions(root, serviceAccount, "acme");
    }

    private InstallOptions windowsOptions(Path root, @Nullable String serviceAccount, String name) throws IOException {
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        return new InstallOptions(
                name, InstallPlatform.Kind.WINDOWS, "C:/ProgramData/" + name,
                "C:/Java/bin/java.exe", Files.createDirectories(tempDir.resolve("jars")), winsw,
                createFile(tempDir.resolve("pg.jar"), "drv"), "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", serviceAccount, null, null, root, false, true);
    }

    private InstallPlan linuxPlan() throws IOException {
        return InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                Files.createDirectories(tempDir.resolve("jars")), null, createFile(tempDir.resolve("pg.jar"), "drv"),
                "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9123, 9223, null, null,
                null, "jaeseongs95/veridger", null, null, null,
                Files.createDirectories(tempDir.resolve("root")), false, true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8809")
    @Test
    @DisplayName("Windows: both services are disabled by sc.exe and released to their start type; Linux runs no tool, as its stop "
            + "takes a restart that is due back")
    void holdsTheServicesOfWindowsOnly() throws Exception {
        List<List<String>> calls = new ArrayList<>();
        HostCommands commands = spec -> {
            calls.add(spec.arguments().subList(1, spec.arguments().size()));
            return ok("        START_TYPE         : 2   AUTO_START\n");
        };
        InstallPlan plan = linuxPlan();
        SystemInstallPlatform linux = linuxPlatform(commands);
        linux.holdServices(plan);
        linux.releaseServices(plan);
        assertThat(calls).isEmpty();

        SystemInstallPlatform windows = windowsPlatform(commands);
        windows.holdServices(plan);
        windows.releaseServices(plan);

        assertThat(calls).filteredOn(call -> "config".equals(call.getFirst())).containsExactly(
                List.of("config", "acme", "start=", "disabled"), List.of("config", "acme-admin", "start=", "disabled"),
                List.of("config", "acme", "start=", "auto"), List.of("config", "acme-admin", "start=", "auto"));
    }

    private SystemInstallPlatform windowsPlatform(HostCommands commands) throws IOException {
        return windowsPlatform(commands, NO_ACCESS);
    }

    private SystemInstallPlatform windowsPlatform(HostCommands commands, ServiceAccess access) throws IOException {
        Path system = Files.createDirectories(tempDir.resolve("sys32"));
        createFile(system.resolve("sc.exe"), "sc");
        return new SystemInstallPlatform(InstallPlatform.Kind.WINDOWS, commands, system, List.of(), access);
    }

    private SystemInstallPlatform linuxPlatform(HostCommands commands) throws IOException {
        Path bin = Files.createDirectories(tempDir.resolve("bin"));
        Path systemctl = createFile(bin.resolve("systemctl"), "systemctl");
        FileModes.apply(systemctl, "rwxr-xr-x");
        return new SystemInstallPlatform(InstallPlatform.Kind.LINUX, commands, null, List.of(bin), NO_ACCESS);
    }

    private static boolean isFor(CommandSpec spec, String service) {
        return service.equals(spec.arguments().getLast());
    }

    private static CommandResult ok(String stdout) {
        return new CommandResult(0, stdout, "", false);
    }

    private static CommandResult failed(int exitCode) {
        return new CommandResult(exitCode, "", "", false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7511")
    @Test
    @DisplayName("reads strict X.Y.Z Implementation-Version from JAR manifest and rejects missing or malformed ones")
    void readsManifestVersionStrictly() throws IOException {
        Path validJar = createJarWithVersion(tempDir.resolve("valid.jar"), "17.0.2");
        assertThat(InstallFiles.readManifestVersion(validJar)).isEqualTo("17.0.2");

        Path malformedJar = createJarWithVersion(tempDir.resolve("bad.jar"), "17.0.2-SNAPSHOT");
        assertThatThrownBy(() -> InstallFiles.readManifestVersion(malformedJar))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not X.Y.Z");

        Path missingJar = createJarWithVersion(tempDir.resolve("missing.jar"), null);
        assertThatThrownBy(() -> InstallFiles.readManifestVersion(missingJar))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no Implementation-Version");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7512")
    @Test
    @DisplayName("step runner strips sensitive env prefixes, avoids secrets on CLI, and cleans up stdin temp files")
    void stepRunnerSanitizesEnvAndCleansSecretTempFiles() throws IOException, InterruptedException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Java/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, null, null, root, true, true));
        Files.createDirectories(plan.lib());

        List<CommandSpec> specs = new ArrayList<>();
        List<Path> seenSecretFiles = new ArrayList<>();
        HostCommands commands = spec -> {
            specs.add(spec);
            if (spec.stdinFile() != null) {
                seenSecretFiles.add(spec.stdinFile());
                assertThat(Files.isRegularFile(spec.stdinFile())).isTrue();
            }
            return new CommandResult(0, "", "", false);
        };
        SecretInput fakeSecret = _ -> "top-secret-pw".toCharArray();
        SystemInstallPlatform platform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS, commands, tempDir.resolve("sys32"), List.of(), NO_ACCESS);
        SystemInstallStepRunner runner = new SystemInstallStepRunner(
                commands, platform, _ -> fakeSecret, () -> _ -> new HostUpdateHealthProbe.ProbeResult(true, "UP"),
                NO_WAITS,
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ofSeconds(5));

        runner.secretSetJdbcPassword(plan);

        assertThat(specs).singleElement().satisfies(spec -> {
            assertThat(spec.strippedEnvPrefixes())
                    .containsAll(CommandSpec.MIGRATION_STRIPPED_PREFIXES);
            // on Windows the step runs as the administrator, who reads nothing that the admin web writes
            assertThat(spec.environmentOverrides()).containsExactly(
                    Map.entry("LEDGER_SECRETS_DRIVER_STATE", plan.etc().resolve(".no-driver-state").toString()));
            assertThat(spec.arguments()).noneMatch(arg -> arg.contains("top-secret-pw"))
                    .contains("secret-set", "ledger.jdbc.password", "--if-absent", "--stdin");
        });
        assertThat(seenSecretFiles).singleElement().satisfies(file -> {
            assertThat(Files.exists(file)).isFalse();
            assertThat(Files.exists(file.getParent())).isFalse();
        });

        // When secret file already exists, no stdin file is created or consumed
        createFile(plan.jdbcPasswordSecretFile(), "existing");
        specs.clear();
        runner.secretSetJdbcPassword(plan);
        assertThat(specs).singleElement().satisfies(spec -> {
            assertThat(spec.stdinFile()).isNull();
            assertThat(spec.arguments()).doesNotContain("--stdin");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8767")
    @Test
    @DisplayName("the installer tells the commands that write the settings that a change of the accounts is its own")
    void theInstallerNamesItsOwnChangeOfTheAccounts() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        List<CommandSpec> specs = new ArrayList<>();
        HostCommands commands = spec -> {
            specs.add(spec);
            return ok("");
        };
        SystemInstallStepRunner runner = stepRunner(commands, windowsPlatform(commands));

        runner.renderDeployCheck(plan);
        runner.prepareHost(plan);

        assertThat(specs).hasSize(2).allSatisfy(spec ->
                assertThat(spec.arguments()).contains("--ledger.install.change-service-account=true"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8786")
    @Test
    @DisplayName("the warnings of prepare-host are what the step returns, not what it prints")
    void theStepReturnsTheWarningsOfPrepareHost() throws IOException, InterruptedException {
        InstallPlan plan = windowsPlan();
        HostCommands commands = _ -> new CommandResult(0, "Wrote a file", "left a folder", false);
        SystemInstallStepRunner runner = stepRunner(commands, windowsPlatform(commands));

        assertThat(runner.prepareHost(plan)).isEqualTo("left a folder");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8141")
    @Test
    @DisplayName("a clean-up that fails neither hides the failure of the command nor keeps the folder of the secret from being removed")
    void aFailedCleanUpHidesNothing() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Java/bin/java.exe", jars, createFile(tempDir.resolve("winsw.exe"), "w"),
                createFile(tempDir.resolve("pg.jar"), "drv"), "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, null, null, root, true, true));
        Files.createDirectories(plan.lib());

        IOException failed = new IOException("the command failed");
        assertThatThrownBy(() -> runnerWhoseCommand(secret -> {
            blockTheDeletion(secret);
            throw failed;
        }).secretSetJdbcPassword(plan)).isSameAs(failed);
        assertThat(failed.getSuppressed()).as("the file that could not be deleted").hasSize(1);
        assertThat(plan.lib()).as("the folder is removed all the same").isEmptyDirectory();

        assertThatThrownBy(() -> runnerWhoseCommand(InstallPlatformAndMetadataTest::blockTheDeletion).secretSetJdbcPassword(plan))
                .as("a clean-up that fails after a command that did not").isInstanceOf(IOException.class);
        assertThat(plan.lib()).isEmptyDirectory();
    }

    /** What a command does with the file of its secret. */
    @FunctionalInterface
    private interface SecretUse {
        void with(Path secret) throws IOException;
    }

    private SystemInstallStepRunner runnerWhoseCommand(SecretUse use) {
        HostCommands commands = spec -> {
            use.with(Objects.requireNonNull(spec.stdinFile()));
            return new CommandResult(0, "", "", false);
        };
        return new SystemInstallStepRunner(commands,
                new SystemInstallPlatform(InstallPlatform.Kind.WINDOWS, commands, tempDir.resolve("sys32"), List.of(), NO_ACCESS),
                _ -> _ -> "top-secret-pw".toCharArray(), () -> _ -> new HostUpdateHealthProbe.ProbeResult(true, "UP"),
                NO_WAITS,
                Clock.systemUTC(), SystemInstallStepRunner.DEFAULT_HEALTH_TIMEOUT);
    }

    /** Puts a folder that is not empty in the place of the file, which no deletion of a file removes. */
    private static void blockTheDeletion(Path secret) throws IOException {
        Files.delete(secret);
        Files.createFile(Files.createDirectory(secret).resolve("inside"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8105")
    @Test
    @RequiresPosixPermissions
    @DisplayName("a secret for a command that runs as the service account stays in a file, in a folder, of the installing account alone: the command gets it as its standard input")
    void theSecretOfAServiceCommandStaysWithTheInstaller() throws IOException, InterruptedException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        Path tools = Files.createDirectory(tempDir.resolve("tools"));
        FileModes.apply(createFile(tools.resolve("runuser"), "#!/bin/sh"), FileModes.PRIVATE_DIRECTORY);
        // there is no account of this name: a file could not be given to it either
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "no-such-account", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9123, 9223, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, true, true));
        Files.createDirectories(plan.lib());
        List<String> seen = new ArrayList<>();

        runnerThatLooksAtTheSecret(tools, seen).secretSetJdbcPassword(plan);

        assertThat(seen).containsExactly("rw-------", "rwx------");
        assertThat(plan.lib()).isEmptyDirectory();
    }

    /** The steps on a Linux host whose commands add the permissions of the file of their secret, and of its folder, to {@code seen}. */
    private SystemInstallStepRunner runnerThatLooksAtTheSecret(Path tools, List<String> seen) {
        HostCommands commands = spec -> {
            Path secret = Objects.requireNonNull(spec.stdinFile());
            for (Path path : List.of(secret, secret.getParent())) {
                assertThat(Files.getOwner(path)).isEqualTo(Files.getOwner(tempDir));
                seen.add(PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
            }
            assertThat(spec.arguments()).containsSequence("-u", "no-such-account", "--");
            return new CommandResult(0, "", "", false);
        };
        return new SystemInstallStepRunner(commands,
                new SystemInstallPlatform(InstallPlatform.Kind.LINUX, commands, null, List.of(tools), NO_ACCESS),
                _ -> _ -> "top-secret-pw".toCharArray(), () -> _ -> new HostUpdateHealthProbe.ProbeResult(true, "UP"),
                NO_WAITS,
                Clock.systemUTC(), SystemInstallStepRunner.DEFAULT_HEALTH_TIMEOUT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7513")
    @Test
    @DisplayName("step runner health check succeeds when endpoints report UP and fails on timeout")
    void stepRunnerHealthCheckBehavior() throws IOException, InterruptedException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "w");
        Path driver = createFile(tempDir.resolve("pg.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/acme",
                "C:/Java/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/acme", null,
                9123, 9223, null, null, null, "jaeseongs95/veridger", null, null, null, root, false, true));

        SystemInstallPlatform platform = new SystemInstallPlatform(
                InstallPlatform.Kind.WINDOWS, _ -> new CommandResult(0, "", "", false),
                tempDir.resolve("sys32"), List.of(), NO_ACCESS);
        List<Integer> probed = new ArrayList<>();
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        SystemInstallStepRunner healthy = new SystemInstallStepRunner(
                _ -> new CommandResult(0, "", "", false),
                platform,
                _ -> _ -> new char[0],
                () -> {
                    opened.incrementAndGet();
                    return new HostUpdateHealthProbe() {
                        @Override
                        public ProbeResult probe(int port) {
                            probed.add(port);
                            return new ProbeResult(probed.size() > 1, "HTTP 503");
                        }

                        @Override
                        public void close() {
                            closed.incrementAndGet();
                        }
                    };
                },
                NO_WAITS,
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ofSeconds(10));
        healthy.verifyHealth(plan);
        assertThat(probed).containsExactly(9123, 9123, 9223);
        assertThat(opened).as("one probe serves every question").hasValue(1);
        assertThat(closed).hasValue(1);

        SystemInstallStepRunner timedOut = new SystemInstallStepRunner(
                _ -> new CommandResult(0, "", "", false),
                platform,
                _ -> _ -> new char[0],
                () -> _ -> new HostUpdateHealthProbe.ProbeResult(false, "no answer (ConnectException)"),
                NO_WAITS,
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ZERO);
        assertThatThrownBy(() -> timedOut.verifyHealth(plan))
                .isInstanceOf(IOException.class)
                .hasMessage("MCP server at http://127.0.0.1:9123/healthz did not report UP before timeout: "
                        + "no answer (ConnectException)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7514")
    @Test
    @DisplayName("InstallCommand declares standalone metadata, options, and rejects extra operands")
    void installCommandRejectsExtraOperands() {
        InstallCommand command = installCommand();

        assertThat(command.name().cliName()).isEqualTo("install");
        assertThat(command.name().usageKey()).isEqualTo("usage.install");
        assertThat(command.name()).isEqualTo(ServerCommand.INSTALL);
        assertThat(ServerCommand.INSTALL.usesDatabase()).isFalse();
        assertThat(command.options()).containsAll(InstallOptions.NAMES);

        assertThatThrownBy(() -> CommandLines.run(command, List.of("unexpected"), new DefaultApplicationArguments("install", "unexpected"), Calls.silent()))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.TOO_MANY_ARGUMENTS);
    }

    /** The command on a host whose tools all succeed and whose standard input is empty. */
    private static InstallCommand installCommand() {
        RecordingOutput output = new RecordingOutput();
        Function<InstallPlatform.Kind, InstallWorkflow> workflows =
                kind -> {
                    SystemInstallPlatform platform = new SystemInstallPlatform(kind, _ -> ok(""), null, List.of(), NO_ACCESS);
                    return new InstallWorkflow(platform, stepRunner(_ -> ok(""), platform), output, InstallBackup::capture,
                            InstallFiles::readManifestVersion, new AttachmentKeyRelocation());
                };
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(InstallPrompts.class, output,
                    (Supplier<InputStream>) () -> new ByteArrayInputStream(new byte[0]), (BooleanSupplier) () -> false);
            context.registerBean(InstallCommand.class, PACKAGED_DEFAULTS, workflows);
            context.refresh();
            return context.getBean(InstallCommand.class);
        }
    }

    /** The steps of an installation that asks for no secret and checks no health. */
    private static SystemInstallStepRunner stepRunner(HostCommands commands, SystemInstallPlatform platform) {
        return new SystemInstallStepRunner(commands, platform,
                _ -> _ -> {
                    throw new AssertionError("a secret was asked for");
                },
                () -> _ -> {
                    throw new AssertionError("the health was checked");
                },
                NO_WAITS,
                Clock.systemUTC(), SystemInstallStepRunner.DEFAULT_HEALTH_TIMEOUT);
    }

    private static final InstallOptions.DefaultsSource PACKAGED_DEFAULTS = new InstallOptions.DefaultsSource() {
        @Override
        public String instanceName() {
            return "veridger";
        }

        @Override
        public int mcpPort() {
            return 8765;
        }

        @Override
        public int adminPort() {
            return 8865;
        }
    };

    private static Path createFile(Path target, String content) throws IOException {
        InstallFiles.writeAtomic(target, content.getBytes(StandardCharsets.UTF_8));
        return target;
    }

    private static Path createJarWithVersion(Path jarPath, @Nullable String version) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (version != null) {
            manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
        }
        try (OutputStream out = Files.newOutputStream(jarPath);
                JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.flush();
        }
        return jarPath;
    }

    private static Document parseSecureXml(byte[] xmlBytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        Document document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
        assertThat(document.getDoctype()).as("the task has no document type").isNull();
        return document;
    }

    private static String elementText(Document doc, String localName) {
        return doc.getElementsByTagNameNS("*", localName).item(0).getTextContent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7515")
    @Test
    @DisplayName("a port of the installation that another program listens on is refused by name, and free ports pass")
    void refusesAPortThatIsInUse() throws IOException {
        HostCommands commands = _ -> ok("");
        SystemInstallStepRunner runner = stepRunner(commands, linuxPlatform(commands));
        try (ServerSocket heldClaim = claimPortBelowTheEphemeralPorts();
                ServerSocket freeClaim = claimPortBelowTheEphemeralPorts()) {
            int held = heldClaim.getLocalPort() - 1;
            int free = freeClaim.getLocalPort() - 1;
            InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                    "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                    Files.createDirectories(tempDir.resolve("jars")), null, createFile(tempDir.resolve("pg.jar"), "drv"),
                    "org.postgresql.Driver", "ledger_owner", "ledger_app",
                    "jdbc:postgresql://127.0.0.1:5432/acme", null, free, held, null, null,
                    null, "jaeseongs95/veridger", null, null, null,
                    Files.createDirectories(tempDir.resolve("root")), false, true));

            try (ServerSocket _ = listen(held)) {
                assertThatThrownBy(() -> runner.requireFreePorts(plan)).isInstanceOf(IOException.class)
                        .hasMessage("port " + held + " (--admin-port) is in use by another program or reserved by the system");
            }
            assertThatCode(() -> runner.requireFreePorts(plan)).doesNotThrowAnyException();
        }
    }

    /**
     * Claims a port that no other program gets from the system and no other test chooses: the claim is the port after it, bound until
     * the caller closes it, the same way as the ports of the system tests are claimed. The claimed port is free at the time.
     */
    private static ServerSocket claimPortBelowTheEphemeralPorts() throws IOException {
        for (int port = 20_000; port < 32_000; port += 2) {
            ServerSocket claim;
            try {
                claim = listen(port + 1);
            } catch (BindException taken) {
                continue;
            }
            try (ServerSocket _ = listen(port)) {
                return claim;
            } catch (BindException taken) {
                claim.close();
            }
        }
        throw new IOException("no port of the loopback address is free below 32000");
    }

    private static ServerSocket listen(int port) throws IOException {
        return new ServerSocket(port, 1, InetAddress.getLoopbackAddress());
    }

    /** The waits of the product, none of them waited. */
    private static final Function<Duration, BackOff> NO_WAITS = ceiling -> () -> {
        BackOffExecution product = HealthPolling.waits(ceiling).start();
        return () -> product.nextBackOff() == BackOffExecution.STOP ? BackOffExecution.STOP : 0;
    };
}
