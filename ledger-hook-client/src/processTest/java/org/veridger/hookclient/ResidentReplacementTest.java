// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;
import java.time.Duration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The replacement of a program of another build: the old program is ended, its address file removed and the copy of its jar
 * (the runtime folder of its build) pruned before the program of this build is started. The copy can only be pruned once the
 * old process has let go of it, and nothing of that happens while the old program is still running.
 */
@VeridgerKind("CLI")
class ResidentReplacementTest {

    private static final String OLD_BUILD = "another-build";

    /** A client over a temporary home whose resident program file is a program that is not ready for 9.5 s. */
    private record Parts(ClientSetup setup) {

        static Parts in(Path dir) throws IOException {
            return new Parts(ClientSetup.in(dir, StubJar.create(dir, HookClientStartDeadlineTest.LateResidentStub.class)));
        }

        /** The folder of the copy of the program of this build. */
        Path copyFolder(String build) {
            return setup.home().resolve(".veridger").resolve("resident-runtime").resolve(build);
        }

        Path oldCopy() throws IOException {
            return Files.write(Files.createDirectories(copyFolder(OLD_BUILD)).resolve(ResidentJar.FILE_NAME), new byte[64]);
        }

        /** An address file of the old build that names this JVM (live, so the finder sees another build) at a closed port. */
        ResidentAddress oldProgram() throws IOException {
            ResidentAddress old = new ResidentAddress(StopServer.closedPort(), ProcessHandle.current().pid(),
                    setup.processes().startOfCurrent(), OLD_BUILD, ClientSetup.SECRET);
            setup.publish(old);
            return old;
        }

        ResidentLauncher launcher(ResidentLauncher.ProcessControl processes) {
            return new ResidentLauncher(setup.state(), setup.environment(), setup.jar(), setup.finder(), setup.client(), new ResidentEnd(processes, 100, Ticker.SYSTEM), setup.addressFile(), Ticker.SYSTEM, null);
        }

        /**
         * A launcher whose waits run on the clock of the test and whose program of this build never gets ready (a fake: no
         * process is started); {@code starts} counts the starts.
         */
        ResidentLauncher launcher(ResidentLauncher.ProcessControl processes, FakeTicker ticker, AtomicInteger starts) {
            return new ResidentLauncher(setup.state(), setup.environment(), setup.jar(), setup.finder(), setup.client(), new ResidentEnd(processes, ResidentLauncher.GONE_WAIT_MILLIS, ticker), setup.addressFile(), ticker, _ -> {
                        starts.incrementAndGet();
                        return new ResidentLauncher.StartedResident() {
                            @Override
                            public boolean isAlive() {
                                return true;
                            }

                            @Override
                            public int exitValue() {
                                throw new IllegalStateException("it runs");
                            }

                            @Override
                            public void close() {
                                // a fake holds no handle
                            }
                        };
                    });
        }
    }

