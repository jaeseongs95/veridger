// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/**
 * The deadline of the word {@code start} against the deadline of a host call: {@code start} (the installers and the login
 * services) waits longer than a host call may. That a host call that comes while {@code start} holds the startup lock still ends
 * with its own deadline is tested on the clock of the test ({@link HookCallTimingTest}, HTD-11). The program of these tests is a
 * stub that gets ready later than a host call may wait, the way a cold start of the real program does on a loaded PC.
 */
class HookClientStartDeadlineTest {

    /** How long the stub takes, after its JVM is up, until it is ready: more than a host call may wait. */
    static final long STUB_READY_AFTER_MILLIS = HookClient.START_DEADLINE_MILLIS + 1_500;

    private static Path currentJavaExecutable() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    @Test
    @DisplayName("RHS-01 the start deadline is longer than the one of a host call and well below the 120 s that the systemd user service allows its start")
    void theDeadlinesKeepTheirOrder() {
        assertThat(HookClient.START_DEADLINE_MILLIS).isEqualTo(8_000L);
        assertThat(HookClient.START_COMMAND_DEADLINE_MILLIS).isEqualTo(60_000L)
                .isGreaterThan(HookClient.START_DEADLINE_MILLIS).isLessThanOrEqualTo(120_000L / 2);
    }

    @Test
    @DisplayName("RHS-07 a start that runs out of its deadline says that the program goes on starting, that the call can be tried again in a few seconds, and where the log of the program is")
    void aStartOutOfTimeSaysWhatToDo(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = Files.createDirectories(dir.resolve("keys"));
        Path clientJar = ResidentLauncherLifecycleTest.createStubJar(dir, LateResidentStub.class);
        ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                keyDir.toString(), currentJavaExecutable(), tmp, clientJar);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ResidentJar jar = ResidentJar.besideClient(clientJar);
        ResidentProcess processes = new ResidentProcess();
        AddressFile addressFile = new AddressFile(state.addressFile());
        ResidentLauncher launcher = new ResidentLauncher(state, environment, jar, new ResidentFinder(addressFile, processes),
                new ResidentClient(new Wire(), 2_000), processes, addressFile);
        try {
            assertThatThrownBy(() -> launcher.ensureRunning(300)).isInstanceOf(ResidentException.class)
                    .hasMessage("the resident hook program did not get ready in time; it goes on starting: try the call again "
                            + "in a few seconds (the log of the resident hook program is " + state.logFile() + ")");
        } finally {
            endStubsOnceNamed(state);
            ResidentLauncherLifecycleTest.awaitRuntimeCleanup(home);
        }
    }

    private static boolean hasStub(StateFolder state) throws IOException {
        try (var entries = Files.list(state.directory())) {
            return entries.anyMatch(path -> path.getFileName().toString().startsWith("stub-"));
        }
    }

    /**
     * {@link #endStubs}, after the stub that a start spawned has named itself (up to 30 s): the log file is made just before a
     * program is spawned, and a stub whose JVM has not reached its first line yet (a loaded machine) would otherwise be missed,
     * outlive the test and hold the copy of its jar in the temporary folder of the test.
     */
    static void endStubsOnceNamed(StateFolder state) throws IOException, InterruptedException {
        long named = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (Files.exists(state.logFile()) && !hasStub(state) && System.nanoTime() < named) {
            Thread.sleep(20L);
        }
        endStubs(state);
    }

    /** Ends every stub that was started for this state folder (each one names itself in a file of the folder). */
    static void endStubs(StateFolder state) throws IOException {
        if (!Files.isDirectory(state.directory())) {
            return;
        }
        try (var entries = Files.list(state.directory())) {
            for (Path marker : entries.filter(path -> path.getFileName().toString().startsWith("stub-")).toList()) {
                ResidentLauncherLifecycleTest.terminatePid(Long.parseLong(Files.readString(marker, StandardCharsets.UTF_8).strip()));
            }
        }
    }

    /** A program that gets ready (writes its address file) {@link #STUB_READY_AFTER_MILLIS} after its JVM is up, then stays. */
    public static final class LateResidentStub {

        public static void main(String[] args) throws IOException, InterruptedException {
            Path stateDir = Path.of(args[1]);
            nameStub(stateDir);
            Thread.sleep(STUB_READY_AFTER_MILLIS);
            long pid = ProcessHandle.current().pid();
            long start = ProcessHandle.current().info().startInstant().map(Instant::toEpochMilli).orElse(0L);
            byte[] secretBytes = new byte[32];
            new SecureRandom().nextBytes(secretBytes);
            String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);
            String body = "port=54323\npid=" + pid + "\nprocessStart=" + start + "\nbuild=" + args[2] + "\nsecret=" + secret + "\n";
            Path partial = stateDir.resolve("address.tmp-" + pid);
            Files.writeString(partial, body, StandardCharsets.UTF_8);
            Files.move(partial, stateDir.resolve("address"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            Thread.sleep(30_000L);
        }

        /** Writes the process id of this stub into the state folder, so that the test can end it ({@link HookClientStartDeadlineTest#endStubs}). */
        static void nameStub(Path stateDir) throws IOException {
            long pid = ProcessHandle.current().pid();
            Path partial = stateDir.resolve("stub.tmp-" + pid);
            Files.writeString(partial, Long.toString(pid), StandardCharsets.UTF_8);
            Files.move(partial, stateDir.resolve("stub-" + pid), StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
