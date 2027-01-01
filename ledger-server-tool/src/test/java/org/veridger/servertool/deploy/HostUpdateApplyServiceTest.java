// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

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
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import com.sun.management.ThreadMXBean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.files.PinnedDirectory;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloadException;
import org.veridger.release.ReleaseDownloader;
import org.veridger.release.UpdateState;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class HostUpdateApplyServiceTest {

    private static final Instant START_TIME = Instant.parse("2026-12-21T07:30:00Z");
    private static final byte[] OLD_CLI = "old-cli-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_MCP = "old-mcp-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_ADMIN = "old-admin-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_TOOL = "old-server-tool-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_CLI = "new-cli-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_MCP = "new-mcp-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_ADMIN = "new-admin-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_TOOL = "new-server-tool-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OLD_SCRIPT = "old-updater-script".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_SCRIPT = "new-updater-script".getBytes(StandardCharsets.UTF_8);
    private static final byte[] VALID_SIG = "valid-sig".getBytes(StandardCharsets.UTF_8);
    private static final String MANIFEST_FLOOR_VERSION = "17.1.0";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7188")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7189")
    @Test
    @DisplayName("a staged JAR that is missing stops the update before a service is stopped, with its name and the reason")
    void refusesAMissingStagedJar(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Files.delete(fixture.stagedDir.resolve(DeployLayout.MCP_JAR));

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().detail()).contains("Missing or unsafe staged jar: " + DeployLayout.MCP_JAR);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
        assertThat(fixture.events).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8386")
    @Test
    @DisplayName("a server JAR has no size limit: one beyond the 256 MiB of earlier versions is copied whole")
    void aServerJarHasNoSizeLimit(@TempDir Path root) throws Exception {
        long beyond = 256L * 1024 * 1024 + 1;
        try (FileChannel sparse = FileChannel.open(root.resolve(DeployLayout.MCP_JAR), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, StandardOpenOption.SPARSE)) {
            assertThat(sparse.write(ByteBuffer.wrap(new byte[1]), beyond - 1)).isOne();
        }
        AtomicLong copied = new AtomicLong();
        DigestedCopy copy = new DigestedCopy(new OutputStream() {
            @Override
            public void write(int value) {
                copied.incrementAndGet();
            }

            @Override
            public void write(byte[] bytes, int offset, int length) {
                copied.addAndGet(length);
            }
        });

        try (PinnedDirectory folder = PinnedDirectory.open(root)) {
            copy.copy(folder, DeployLayout.MCP_JAR);
        }

        assertThat(copied).hasValue(beyond);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7190")
    @Test
    @DisplayName("an update takes no more memory for a large JAR than for a small one: the staged and the installed JAR are copied in "
            + "pieces")
    void largeJarsAreNotHeldInMemory(@TempDir Path root) throws Exception {
        int jarBytes = 32 * 1024 * 1024;
        // the first update of a JVM also loads classes, which is no part of what an update takes
        allocatedByUpdate(root.resolve("first"), 1);

        long small = allocatedByUpdate(root.resolve("small"), 1);
        long large = allocatedByUpdate(root.resolve("large"), jarBytes);

        assertThat(small).as("this JVM counts what a thread allocates").isPositive();
        // one JAR held once would add all its bytes
        assertThat(large - small).as("bytes that the update with the large JAR allocates beyond the %d of the small one", small)
                .isLessThan(jarBytes / 2);
    }

    /** The bytes that an update allocates whose staged and installed JAR of the command line have {@code jarBytes} bytes. */
    private static long allocatedByUpdate(Path root, int jarBytes) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.newCli = new byte[jarBytes];
        fixture.stageRelease("17.0.3");
        Files.write(fixture.lib.resolve(DeployLayout.CLI_JAR), new byte[jarBytes]);
        ThreadMXBean threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

        long before = threads.getCurrentThreadAllocatedBytes();
        HostUpdateApplyResult result = fixture.run();
        long allocated = threads.getCurrentThreadAllocatedBytes() - before;

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(fixture.lib.resolve(DeployLayout.CLI_JAR)).hasSize(jarBytes);
        return allocated;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7191")
    @Test
    @DisplayName("held updater lock returns ALREADY_LOCKED and leaves request.properties untouched")
    void alreadyLockedLeavesRequest(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7192")
    @Test
    @DisplayName("malformed request.properties fails cleanly and removes the request")
    void malformedRequestFails(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        Files.writeString(fixture.updDir.resolve("request.properties"), "targetVersion=not-a-version\n");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.FAILED);
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7193")
    @Test
    @DisplayName("existing recovery marker short-circuits to RECOVERY_REQUIRED without deleting marker")
    void existingRecoveryMarkerBlocksUpdate(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Path marker = fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE);
        Files.writeString(marker, "target=17.0.3\n");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.RECOVERY_REQUIRED);
        assertThat(Files.exists(marker)).isTrue();
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7194")
    @Test
    @DisplayName("downgrade and equal version are refused against .installed-version and JAR manifest floor")
    void refusesDowngradeAndUnreadableFloor(@TempDir Path root) throws Exception {
        Fixture same = new Fixture(root.resolve("same"), "17.0.3", true);
        same.stageRelease("17.0.3");
        assertThat(same.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(same.events).isEmpty();

        Fixture badFile = new Fixture(root.resolve("bad"), "corrupt", true);
        badFile.stageRelease("17.0.3");
        assertThat(badFile.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badFile.events).isEmpty();

        Fixture manifestFloor = new Fixture(root.resolve("manifest"), null, true);
        writeJarWithManifestVersion(manifestFloor.lib.resolve(DeployLayout.ADMIN_JAR));
        manifestFloor.stageRelease("17.0.9");
        HostUpdateApplyResult result = manifestFloor.run();
        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(result.detail()).contains(MANIFEST_FLOOR_VERSION);
        assertThat(manifestFloor.events).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7195")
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
        linkedStaged.stageRelease("17.0.3");
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.move(linkedStaged.stagedDir, root.resolve("moved-staged"));
        DirectoryLinks.createDirectoryLink(linkedStaged.stagedDir, outside);
        HostUpdateApplyResult stagedResult = linkedStaged.run();
        assertThat(stagedResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(linkedStaged.events).isEmpty();
        assertThat(Files.readAllBytes(linkedStaged.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7386")
    @Test
    @DisplayName("invalid signature, wrong release binding line, duplicate manifest entry, and hash mismatch fail before stop")
    void rejectsUntrustedManifestAndJars(@TempDir Path root) throws Exception {
        Fixture badSig = new Fixture(root.resolve("sig"), "17.0.2", true);
        badSig.stageRelease("17.0.3");
        doThrow(new IOException("bad signature")).when(badSig.verifier).verifyManifestSignature(any(), any());
        assertThat(badSig.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badSig.events).isEmpty();
        assertThat(Files.readAllBytes(badSig.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);

        Fixture wrongTag = new Fixture(root.resolve("tag"), "17.0.2", true);
        wrongTag.stageRelease("17.0.3", "# veridger-release v17.0.1\n", false);
        assertThat(wrongTag.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(wrongTag.events).isEmpty();

        Fixture duplicate = new Fixture(root.resolve("dup"), "17.0.2", true);
        duplicate.stageRelease("17.0.3", "# veridger-release v17.0.3\n", true);
        HostUpdateApplyResult dupResult = duplicate.run();
        assertThat(dupResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(dupResult.detail()).startsWith("duplicate entry in SHA256SUMS manifest: ");
        assertThat(duplicate.events).isEmpty();

        Fixture badHash = new Fixture(root.resolve("hash"), "17.0.2", true);
        badHash.stageRelease("17.0.3");
        Files.writeString(badHash.stagedDir.resolve(DeployLayout.MCP_JAR), "tampered");
        assertThat(badHash.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(badHash.events).isEmpty();
        assertThat(Files.readAllBytes(badHash.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7387")
    @Test
    @DisplayName("schema preflight failure stops before backing up or touching services")
    void preflightFailureAbortsCleanly(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.planFailure = new IOException("host-update: settings changed\nline2");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(result.detail()).startsWith("Schema preflight failed: ");
        assertThat(fixture.events).isEmpty();
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
    }

    /** What another program does in the installation folder during an update. */
    @FunctionalInterface
    private interface FolderChange {
        void apply(Path lib) throws IOException;
    }

    private static Path onlyFolder(Path lib, String pattern) throws IOException {
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(lib, pattern)) {
            return folders.iterator().next();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7388")
    @Test
    @DisplayName("a JAR that changes between its check and the swap is not installed, and the update is rolled back")
    void aCheckedJarThatChangesIsNotInstalled(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.healthyAfterRollback = true;
        fixture.atFirstStop = lib -> Files.writeString(
                onlyFolder(lib, ".veridger-upd-*").resolve(DeployLayout.MCP_JAR), "changed after the check");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.detail()).isEqualTo("SHA-256 checksum mismatch for " + DeployLayout.MCP_JAR);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
        assertThat(fixture.lib).isDirectoryNotContaining("glob:**.tmp");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7389")
    @Test
    @DisplayName("a backup that is not what was backed up is not restored, and the result asks for a recovery by hand")
    void aChangedBackupIsNotRestored(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.healthyAfterRollback = true;
        fixture.probeFailure = new IllegalStateException("probe failure");
        fixture.atFirstStop = lib -> Files.writeString(
                onlyFolder(lib, "backup-*").resolve(DeployLayout.MCP_JAR), "changed after the backup");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(result.detail()).contains("rollback failed (" + DeployLayout.MCP_JAR + ": SHA-256 checksum mismatch");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(NEW_MCP);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7390")
    @Test
    @DisplayName("an updater that runs from a copy of ledger-cli.jar replaces the installed one while the copy stays open")
    void replacesTheInstalledJarWhileTheUpdaterRunsFromACopy(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root.resolve("host"), "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Path copy = Files.createDirectory(root.resolve("stage")).resolve(DeployLayout.CLI_JAR);
        writeJarWithManifestVersion(copy);

        // as a JVM holds the JAR it runs from
        try (JarFile running = new JarFile(copy.toFile())) {
            HostUpdateApplyResult result = fixture.run();

            assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
            assertThat(running.getManifest()).isNotNull();
        }
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(NEW_CLI);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7391")
    @Test
    @DisplayName("an unexpected failure during the health wait rolls the jars back instead of leaving the new ones in place")
    void anUncheckedFailureRollsBack(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.healthyAfterRollback = true;
        fixture.probeFailure = new IllegalStateException("probe failure");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.detail()).isEqualTo("probe failure");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(fixture.events).containsExactly("stop", "start", "stop", "start");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7392")
    @Test
    @DisplayName("JARS_ONLY happy path swaps jars, records version and SUCCEEDED status, and cleans staged queue; the status tells of a "
            + "service that the operator had disabled that its health was not checked")
    void jarsOnlyHappyPath(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(result.succeeded()).isTrue();
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(NEW_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(NEW_MCP);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo(NEW_ADMIN);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.SERVER_TOOL_JAR))).isEqualTo(NEW_TOOL);
        assertThat(Files.readString(fixture.lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE)).strip())
                .isEqualTo("17.0.3");
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.SUCCEEDED);
        assertThat(fixture.readStatus().targetVersion()).isEqualTo("17.0.3");
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(Files.exists(fixture.stagedDir.resolve(DeployLayout.CLI_JAR))).isFalse();
        assertThat(Files.exists(fixture.stagedDir.resolve(HostUpdateApplyService.SUMS_FILE_NAME))).isFalse();
        assertThat(fixture.events).containsExactly("stop", "start");
        try (var libEntries = Files.list(fixture.lib)) {
            assertThat(libEntries.filter(p -> p.getFileName().toString().startsWith(".veridger-upd-"))).isEmpty();
        }
        assertThat(result.detail()).isEqualTo("Updated and verified both /healthz endpoints");

        assertThat(detailWithDisabled(root.resolve("admin"), "veridger-admin"))
                .isEqualTo("Updated, verified /healthz of veridger, and left disabled and did not check veridger-admin");
        assertThat(detailWithDisabled(root.resolve("both"), "veridger", "veridger-admin"))
                .isEqualTo("Updated, and left disabled and did not check veridger and veridger-admin");
    }

    /** What the status of a successful update tells where the operator had disabled the {@code services}. */
    private static String detailWithDisabled(Path root, String... services) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.disabled.addAll(List.of(services));
        fixture.stageRelease("17.0.3");

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        return fixture.readStatus().detail();
    }

    /** A JVM that extracts by copying the JAR and writes the cache that a training start names. */
    private static HostCommands.CommandResult trainingJvm(HostCommands.CommandSpec spec) throws IOException {
        List<String> arguments = spec.arguments();
        if (arguments.contains("extract")) {
            Path jar = Path.of(arguments.get(arguments.indexOf("-jar") + 1));
            Files.copy(jar, Files.createDirectories(Path.of(arguments.getLast())).resolve(jar.getFileName().toString()));
        } else {
            String output = "-XX:AOTCacheOutput=";
            Files.writeString(Path.of(arguments.stream().filter(word -> word.startsWith(output)).findFirst().orElseThrow()
                    .substring(output.length())), "cache");
        }
        return new HostCommands.CommandResult(0, "", "", false);
    }

    private static Path argumentFile(Path lib) throws IOException {
        Path file = lib.resolve("run").resolve("mcp.args");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "the argument file of before");
    }

    private static Path startedJar(Path argumentFile) throws IOException {
        List<String> lines = Files.readAllLines(argumentFile);
        return Path.of(lines.get(lines.indexOf("-jar") + 1).replace("\"", ""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8753")
    @Test
    @DisplayName("an update switches the argument file to a build of the new JAR")
    void anUpdateBuildsTheStartOfTheNewJar(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Path argumentFile = argumentFile(fixture.lib);

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        assertThat(startedJar(argumentFile)).hasBinaryContent(NEW_MCP)
                .isNotEqualTo(fixture.lib.resolve(DeployLayout.MCP_JAR));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8754")
    @Test
    @DisplayName("a rolled back update puts the argument file back with the JARs that it was made of")
    void aRolledBackUpdatePutsTheStartBack(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 999;
        fixture.mcpFailStateAtAttempt = 4;
        fixture.healthyAfterRollback = true;
        Path argumentFile = argumentFile(fixture.lib);

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);

        assertThat(argumentFile).hasContent("the argument file of before");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8762")
    @Test
    @DisplayName("an update records its success before it makes the caches, and a training start that fails leaves the start "
            + "from the installed JAR and the success as it is")
    void anUpdateSaysItSucceededBeforeItMakesTheCaches(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Path argumentFile = argumentFile(fixture.lib);
        List<String> statusAtTraining = new ArrayList<>();
        fixture.training = spec -> {
            if (spec.arguments().contains("extract")) {
                return trainingJvm(spec);
            }
            statusAtTraining.add(Files.readString(fixture.etc.resolve("update/status.properties")));
            return new HostCommands.CommandResult(1, "", "", false);
        };

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        assertThat(statusAtTraining).isNotEmpty().allSatisfy(status -> assertThat(status).contains("SUCCEEDED"));
        assertThat(startedJar(argumentFile)).isEqualTo(Path.of(fixture.lib.resolve(DeployLayout.MCP_JAR).toString()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8770")
    @Test
    @DisplayName("an update that could not make a cache says why that can be and what to do about it")
    void anUpdateWithoutCachesSaysWhyAndWhatToDo(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        argumentFile(fixture.lib);
        fixture.training = spec -> spec.arguments().contains("extract") ? trainingJvm(spec)
                : new HostCommands.CommandResult(1, "", "", false);

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        assertThat(String.join("\n", fixture.output.warnings())).contains("No AOT cache for mcp", "training start did not succeed",
                "account of the updater", "Run the installer");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7932")
    @Test
    @DisplayName("an installation without ledger-server-tool.jar, as the updater of 18.0.0 leaves it, gets the jar with the update; a failed update takes it away again, and any other missing jar stops the update")
    void anInstallationWithoutTheServerToolGetsIt(@TempDir Path root) throws Exception {
        Fixture updated = new Fixture(root.resolve("updated"), "17.0.2", true);
        Files.delete(updated.lib.resolve(DeployLayout.SERVER_TOOL_JAR));
        updated.stageRelease("17.0.3");
        assertThat(updated.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(Files.readAllBytes(updated.lib.resolve(DeployLayout.SERVER_TOOL_JAR))).isEqualTo(NEW_TOOL);

        Fixture rolledBack = new Fixture(root.resolve("rolled-back"), "17.0.2", true);
        Files.delete(rolledBack.lib.resolve(DeployLayout.SERVER_TOOL_JAR));
        rolledBack.stageRelease("17.0.3");
        rolledBack.healthyAfterRollback = true;
        rolledBack.probeFailure = new IllegalStateException("probe failure");
        assertThat(rolledBack.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(rolledBack.lib.resolve(DeployLayout.SERVER_TOOL_JAR)).doesNotExist();
        assertThat(Files.readAllBytes(rolledBack.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);

        Fixture incomplete = new Fixture(root.resolve("incomplete"), "17.0.2", true);
        Files.delete(incomplete.lib.resolve(DeployLayout.ADMIN_JAR));
        incomplete.stageRelease("17.0.3");
        assertThat(incomplete.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(Files.readAllBytes(incomplete.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8153")
    @ParameterizedTest
    @ValueSource(strings = {DeployLayout.UPDATER_SH, DeployLayout.UPDATER_CMD})
    @DisplayName("an update replaces the updater script that the installation has by the one of the release and brings no other; a rollback puts the old one back")
    void theInstalledUpdaterScriptIsReplaced(String script, @TempDir Path root) throws Exception {
        Fixture updated = new Fixture(root.resolve("updated"), "17.0.2", true);
        Files.write(updated.lib.resolve(script), OLD_SCRIPT);
        updated.stageRelease("17.0.3");
        assertThat(updated.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(updated.lib.resolve(script)).hasBinaryContent(NEW_SCRIPT);
        for (String other : List.of(DeployLayout.UPDATER_SH, DeployLayout.UPDATER_CMD)) {
            assertThat(Files.exists(updated.lib.resolve(other))).isEqualTo(other.equals(script));
        }

        Fixture rolledBack = new Fixture(root.resolve("rolled-back"), "17.0.2", true);
        Files.write(rolledBack.lib.resolve(script), OLD_SCRIPT);
        rolledBack.stageRelease("17.0.3");
        rolledBack.healthyAfterRollback = true;
        rolledBack.probeFailure = new IllegalStateException("probe failure");
        assertThat(rolledBack.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(rolledBack.lib.resolve(script)).hasBinaryContent(OLD_SCRIPT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8154")
    @Test
    @DisplayName("an updater script that differs from the signed list, or that the list does not name, stops the update before a service is stopped")
    void anUnverifiedUpdaterScriptStopsTheUpdate(@TempDir Path root) throws Exception {
        Fixture changed = new Fixture(root.resolve("changed"), "17.0.2", true);
        changed.downloadedScript = "another script".getBytes(StandardCharsets.UTF_8);
        Fixture unlisted = new Fixture(root.resolve("unlisted"), "17.0.2", true);
        unlisted.scriptsListed = false;

        for (Fixture fixture : List.of(changed, unlisted)) {
            Files.write(fixture.lib.resolve(DeployLayout.UPDATER_SH), OLD_SCRIPT);
            fixture.stageRelease("17.0.3");
            HostUpdateApplyResult result = fixture.run();
            assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
            assertThat(result.detail()).contains(DeployLayout.UPDATER_SH);
            assertThat(fixture.events).isEmpty();
            assertThat(fixture.lib.resolve(DeployLayout.UPDATER_SH)).hasBinaryContent(OLD_SCRIPT);
            assertThat(fixture.lib.resolve(DeployLayout.CLI_JAR)).hasBinaryContent(OLD_CLI);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7393")
    @Test
    @DisplayName("MIGRATE happy path executes backup, marker, swap, migrate, start, health check, and clears marker")
    void migrateHappyPath(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.stageRelease("17.0.3");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(fixture.events).containsExactly("stop", "backup", "migrate", "start");
        assertThat(fixture.markedDuringMigration).as("the marker while the schema changes").isTrue();
        assertThat(fixture.lib.resolve(DeployLayout.CLI_JAR)).hasBinaryContent(NEW_CLI);
        assertThat(fixture.mcpProbes).as("health checks").hasPositiveValue();
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isFalse();
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.SUCCEEDED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7394")
    @Test
    @DisplayName("slow startup past 30 simulated seconds succeeds without waiting in real time")
    void slowStartupWaitsPastThirtySeconds(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 46;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        assertThat(fixture.sleeps).isEqualTo(45);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.SUCCEEDED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7395")
    @Test
    @DisplayName("health failure after JARS_ONLY swap rolls back jars and verifies previous services healthy")
    void healthFailureRollsBackJars(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 999;
        fixture.mcpFailStateAtAttempt = 4;
        fixture.healthyAfterRollback = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.succeeded()).isFalse();
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.ROLLED_BACK);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo(OLD_ADMIN);
        assertThat(Files.readString(fixture.lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE)).strip())
                .isEqualTo("17.0.2");
        assertThat(fixture.events).containsExactly("stop", "start", "stop", "start");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7396")
    @Test
    @DisplayName("health ceiling exhaustion rolls back jars and reports ceiling message")
    void healthCeilingTriggersRollback(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.healthCeiling = Duration.ofSeconds(12);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 999;
        fixture.healthyAfterRollback = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.detail()).contains("12s safety ceiling");
        assertThat(fixture.sleeps).isEqualTo(12);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7397")
    @Test
    @DisplayName("AUTO_RESTART and restart count growth abort health wait immediately and roll back")
    void crashLoopAbortsImmediately(@TempDir Path root) throws Exception {
        Fixture autoRestart = new Fixture(root.resolve("auto"), "17.0.2", true);
        autoRestart.stageRelease("17.0.3");
        autoRestart.mcpUpAtAttempt = 999;
        autoRestart.mcpAutoRestartAtAttempt = 2;
        autoRestart.healthyAfterRollback = true;
        HostUpdateApplyResult autoResult = autoRestart.run();
        assertThat(autoResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(autoResult.detail()).contains("auto-restart");
        assertThat(autoRestart.sleeps).isEqualTo(1);

        Fixture restartGrew = new Fixture(root.resolve("restarts"), "17.0.2", true);
        restartGrew.stageRelease("17.0.3");
        restartGrew.mcpUpAtAttempt = 999;
        restartGrew.mcpRestartGrowthAtAttempt = 3;
        restartGrew.healthyAfterRollback = true;
        HostUpdateApplyResult grewResult = restartGrew.run();
        assertThat(grewResult.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(grewResult.detail()).contains("restarted after a crash");
        assertThat(restartGrew.sleeps).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7398")
    @Test
    @DisplayName("failed recovery after rollback writes RECOVERY_REQUIRED")
    void rollbackRecoveryFailureMarksRecoveryRequired(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 999;
        fixture.mcpFailStateAtAttempt = 1;
        fixture.healthyAfterRollback = false;
        fixture.rollbackAlwaysFailsStart = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.RECOVERY_REQUIRED);
        assertThat(fixture.releases).as("services that stay stopped keep their start type").isEqualTo(1);
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7399")
    @Test
    @DisplayName("database backup failure restarts services and leaves old jars and FAILED status")
    void backupFailureRestartsWithoutSwap(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.backupFailure = new IOException("pg_dump exited 1");
        fixture.stageRelease("17.0.3");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.FAILED);
        assertThat(fixture.events).containsExactly("stop", "backup", "start");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7852")
    @Test
    @DisplayName("an update that cannot stop the admin web fails with the old jars in place and both services running")
    void aFailedStopLeavesBothServicesRunning(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.adminStopFailure = new IOException("veridger-admin stop failed");
        fixture.stageRelease("17.0.3");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(fixture.readStatus().detail()).contains("veridger-admin stop failed");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.MCP_JAR))).isEqualTo(OLD_MCP);
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo(OLD_ADMIN);
        assertThat(fixture.running).as("running services").containsExactlyInAnyOrder("veridger", "veridger-admin");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7400")
    @Test
    @DisplayName("database migration failure stops services, keeps recovery marker, and records RECOVERY_REQUIRED")
    void migrationFailureMarksRecoveryRequired(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.plan = HostUpdateDatabaseOperations.Plan.MIGRATE;
        fixture.migrateFailure = new IOException("migration sql failed");
        fixture.stageRelease("17.0.3");

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.RECOVERY_REQUIRED);
        assertThat(fixture.readStatus().state()).isEqualTo(UpdateState.RECOVERY_REQUIRED);
        assertThat(result.detail()).contains("backup-");
        assertThat(Files.exists(fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE))).isTrue();
        assertThat(Files.exists(fixture.updDir.resolve("request.properties"))).isFalse();
        assertThat(fixture.events).containsExactly("stop", "backup", "migrate", "stop");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8096")
    @Test
    @DisplayName("an update without a migration leaves a recovery marker alone that it did not write, and one that cannot be removed does not undo the update")
    void aMarkerOfAnotherIsNoPartOfAnUpdateWithoutAMigration(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        Path marker = fixture.lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE);
        fixture.atFirstStop = _ -> Files.createFile(Files.createDirectory(marker).resolve("not-empty"));

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        assertThat(fixture.installedVersion()).hasContent("17.0.3");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(NEW_CLI);
        assertThat(marker).isNotEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8097")
    @Test
    @DisplayName("a rollback gives the installation the version back that it had, or none, so the same update can be tried again")
    void aRollbackBringsTheVersionBack(@TempDir Path root) throws Exception {
        for (String installed : new @Nullable String[] {"17.0.2", null}) {
            Fixture fixture = new Fixture(root.resolve("installed-" + installed), installed, true);
            for (String jar : HostUpdateApplyOptions.SERVER_JARS) {
                writeJarWithManifestVersion(fixture.lib.resolve(jar));
            }
            fixture.stageRelease("17.2.0");
            fixture.healthyAfterRollback = true;
            fixture.probeFailure = new IllegalStateException("probe failure");
            // as an update that fails after it has written its version
            fixture.atFirstStop = _ -> Files.writeString(fixture.installedVersion(), "17.2.0\n");

            assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
            if (installed == null) {
                assertThat(fixture.installedVersion()).doesNotExist();
            } else {
                assertThat(fixture.installedVersion()).hasContent(installed);
            }

            fixture.probeFailure = null;
            fixture.inRollback = false;
            fixture.events.clear();
            fixture.stageRelease("17.2.0");
            assertThat(fixture.run().outcome()).as("the second try").isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8098")
    @Test
    @DisplayName("the health ceiling holds for the two services together: what the MCP server took is no longer there for the admin web")
    void theCeilingHoldsForBothServicesTogether(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.healthCeiling = Duration.ofSeconds(12);
        fixture.stageRelease("17.0.3");
        fixture.mcpUpAtAttempt = 9;
        fixture.adminNeverUp = true;
        fixture.healthyAfterRollback = true;

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);
        assertThat(result.detail()).contains("Admin", "12s safety ceiling");
        assertThat(fixture.sleeps).isEqualTo(12);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8099")
    @Test
    @DisplayName("a failure whose message is a path alone names its kind too")
    void aFailureOfAFileNamesItsKind(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.adminStopFailure = new AccessDeniedException("/lib/veridger");
        fixture.stageRelease("17.0.3");

        assertThat(fixture.run().detail()).isEqualTo("AccessDeniedException: /lib/veridger");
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
        /** The services that run now: both before the update; they stop one after the other, the MCP server first. */
        final Set<String> running = new LinkedHashSet<>(List.of("veridger", "veridger-admin"));

        /** The services that the operator had disabled before the update. */
        final Set<String> disabled = new LinkedHashSet<>();

        Duration healthCeiling = Duration.ofSeconds(600);
        byte[] newCli = NEW_CLI;
        byte[] downloadedScript = NEW_SCRIPT;
        boolean scriptsListed = true;
        HostCommands training = HostUpdateApplyServiceTest::trainingJvm;
        @Nullable FolderChange atFirstStop;
        HostUpdateDatabaseOperations.Plan plan = HostUpdateDatabaseOperations.Plan.JARS_ONLY;
        @Nullable IOException adminStopFailure;
        @Nullable IOException planFailure;
        @Nullable IOException backupFailure;
        @Nullable IOException migrateFailure;
        @Nullable RuntimeException probeFailure;
        int mcpUpAtAttempt = 1;
        int mcpFailStateAtAttempt;
        int mcpAutoRestartAtAttempt;
        int mcpRestartGrowthAtAttempt;
        boolean adminNeverUp;
        boolean healthyAfterRollback;
        boolean rollbackAlwaysFailsStart;
        boolean inRollback;
        boolean markedDuringMigration;
        int sleeps;
        int releases;
        Instant now = START_TIME;

        final HostUpdateApplyService service;
        HostUpdateApplyService.KeyRelocation keys = (_, _) -> Optional.empty();

        Fixture(Path root, @Nullable String installedVersion, boolean createUpdateDirs) throws Exception {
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
            Files.write(lib.resolve(DeployLayout.SERVER_TOOL_JAR), OLD_TOOL);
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
                public TrainingDriver trainingDriver(Path l) {
                    return new TrainingDriver(l.resolve("driver.jar"), "ab".repeat(32), "org.example.Driver");
                }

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
                    markedDuringMigration = Files.exists(lib.resolve(HostUpdateApplyService.RECOVERY_MARKER_FILE));
                    if (migrateFailure != null) {
                        throw migrateFailure;
                    }
                }
            };

            HostUpdateServiceControl control = new HostUpdateServiceControl() {
                @Override
                public void stopServices(String mcp, String admin) throws IOException {
                    events.add("stop");
                    FolderChange change = atFirstStop;
                    if (change != null) {
                        atFirstStop = null;
                        change.apply(lib);
                    }
                    if (events.contains("start")) {
                        inRollback = true;
                        mcpProbes.set(0);
                    }
                    running.remove(mcp);
                    if (adminStopFailure != null) {
                        throw adminStopFailure;
                    }
                    running.remove(admin);
                }

                @Override
                public void releaseServices() {
                    releases++;
                }

                @Override
                public void startServices(String mcp, String admin) throws IOException {
                    events.add("start");
                    if (inRollback && rollbackAlwaysFailsStart) {
                        throw new IOException("failed to start previous service");
                    }
                    running.addAll(List.of(mcp, admin));
                    running.removeAll(disabled);
                }

                @Override
                public boolean keptOff(String service) {
                    return disabled.contains(service);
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
                if (probeFailure != null) {
                    throw probeFailure;
                }
                if (port == 8765) {
                    int attempt = mcpProbes.incrementAndGet();
                    return attempt >= mcpUpAtAttempt
                            ? HostUpdateHealthProbe.ProbeResult.healthy()
                            : HostUpdateHealthProbe.ProbeResult.unhealthy("starting");
                }
                if (adminNeverUp) {
                    return HostUpdateHealthProbe.ProbeResult.unhealthy("starting");
                }
                return HostUpdateHealthProbe.ProbeResult.healthy();
            };

            // the waits of the product, each one passed on the fake clock instead of waited
            Function<Duration, BackOff> waits = ceiling -> () -> {
                BackOffExecution product = HealthPolling.waits(ceiling).start();
                return () -> {
                    long wait = product.nextBackOff();
                    if (wait == BackOffExecution.STOP) {
                        return wait;
                    }
                    sleeps++;
                    now = now.plusMillis(wait);
                    return 0;
                };
            };

            this.service = new HostUpdateApplyService(
                    downloader, verifier, db, control, probe, clock, waits,
                    Files::createDirectory, (name, folder) -> keys.relocate(name, folder), spec -> training.run(spec), output);
        }

        void stageRelease(String version) throws Exception {
            stageRelease(version, "# veridger-release v" + version + "\n", false);
        }

        void stageRelease(String version, String headerLine,
                boolean duplicateCli) throws Exception {
            Files.createDirectories(stagedDir);
            Map<String, byte[]> jars = new LinkedHashMap<>();
            jars.put(DeployLayout.CLI_JAR, newCli);
            jars.put(DeployLayout.MCP_JAR, NEW_MCP);
            jars.put(DeployLayout.ADMIN_JAR, NEW_ADMIN);
            jars.put(DeployLayout.SERVER_TOOL_JAR, NEW_TOOL);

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
            if (scriptsListed) {
                for (String script : List.of(DeployLayout.UPDATER_SH, DeployLayout.UPDATER_CMD)) {
                    manifest.append(sha256(NEW_SCRIPT)).append("  ").append(script).append('\n');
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
                if (requested.getPath().contains("/v" + version + "/veridger-updater.")) {
                    return downloadedScript;
                }
                throw new ReleaseDownloadException(ReleaseDownloadException.Reason.HTTP_STATUS, 404, "not found");
            });
        }

        Path installedVersion() {
            return lib.resolve(HostUpdateApplyService.INSTALLED_VERSION_FILE);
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

    /** A move of the keys that only says when it was made and taken back. */
    private static HostUpdateApplyService.KeyRelocation recordedMove(List<String> events) {
        return (_, folder) -> {
            events.add("keys moved");
            return Optional.of(new AttachmentKeyRelocation.Moved(folder.resolve("attachment-keys"), folder.resolve("moved"),
                    () -> events.add("keys back")));
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8352")
    @Test
    @DisplayName("an update moves the attachment keys after the services stop, and keeps them there when it succeeds")
    void movesTheKeysWhileTheServicesAreStopped(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.keys = recordedMove(fixture.events);

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.SUCCEEDED);

        assertThat(fixture.events).containsSubsequence("stop", "keys moved", "start").doesNotContain("keys back");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8353")
    @Test
    @DisplayName("an update that rolls the jars back moves the attachment keys back before the services start again")
    void aRolledBackUpdateMovesTheKeysBack(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.keys = recordedMove(fixture.events);
        fixture.healthyAfterRollback = true;
        fixture.probeFailure = new IllegalStateException("probe failure");

        assertThat(fixture.run().outcome()).isEqualTo(HostUpdateApplyResult.Outcome.ROLLED_BACK);

        assertThat(fixture.events).containsSubsequence("keys moved", "start", "stop", "keys back", "start");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8354")
    @Test
    @DisplayName("an update whose move of the attachment keys fails stops with its reason, replaces no jar and starts the services again")
    void aFailedMoveOfTheKeysStopsTheUpdate(@TempDir Path root) throws Exception {
        Fixture fixture = new Fixture(root, "17.0.2", true);
        fixture.stageRelease("17.0.3");
        fixture.keys = (_, _) -> {
            throw new IOException("Both folders exist");
        };

        HostUpdateApplyResult result = fixture.run();

        assertThat(result.outcome()).isEqualTo(HostUpdateApplyResult.Outcome.FAILED);
        assertThat(result.detail()).contains("Both folders exist");
        assertThat(Files.readAllBytes(fixture.lib.resolve(DeployLayout.CLI_JAR))).isEqualTo(OLD_CLI);
        assertThat(fixture.events).containsSubsequence("stop", "start");
    }

    private static void writeJarWithManifestVersion(Path jarPath) throws IOException {
        try (OutputStream file = Files.newOutputStream(jarPath);
                ZipOutputStream zip = new ZipOutputStream(file)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write(("Manifest-Version: 1.0\r\nImplementation-Version: " + MANIFEST_FLOOR_VERSION + "\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