    /** An old program that never ends, not even when it is ended by force; {@code destroyed} counts the forced ends. */
    private static ResidentLauncher.ProcessControl neverEnding(ResidentAddress old, AtomicInteger destroyed) {
        return new ResidentLauncher.ProcessControl() {
            @Override
            public boolean isLive(ResidentAddress address) {
                return old.equals(address);
            }

            @Override
            public void destroy(ResidentAddress address) {
                destroyed.incrementAndGet();
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1441")
    @Test
    @DisplayName("RHS-16 the copy of the jar of a replaced build is pruned once the old process has let go of it: on Windows an ended process holds its files a moment after its exit code is set, and the replacement waits for that before it prunes")
    void theCopyOfAReplacedBuildIsPrunedOnceTheOldProcessLetsGoOfIt(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        Path oldCopy = parts.oldCopy();
        ResidentAddress old = parts.oldProgram();
        ResidentProcess real = new ResidentProcess();
        FakeTicker ticker = new FakeTicker();
        AtomicInteger starts = new AtomicInteger();
        AtomicBoolean ended = new AtomicBoolean();
        AtomicLong letGoAt = new AtomicLong(-1L);
        try (RandomAccessFile held = new RandomAccessFile(oldCopy.toFile(), "r")) {
            // the old program: seen ended at once when it is ended, but it holds the copy of its jar 400 ms longer (on the clock
            // of the test)
            ResidentLauncher.ProcessControl endingProcess = new ResidentLauncher.ProcessControl() {
                @Override
                public boolean isLive(ResidentAddress address) {
                    return old.equals(address) ? !ended.get() : real.isLive(address);
                }

                @Override
                public void destroy(ResidentAddress address) {
                    if (!old.equals(address)) {
                        real.destroy(address);
                        return;
                    }
                    ended.set(true);
                    ticker.at(400, () -> {
                        closeEarly(held);
                        letGoAt.set(ticker.elapsedMillis());
                    });
                }
            };

            assertThatThrownBy(() -> parts.launcher(endingProcess, ticker, starts).ensureRunning(2_000))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageStartingWith("the resident hook program did not get ready in time");

            assertThat(ended).as("the old program was ended").isTrue();
            assertThat(letGoAt.get()).as("it let go of its files after backoff advanced the ticker").isGreaterThanOrEqualTo(400);
            assertThat(oldCopy.getParent()).as("the copy of the old build is removed via NIO backoff retry").doesNotExist();
            assertThat(starts).as("the program of this build was started after it").hasValue(1);
            assertThat(ticker.elapsedMillis()).as("the start waited the rest of the deadline")
                    .isBetween(2_000L, 2_000L + ResidentLauncher.POLL_MILLIS);
        }
    }

    private static void closeEarly(RandomAccessFile file) {
        try {
            file.close();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1442")
    @Test
    @DisplayName("RHS-19 an old program that is still ending when the deadline of the start is reached is neither forgotten nor pruned: no program is started beside it, its address file and the copy of its jar stay, and the call says what to do")
    void anOldProgramThatEndsSlowlyIsNotPrunedWhileItRuns(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        Path oldCopy = parts.oldCopy();
        ResidentAddress old = parts.oldProgram();
        ResidentProcess real = new ResidentProcess();
        FakeTicker ticker = new FakeTicker();
        AtomicInteger starts = new AtomicInteger();
        AtomicLong endingSince = new AtomicLong();
        // the old program: it ends 3 s after it is asked to (the stop finds no listener, so the client ends the process), on
        // the clock of the test
        ResidentLauncher.ProcessControl slowToEnd = new ResidentLauncher.ProcessControl() {
            @Override
            public boolean isLive(ResidentAddress address) {
                if (!old.equals(address)) {
                    return real.isLive(address);
                }
                long since = endingSince.get();
                return since == 0L || ticker.nanoTime() - since < TimeUnit.SECONDS.toNanos(3);
            }

            @Override
            public void destroy(ResidentAddress address) {
                if (old.equals(address)) {
                    endingSince.compareAndSet(0L, ticker.nanoTime());
                } else {
                    real.destroy(address);
                }
            }
        };
        String expected = "the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the call "
                + "again in a few seconds (the log of the resident hook program is " + parts.setup().state().logFile() + ")";
        try {
            assertThatThrownBy(() -> parts.launcher(slowToEnd, ticker, starts).ensureRunning(1_000))
                    .isInstanceOf(ResidentException.class).hasMessage(expected);

            assertThat(ticker.elapsedMillis()).as("it gave up with the deadline").isEqualTo(1_000);
            assertThat(endingSince.get()).as("the old program was asked to end").isNotZero();
            assertThat(parts.setup().addressFile().read()).as("the address file still names the old program").contains(old);
            assertThat(oldCopy).as("the copy of the old build stays while its program runs").exists();
            assertThat(parts.setup().state().logFile()).as("no program of this build was started beside it").doesNotExist();
            assertThat(starts).hasValue(0);
        } finally {
            HookClientStartDeadlineTest.endStubs(parts.setup().state());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1443")
    @Test
    @DisplayName("RES-02 an old program that does not end when the deadline cuts the waits for its end is reported as out of time, even with half a millisecond of the deadline left after the waits; waits that ran their own length report a program that survived its forced end")
    void aWaitForTheEndCutByTheDeadlineIsOutOfTime(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        ResidentAddress old = parts.oldProgram();
        AtomicInteger destroyed = new AtomicInteger();
        ResidentLauncher launcher = parts.launcher(neverEnding(old, destroyed));

        assertThatThrownBy(() -> launcher.retire(old, DeadlineTest.stopsHalfAMilliShort()))
                .isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the call "
                        + "again in a few seconds (the log of the resident hook program is " + parts.setup().state().logFile() + ")");
        assertThat(destroyed.get()).as("it was ended by force after the stop was refused").isPositive();

        destroyed.set(0);
        assertThatThrownBy(() -> launcher.retire(old, Deadline.after(60_000))).isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program (pid " + old.pid() + ") did not exit after stop and forced termination");
        assertThat(destroyed.get()).as("the refused stop and the wait that ran its length each end it by force").isEqualTo(2);
        assertThat(parts.setup().addressFile().read()).contains(old);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1444")
    @Tag("timed")
    @Test
    @DisplayName("RHS-21 ResidentRuntime.pruneOtherBuilds removes an ended holder's copy via pure NIO backoff retry without native process polling")
    void endedHolderCopyIsPrunedByPureNioBackoff(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        ResidentProcess processes = parts.setup().processes();
        ResidentRuntime runtime = new ResidentRuntime(parts.setup().home(), parts.setup().files(), Ticker.SYSTEM);
        Path buildDir = Files.createDirectories(parts.copyFolder("held"));
        Path held = Files.write(buildDir.resolve(ResidentJar.FILE_NAME), new byte[64]);
        try (ChildProcesses children = new ChildProcesses()) {
            Process holder = children.start(new ProcessBuilder(ClientSetup.currentJava().toString(),
                    "-XX:+UseSerialGC", "-Xmx32m", "-cp", System.getProperty("java.class.path"), FileHolder.class.getName(),
                    held.toString()).redirectErrorStream(true));
            try (InputStream output = holder.getInputStream()) {
                assertThat(output.read()).as("the holder has the file open").isEqualTo('o');
                ResidentAddress address = new ResidentAddress(1, holder.pid(),
                        holder.info().startInstant().map(Instant::toEpochMilli).orElse(0L), "b", ClientSetup.SECRET);
                processes.destroy(address);
                Waits.untilOrFail("the end of the holder", Duration.ofSeconds(30), () -> !processes.isLive(address));
                // a prune that finds the file still held leaves the copy for the next one
                assertThat(Waits.until(Waits.STUCK, () -> runtime.pruneOtherBuilds("current-build") == 0))
                        .as("the copy of the ended build is removed").isTrue();
                assertThat(buildDir).doesNotExist();
            }
        }
    }

    /** Holds the file named by its argument open, says so with one byte on its output, and waits to be ended. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class FileHolder {

        static void main(String[] args) throws IOException, InterruptedException {
            try (RandomAccessFile file = new RandomAccessFile(args[0], "r")) {
                file.read();
                System.out.print('o');
                System.out.flush();
                Waits.hang(Duration.ofMinutes(5));
            }
        }
    }
}
