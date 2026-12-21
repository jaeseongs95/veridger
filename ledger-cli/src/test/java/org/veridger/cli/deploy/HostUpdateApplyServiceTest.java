// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloadException;
import org.veridger.release.ReleaseDownloader;
import org.veridger.testing.DirectoryLinks;

class HostUpdateApplyServiceTest {

    private static final Instant START_TIME = Instant.parse("2026-12-21T07:30:00Z");
    private static final byte[] OLD_CLI = "old-cli-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_MCP = "old-mcp-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_ADMIN = "old-admin-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_CLI = "new-cli-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_MCP = "new-mcp-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_ADMIN = "new-admin-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] VALID_SIG = "valid-sig".getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("missing update directory or request.properties returns NO_REQUEST without writing status")
    void noRequestWhenMissing(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", false);
        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.NO_REQUEST);
        assertThat(result.succeeded()).isTrue();
        assertThat(Files.exists(fixture.updDir.resolve("status.properties"))).isFalse();
        assertThat(fixture.events).isEmpty();
    }

    @Test
    @DisplayName("held updater lock returns ALREADY_LOCKED and leaves request.properties untouched")
    void alreadyLockedLeavesRequest(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);

        Path lockPath = fixture.lib.resolve(HostUpdateApplyService.LOCK_FILE_NAME);
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock held = channel.lock()) {
            assertThat(held.isValid()).isTrue();
            HostUpdateApplyResult result = fixture.run();
            assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ALREADY_LOCKED);
            assertThat(result.succeeded()).isTrue();
            assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isTrue();
            assertThat(fixture.events).isEmpty();
        }
    }

    @Test
    @DisplayName("malformed request.properties fails cleanly and removes the request")
    void malformedRequestFails(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        Files.writeString(fixture.updDir.resolve("request.properties"), "targetVersion=not-a-version\n");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.FAILED);
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).isEmpty();
    }

    @Test
    @DisplayName("existing recovery marker short-circuits to RECOVERY_REQUIRED without deleting marker")
    void existingRecoveryMarkerBlocksUpdate(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        Path marker = fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE);
        Files.writeString(marker, "target=17.0.3\n");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.RECOVERY_REQUIRED);
        assertThat(Files.exists(marker)).isTrue();
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).isEmpty();
    }

    @Test
    @DisplayName("downgrade and equal version are refused against .installed-version and JAR manifest floor")
    void refusesDowngradeAndUnreadableFloor(@TempDir Path root) throws Exception {
        Fixture same = new Fixture(root.resolve("same"), "17.0.3", true);
        same.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        assertThat(same.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(same.events).isEmpty();

        Fixture badFile = new Fixture(root.resolve("bad"), "corrupt", true);
        badFile.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        assertThat(badFile.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badFile.events).isEmpty();

        Fixture manifestFloor = new Fixture(root.resolve("manifest"), null, true);
        writeJarWithManifestVersion(manifestFloor.lib.resolve(DeployLayout.ADMIN_JAR), "17.1.0");
        manifestFloor.stageRelease("17.0.9", NEW_CLI, NEW_MCP, NEW_ADMIN);
        HostUpdateApplyResult result = manifestFloor.run();
        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(result.detail()).contains("17.1.0");
        assertThat(manifestFloor.events).isEmpty();
    }

    @Test
    @DisplayName("directory link at etc or staged is refused before touching lib or stopping services")
    void refusesLinkedDirectories(@TempDir Path root) throws Exception {
        Path realEtc = Files.createDirectories(root.resolve("real-etc"));
        Path realLib = Files.createDirectories(root.resolve("real-lib"));
        Path linkedEtc = root.resolve("linked-etc");
        DirectoryLinks.createDirectoryLink(linkedEtc, realEtc);

        Fixture linkedRootFixture = new Fixture(root.resolve("ok"), "17.0.2", true);
        HostUpdateApplyOptions badEtc = new HostUpdateApplyOptions(
                "veridger", realLib, linkedEtc, 8765, 8865, "jaeseongs95/veridger",
                Duration.ofSeconds(60), null);
        HostUpdateApplyResult etcResult = linkedRootFixture.service.apply(badEtc);
        assertThat(etcResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(linkedRootFixture.events).isEmpty();

        Fixture linkedStaged = new Fixture(root.resolve("staged"), "17.0.2", true);
        linkedStaged.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.move(linkedStaged.stagedDir, root.resolve("moved-staged"));
        DirectoryLinks.createDirectoryLink(linkedStaged.stagedDir, outside);
        HostUpdateApplyResult stagedResult = linkedStaged.run();
        assertThat(stagedResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(linkedStaged.events).isEmpty();
        assertThat(Files.readAllBytes(linkedStaged.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
    }

    @Test
    @DisplayName("invalid signature, wrong release binding line, duplicate manifest entry, and hash mismatch fail before stop")
    void rejectsUntrustedManifestAndJars(@TempDir Path root) throws Exception {
        Fixture badSig = new Fixture(root.resolve("sig"), "17.0.2", true);
        badSig.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        doThrow(new IOException("bad signature")).when(badSig.verifier).verifyManifestSignature(any(), any());
        assertThat(badSig.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badSig.events).isEmpty();
        assertThat(Files.readAllBytes(badSig.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);

        Fixture wrongTag = new Fixture(root.resolve("tag"), "17.0.2", true);
        wrongTag.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN, "# veridger-release v17.0.1\n", false);
        assertThat(wrongTag.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(wrongTag.events).isEmpty();

        Fixture duplicate = new Fixture(root.resolve("dup"), "17.0.2", true);
        duplicate.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN, "# veridger-release v17.0.3\n", true);
        HostUpdateApplyResult dupResult = duplicate.run();
        assertThat(dupResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(dupResult.detail()).contains("Duplicate");
        assertThat(duplicate.events).isEmpty();

        Fixture badHash = new Fixture(root.resolve("hash"), "17.0.2", true);
        badHash.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        Files.writeString(badHash.stagedDir.resolve(DeployLayout.MCP_JAR), "tampered");
        assertThat(badHash.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badHash.events).isEmpty();
        assertThat(Files.readAllBytes(badHash.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
    }

    @Test
    @DisplayName("schema preflight failure stops before backing up or touching services")
    void preflightFailureAbortsCleanly(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        fixture.planFailure = new IOException("host-update: settings changed\nline2");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(result.detail()).startsWith("Schema preflight failed: ");
        assertThat(fixture.events).isEmpty();
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
    }

    @Test
    @DisplayName("JARS_ONLY happy path swaps jars, records version and SUCCEEDED status, and cleans staged queue")
    void jarsOnlyHappyPath(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(result.succeeded()).isTrue();
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(NEW_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(NEW_MCP);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo(NEW_ADMIN);
        assertThat(Files.readString(fixture.lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE)).strip())
                .isEqualTo("17.0.3");
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.SUCCEEDED);
        assertThat(fixture.readStatus().targetVersion()).isEqualTo("17.0.3");
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(Files.exists(fixture.stagedDir.resolve(DeployLayout.CLI_JAR))).isFalse();
        assertThat(Files.exists(fixture.stagedDir.resolve(HostUpdateApplyService.SUMS_FILE_NAME))).isFalse();
        assertThat(fixture.events).containsExactly("stop", "start");
        try (var libEntries = Files.list(fixture.lib)) {
            assertThat(libEntries.filter(p -> p.getFileName().toString().startsWith(".veridger-upd-"))).isEmpty();
        }
    }

    @Test
    @DisplayName("MIGRATE happy path executes backup, marker, swap, migrate, start, health check, and clears marker")
    void migrateHappyPath(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(fixture.events).containsExactly("stop", "backup", "migrate", "start");
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isFalse();
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.SUCCEEDED);
    }

    @Test
    @DisplayName("slow startup past 30 simulated seconds succeeds without waiting in real time")
    void slowStartupWaitsPastThirtySeconds(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        fixture.mcpUpAtAttempt = 46;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(fixture.sleeps).isEqualTo(45);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.SUCCEEDED);
    }

    @Test
    @DisplayName("health failure after JARS_ONLY swap rolls back jars and verifies previous services healthy")
    void healthFailureRollsBackJars(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        fixture.mcpUpAtAttempt = 999;
        fixture.mcpFailStateAtAttempt = 4;
        fixture.healthyAfterRollback = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.succeeded()).isFalse();
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.ROLLED_BACK);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo(OLD_ADMIN);
        assertThat(Files.readString(fixture.lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE)).strip())
                .isEqualTo("17.0.2");
        assertThat(fixture.events).containsExactly("stop", "start", "stop", "start");
    }

    @Test
    @DisplayName("health ceiling exhaustion rolls back jars and reports ceiling message")
    void healthCeilingTriggersRollback(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.healthCeiling = Duration.ofSeconds(12);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        fixture.mcpUpAtAttempt = 999;
        fixture.healthyAfterRollback = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.detail()).contains("12s safety ceiling");
        assertThat(fixture.sleeps).isEqualTo(12);
    }

    @Test
    @DisplayName("AUTO_RESTART and restart count growth abort health wait immediately and roll back")
    void crashLoopAbortsImmediately(@TempDir Path root) throws Exception {
        Fixture autoRestart = new Fixture(root.resolve("auto"), "17.0.2", true);
        autoRestart.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        autoRestart.mcpUpAtAttempt = 999;
        autoRestart.mcpAutoRestartAtAttempt = 2;
        autoRestart.healthyAfterRollback = true;
        HostUpdateApplyResult autoResult = autoRestart.run();
        assertThat(autoResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(autoResult.detail()).contains("auto-restart");
        assertThat(autoRestart.sleeps).isEqualTo(1);

        Fixture restartGrew = new Fixture(root.resolve("restarts"), "17.0.2", true);
        restartGrew.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        restartGrew.mcpUpAtAttempt = 999;
        restartGrew.mcpRestartGrowthAtAttempt = 3;
        restartGrew.healthyAfterRollback = true;
        HostUpdateApplyResult grewResult = restartGrew.run();
        assertThat(grewResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(grewResult.detail()).contains("restarted after a crash");
        assertThat(restartGrew.sleeps).isEqualTo(2);
    }

    @Test
    @DisplayName("failed recovery after rollback writes RECOVERY_REQUIRED")
    void rollbackRecoveryFailureMarksRecoveryRequired(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);
        fixture.mcpUpAtAttempt = 999;
        fixture.mcpFailStateAtAttempt = 1;
        fixture.healthyAfterRollback = false;
        fixture.rollbackAlwaysFailsStart = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.RECOVERY_REQUIRED);
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
    }

    @Test
    @DisplayName("database backup failure restarts services and leaves old jars and FAILED status")
    void backupFailureRestartsWithoutSwap(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.backupFailure = new IOException("pg_dump exited 1");
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.FAILED);
        assertThat(fixture.events).containsExactly("stop", "backup", "start");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isFalse();
    }

    @Test
    @DisplayName("database migration failure stops services, keeps recovery marker, and records RECOVERY_REQUIRED")
    void migrationFailureMarksRecoveryRequired(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.migrateFailure = new IOException("migration sql failed");
        fixture.stageRelease("17.0.3", NEW_CLI, NEW_MCP, NEW_ADMIN);

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(HostUpdateStatus.State.RECOVERY_REQUIRED);
        assertThat(result.detail()).contains("backup-");
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isTrue();
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).containsExactly("stop", "backup", "migrate", "stop");
    }

    private static final class Fixture {

        final Path lib;
        final Path etc;
        final Path updDir;
        final Path stagedDir;
        final ReleaseDownloader downloader = mock(ReleaseDownloader.class);
        final ChecksumVerifier verifier = spy(new ChecksumVerifier());
        final RecordingOutput output = new RecordingOutput();
        final List<String> events = new ArrayList<>();
        final AtomicInteger mcpProbes = new AtomicInteger();

        Duration healthCeiling = Duration.ofSeconds(600);
        HostUpdateDatabaseOperations.Plan plan = HostUpdateDatabaseOperations.Plan.JARS_ONLY;
        IOException planFailure;
        IOException backupFailure;
        IOException migrateFailure;
        int mcpUpAtAttempt = 1;
        int mcpFailStateAtAttempt;
        int mcpAutoRestartAtAttempt;
        int mcpRestartGrowthAtAttempt;
        boolean healthyAfterRollback;
        boolean rollbackAlwaysFailsStart;
        boolean inRollback;
        int sleeps;
        Instant now = START_TIME;

        final HostUpdateApplyService service;

        Fixture(Path root, String installedVersion, boolean createUpdateDirs) throws Exception {
            this.lib = Files.createDirectories(root.resolve("lib"));
            this.etc = Files.createDirectories(root.resolve("etc"));
            this.updDir = etc.resolve("update");
            this.stagedDir = updDir.resolve("staged");
            if (createUpdateDirs) {
                Files.createDirectories(stagedDir);
            }
            Files.write(lib.resolve(DeployLayout.CLI_JAR), OLD_CLI);
            Files.write(lib.resolve(DeployLayout.MCP_JAR), OLD_MCP);
            Files.write(lib.resolve(DeployLayout.ADMIN_JAR), OLD_ADMIN);
            if (installedVersion != null) {
                Files.writeString(lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE), installedVersion + "\n");
            }
            doNothing().when(verifier).verifyManifestSignature(any(), any());

            Clock clock = new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return now;
                }
            };

            HostUpdateDatabaseOperations db = new HostUpdateDatabaseOperations() {
                @Override
                public Plan plan(Path l, Path candidate, Path e) throws IOException {
                    if (planFailure != null) {
                        throw planFailure;
                    }
                    return plan;
                }

                @Override
                public void backup(Path l, Path backup) throws IOException {
                    events.add("backup");
                    if (backupFailure != null) {
                        throw backupFailure;
                    }
                }

                @Override
                public void migrate(Path l, Path candidate, Path backup) throws IOException {
                    events.add("migrate");
                    if (migrateFailure != null) {
                        throw migrateFailure;
                    }
                }
            };

            HostUpdateServiceControl control = new HostUpdateServiceControl() {
                @Override
                public void stopServices(String mcp, String admin) {
                    events.add("stop");
                    if (events.contains("start")) {
                        inRollback = true;
                        mcpProbes.set(0);
                    }
                }

                @Override
                public void startServices(String mcp, String admin) throws IOException {
                    events.add("start");
                    if (inRollback && rollbackAlwaysFailsStart) {
                        throw new IOException("failed to start previous service");
                    }
                }

                @Override
                public ServiceState queryState(String serviceName) {
                    if (inRollback) {
                        return new ServiceState(Phase.ACTIVE, "active", "running", 0L);
                    }
                    if (!"veridger".equals(serviceName)) {
                        return new ServiceState(Phase.ACTIVE, "active", "running", 0L);
                    }
                    int attempt = mcpProbes.get();
                    if (mcpFailStateAtAttempt > 0 && attempt >= mcpFailStateAtAttempt) {
                        return new ServiceState(Phase.FAILED, "failed", "failed", 0L);
                    }
                    if (mcpAutoRestartAtAttempt > 0 && attempt >= mcpAutoRestartAtAttempt) {
                        return new ServiceState(Phase.AUTO_RESTART, "activating", "auto-restart", 0L);
                    }
                    if (mcpRestartGrowthAtAttempt > 0 && attempt >= mcpRestartGrowthAtAttempt) {
                        return new ServiceState(Phase.ACTIVE, "active", "running", 1L);
                    }
                    return new ServiceState(Phase.ACTIVE, "active", "running", 0L);
                }
            };

            HostUpdateHealthProbe probe = port -> {
                if (inRollback) {
                    return healthyAfterRollback
                            ? HostUpdateHealthProbe.ProbeResult.healthy()
                            : HostUpdateHealthProbe.ProbeResult.unhealthy("down");
                }
                if (port == 8765) {
                    int attempt = mcpProbes.incrementAndGet();
                    return attempt >= mcpUpAtAttempt
                            ? HostUpdateHealthProbe.ProbeResult.healthy()
                            : HostUpdateHealthProbe.ProbeResult.unhealthy("starting");
                }
                return HostUpdateHealthProbe.ProbeResult.healthy();
            };

            HostUpdateApplyService.Sleeper sleeper = duration -> {
                sleeps++;
                now = now.plus(duration);
            };

            this.service = new HostUpdateApplyService(
                    downloader, verifier, db, control, probe, clock, sleeper,
                    Files::createDirectory, output);
        }

        void stageRelease(String version, byte[] cli, byte[] mcp, byte[] admin) throws Exception {
            stageRelease(version, cli, mcp, admin, "# veridger-release v" + version + "\n", false);
        }

        void stageRelease(String version, byte[] cli, byte[] mcp, byte[] admin, String headerLine,
                boolean duplicateCli) throws Exception {
            Files.createDirectories(stagedDir);
            Map<String, byte[]> jars = new LinkedHashMap<>();
            jars.put(DeployLayout.CLI_JAR, cli);
            jars.put(DeployLayout.MCP_JAR, mcp);
            jars.put(DeployLayout.ADMIN_JAR, admin);

            StringBuilder request = new StringBuilder();
            request.append("targetVersion=").append(version).append('\n');
            request.append("tagName=v").append(version).append('\n');
            StringBuilder manifest = new StringBuilder(headerLine);
            for (Map.Entry<String, byte[]> entry : jars.entrySet()) {
                Files.write(stagedDir.resolve(entry.getKey()), entry.getValue());
                String digest = sha256(entry.getValue());
                request.append("sha256.").append(entry.getKey()).append('=').append(digest).append('\n');
                manifest.append(digest).append("  ").append(entry.getKey()).append('\n');
                if (duplicateCli && DeployLayout.CLI_JAR.equals(entry.getKey())) {
                    manifest.append(digest).append("  ").append(entry.getKey()).append('\n');
                }
            }
            Files.writeString(updDir.resolve("request.properties"), request.toString());
            Files.writeString(stagedDir.resolve(HostUpdateApplyService.SUMS_FILE_NAME), "untrusted-staged-copy\n");

            URI sumsUri = URI.create(
                    "https://github.com/jaeseongs95/veridger/releases/download/v" + version + "/SHA256SUMS");
            URI sigUri = URI.create(
                    "https://github.com/jaeseongs95/veridger/releases/download/v" + version + "/SHA256SUMS.sig");
            when(downloader.downloadBytes(any(URI.class), anyLong())).thenAnswer(invocation -> {
                URI requested = invocation.getArgument(0);
                if (sumsUri.equals(requested)) {
                    return manifest.toString().getBytes(StandardCharsets.UTF_8);
                }
                if (sigUri.equals(requested)) {
                    return VALID_SIG;
                }
                throw new ReleaseDownloadException(ReleaseDownloadException.Reason.HTTP_STATUS, 404, "not found");
            });
        }

        HostUpdateApplyResult run() {
            HostUpdateApplyOptions options = new HostUpdateApplyOptions(
                    "veridger", lib, etc, 8765, 8865, "jaeseongs95/veridger", healthCeiling, null);
            return service.apply(options);
        }

        HostUpdateStatus readStatus() throws IOException {
            return HostUpdateStatus.parse(Files.readAllBytes(updDir.resolve("status.properties")));
        }
    }

    private static void writeJarWithManifestVersion(Path jarPath, String version) throws IOException {
        try (OutputStream file = Files.newOutputStream(jarPath);
                ZipOutputStream zip = new ZipOutputStream(file)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write(("Manifest-Version: 1.0\r\nImplementation-Version: " + version + "\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
