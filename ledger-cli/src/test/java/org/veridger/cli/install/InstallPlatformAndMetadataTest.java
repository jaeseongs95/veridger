// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.UsageException;
import org.veridger.cli.deploy.HostCommands;
import org.veridger.cli.deploy.HostCommands.CommandResult;
import org.veridger.cli.deploy.HostCommands.CommandSpec;
import org.veridger.cli.secret.SecretInput;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.files.FileModes;

class InstallPlatformAndMetadataTest {

    @TempDir
    Path tempDir;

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
                .contains("--name=acme --mcp-port=9765 --admin-port=9865 --repo=jaeseongs95/veridger")
                .contains("\"--java=/opt/jdk%%25/bin/java\"");
        assertThat(pathUnit).contains("PathExists=/etc/acme/update/request.properties")
                .contains("Unit=acme-updater.service");
        assertThat(SystemInstallPlatform.systemdQuote("a\\b\"c%d$e")).isEqualTo("\"a\\\\b\\\"c%%d$$e\"");
    }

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
                tempDir.resolve("sys32"), List.of());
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
                sys32, List.of());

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
        assertThat(elementText(doc, "Arguments")).isEqualTo("acme 9123 9223 jaeseongs95/veridger");
        assertThat(elementText(doc, "WorkingDirectory")).isEqualTo(plan.lib().toString().replace('/', '\\'));
        assertThat(Files.exists(plan.lib().resolve("veridger-updater.cmd"))).isTrue();
    }

    @Test
    @DisplayName("escapes XML special characters in Windows updater task XML and removes temp XML on failure")
    void escapesXmlAndCleansUpTaskXmlOnFailure() throws Exception {
        assertThat(SystemInstallPlatform.xmlEscape("a&b<c>d\"e'f"))
                .isEqualTo("a&amp;b&lt;c&gt;d&quot;e&apos;f");
        assertThatThrownBy(() -> SystemInstallPlatform.xmlEscape("bad\nvalue"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SystemInstallPlatform.xmlEscape("bad\u0000value"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SystemInstallPlatform.xmlEscape("bad\uD800value"))
                .isInstanceOf(IllegalArgumentException.class);

        Path root = Files.createDirectory(tempDir.resolve("dir&name'1"));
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
                sys32, List.of());

        assertThatThrownBy(() -> platform.installUpdater(plan, updater))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exit 5");
        assertThat(seenTaskXmlFiles).singleElement().satisfies(xmlFile -> assertThat(Files.exists(xmlFile)).isFalse());
        byte[] xmlBytes = capturedXmlBytes.getFirst();
        String rawXml = StandardCharsets.UTF_16LE.decode(ByteBuffer.wrap(xmlBytes, 2, xmlBytes.length - 2)).toString();
        assertThat(rawXml).contains("dir&amp;name&apos;1");
        Document doc = parseSecureXml(xmlBytes);
        assertThat(elementText(doc, "ExecutionTimeLimit")).isEqualTo("PT7H");
        assertThat(elementText(doc, "Command"))
                .isEqualTo(plan.lib().resolve("veridger-updater.cmd").toString().replace('/', '\\'));
        assertThat(elementText(doc, "WorkingDirectory")).isEqualTo(plan.lib().toString().replace('/', '\\'));
    }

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
                sys32, List.of());

        Set<String> running = winPlatform.queryRunningServices(winPlan);
        assertThat(running).containsExactly("acme");
        assertThat(winPlatform.mcpCheckHint(winPlan))
                .contains("--ledger.secrets.home=C:/ProgramData/acme/etc")
                .contains("mcp-check --url=http://127.0.0.1:9123/mcp");

        InstallPlan linuxPlan = InstallOptions.buildPlan(new InstallOptions(
                "acme", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/acme", null, 9123, 9223, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, false, true));
        SystemInstallPlatform linuxPlatform = new SystemInstallPlatform(
                InstallPlatform.Kind.LINUX, _ -> new CommandResult(0, "", "", false));
        assertThat(linuxPlatform.mcpCheckHint(linuxPlan))
                .contains("runuser -u acme -- /opt/jdk-25/bin/java")
                .contains("--ledger.secrets.instance=acme mcp-check --url=http://127.0.0.1:9123/mcp");
    }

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
                InstallPlatform.Kind.WINDOWS, commands, tempDir.resolve("sys32"), List.of());
        SystemInstallStepRunner runner = new SystemInstallStepRunner(
                commands, platform, _ -> fakeSecret, _ -> true,
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ofSeconds(5));

        runner.secretSetJdbcPassword(plan);

        assertThat(specs).singleElement().satisfies(spec -> {
            assertThat(spec.strippedEnvPrefixes())
                    .containsAll(CommandSpec.MIGRATION_STRIPPED_PREFIXES);
            assertThat(spec.environmentOverrides()).isEmpty();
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
                tempDir.resolve("sys32"), List.of());
        AtomicInteger probes = new AtomicInteger();
        SystemInstallStepRunner healthy = new SystemInstallStepRunner(
                _ -> new CommandResult(0, "", "", false),
                platform,
                _ -> _ -> new char[0],
                _ -> {
                    probes.incrementAndGet();
                    return true;
                },
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ofSeconds(10));
        healthy.verifyHealth(plan);
        assertThat(probes.get()).isEqualTo(2);

        SystemInstallStepRunner timedOut = new SystemInstallStepRunner(
                _ -> new CommandResult(0, "", "", false),
                platform,
                _ -> _ -> new char[0],
                _ -> false,
                Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC),
                Duration.ZERO);
        assertThatThrownBy(() -> timedOut.verifyHealth(plan))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("did not report UP before timeout");
    }

    @Test
    @DisplayName("InstallCommand declares standalone metadata, options, and rejects extra operands and secrets")
    void installCommandRejectsExtraOperandsAndSecrets() {
        RecordingOutput output = new RecordingOutput();
        InstallOptions.DefaultsSource defaults = new InstallOptions.DefaultsSource() {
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
        InstallCommand command = new InstallCommand(
                defaults,
                new InstallPrompts(output, () -> new java.io.ByteArrayInputStream(new byte[0]), () -> false),
                kind -> new InstallWorkflow(
                        new SystemInstallPlatform(kind, _ -> new CommandResult(0, "", "", false)),
                        new SystemInstallStepRunner(
                                _ -> new CommandResult(0, "", "", false),
                                new SystemInstallPlatform(kind, _ -> new CommandResult(0, "", "", false)),
                                () -> new java.io.ByteArrayInputStream(new byte[0])),
                        output));

        assertThat(command.name().cliName()).isEqualTo("install");
        assertThat(command.name().usageKey()).isEqualTo("usage.install");
        assertThat(command.name().usesDatabase()).isFalse();
        assertThat(command.options()).containsAll(InstallOptions.NAMES);

        assertThatThrownBy(() -> command.run(List.of("unexpected"), new DefaultApplicationArguments("install", "unexpected")))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.TOO_MANY_ARGUMENTS);

        assertThatThrownBy(() -> command.run(List.of(), new DefaultApplicationArguments(
                "--platform=linux", "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                "--driver-jar=" + tempDir.resolve("pg.jar"), "--driver-class=org.postgresql.Driver",
                "--owner-account=ledger_owner", "--app-account=ledger_app",
                "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/db?password=leak", "--non-interactive")))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.SECRET_ON_COMMAND_LINE);
    }

    private static Path createFile(Path target, String content) throws IOException {
        InstallFiles.writeAtomic(target, content.getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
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
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
    }

    private static String elementText(Document doc, String localName) {
        return doc.getElementsByTagNameNS("*", localName).item(0).getTextContent();
    }
}
