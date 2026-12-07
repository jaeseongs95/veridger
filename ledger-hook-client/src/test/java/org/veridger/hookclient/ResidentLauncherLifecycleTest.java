// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/** Lifecycle, retirement, startup-wait, timeout, and interruption tests for {@link ResidentLauncher}. */
class ResidentLauncherLifecycleTest {

    private static final String SECRET = ResidentAddress.newSecret();

    private static Path currentJavaExecutable() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    private static ClientEnvironment env(Path home, Path tmp, Path clientJar, Path keyDir) {
        return new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                keyDir.toString(), currentJavaExecutable(), tmp, clientJar);
    }

    private static Path createInvalidJars(Path dir, String residentBody) throws IOException {
        Path clientJar = dir.resolve("ledger-hook-client.jar");
        Path residentJar = dir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(clientJar, "client-jar-placeholder", StandardCharsets.UTF_8);
        Files.writeString(residentJar, residentBody, StandardCharsets.UTF_8);
        return clientJar;
    }

    static Path createStubJar(Path dir, Class<?> mainClass) throws IOException {
        Path clientJar = dir.resolve("ledger-hook-client.jar");
        Path residentJar = dir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(clientJar, "client-jar-placeholder", StandardCharsets.UTF_8);

        String entryName = mainClass.getName().replace('.', '/') + ".class";
        byte[] bytecode;
        try (InputStream in = mainClass.getClassLoader().getResourceAsStream(entryName)) {
            assertThat(in).as("compiled class bytes for " + entryName).isNotNull();
            bytecode = in.readAllBytes();
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, mainClass.getName());
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(residentJar), manifest)) {
            jar.putNextEntry(new JarEntry(entryName));
            jar.write(bytecode);
            jar.closeEntry();
        }
        return clientJar;
    }

    private static Process startSleeper(long millis) throws IOException {
        return new ProcessBuilder(
                currentJavaExecutable().toString(),
                "-XX:+UseSerialGC",
                "-Xmx64m",
                "-cp", System.getProperty("java.class.path"),
                SleepingTarget.class.getName(),
                Long.toString(millis))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private static long startMillisOf(Process process) {
        return process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }

    private static int unusedLoopbackPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    /**
     * Ends the process of this pid and returns once it has let go of all it held ({@link #awaitLetGo}). A process that is
     * already seen ended ({@link ProcessHandle#of} no longer finds it) may still hold its files, so its release is waited for
     * too.
     */
    static void terminatePid(long pid) {
        ProcessHandle.of(pid).ifPresent(ResidentLauncherLifecycleTest::end);
        awaitLetGo(pid);
    }

    private static void end(ProcessHandle handle) {
        handle.destroyForcibly();
        handle.onExit().orTimeout(10, TimeUnit.SECONDS).exceptionally(ignored -> handle).join();
    }

    /**
     * Waits up to 10 s until the ended process of this pid has let go of all it held, with the signal that the product uses
     * before it prunes the copy of a jar ({@link ResidentLauncher#processReleased}): on Windows a process holds its files a
     * moment after its exit code is set, which is all that {@link ProcessHandle#onExit} waits for, so the copy of the jar of a
     * stub could not be removed with the temporary folder of the test yet.
     */
    private static void awaitLetGo(long pid) {
        if (!ResidentLauncher.processReleased(pid, 10_000)) {
            throw new AssertionError("the ended process " + pid + " did not let go of its files within 10 s");
        }
    }

    /**
     * Removes the runtime folder of the copies of the jar, retrying for up to 5 s, after a program that ended on its own: the
     * test does not know its pid, so the release of its files cannot be waited for ({@link #terminatePid} waits for that).
     */
    static void awaitRuntimeCleanup(Path home) throws InterruptedException {
        Path runtimeDir = home.resolve(".veridger").resolve("resident-runtime");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Files.exists(runtimeDir) && System.nanoTime() < deadline) {
            if (tryDeleteTree(runtimeDir)) {
                return;
            }
            Thread.sleep(50L);
        }
        tryDeleteTree(runtimeDir);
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

    @Test
    @DisplayName("detached wraps the resident command with sh -c and the POSIX detach script")
    void detachedBuildsExpectedShellInvocation() {
        List<String> command = List.of("/usr/bin/java", "-jar", "/opt/ledger-hook-resident.jar", "start");
        assertThat(ResidentLauncher.detached(command)).containsExactly(
                "/bin/sh", "-c", ResidentLauncher.DETACH_SCRIPT, "sh",
                "/usr/bin/java", "-jar", "/opt/ledger-hook-resident.jar", "start");
    }

    @Test
    @DisplayName("ensureRunning wraps state directory IOException in ResidentException")
    void ensureRunningWrapsIoExceptionInResidentException(@TempDir Path dir) throws IOException {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createInvalidJars(dir, "placeholder");
        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);

        Path blockingFile = Files.writeString(dir.resolve("not-a-directory"), "x", StandardCharsets.UTF_8);
        StateFolder state = new StateFolder(blockingFile);
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 1000), processes, addressFile);

        assertThatThrownBy(() -> launcher.ensureRunning(1000))
                .isInstanceOf(ResidentException.class)
                .hasMessageContaining("cannot be started")
                .hasCauseInstanceOf(FileAlreadyExistsException.class);
    }

    @Test
    @DisplayName("WCL-14 ensureRunning spawns a runnable resident jar and returns its address once published, within the deadline of the start command (a real start is not raced against a shorter time)")
    void ensureRunningSpawnsAndReturnsPublishedAddress(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createStubJar(dir, ReadyResidentStub.class);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2000), processes, addressFile);

        ResidentAddress started = launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);
        try {
            assertThat(started.port()).isEqualTo(54321);
            assertThat(started.build()).isEqualTo(jar.build());
            assertThat(started.pid()).isNotEqualTo(ProcessHandle.current().pid());
            assertThat(processes.isLive(started)).isTrue();
        } finally {
            terminatePid(started.pid());
            awaitRuntimeCleanup(home);
        }
    }

    @Test
    @DisplayName("ensureRunning times out with a clear error when a live spawned resident never publishes its address")
    void ensureRunningTimesOutWhenSpawnedResidentNeverBecomesReady(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createStubJar(dir, SlowResidentStub.class);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2000), processes, addressFile);

        try {
            assertThatThrownBy(() -> launcher.ensureRunning(150))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("did not get ready in time");
        } finally {
            String markerDir = state.directory().toString();
            long selfPid = ProcessHandle.current().pid();
            boolean terminatedByCmdLine = false;
            for (ProcessHandle candidate : ProcessHandle.allProcesses().toList()) {
                if (candidate.pid() != selfPid && matchesStateDirectory(candidate, markerDir)) {
                    terminateHandle(candidate);
                    terminatedByCmdLine = true;
                }
            }
            Path pidMarker = state.directory().resolve("slow.pid");
            if (!terminatedByCmdLine) {
                long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (!Files.isRegularFile(pidMarker) && System.nanoTime() < waitDeadline) {
                    Thread.sleep(25L);
                }
            }
            if (Files.isRegularFile(pidMarker)) {
                String text = Files.readString(pidMarker, StandardCharsets.UTF_8).strip();
                if (!text.isEmpty()) {
                    terminatePid(Long.parseLong(text));
                }
            }
            awaitRuntimeCleanup(home);
        }
    }

    static boolean matchesStateDirectory(ProcessHandle handle, String stateDir) {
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

    /** {@link #terminatePid} for a process found by its handle. */
    static void terminateHandle(ProcessHandle handle) {
        end(handle);
        awaitLetGo(handle.pid());
    }

    @Test
    @DisplayName("WCL-15 ensureRunning retires an older build via /stop and starts the new build, within the deadline of the start command")
    void ensureRunningRetiresOlderBuildGracefullyAndStartsReplacement(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createStubJar(dir, ReadyResidentStub.class);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());

        Process oldChild = startSleeper(30_000L);
        AtomicBoolean stopCalled = new AtomicBoolean();
        HttpServer stopServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stopServer.createContext("/stop", exchange -> {
            try (exchange) {
                stopCalled.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
            oldChild.destroyForcibly();
        });
        stopServer.start();
        ResidentAddress replacement = null;
        try {
            ResidentAddress oldAddress = new ResidentAddress(stopServer.getAddress().getPort(),
                    oldChild.pid(), startMillisOf(oldChild), "old-build-v0", SECRET);
            addressFile.write(oldAddress, files);

            ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                    new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2000), processes, addressFile);
            replacement = launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);

            assertThat(stopCalled).isTrue();
            assertThat(oldChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(oldChild.isAlive()).isFalse();
            assertThat(replacement.build()).isEqualTo(jar.build());
            assertThat(replacement.pid()).isNotEqualTo(oldChild.pid());
        } finally {
            stopServer.stop(0);
            oldChild.destroyForcibly();
            oldChild.waitFor(5, TimeUnit.SECONDS);
            if (replacement != null) {
                terminatePid(replacement.pid());
            }
            String markerDir = state.directory().toString();
            long selfPid = ProcessHandle.current().pid();
            for (ProcessHandle candidate : ProcessHandle.allProcesses().toList()) {
                if (candidate.pid() != selfPid && matchesStateDirectory(candidate, markerDir)) {
                    terminateHandle(candidate);
                }
            }
            awaitRuntimeCleanup(home);
        }
    }

    @Test
    @DisplayName("WCL-16 ensureRunning forcibly destroys an older build that acknowledges /stop without exiting; the start that follows fails because its program ended, which no deadline overtakes")
    void ensureRunningForceDestroysStubbornOlderBuild(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createInvalidJars(dir, "not-a-jar");

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());

        Process stubborn = startSleeper(30_000L);
        AtomicBoolean stopCalled = new AtomicBoolean();
        HttpServer stopServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stopServer.createContext("/stop", exchange -> {
            try (exchange) {
                stopCalled.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        stopServer.start();
        try {
            ResidentAddress oldAddress = new ResidentAddress(stopServer.getAddress().getPort(),
                    stubborn.pid(), startMillisOf(stubborn), "stubborn-old-build", SECRET);
            addressFile.write(oldAddress, files);

            ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                    new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2000), processes, addressFile);

            assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("ended while starting");
            assertThat(stopCalled).isTrue();
            assertThat(stubborn.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(stubborn.isAlive()).isFalse();
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            stopServer.stop(0);
            stubborn.destroyForcibly();
            stubborn.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("WCL-17 ensureRunning forcibly destroys an older build when /stop fails with ResidentException; the start that follows fails because its program ended, which no deadline overtakes")
    void ensureRunningForceDestroysUnreachableOlderBuild(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createInvalidJars(dir, "not-a-jar");

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());

        Process unreachable = startSleeper(30_000L);
        try {
            ResidentAddress oldAddress = new ResidentAddress(unusedLoopbackPort(),
                    unreachable.pid(), startMillisOf(unreachable), "unreachable-old-build", SECRET);
            addressFile.write(oldAddress, files);

            ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                    new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 2000), processes, addressFile);

            assertThatThrownBy(() -> launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("ended while starting");
            assertThat(unreachable.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(unreachable.isAlive()).isFalse();
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            unreachable.destroyForcibly();
            unreachable.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("awaitGone waits until a short-lived process exits and propagates thread interruption as ResidentException")
    void awaitGoneWaitsForExitAndHandlesInterruption(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createInvalidJars(dir, "placeholder");

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar,
                new ResidentFinder(addressFile, processes), new ResidentClient(new Wire(), 1000), processes, addressFile);

        Process shortLived = startSleeper(120L);
        try {
            ResidentAddress childAddress = new ResidentAddress(12345, shortLived.pid(),
                    startMillisOf(shortLived), jar.build(), SECRET);
            launcher.awaitGone(childAddress);
            assertThat(shortLived.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(shortLived.isAlive()).isFalse();
        } finally {
            shortLived.destroyForcibly();
            shortLived.waitFor(5, TimeUnit.SECONDS);
        }

        ResidentAddress self = new ResidentAddress(12345, ProcessHandle.current().pid(),
                processes.startOfCurrent(), jar.build(), SECRET);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> launcher.awaitGone(self))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("interrupted")
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("WCL-13 ensureRunning waits while another starter holds the startup lock and returns the address it publishes: the starter publishes during the first pause of the wait, on the clock of the test, and the wait ends with the next look")
    void ensureRunningReturnsAddressPublishedByLockHolder(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createInvalidJars(dir, "placeholder");

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());
        FakeTicker ticker = new FakeTicker();
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, new ResidentFinder(addressFile, processes),
                new ResidentClient(new Wire(), 1000), processes, addressFile, ResidentLauncher.GONE_WAIT_MILLIS, ticker, null);

        ResidentAddress published = new ResidentAddress(54322, ProcessHandle.current().pid(),
                processes.startOfCurrent(), jar.build(), SECRET);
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
                try (FileChannel channel = FileChannel.open(state.startupLock(),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        FileLock lock = channel.lock()) {
                    assertThat(lock.isValid()).isTrue();
                    lockHeld.countDown();
                    assertThat(publish.await(60, TimeUnit.SECONDS)).as("the other call waits").isTrue();
                    addressFile.write(published, files);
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

    /** Minimal sleeping target process for retirement and liveness tests. */
    public static final class SleepingTarget {

        public static void main(String[] args) throws InterruptedException {
            long millis = args.length > 0 ? Long.parseLong(args[0]) : 30_000L;
            Thread.sleep(millis);
        }
    }

    /** Minimal executable JAR main class that writes a valid resident address file and stays alive. */
    public static final class ReadyResidentStub {

        public static void main(String[] args) throws IOException, InterruptedException {
            Path stateDir = Path.of(args[1]);
            String build = args[2];
            long pid = ProcessHandle.current().pid();
            long start = ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(0L);
            byte[] secretBytes = new byte[32];
            new SecureRandom().nextBytes(secretBytes);
            String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);
            String body = "port=54321\npid=" + pid + "\nprocessStart=" + start
                    + "\nbuild=" + build + "\nsecret=" + secret + "\n";
            Path tmp = stateDir.resolve("address.tmp-" + pid);
            Files.writeString(tmp, body, StandardCharsets.UTF_8);
            Files.move(tmp, stateDir.resolve("address"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Thread.sleep(15_000L);
        }
    }

    /** Minimal executable JAR main class that stays alive without writing an address file. */
    public static final class SlowResidentStub {

        public static void main(String[] args) throws IOException, InterruptedException {
            Path stateDir = Path.of(args[1]);
            long pid = ProcessHandle.current().pid();
            Path tmp = stateDir.resolve("slow.pid.tmp-" + pid);
            Files.writeString(tmp, Long.toString(pid), StandardCharsets.UTF_8);
            Files.move(tmp, stateDir.resolve("slow.pid"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Thread.sleep(10_000L);
        }
    }
}
