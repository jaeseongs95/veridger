// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.deploy.DeployLayout;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.files.FileModes;

class InstallWorkflowTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("fresh Linux install with automatic schema updates executes steps in exact order and emits tokens")
    void freshLinuxInstallExecutesExactOrder() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.LINUX);
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                Path.of("/usr/bin/pg_dump"), "jaeseongs95/veridger", null, null, "v17.0.2", root,
                true, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        List<String> events = new ArrayList<>();
        RecordingOutput output = new RecordingOutput();
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events);
        RecordingSteps steps = new RecordingSteps(events);
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2");

        workflow.execute(plan);

        assertThat(events).containsExactly(
                "verifyToolsAvailable",
                "renderDeployCheck",
                "queryRunningServices",
                "stopServices",
                "ensureServiceUser",
                "prepareHost",
                "secretSetJdbcPassword",
                "tokenGenerateAdmin",
                "tokenGenerateMcp",
                "driverRegister",
                "initAttachmentKey",
                "hostUpdateProvision",
                "setup:true",
                "installUpdater",
                "writeUpdaterMetadata:17.0.2",
                "writeSchemaUpdatesMarker",
                "registerAndStartServices",
                "verifyHealth");
        assertThat(output.info()).contains("ADMIN-TOKEN-ONCE")
                .contains("MCP-TOKEN-ONCE")
                .contains("install: done.");
    }

    @Test
    @DisplayName("fresh Windows install without pg-dump skips initAttachmentKey, provision, and schema marker")
    void freshWindowsInstallWithoutPgDump() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.WINDOWS);
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "winsw");
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/veridger",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/veridger", null,
                8765, 8865, null, null, null, "jaeseongs95/veridger", null, null, null, root,
                false, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        List<String> events = new ArrayList<>();
        RecordingOutput output = new RecordingOutput();
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.WINDOWS, Set.of(), events);
        RecordingSteps steps = new RecordingSteps(events);
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2");

        workflow.execute(plan);

        assertThat(events).containsExactly(
                "verifyToolsAvailable",
                "renderDeployCheck",
                "queryRunningServices",
                "stopServices",
                "ensureServiceUser",
                "prepareHost",
                "secretSetJdbcPassword",
                "tokenGenerateAdmin",
                "tokenGenerateMcp",
                "driverRegister",
                "setup:false",
                "installUpdater",
                "writeUpdaterMetadata:17.0.2",
                "registerAndStartServices",
                "verifyHealth");
    }

    @Test
    @DisplayName("failure during setup restores previous jars, config, metadata, and running services on upgrade")
    void upgradeFailureAtSetupRestoresPriorState() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.WINDOWS);
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "new-winsw");
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "new-drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/veridger",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/veridger", null,
                8765, 8865, null, null, null, "jaeseongs95/veridger", null, null, null, root,
                false, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        createFile(plan.installedCliJar(), "old-cli");
        createFile(plan.etc().resolve("application.yaml"), "old-app-yaml");
        createFile(plan.lib().resolve(".installed-version"), "17.0.0\n");
        createFile(plan.lib().resolve(".updater-java"), "C:/old/java.exe");
        createFile(plan.etc().resolve("local.yaml"), "keep-me");
        createFile(plan.jdbcPasswordSecretFile(), "secret-keep-me");

        List<String> events = new ArrayList<>();
        RecordingOutput output = new RecordingOutput();
        Set<String> running = new LinkedHashSet<>(List.of("veridger", "veridger-admin"));
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.WINDOWS, running, events);
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public void prepareHost(InstallPlan p) throws IOException {
                events.add("prepareHost");
                InstallFiles.writeAtomic(p.installedCliJar(), "new-cli".getBytes(StandardCharsets.UTF_8),
                        FileModes.WORLD_READABLE);
                InstallFiles.writeAtomic(p.etc().resolve("application.yaml"),
                        "new-app-yaml".getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
                InstallFiles.writeAtomic(p.lib().resolve(".installed-version"),
                        "17.0.2\n".getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
                InstallFiles.writeAtomic(p.etc().resolve("mcp.yaml"),
                        "new-mcp-yaml".getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
            }

            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws IOException {
                events.add("setup:" + useProvisionedOwnerPassword);
                throw new IOException("schema setup failed");
            }
        };
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2");

        assertThatThrownBy(() -> workflow.execute(plan))
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> {
                    FailureException failure = (FailureException) ex;
                    assertThat(failure.code()).isEqualTo(ErrorCode.HOST_UPDATE_FAILED);
                    assertThat(failure.arguments()).containsExactly("schema setup failed");
                });

        assertThat(Files.readString(plan.installedCliJar())).isEqualTo("old-cli");
        assertThat(Files.readString(plan.etc().resolve("application.yaml"))).isEqualTo("old-app-yaml");
        assertThat(Files.readString(plan.lib().resolve(".installed-version"))).isEqualTo("17.0.0\n");
        assertThat(Files.readString(plan.lib().resolve(".updater-java"))).isEqualTo("C:/old/java.exe");
        assertThat(Files.exists(plan.etc().resolve("mcp.yaml"))).isFalse();
        assertThat(Files.readString(plan.etc().resolve("local.yaml"))).isEqualTo("keep-me");
        assertThat(Files.readString(plan.jdbcPasswordSecretFile())).isEqualTo("secret-keep-me");
        assertThat(events).contains("restoreServices:[veridger, veridger-admin]");
        assertThat(events).doesNotContain("removeUpdaterRegistration");
    }

    @Test
    @DisplayName("failure at writeUpdaterMetadata removes newly registered updater and restores prior files")
    void failureAtUpdaterMetadataRemovesUpdaterAndRestores() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.LINUX);
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, false, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        List<String> events = new ArrayList<>();
        RecordingOutput output = new RecordingOutput();
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events) {
            @Override
            public void writeUpdaterMetadata(InstallPlan p, String installedVersion) throws IOException {
                events.add("writeUpdaterMetadata:" + installedVersion);
                throw new IOException("failed to write updater metadata (.updater-java / .installed-version)");
            }
        };
        RecordingSteps steps = new RecordingSteps(events);
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2");

        assertThatThrownBy(() -> workflow.execute(plan))
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> {
                    FailureException failure = (FailureException) ex;
                    assertThat(failure.code()).isEqualTo(ErrorCode.HOST_UPDATE_FAILED);
                    assertThat(failure.arguments().getFirst()).contains("failed to write updater metadata");
                });

        assertThat(events).contains("removeUpdaterRegistration", "restoreServices:[veridger]");
    }

    @Test
    @DisplayName("failure at prepareHost, service start, and health check all restore prior state")
    void failuresAtPrepareHostStartAndHealthRestoreState() throws IOException {
        for (String stage : List.of("prepareHost", "start", "health")) {
            Path caseDir = Files.createDirectory(tempDir.resolve("case-" + stage));
            Path root = Files.createDirectory(caseDir.resolve("root"));
            Path jars = createStagedJars(caseDir.resolve("jars"), InstallPlatform.Kind.LINUX);
            Path driver = createFile(caseDir.resolve("postgresql.jar"), "drv");
            InstallOptions options = new InstallOptions(
                    "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                    jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                    "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                    null, "jaeseongs95/veridger", null, null, null, root, false, true);
            InstallPlan plan = InstallOptions.buildPlan(options);
            createFile(plan.installedCliJar(), "previous-cli");

            List<String> events = new ArrayList<>();
            RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events) {
                @Override
                public void registerAndStartServices(InstallPlan p) throws IOException {
                    events.add("registerAndStartServices");
                    if ("start".equals(stage)) {
                        throw new IOException("start boom");
                    }
                }
            };
            RecordingSteps steps = new RecordingSteps(events) {
                @Override
                public void prepareHost(InstallPlan p) throws IOException {
                    events.add("prepareHost");
                    InstallFiles.writeAtomic(p.installedCliJar(), "updated-cli".getBytes(StandardCharsets.UTF_8),
                            FileModes.WORLD_READABLE);
                    if ("prepareHost".equals(stage)) {
                        throw new IOException("prepareHost boom");
                    }
                }

                @Override
                public void verifyHealth(InstallPlan p) throws IOException {
                    events.add("verifyHealth");
                    if ("health".equals(stage)) {
                        throw new IOException("health boom");
                    }
                }
            };
            InstallWorkflow workflow = new InstallWorkflow(
                    platform, steps, new RecordingOutput(), InstallBackup::capture, _ -> "17.0.2");

            assertThatThrownBy(() -> workflow.execute(plan))
                    .isInstanceOf(FailureException.class)
                    .satisfies(ex -> assertThat(((FailureException) ex).arguments().getFirst()).contains(stage + " boom"));

            assertThat(Files.readString(plan.installedCliJar())).isEqualTo("previous-cli");
            assertThat(events).contains("restoreServices:[veridger]");
        }
    }

    @Test
    @DisplayName("interruption during setup preserves interrupt flag, rolls back, and throws HOST_UPDATE_INTERRUPTED")
    void interruptionPreservesFlagAndRollsBack() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.LINUX);
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                null, "jaeseongs95/veridger", null, null, null, root, false, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        List<String> events = new ArrayList<>();
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events);
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws InterruptedException {
                events.add("setup");
                throw new InterruptedException("cancelled");
            }
        };
        InstallWorkflow workflow = new InstallWorkflow(
                platform, steps, new RecordingOutput(), InstallBackup::capture, _ -> "17.0.2");

        try {
            assertThatThrownBy(() -> workflow.execute(plan))
                    .isInstanceOf(FailureException.class)
                    .extracting(ex -> ((FailureException) ex).code())
                    .isEqualTo(ErrorCode.HOST_UPDATE_INTERRUPTED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(events).contains("restoreServices:[veridger]");
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
    }

    @Test
    @DisplayName("refuses automatic schema updates when host updater script is absent")
    void refusesPgDumpWithoutUpdaterScript() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = Files.createDirectory(tempDir.resolve("jars"));
        createFile(jars.resolve(DeployLayout.CLI_JAR), "cli");
        createFile(jars.resolve(DeployLayout.MCP_JAR), "mcp");
        createFile(jars.resolve(DeployLayout.ADMIN_JAR), "admin");
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallOptions options = new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                Path.of("/usr/bin/pg_dump"), "jaeseongs95/veridger", null, null, null, root, false, true);
        InstallPlan plan = InstallOptions.buildPlan(options);

        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = new InstallWorkflow(
                new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events),
                new RecordingSteps(events), new RecordingOutput(), InstallBackup::capture, _ -> "17.0.2");

        assertThatThrownBy(() -> workflow.execute(plan))
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> assertThat(((FailureException) ex).arguments().getFirst())
                        .contains("host updater script is required"));
    }

    private static Path createStagedJars(Path dir, InstallPlatform.Kind kind) throws IOException {
        Files.createDirectories(dir);
        createFile(dir.resolve(DeployLayout.CLI_JAR), "cli");
        createFile(dir.resolve(DeployLayout.MCP_JAR), "mcp");
        createFile(dir.resolve(DeployLayout.ADMIN_JAR), "admin");
        createFile(dir.resolve(kind.updaterFileName()), "updater");
        return dir;
    }

    private static Path createFile(Path target, String content) throws IOException {
        InstallFiles.writeAtomic(target, content.getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
        return target;
    }

    private static class RecordingPlatform implements InstallPlatform {

        private final Kind kind;
        private final Set<String> running;
        private final List<String> events;

        RecordingPlatform(Kind kind, Set<String> running, List<String> events) {
            this.kind = kind;
            this.running = running;
            this.events = events;
        }

        @Override
        public Kind kind() {
            return kind;
        }

        @Override
        public boolean requiresServiceUser() {
            return kind == Kind.LINUX;
        }

        @Override
        public boolean initializesAttachmentKeyAsInstaller() {
            return kind == Kind.LINUX;
        }

        @Override
        public Set<String> queryRunningServices(InstallPlan plan) {
            events.add("queryRunningServices");
            return running;
        }

        @Override
        public void stopServices(InstallPlan plan) {
            events.add("stopServices");
        }

        @Override
        public void ensureServiceUser(InstallPlan plan) {
            events.add("ensureServiceUser");
        }

        @Override
        public void installUpdater(InstallPlan plan, Path updaterSource) {
            events.add("installUpdater");
        }

        @Override
        public void writeUpdaterMetadata(InstallPlan plan, String installedVersion) throws IOException {
            events.add("writeUpdaterMetadata:" + installedVersion);
        }

        @Override
        public void writeSchemaUpdatesMarker(InstallPlan plan) {
            events.add("writeSchemaUpdatesMarker");
        }

        @Override
        public void registerAndStartServices(InstallPlan plan) throws IOException {
            events.add("registerAndStartServices");
        }

        @Override
        public void restoreServices(InstallPlan plan, Set<String> previouslyRunning) {
            events.add("restoreServices:" + previouslyRunning);
        }

        @Override
        public void removeUpdaterRegistration(InstallPlan plan) {
            events.add("removeUpdaterRegistration");
        }

        @Override
        public void verifyToolsAvailable(InstallPlan plan) {
            events.add("verifyToolsAvailable");
        }

        @Override
        public String mcpCheckHint(InstallPlan plan) {
            return "mcp-check --url=http://127.0.0.1:" + plan.mcpPort() + "/mcp";
        }
    }

    private static class RecordingSteps implements InstallStepRunner {

        private final List<String> events;

        RecordingSteps(List<String> events) {
            this.events = events;
        }

        @Override
        public void renderDeployCheck(InstallPlan plan) {
            events.add("renderDeployCheck");
        }

        @Override
        public void prepareHost(InstallPlan plan) throws IOException {
            events.add("prepareHost");
        }

        @Override
        public void secretSetJdbcPassword(InstallPlan plan) {
            events.add("secretSetJdbcPassword");
        }

        @Override
        public String tokenGenerateAdmin(InstallPlan plan) {
            events.add("tokenGenerateAdmin");
            return "Token ledger.admin.token: ADMIN-TOKEN-ONCE";
        }

        @Override
        public String tokenGenerateMcp(InstallPlan plan) {
            events.add("tokenGenerateMcp");
            return "Token ledger.mcp.token: MCP-TOKEN-ONCE";
        }

        @Override
        public String driverRegister(InstallPlan plan) {
            events.add("driverRegister");
            return "Registered driver.";
        }

        @Override
        public void initAttachmentKey(InstallPlan plan) {
            events.add("initAttachmentKey");
        }

        @Override
        public void hostUpdateProvision(InstallPlan plan) {
            events.add("hostUpdateProvision");
        }

        @Override
        public void setup(InstallPlan plan, boolean useProvisionedOwnerPassword)
                throws IOException, InterruptedException {
            events.add("setup:" + useProvisionedOwnerPassword);
        }

        @Override
        public void verifyHealth(InstallPlan plan) throws IOException {
            events.add("verifyHealth");
        }
    }
}
