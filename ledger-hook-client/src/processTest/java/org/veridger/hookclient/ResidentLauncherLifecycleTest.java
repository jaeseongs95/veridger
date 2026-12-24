// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;

/** Lifecycle, retirement, startup-wait, timeout, and interruption tests for {@link ResidentLauncher}. */
@VeridgerKind("CLI")
class ResidentLauncherLifecycleTest {

    /** Ends the process of this pid and waits for its exit handle to finish. */
    static void terminatePid(long pid) {
        ProcessHandle.of(pid).ifPresent(ResidentLauncherLifecycleTest::end);
    }

    private static void end(ProcessHandle handle) {
        handle.destroyForcibly();
        handle.onExit().orTimeout(10, TimeUnit.SECONDS).exceptionally(ignored -> handle).join();
    }

    /**
     * Removes the runtime folder of the copies of the jar, retrying for up to 5 s, after a program that ended on its own: the
     * test does not know its pid, so the release of its files cannot be waited for ({@link #terminatePid} waits for that).
     */
    static void awaitRuntimeCleanup(Path home) throws InterruptedException {
        Path runtimeDir = home.resolve(".veridger").resolve("resident-runtime");
        if (!Waits.until(Duration.ofSeconds(5), () -> !Files.exists(runtimeDir) || tryDeleteTree(runtimeDir))) {
            tryDeleteTree(runtimeDir);
        }
    }

