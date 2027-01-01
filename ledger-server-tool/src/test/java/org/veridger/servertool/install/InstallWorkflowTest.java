// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.RequiredArgsConstructor;
import org.assertj.core.api.AbstractThrowableAssert;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.AotStart;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.DeployLayout;

@VeridgerKind("UNIT")
class InstallWorkflowTest {

    private static final List<String> INSTALLED_JARS =
            List.of(DeployLayout.CLI_JAR, DeployLayout.MCP_JAR, DeployLayout.ADMIN_JAR);

    @TempDir
    Path tempDir;

    private final RecordingOutput output = new RecordingOutput();

    /** The installation fails, and never says that it is done. */
    private AbstractThrowableAssert<?, ? extends Throwable> assertThatInstallFails(InstallWorkflow workflow, InstallPlan plan) {
        Throwable failure = catchThrowable(() -> workflow.execute(plan));
        assertThat(output.info()).doesNotContain("install: done");
        return assertThat(failure);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7516")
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
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events);
        RecordingSteps steps = new RecordingSteps(events);
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());

        workflow.execute(plan);

        assertThat(events).containsExactly(
                "verifyToolsAvailable",
                "renderDeployCheck",
                "queryRunningServices",
                "holdServices",
                "stopServices",
                "requireFreePorts",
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
                "verifyHealth",
                "endHold",
                "buildAotCaches",
                "removeUnusedAotCaches");
        assertThat(output.info()).contains("ADMIN-TOKEN-ONCE")
                .contains("MCP-TOKEN-ONCE")
                .contains("install: done.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7517")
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
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.WINDOWS, Set.of(), events);
        RecordingSteps steps = new RecordingSteps(events);
        InstallWorkflow workflow = new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());

        workflow.execute(plan);

        assertThat(events).containsExactly(
                "verifyToolsAvailable",
                "renderDeployCheck",
                "queryRunningServices",
                "holdServices",
                "stopServices",
                "requireFreePorts",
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
                "verifyHealth",
                "endHold",
                "buildAotCaches",
                "removeUnusedAotCaches");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8785")
    @Test
    @DisplayName("what prepare-host warns about is told by the installation")
    void theWarningsOfPrepareHostAreTold() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events),
                new RecordingSteps(events) {
                    @Override
                    public String prepareHost(InstallPlan p) throws IOException {
                        super.prepareHost(p);
                        return "a folder was left as it was\n";
                    }
                });

        workflow.execute(plan);

        assertThat(output.warnings()).contains("a folder was left as it was");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7518")
    @Test
    @DisplayName("failure during setup of an upgrade without a new schema file restores previous jars, config, metadata, and "
            + "running services")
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

        releaseCli(plan.stagedCliJar(), "new", 1);
        byte[] previousCli = Files.readAllBytes(releaseCli(plan.installedCliJar(), "old", 1));
        createFile(plan.etc().resolve("application.yaml"), "old-app-yaml");
        createFile(plan.lib().resolve(".installed-version"), "17.0.0\n");
        createFile(plan.lib().resolve(".updater-java"), "C:/old/java.exe");
        createFile(plan.etc().resolve("local.yaml"), "keep-me");
        createFile(plan.jdbcPasswordSecretFile(), "secret-keep-me");

        List<String> events = new ArrayList<>();
        Set<String> running = new LinkedHashSet<>(List.of("veridger", "veridger-admin"));
        InstallWorkflow workflow = workflow(new RecordingPlatform(InstallPlatform.Kind.WINDOWS, running, events),
                stepsWhoseSetupFails(events));

        assertThatInstallFails(workflow, plan)
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> {
                    FailureException failure = (FailureException) ex;
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.HOST_UPDATE_FAILED);
                    assertThat(failure.arguments()).containsExactly("schema setup failed");
                });

        assertThat(plan.installedCliJar()).hasBinaryContent(previousCli);
        assertThat(Files.readString(plan.etc().resolve("application.yaml"))).isEqualTo("old-app-yaml");
        assertThat(Files.readString(plan.lib().resolve(".installed-version"))).isEqualTo("17.0.0\n");
        assertThat(Files.readString(plan.lib().resolve(".updater-java"))).isEqualTo("C:/old/java.exe");
        assertThat(Files.exists(plan.etc().resolve("mcp.yaml"))).isFalse();
        assertThat(Files.readString(plan.etc().resolve("local.yaml"))).isEqualTo("keep-me");
        assertThat(Files.readString(plan.jdbcPasswordSecretFile())).isEqualTo("secret-keep-me");
        assertThat(events).contains("restoreServices:[veridger, veridger-admin]");
        assertThat(events).doesNotContain("removeUpdaterRegistration");
    }

    /** The workflow under test, for release JARs of 17.0.2. */
    private InstallWorkflow workflow(InstallPlatform platform, InstallStepRunner steps) {
        return new InstallWorkflow(platform, steps, output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());
    }

    /** Steps that replace files of the installation and then fail in the setup of the schema. */
    private static RecordingSteps stepsWhoseSetupFails(List<String> events) {
        return new RecordingSteps(events) {
            @Override
            public String prepareHost(InstallPlan p) throws IOException {
                events.add("prepareHost");
                InstallFiles.writeAtomic(p.installedCliJar(), "new-cli".getBytes(StandardCharsets.UTF_8));
                InstallFiles.writeAtomic(p.etc().resolve("application.yaml"),
                        "new-app-yaml".getBytes(StandardCharsets.UTF_8));
                InstallFiles.writeAtomic(p.lib().resolve(".installed-version"),
                        "17.0.2\n".getBytes(StandardCharsets.UTF_8));
                InstallFiles.writeAtomic(p.etc().resolve("mcp.yaml"),
                        "new-mcp-yaml".getBytes(StandardCharsets.UTF_8));
                return "";
            }

            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws IOException {
                events.add("setup:" + useProvisionedOwnerPassword);
                throw new IOException("schema setup failed");
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7851")
    @Test
    @DisplayName("an upgrade that fails after it registered another JDBC driver puts the registration of the previous one back")
    void aFailedUpgradePutsTheDriverRegistrationBack() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        Path registration = plan.etc().resolve("driver-state").resolve("jdbc-driver.yaml");
        createFile(registration, "previous driver");
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events),
                stepsWhoseSetupFailsAfterRegistering(registration, events));

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class);

        assertThat(events).containsSubsequence("driverRegister", "setup:false", "restoreServices:[veridger]");
        assertThat(registration).as("the registration that the restored services read").hasContent("previous driver");
    }

    /** Steps that write the registration of the new driver, as {@code driver-register} does, and then fail in the setup. */
    private static RecordingSteps stepsWhoseSetupFailsAfterRegistering(Path registration, List<String> events) {
        return new RecordingSteps(events) {
            @Override
            public String driverRegister(InstallPlan p) throws IOException {
                createFile(registration, "new driver");
                return super.driverRegister(p);
            }

            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws IOException {
                events.add("setup:" + useProvisionedOwnerPassword);
                throw new IOException("schema setup failed");
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7519")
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
        releaseCli(plan.stagedCliJar(), "new", 1);
        byte[] previousCli = Files.readAllBytes(releaseCli(plan.installedCliJar(), "old", 1));

        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(platformWhoseMetadataFails(events), new RecordingSteps(events));

        assertThatInstallFails(workflow, plan)
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> {
                    FailureException failure = (FailureException) ex;
                    assertThat(failure.code()).isEqualTo(ServerErrorCode.HOST_UPDATE_FAILED);
                    assertThat(failure.arguments().getFirst()).contains("failed to write updater metadata");
                });

        assertThat(events).contains("removeUpdaterRegistration", "restoreServices:[veridger]");
        assertThat(plan.installedCliJar()).hasBinaryContent(previousCli);
    }

    private static RecordingPlatform platformWhoseMetadataFails(List<String> events) {
        return new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events) {
            @Override
            public void writeUpdaterMetadata(InstallPlan p, String installedVersion) throws IOException {
                events.add("writeUpdaterMetadata:" + installedVersion);
                throw new IOException("failed to write updater metadata (.updater-java / .installed-version)");
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7520")
    @Test
    @DisplayName("failure at prepareHost, service start, and health check of an upgrade without a new schema file all restore "
            + "prior state")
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
            releaseCli(plan.stagedCliJar(), "new", 1);
            byte[] previousCli = Files.readAllBytes(releaseCli(plan.installedCliJar(), "old", 1));

            List<String> events = new ArrayList<>();
            InstallWorkflow workflow = workflow(platformFailingAt(stage, events), stepsFailingAt(stage, events));

            assertThatInstallFails(workflow, plan)
                    .isInstanceOf(FailureException.class)
                    .satisfies(ex -> assertThat(((FailureException) ex).arguments().getFirst()).contains(stage + " boom"));

            assertThat(plan.installedCliJar()).hasBinaryContent(previousCli);
            assertThat(events).contains("restoreServices:[veridger]");
            // services that were started run from the new files: they are stopped before the old files are put back
            assertThat(events.stream().filter("stopServices"::equals).count())
                    .isEqualTo("prepareHost".equals(stage) ? 1 : 2);
            if (!"prepareHost".equals(stage)) {
                assertThat(events.lastIndexOf("stopServices")).isGreaterThan(events.indexOf("registerAndStartServices"));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7864")
    @ParameterizedTest
    @ValueSource(strings = {"setup", "start", "health"})
    @DisplayName("an upgrade with a new schema file that fails from its setup on keeps the new program, leaves the services "
            + "stopped, and tells the operator to install again or to restore the backup")
    void anUpgradeThatMayHaveRaisedTheSchemaIsNotPutBack(String stage) throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 2);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(platformFailingAt(stage, events), stepsFailingAt(stage, events));

        assertThatInstallFails(workflow, plan).isInstanceOfSatisfying(FailureException.class,
                failure -> assertThat(failure.arguments().getFirst()).contains(stage + " boom"));

        assertThat(plan.installedCliJar()).as("the program that stays").hasContent("updated-cli");
        assertThat(events).noneMatch(event -> event.startsWith("restoreServices"));
        assertThat(events.lastIndexOf("stopServices")).as("the last thing done to the services")
                .isGreaterThan(events.indexOf("registerAndStartServices"));
        assertThat(output.warnings()).singleElement().asString()
                .contains("install again with the same options").contains("restore the backup");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8804")
    @Test
    @DisplayName("the services are kept from starting before each stop, also the one that takes new services back, and get their "
            + "start type again after the previous ones are restored")
    void theServicesAreHeldWhileTheFilesChange() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(platformFailingAt("start", events), stepsFailingAt("start", events));

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class);

        assertThat(events.stream().filter(event -> event.endsWith("Services") || event.startsWith("restoreServices")))
                .containsExactly("queryRunningServices", "holdServices", "stopServices", "registerAndStartServices",
                        "holdServices", "stopServices", "restoreServices:[veridger]", "releaseServices");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8805")
    @Test
    @DisplayName("a run that is interrupted gives the services their start type again, and a start type that cannot be put back "
            + "is told")
    void theStartTypesArePutBackAfterAnInterruptAndAFailureIsTold() throws IOException {
        InstallPlan plan = linuxPlan(null);
        List<String> events = new ArrayList<>();
        List<Boolean> interruptedAtRelease = new ArrayList<>();
        RecordingPlatform platform = new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events) {
            @Override
            public void stopServices(InstallPlan p) throws InterruptedException {
                throw new InterruptedException("stopped by the operator");
            }

            @Override
            public void releaseServices(InstallPlan p) throws IOException {
                interruptedAtRelease.add(Thread.currentThread().isInterrupted());
                throw new IOException("sc.exe config veridger start= auto failed");
            }
        };
        InstallWorkflow workflow = workflow(platform, new RecordingSteps(events));

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class);

        assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
        assertThat(interruptedAtRelease).containsExactly(false);
        assertThat(output.warnings()).singleElement().asString().contains("may be left disabled")
                .contains("start= auto failed");
    }

    private static RecordingPlatform platformFailingAt(String stage, List<String> events) {
        return new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events) {
            @Override
            public void registerAndStartServices(InstallPlan p) throws IOException {
                events.add("registerAndStartServices");
                if ("start".equals(stage)) {
                    throw new IOException("start boom");
                }
            }
        };
    }

    private static RecordingSteps stepsFailingAt(String stage, List<String> events) {
        return new RecordingSteps(events) {
            @Override
            public String prepareHost(InstallPlan p) throws IOException {
                events.add("prepareHost");
                InstallFiles.writeAtomic(p.installedCliJar(), "updated-cli".getBytes(StandardCharsets.UTF_8));
                if ("prepareHost".equals(stage)) {
                    throw new IOException("prepareHost boom");
                }
                return "";
            }

            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws IOException {
                events.add("setup");
                if ("setup".equals(stage)) {
                    throw new IOException("setup boom");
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8731")
    @ParameterizedTest
    @ValueSource(strings = {"prepareHost", "setup", "start", "health"})
    @DisplayName("a failure at any step after the accounts were prepared puts the accounts back, then restores the services")
    void aFailurePutsTheAccountsBackBeforeTheServices(String stage) throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(platformFailingAt(stage, events), stepsFailingAt(stage, events));

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class);

        assertThat(events).containsSubsequence("ensureServiceUser", "restoreAccounts", "restoreServices:[veridger]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8803")
    @Test
    @DisplayName("an installation whose services do not become healthy fails with where their logs are")
    void anUnhealthyInstallationNamesTheLogs() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(platformFailingAt("health", events), stepsFailingAt("health", events));

        assertThatInstallFails(workflow, plan).isInstanceOfSatisfying(FailureException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ServerErrorCode.INSTALL_SERVICES_UNHEALTHY);
            assertThat(failure.arguments()).containsExactly("health boom",
                    "journalctl -u " + plan.mcpServiceName() + " -u " + plan.adminServiceName());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8755")
    @Test
    @DisplayName("the caches are made after the services run and are healthy, and one that cannot be made is warned of in one line")
    void aFailedCacheDoesNotFailTheInstallation() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events),
                new RecordingSteps(events) {
                    @Override
                    public List<AotStart.Uncached> buildAotCaches(InstallPlan ignored) {
                        return List.of(new AotStart.Uncached("mcp", null), new AotStart.Uncached("admin", null));
                    }
                });

        workflow.execute(plan);

        assertThat(output.warnings()).filteredOn(line -> line.contains("AOT")).singleElement().asString().contains("mcp, admin");
        assertThat(events).containsSubsequence("registerAndStartServices", "verifyHealth", "removeUnusedAotCaches");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8761")
    @Test
    @DisplayName("an interruption while the caches are made leaves the installation done, the services running and the "
            + "interrupt flag set")
    void nothingOfTheCachesTakesTheInstallationBack() throws IOException {
        InstallPlan plan = linuxPlan(null);
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = workflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events),
                new RecordingSteps(events) {
                    @Override
                    public List<AotStart.Uncached> buildAotCaches(InstallPlan ignored) throws InterruptedException {
                        events.add("buildAotCaches");
                        throw new InterruptedException();
                    }
                });

        workflow.execute(plan);

        assertThat(Thread.interrupted()).isTrue();
        assertThat(events).endsWith("verifyHealth", "endHold", "buildAotCaches");
        assertThat(output.info()).contains("install: done.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7521")
    @Test
    @DisplayName("a failure of the stop replaces no file, restores the services that ran, and keeps the failure when the restore fails too")
    void aFailedStopReplacesNothing() throws IOException {
        InstallPlan plan = linuxPlan(null);
        createFile(plan.installedCliJar(), "previous-cli");
        List<String> events = new ArrayList<>();
        IOException stopFailure = new IOException("systemctl stop veridger failed (exit 1)");
        IOException restoreFailure = new IOException("restore boom");
        InstallWorkflow workflow = workflow(platformThatCannotStop(stopFailure, restoreFailure, events),
                new RecordingSteps(events));

        assertThatInstallFails(workflow, plan)
                .isInstanceOf(FailureException.class).hasCause(stopFailure);

        assertThat(stopFailure.getSuppressed()).containsExactly(restoreFailure);
        assertThat(events).containsExactly("verifyToolsAvailable", "renderDeployCheck", "queryRunningServices",
                "holdServices", "restoreServices:[veridger]", "releaseServices");
        assertThat(Files.readString(plan.installedCliJar())).isEqualTo("previous-cli");
    }

    private static RecordingPlatform platformThatCannotStop(IOException stopFailure, IOException restoreFailure,
            List<String> events) {
        return new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events) {
            @Override
            public void stopServices(InstallPlan p) throws IOException {
                throw stopFailure;
            }

            @Override
            public void restoreServices(InstallPlan p, Set<String> previouslyRunning) throws IOException {
                super.restoreServices(p, previouslyRunning);
                throw restoreFailure;
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7522")
    @Test
    @DisplayName("release JARs of another version than --version are refused before a service is stopped")
    void refusesJarsOfAnotherVersion() throws IOException {
        InstallPlan plan = linuxPlan("v17.0.3");
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = new InstallWorkflow(
                new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events), new RecordingSteps(events),
                output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());

        assertThatInstallFails(workflow, plan).isInstanceOfSatisfying(FailureException.class, refused ->
                assertThat(refused.arguments()).containsExactly(
                        "the release JARs are of v17.0.2, not of the requested version v17.0.3"));
        assertThat(events).containsExactly("verifyToolsAvailable");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7523")
    @Test
    @DisplayName("a port that another program holds stops the installation before a file is replaced and restores the services that ran")
    void aHeldPortStopsBeforeFilesAreReplaced() throws IOException {
        InstallPlan plan = linuxPlan(null);
        List<String> events = new ArrayList<>();
        IOException held = new IOException("port 8765 (--mcp-port) is in use");
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public void requireFreePorts(InstallPlan p) throws IOException {
                throw held;
            }
        };
        InstallWorkflow workflow = new InstallWorkflow(
                new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events), steps,
                output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class).hasCause(held);

        assertThat(events).containsExactly("verifyToolsAvailable", "renderDeployCheck", "queryRunningServices",
                "holdServices", "stopServices",
                "restoreServices:[veridger]", "releaseServices");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7524")
    @Test
    @DisplayName("on Windows an installed JAR whose version cannot be read fails the installation instead of recording no version")
    void anUnreadableInstalledVersionFailsOnWindowsWithoutUpdater() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.WINDOWS);
        Files.delete(jars.resolve(InstallPlatform.Kind.WINDOWS.updaterFileName()));
        Path winsw = createFile(tempDir.resolve("winsw.exe"), "winsw");
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "veridger", InstallPlatform.Kind.WINDOWS, "C:/ProgramData/veridger",
                "C:/Program Files/jdk-25/bin/java.exe", jars, winsw, driver, "org.postgresql.Driver",
                "ledger_owner", "ledger_app", "jdbc:postgresql://127.0.0.1:5432/veridger", null,
                8765, 8865, null, null, null, "jaeseongs95/veridger", null, null, null, root, false, true));
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);
        List<String> events = new ArrayList<>();
        IOException unreadable = new IOException("no Implementation-Version");
        InstallWorkflow workflow = new InstallWorkflow(
                new RecordingPlatform(InstallPlatform.Kind.WINDOWS, Set.of("veridger"), events), new RecordingSteps(events),
                output, InstallBackup::capture, _ -> {
                    throw unreadable;
                }, new AttachmentKeyRelocation());

        assertThatInstallFails(workflow, plan).isInstanceOf(FailureException.class).hasCause(unreadable);
        assertThat(events).contains("restoreServices:[veridger]").doesNotContain("registerAndStartServices")
                .noneMatch(event -> event.startsWith("writeUpdaterMetadata"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7525")
    @Test
    @DisplayName("interruption during setup without a new schema file preserves interrupt flag, rolls back, and throws "
            + "HOST_UPDATE_INTERRUPTED")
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
        releaseCli(plan.stagedCliJar(), "new", 1);
        releaseCli(plan.installedCliJar(), "old", 1);

        List<String> events = new ArrayList<>();
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public void setup(InstallPlan p, boolean useProvisionedOwnerPassword) throws InterruptedException {
                events.add("setup");
                throw new InterruptedException("cancelled");
            }
        };
        InstallWorkflow workflow = workflow(
                new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events), steps);

        try {
            assertThatInstallFails(workflow, plan)
                    .isInstanceOf(FailureException.class)
                    .extracting(ex -> ((FailureException) ex).code())
                    .isEqualTo(ServerErrorCode.HOST_UPDATE_INTERRUPTED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(events).contains("restoreServices:[veridger]");
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7526")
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
                new RecordingSteps(events), output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());

        assertThatInstallFails(workflow, plan)
                .isInstanceOf(FailureException.class)
                .satisfies(ex -> assertThat(((FailureException) ex).arguments().getFirst())
                        .contains("host updater script is required"));
    }

    /** Copies as the installer does, but the copies into the installation whose number {@code stops} accepts stop half way. */
    private record StoppingCopies(AtomicInteger seen, IntPredicate stops, Supplier<IOException> failure)
            implements InstallBackup.Copier {

        StoppingCopies(IntPredicate stops, Supplier<IOException> failure) {
            this(new AtomicInteger(), stops, failure);
        }

        @Override
        public void copy(Path source, Path target, NewFile file) throws IOException {
            boolean intoBackup = target.getParent().getFileName().toString().startsWith("veridger-install-backup-");
            if (!intoBackup && stops.test(seen.incrementAndGet())) {
                InstallFiles.writeAtomic(target, file, out -> {
                    out.write(1);
                    throw failure.get();
                });
            } else {
                InstallFiles.copyAtomic(source, target, file);
            }
        }
    }

    /** Steps whose {@code prepareHost} replaces the three installed JARs by the staged ones. */
    private static RecordingSteps replacingJars(List<String> events, InstallBackup.Copier copier) {
        return new RecordingSteps(events) {
            @Override
            public String prepareHost(InstallPlan p) throws IOException {
                super.prepareHost(p);
                for (String jar : INSTALLED_JARS) {
                    copier.copy(p.jars().resolve(jar), p.lib().resolve(jar), NewFile.of(NewFileMode.WORLD_READABLE));
                }
                return "";
            }
        };
    }

    private static List<Path> leftBehind(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.getFileName().toString().startsWith("..pinned-")
                    || file.getFileName().toString().startsWith("veridger-install-backup-")).toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7527")
    @Test
    @DisplayName("a disk that is full, or a file that may not be replaced, at the second JAR puts the first one back, restores the "
            + "services and leaves no part of a file behind")
    void aFullDiskOrARefusedReplacementRestoresEveryJar() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        for (Supplier<IOException> fault : List.<Supplier<IOException>>of(() -> new IOException("simulated full disk"),
                () -> new AccessDeniedException("target"))) {
            StoppingCopies copier = new StoppingCopies(number -> number == 2, fault);
            InstallPlan plan = linuxPlan(null, root);
            for (String jar : INSTALLED_JARS) {
                createFile(plan.lib().resolve(jar), "previous " + jar);
            }
            List<String> events = new ArrayList<>();
            InstallWorkflow workflow = new InstallWorkflow(
                    new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events),
                    replacingJars(events, copier), output, p -> InstallBackup.capture(p, copier), _ -> "17.0.2", new AttachmentKeyRelocation());

            assertThatInstallFails(workflow, plan).isInstanceOfSatisfying(FailureException.class, failure -> {
                assertThat(failure.code()).isEqualTo(ServerErrorCode.HOST_UPDATE_FAILED);
                assertThat(failure.getCause()).hasSameClassAs(fault.get()).hasMessage(fault.get().getMessage());
                assertThat(failure.getCause().getSuppressed()).isEmpty();
            });

            for (String jar : INSTALLED_JARS) {
                assertThat(plan.lib().resolve(jar)).hasContent("previous " + jar);
            }
            assertThat(events).contains("prepareHost").endsWith("restoreServices:[veridger]", "releaseServices");
            assertThat(leftBehind(root)).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7528")
    @Test
    @DisplayName("a disk that stays full while the files are put back keeps the first failure and tells each file that was not restored")
    void aDiskThatStaysFullKeepsTheFirstFailure() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        StoppingCopies copier = new StoppingCopies(number -> number >= 2, () -> new IOException("simulated full disk"));
        InstallPlan plan = linuxPlan(null, root);
        for (String jar : INSTALLED_JARS) {
            createFile(plan.lib().resolve(jar), "previous " + jar);
        }
        List<String> events = new ArrayList<>();
        InstallWorkflow workflow = new InstallWorkflow(
                new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of("veridger"), events),
                replacingJars(events, copier), output, p -> InstallBackup.capture(p, copier), _ -> "17.0.2", new AttachmentKeyRelocation());

        assertThatInstallFails(workflow, plan).isInstanceOfSatisfying(FailureException.class, failure -> {
            assertThat(failure.getCause()).hasMessage("simulated full disk");
            assertThat(failure.getCause().getSuppressed()).hasSize(INSTALLED_JARS.size())
                    .allSatisfy(notRestored -> assertThat(notRestored).hasMessage("simulated full disk"));
        });

        assertThat(plan.installedCliJar()).as("replaced before the disk was full, and not restorable").hasContent("cli");
        assertThat(plan.lib().resolve(DeployLayout.MCP_JAR)).hasContent("previous " + DeployLayout.MCP_JAR);
        assertThat(events).endsWith("restoreServices:[veridger]", "releaseServices");
        assertThat(leftBehind(root)).isEmpty();
    }

    private InstallPlan linuxPlan(@Nullable String version) throws IOException {
        return linuxPlan(version, Files.createDirectory(tempDir.resolve("root")));
    }

    private InstallPlan linuxPlan(@Nullable String version, Path root) throws IOException {
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.LINUX);
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        return InstallOptions.buildPlan(new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                null, "jaeseongs95/veridger", null, null, version, root, false, true));
    }

    private static Path createStagedJars(Path dir, InstallPlatform.Kind kind) throws IOException {
        Files.createDirectories(dir);
        createFile(dir.resolve(DeployLayout.CLI_JAR), "cli");
        createFile(dir.resolve(DeployLayout.MCP_JAR), "mcp");
        createFile(dir.resolve(DeployLayout.ADMIN_JAR), "admin");
        createFile(dir.resolve(kind.updaterFileName()), "updater");
        return dir;
    }

    /**
     * The CLI JAR of a release that ships the schema files V1 to {@code schemaVersion}; {@code release} tells two of them apart.
     */
    private static Path releaseCli(Path target, String release, int schemaVersion) throws IOException {
        ByteArrayOutputStream library = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(library)) {
            for (int version = 1; version <= schemaVersion; version++) {
                entry(zip, "db/V" + version + "__file.sql", ("SELECT " + version + ";").getBytes(StandardCharsets.UTF_8));
            }
            entry(zip, GrantTemplate.LOCATION, "GRANT SELECT;".getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream jar = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(jar)) {
            entry(zip, "release", release.getBytes(StandardCharsets.UTF_8));
            entry(zip, "BOOT-INF/lib/ledger-database.jar", library.toByteArray());
        }
        InstallFiles.writeAtomic(target, jar.toByteArray());
        return target;
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private static Path createFile(Path target, String content) throws IOException {
        InstallFiles.writeAtomic(target, content.getBytes(StandardCharsets.UTF_8));
        return target;
    }

    /** A Linux installation below a root that keeps its attachment keys in the settings folder, as before 18.2.0. */
    private InstallPlan planOverFormerKeys() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("root"));
        Path jars = createStagedJars(tempDir.resolve("jars"), InstallPlatform.Kind.LINUX);
        Path driver = createFile(tempDir.resolve("postgresql.jar"), "drv");
        InstallPlan plan = InstallOptions.buildPlan(new InstallOptions(
                "veridger", InstallPlatform.Kind.LINUX, null, "/opt/jdk-25/bin/java",
                jars, null, driver, "org.postgresql.Driver", "ledger_owner", "ledger_app",
                "jdbc:postgresql://127.0.0.1:5432/veridger", null, 8765, 8865, null, null,
                null, "jaeseongs95/veridger", null, null, null, root,
                false, true));
        Files.createDirectories(plan.etc().resolve("attachment-keys"));
        createFile(plan.etc().resolve("attachment-keys").resolve("key-1"), "key-bytes");
        return plan;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8361")
    @Test
    @DisplayName("an upgrade moves the attachment keys out of the settings folder before prepare-host, while the services are stopped")
    void anUpgradeMovesTheAttachmentKeys() throws IOException {
        InstallPlan plan = planOverFormerKeys();
        Path moved = Objects.requireNonNull(plan.root()).resolve("var/lib/veridger.attachment-keys/key-1");
        List<String> events = new ArrayList<>();
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public String prepareHost(InstallPlan ignored) throws IOException {
                assertThat(moved).hasContent("key-bytes");
                return super.prepareHost(ignored);
            }
        };

        new InstallWorkflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events), steps, output,
                InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation()).execute(plan);

        assertThat(events).containsSubsequence("stopServices", "prepareHost");
        assertThat(moved).hasContent("key-bytes");
        assertThat(plan.etc().resolve("attachment-keys")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8362")
    @Test
    @DisplayName("an upgrade that fails after the move puts the attachment keys back into the settings folder")
    void aFailedUpgradeMovesTheAttachmentKeysBack() throws IOException {
        InstallPlan plan = planOverFormerKeys();

        assertThatInstallFails(workflowWhoseDriverIsRefused(), plan).hasRootCauseMessage("driver refused");

        assertThat(plan.etc().resolve("attachment-keys/key-1")).hasContent("key-bytes");
        assertThat(Objects.requireNonNull(plan.root()).resolve("var/lib/veridger.attachment-keys")).doesNotExist();
    }

    private InstallWorkflow workflowWhoseDriverIsRefused() {
        List<String> events = new ArrayList<>();
        RecordingSteps steps = new RecordingSteps(events) {
            @Override
            public String driverRegister(InstallPlan ignored) throws IOException {
                throw new IOException("driver refused");
            }
        };
        return new InstallWorkflow(new RecordingPlatform(InstallPlatform.Kind.LINUX, Set.of(), events),
                steps, output, InstallBackup::capture, _ -> "17.0.2", new AttachmentKeyRelocation());
    }

    @RequiredArgsConstructor
    private static class RecordingPlatform implements InstallPlatform {

        private final Kind kind;
        private final Set<String> running;
        private final List<String> events;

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
        public void holdServices(InstallPlan plan) {
            events.add("holdServices");
        }

        @Override
        public void releaseServices(InstallPlan plan) throws IOException {
            events.add("releaseServices");
        }

        @Override
        public void endHold(InstallPlan plan) {
            events.add("endHold");
        }

        @Override
        public void stopServices(InstallPlan plan) throws IOException, InterruptedException {
            events.add("stopServices");
        }

        @Override
        public AttachmentKeyRelocation.Reversal ensureServiceUser(InstallPlan plan) {
            events.add("ensureServiceUser");
            return () -> events.add("restoreAccounts");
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
        public void restoreServices(InstallPlan plan, Set<String> previouslyRunning) throws IOException {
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

    @RequiredArgsConstructor
    private static class RecordingSteps implements InstallStepRunner {

        private final List<String> events;

        @Override
        public List<AotStart.Uncached> buildAotCaches(InstallPlan plan) throws InterruptedException {
            events.add("buildAotCaches");
            return List.of();
        }

        @Override
        public void removeUnusedAotCaches(InstallPlan plan) {
            events.add("removeUnusedAotCaches");
        }

        @Override
        public void renderDeployCheck(InstallPlan plan) {
            events.add("renderDeployCheck");
        }

        @Override
        public String prepareHost(InstallPlan plan) throws IOException {
            events.add("prepareHost");
            return "";
        }

        @Override
        public void requireFreePorts(InstallPlan plan) throws IOException {
            events.add("requireFreePorts");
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
        public String driverRegister(InstallPlan plan) throws IOException {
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
