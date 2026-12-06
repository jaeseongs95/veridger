// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/** Recovery, retry-once, stop, and factory validation tests for {@link HookClient}. */
class HookClientRecoveryTest {

    private static final String SECRET = ResidentAddress.newSecret();

    private static Path currentJavaExecutable() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    private static Path createJars(Path dir) throws IOException {
        Path clientJar = dir.resolve("ledger-hook-client.jar");
        Files.writeString(clientJar, "client-jar-placeholder", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(ResidentJar.FILE_NAME), "not-a-valid-jar", StandardCharsets.UTF_8);
        return clientJar;
    }

    private static ClientEnvironment env(Path home, Path tmp, Path clientJar, Path keyDir) {
        return new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                keyDir.toString(), currentJavaExecutable(), tmp, clientJar);
    }

    private static Process startSleeper(long millis) throws IOException {
        return new ProcessBuilder(
                currentJavaExecutable().toString(),
                "-XX:+UseSerialGC",
                "-Xmx64m",
                "-cp", System.getProperty("java.class.path"),
                ResidentLauncherLifecycleTest.SleepingTarget.class.getName(),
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

    @Test
    @DisplayName("HookClient factory refuses missing resident jar and invalid home directories")
    void factoryRefusesMissingJarAndInvalidHome(@TempDir Path dir) throws IOException {
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJarOnly = dir.resolve("ledger-hook-client.jar");
        Files.writeString(clientJarOnly, "client-only", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> HookClient.of(env(dir, tmp, clientJarOnly, keyDir)))
                .isInstanceOf(NoSuchFileException.class);

        ClientEnvironment relativeHome = new ClientEnvironment("relative-home", ProcessAccount.name().orElse(""),
                keyDir.toString(), currentJavaExecutable(), tmp, clientJarOnly);
        assertThatThrownBy(() -> HookClient.of(relativeHome))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("HookClient retries once when the initial resident refuses a call and exits, then succeeds against the replacement")
    void callRetriesOnceWhenInitialResidentExitsAndReplacementAnswers(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createJars(dir);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());
        Wire wire = new Wire();

        AtomicInteger replacementCalls = new AtomicInteger();
        HttpServer replacementServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        replacementServer.createContext("/call", exchange -> {
            try (exchange) {
                replacementCalls.incrementAndGet();
                wire.decodeCall(exchange.getRequestBody());
                byte[] body = wire.encode(new HookAnswer(0, "retried-ok".getBytes(StandardCharsets.UTF_8), new byte[0]));
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        replacementServer.start();

        Process exitingChild = startSleeper(30_000L);
        AtomicInteger staleCalls = new AtomicInteger();
        HttpServer staleServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        staleServer.createContext("/call", exchange -> {
            try (exchange) {
                staleCalls.incrementAndGet();
                ResidentAddress replacementAddress = new ResidentAddress(replacementServer.getAddress().getPort(),
                        ProcessHandle.current().pid(), processes.startOfCurrent(), jar.build(), SECRET);
                addressFile.write(replacementAddress, files);
                exchange.sendResponseHeaders(401, -1);
            }
            exitingChild.destroyForcibly();
        });
        staleServer.start();

        try {
            ResidentAddress staleAddress = new ResidentAddress(staleServer.getAddress().getPort(),
                    exitingChild.pid(), startMillisOf(exitingChild), jar.build(), SECRET);
            addressFile.write(staleAddress, files);

            HookClient hookClient = HookClient.of(environment);
            HookAnswer answer = hookClient.call(new HookCall(List.of("codex"), "{}".getBytes(StandardCharsets.UTF_8)));

            assertThat(answer.exit()).isZero();
            assertThat(answer.stdout()).asString(StandardCharsets.UTF_8).isEqualTo("retried-ok");
            assertThat(staleCalls).hasValue(1);
            assertThat(replacementCalls).hasValue(1);
            assertThat(exitingChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(exitingChild.isAlive()).isFalse();
        } finally {
            staleServer.stop(0);
            replacementServer.stop(0);
            exitingChild.destroyForcibly();
            exitingChild.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("HookClient destroys a live resident that refuses calls and stays alive, then attempts recovery via launcher")
    void callDestroysLiveBrokenResidentBeforeRetrying(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createJars(dir);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());

        Process broken = startSleeper(30_000L);
        try {
            ResidentAddress brokenAddress = new ResidentAddress(unusedLoopbackPort(),
                    broken.pid(), startMillisOf(broken), jar.build(), SECRET);
            addressFile.write(brokenAddress, files);

            HookClient hookClient = HookClient.of(environment);
            assertThatThrownBy(() -> hookClient.call(new HookCall(List.of("codex"), new byte[0])))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageContaining("ended while starting");
            assertThat(broken.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(broken.isAlive()).isFalse();
        } finally {
            broken.destroyForcibly();
            broken.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("HookClient stop ends both usable and other-build residents via /stop and destroys unreachable ones")
    void stopHandlesUsableOtherBuildAndUnreachableResidents(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createJars(dir);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());
        HookClient hookClient = HookClient.of(environment);

        // Case 1: Usable build stopped cleanly over HTTP /stop
        Process usableChild = startSleeper(30_000L);
        AtomicBoolean usableStopped = new AtomicBoolean();
        HttpServer usableServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        usableServer.createContext("/stop", exchange -> {
            try (exchange) {
                usableStopped.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
            usableChild.destroyForcibly();
        });
        usableServer.start();
        try {
            addressFile.write(new ResidentAddress(usableServer.getAddress().getPort(),
                    usableChild.pid(), startMillisOf(usableChild), jar.build(), SECRET), files);
            hookClient.stop();
            assertThat(usableStopped).isTrue();
            assertThat(usableChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(usableChild.isAlive()).isFalse();
        } finally {
            usableServer.stop(0);
            usableChild.destroyForcibly();
            usableChild.waitFor(5, TimeUnit.SECONDS);
        }

        // Case 2: Other build stopped cleanly over HTTP /stop
        Process otherChild = startSleeper(30_000L);
        AtomicBoolean otherStopped = new AtomicBoolean();
        HttpServer otherServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        otherServer.createContext("/stop", exchange -> {
            try (exchange) {
                otherStopped.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
            otherChild.destroyForcibly();
        });
        otherServer.start();
        try {
            addressFile.write(new ResidentAddress(otherServer.getAddress().getPort(),
                    otherChild.pid(), startMillisOf(otherChild), "other-build-xyz", SECRET), files);
            hookClient.stop();
            assertThat(otherStopped).isTrue();
            assertThat(otherChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(otherChild.isAlive()).isFalse();
        } finally {
            otherServer.stop(0);
            otherChild.destroyForcibly();
            otherChild.waitFor(5, TimeUnit.SECONDS);
        }

        // Case 3: Unreachable live resident is forcibly destroyed when /stop fails
        Process unreachableChild = startSleeper(30_000L);
        try {
            addressFile.write(new ResidentAddress(unusedLoopbackPort(),
                    unreachableChild.pid(), startMillisOf(unreachableChild), jar.build(), SECRET), files);
            hookClient.stop();
            assertThat(unreachableChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(unreachableChild.isAlive()).isFalse();
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            unreachableChild.destroyForcibly();
            unreachableChild.waitFor(5, TimeUnit.SECONDS);
        }

        // Case 4: Live resident that acknowledges HTTP 200 to /stop without exiting is forcibly destroyed and cleaned up
        Process stubbornChild = startSleeper(30_000L);
        AtomicBoolean stubbornStopCalled = new AtomicBoolean();
        HttpServer stubbornServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stubbornServer.createContext("/stop", exchange -> {
            try (exchange) {
                stubbornStopCalled.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        stubbornServer.start();
        try {
            addressFile.write(new ResidentAddress(stubbornServer.getAddress().getPort(),
                    stubbornChild.pid(), startMillisOf(stubbornChild), jar.build(), SECRET), files);
            hookClient.stop();
            assertThat(stubbornStopCalled).isTrue();
            assertThat(stubbornChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(stubbornChild.isAlive()).isFalse();
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            stubbornServer.stop(0);
            stubbornChild.destroyForcibly();
            stubbornChild.waitFor(5, TimeUnit.SECONDS);
        }

        // Case 5: Live resident returning HTTP 500 on /stop is forcibly destroyed and cleaned up
        Process errorChild = startSleeper(30_000L);
        HttpServer errorServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        errorServer.createContext("/stop", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(500, -1);
            }
        });
        errorServer.start();
        try {
            addressFile.write(new ResidentAddress(errorServer.getAddress().getPort(),
                    errorChild.pid(), startMillisOf(errorChild), jar.build(), SECRET), files);
            hookClient.stop();
            assertThat(errorChild.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(errorChild.isAlive()).isFalse();
            assertThat(state.addressFile()).doesNotExist();
        } finally {
            errorServer.stop(0);
            errorChild.destroyForcibly();
            errorChild.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("HookClient stop throws ResidentException and ClientCommand exits non-zero if a live resident survives destroy")
    void stopFailsNonZeroWhenResidentSurvivesForcedDestroy(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = createJars(dir);

        ClientEnvironment environment = env(home, tmp, clientJar, keyDir);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        AddressFile addressFile = new AddressFile(state.addressFile());
        OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
        files.createDirectories(state.directory());

        long currentPid = ProcessHandle.current().pid();
        long currentStart = new ResidentProcess().startOfCurrent();
        addressFile.write(new ResidentAddress(unusedLoopbackPort(), currentPid, currentStart, jar.build(), SECRET), files);

        AtomicInteger destroyCalls = new AtomicInteger();
        ResidentLauncher.ProcessControl unkillable = new ResidentLauncher.ProcessControl() {
            @Override
            public boolean isLive(ResidentAddress address) {
                return true;
            }

            @Override
            public void destroy(ResidentAddress address) {
                destroyCalls.incrementAndGet();
            }

            @Override
            public boolean released(ResidentAddress address, long waitMillis) {
                throw new AssertionError("a live program is never asked whether it let go of its files");
            }
        };
        ResidentFinder finder = new ResidentFinder(addressFile, new ResidentProcess());
        ResidentClient client = new ResidentClient(new Wire(), 1000);
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, finder, client, unkillable, addressFile, 40L);
        HookClient unkillableClient = new HookClient(jar, finder, client, launcher, new ResidentProcess());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = new ClientCommand(unkillableClient).run(new String[] { "stop" },
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(exit).isEqualTo(2);
        assertThat(destroyCalls.get()).isGreaterThanOrEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("did not exit");
        assertThat(state.addressFile()).exists();
    }
}