    private static boolean tryDeleteTree(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
            return !Files.exists(root);
        } catch (IOException busy) {
            return false;
        }
    }

    /** Ends every process that was started for this state folder, found by its command line; answers whether there was one. */
    private static boolean terminateProgramsOf(StateFolder state) {
        String stateDir = state.directory().toString();
        long selfPid = ProcessHandle.current().pid();
        List<ProcessHandle> programs = ProcessHandle.allProcesses()
                .filter(candidate -> candidate.pid() != selfPid && matchesStateDirectory(candidate, stateDir)).toList();
        programs.forEach(ResidentLauncherLifecycleTest::end);
        return !programs.isEmpty();
    }

    private static boolean matchesStateDirectory(ProcessHandle handle, String stateDir) {
        var info = handle.info();
        if (info.arguments().isPresent()) {
            for (String arg : info.arguments().get()) {
                if (stateDir.equals(arg)) {
                    return true;
                }
            }
        }
        return info.commandLine().map(line -> line.contains(stateDir)).orElse(false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1428")
    @Test
    @DisplayName("detached wraps the resident command with sh -c and the POSIX detach script")
    void detachedBuildsExpectedShellInvocation() {
        List<String> command = List.of("/usr/bin/java", "-jar", "/opt/ledger-hook-resident.jar", "start");
        assertThat(ResidentLauncher.detached(command)).containsExactly(
                "/bin/sh", "-c", ResidentLauncher.DETACH_SCRIPT, "sh",
                "/usr/bin/java", "-jar", "/opt/ledger-hook-resident.jar", "start");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1429")
    @Test
    @DisplayName("ensureRunning wraps state directory IOException in ResidentException")
    void ensureRunningWrapsIoExceptionInResidentException(@TempDir Path dir) throws IOException {
        Path blockingFile = Files.writeString(dir.resolve("not-a-directory"), "x", StandardCharsets.UTF_8);
        ResidentLauncher launcher = ClientSetup.of(
                ClientSetup.environment(dir, ClientSetup.placeholderJars(dir), ClientSetup.currentJava()),
                new StateFolder(blockingFile)).launcher();

        assertThatThrownBy(() -> launcher.ensureRunning(1000))
                .isInstanceOf(ResidentException.class)
                .hasMessageContaining("cannot be started")
                .hasCauseInstanceOf(FileAlreadyExistsException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1430")
    @Test
    @DisplayName("WCL-14 ensureRunning spawns a runnable resident jar and returns its address once published, within the deadline of the start command (a real start is not raced against a shorter time)")
    void ensureRunningSpawnsAndReturnsPublishedAddress(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, StubJar.create(dir, ReadyResidentStub.class));

        ResidentAddress started = setup.launcher().ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);
        try {
            assertThat(started.port()).isEqualTo(54321);
            assertThat(started.build()).isEqualTo(setup.jar().build());
            assertThat(started.pid()).isNotEqualTo(ProcessHandle.current().pid());
            assertThat(setup.processes().isLive(started)).isTrue();
        } finally {
            terminatePid(started.pid());
            awaitRuntimeCleanup(setup.home());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1431")
    @Test
    @DisplayName("ensureRunning times out with a clear error when a live spawned resident never publishes its address")
    void ensureRunningTimesOutWhenSpawnedResidentNeverBecomesReady(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, StubJar.create(dir, SlowResidentStub.class));
        ResidentLauncher launcher = setup.launcher();

        try {
            assertThatThrownBy(() -> launcher.ensureRunning(150))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("did not get ready in time");
        } finally {
            Path pidMarker = setup.state().directory().resolve(SlowResidentStub.MARKER);
            if (!terminateProgramsOf(setup.state())) {
                Waits.until(Duration.ofSeconds(15), () -> Files.isRegularFile(pidMarker));
            }
            if (Files.isRegularFile(pidMarker)) {
                terminatePid(Long.parseLong(Files.readString(pidMarker, StandardCharsets.UTF_8)));
            }
            awaitRuntimeCleanup(setup.home());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1432")
    @Test
    @DisplayName("WCL-15 ensureRunning retires an older build via /stop and starts the new build, within the deadline of the start command")
    void ensureRunningRetiresOlderBuildGracefullyAndStartsReplacement(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, StubJar.create(dir, ReadyResidentStub.class));

        try (SleepingProcess old = new SleepingProcess(SleepingProcess.UNTIL_ENDED);
                StopServer stopServer = new StopServer(200, old::end)) {
            ResidentAddress oldAddress = old.address(stopServer.port(), "old-build-v0");
            setup.publish(oldAddress);

            ResidentAddress replacement = setup.launcher().ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);

            assertThat(stopServer.requests()).isEqualTo(1);
            old.assertEnded();
            assertThat(replacement.build()).isEqualTo(setup.jar().build());
            assertThat(replacement.pid()).isNotEqualTo(oldAddress.pid());
        } finally {
            terminateProgramsOf(setup.state());
            // the replacement is named by the address file too, should its command line not be readable here
            setup.addressFile().read().ifPresent(address -> terminatePid(address.pid()));
            awaitRuntimeCleanup(setup.home());
        }
    }

    /** The launcher ends this program of an older build by force; the start that follows fails, because its file is no program. */
    private static void assertForcedEndThenFailedStart(ClientSetup setup, ResidentLauncher launcher, SleepingProcess old, int port)
            throws Exception {
        setup.publish(old.address(port, "older-build"));

        assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS))
                .isInstanceOf(ResidentException.class)
                .hasMessageContaining("ended while starting");
        old.assertEnded();
        assertThat(setup.state().addressFile()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1433")
    @Test
    @DisplayName("WCL-16 ensureRunning forcibly destroys an older build that acknowledges /stop without exiting; the start that follows fails because its program ended, which no deadline overtakes")
    void ensureRunningForceDestroysStubbornOlderBuild(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));

        try (SleepingProcess stubborn = new SleepingProcess(SleepingProcess.UNTIL_ENDED);
                StopServer stopServer = new StopServer(200, () -> { })) {
            // the wait for the program that does not end is as long as in the product, on a clock that jumps over it
            assertForcedEndThenFailedStart(setup, setup.launcher(new SkippingTicker(ResidentLauncher.GONE_WAIT_MILLIS)), stubborn,
                    stopServer.port());
            assertThat(stopServer.requests()).isEqualTo(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1434")
    @Test
    @DisplayName("WCL-17 ensureRunning forcibly destroys an older build when /stop fails with ResidentException; the start that follows fails because its program ended, which no deadline overtakes")
    void ensureRunningForceDestroysUnreachableOlderBuild(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));

        try (SleepingProcess unreachable = new SleepingProcess(SleepingProcess.UNTIL_ENDED)) {
            assertForcedEndThenFailedStart(setup, setup.launcher(), unreachable, StopServer.closedPort());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1435")
    @Test
    @DisplayName("awaitGone waits until a short-lived process exits and propagates thread interruption as ResidentException")
    void awaitGoneWaitsForExitAndHandlesInterruption(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        ResidentLauncher launcher = setup.launcher();

        try (SleepingProcess shortLived = new SleepingProcess(Duration.ofMillis(120))) {
            launcher.awaitGone(shortLived.address(12345, setup.jar().build()));
            shortLived.assertEnded();
        }

        ResidentAddress self = setup.ownAddress(12345);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> launcher.awaitGone(self))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("interrupted")
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            boolean _ = Thread.interrupted();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1436")
    @Test
    @DisplayName("WCL-13 ensureRunning waits while another starter holds the startup lock and returns the address it publishes: the starter publishes during the first pause of the wait, on the clock of the test, and the wait ends with the next look")
    void ensureRunningReturnsAddressPublishedByLockHolder(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        OwnerOnlyFiles files = setup.files();
        FakeTicker ticker = new FakeTicker();
        ResidentLauncher launcher = new ResidentLauncher(setup.state(), setup.environment(), setup.jar(), setup.finder(),
                setup.client(), setup.processes(), setup.addressFile(), ResidentLauncher.GONE_WAIT_MILLIS, ticker, null);

        ResidentAddress published = setup.ownAddress(54322);
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch publish = new CountDownLatch(1);
        CountDownLatch letGo = new CountDownLatch(1);
        // the bounds of 60 s only keep a broken launcher from hanging the build; the order of the events decides the case
        ticker.beforePause(() -> {
            publish.countDown();
            assertThat(letGo.await(60, TimeUnit.SECONDS)).as("the starter published and let go of the lock").isTrue();
        });
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> starter = pool.submit(() -> {
                try (FileChannel channel = FileChannel.open(setup.state().startupLock(),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        FileLock lock = channel.lock()) {
                    assertThat(lock.isValid()).isTrue();
                    lockHeld.countDown();
                    assertThat(publish.await(60, TimeUnit.SECONDS)).as("the other call waits").isTrue();
                    setup.addressFile().write(published, files);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                }
            });
            assertThat(lockHeld.await(60, TimeUnit.SECONDS)).isTrue();
            // the pool has one thread: this runs once the starter has published and let go of the lock
            pool.submit(letGo::countDown);

            ResidentAddress found = launcher.ensureRunning(3_000);
            assertThat(found).isEqualTo(published);
            assertThat(ticker.pauses()).as("one pause while the lock was held").isEqualTo(1);
            assertThat(ticker.elapsedMillis()).isEqualTo(ResidentLauncher.POLL_MILLIS);
            starter.get(60, TimeUnit.SECONDS);
        }
    }

    /** Minimal executable JAR main class that writes a valid resident address file and stays alive. */
    public static final class ReadyResidentStub {

        static void main(String[] args) throws IOException, InterruptedException {
            StubJar.Program.publish(Path.of(args[1]), "54321", args[2]);
            Thread.sleep(15_000L);
        }
    }

    /** Minimal executable JAR main class that stays alive without writing an address file. */
    public static final class SlowResidentStub {

        static final String MARKER = "slow.pid";

        static void main(String[] args) throws IOException, InterruptedException {
            StubJar.Program.name(Path.of(args[1]), MARKER);
            Thread.sleep(10_000L);
        }
    }
}
