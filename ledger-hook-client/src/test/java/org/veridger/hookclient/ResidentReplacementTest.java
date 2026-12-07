// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/**
 * The replacement of a program of another build: the old program is ended, its address file removed and the copy of its jar
 * (the runtime folder of its build) pruned before the program of this build is started. The copy can only be pruned once the
 * old process has let go of it, and nothing of that happens while the old program is still running.
 */
class ResidentReplacementTest {

    private static final String SECRET = ResidentAddress.newSecret();
    private static final String OLD_BUILD = "another-build";

    /** A client over a temporary home whose resident program file is a program that is not ready for 9.5 s. */
    private record Parts(Path home, ClientEnvironment environment, StateFolder state, ResidentJar jar, AddressFile addressFile,
            OwnerOnlyFiles files) {

        static Parts in(Path dir) throws IOException {
            Path home = Files.createDirectories(dir.resolve("home"));
            Path tmp = Files.createDirectories(dir.resolve("tmp"));
            Path keyDir = Files.createDirectories(dir.resolve("keys"));
            Path clientJar = ResidentLauncherLifecycleTest.createStubJar(dir, HookClientStartDeadlineTest.LateResidentStub.class);
            ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                    keyDir.toString(), Path.of(ProcessHandle.current().info().command().orElseThrow()), tmp, clientJar);
            StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
            OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
            files.createDirectories(state.directory());
            return new Parts(home, environment, state, ResidentJar.besideClient(clientJar), new AddressFile(state.addressFile()),
                    files);
        }

        Path oldCopy() throws IOException {
            Path folder = Files.createDirectories(home.resolve(".veridger").resolve("resident-runtime").resolve(OLD_BUILD));
            Path copy = folder.resolve(ResidentJar.FILE_NAME);
            Files.write(copy, new byte[64]);
            return copy;
        }

        /** An address file of the old build that names this JVM (live, so the finder sees another build) at a closed port. */
        ResidentAddress oldProgram() throws IOException {
            ResidentAddress old = new ResidentAddress(unusedLoopbackPort(), ProcessHandle.current().pid(),
                    new ResidentProcess().startOfCurrent(), OLD_BUILD, SECRET);
            addressFile.write(old, files);
            return old;
        }

        ResidentLauncher launcher(ResidentLauncher.ProcessControl processes) {
            return launcher(processes, 5_000);
        }

        ResidentLauncher launcher(ResidentLauncher.ProcessControl processes, long goneWaitMillis) {
            ResidentFinder finder = new ResidentFinder(addressFile, new ResidentProcess());
            return new ResidentLauncher(state, environment, jar, finder, new ResidentClient(new Wire(), 1_000), processes,
                    addressFile, goneWaitMillis);
        }

        /**
         * A launcher whose waits run on the clock of the test and whose program of this build never gets ready (a fake: no
         * process is started); {@code starts} counts the starts.
         */
        ResidentLauncher launcher(ResidentLauncher.ProcessControl processes, FakeTicker ticker, AtomicInteger starts) {
            ResidentFinder finder = new ResidentFinder(addressFile, new ResidentProcess());
            return new ResidentLauncher(state, environment, jar, finder, new ResidentClient(new Wire(), 1_000), processes,
                    addressFile, ResidentLauncher.GONE_WAIT_MILLIS, ticker, command -> {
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

    /** The value of a counter of {@link #holdingOn} that was never set: the old program was not asked about its files. */
    private static final long NOT_ASKED = -1L;

    /**
     * An old program that has ended but never lets go of its files: each wait for it runs the whole time it is given (the wait
     * of the last one is kept in {@code asked}) and ends with the files still held.
     */
    private static ResidentLauncher.ProcessControl holdingOn(ResidentAddress old, AtomicLong asked) {
        return new ResidentLauncher.ProcessControl() {
            @Override
            public boolean isLive(ResidentAddress address) {
                return !old.equals(address);
            }

            @Override
            public void destroy(ResidentAddress address) {
                // it has ended already
            }

            @Override
            public boolean released(ResidentAddress address, long waitMillis) {
                asked.set(waitMillis);
                try {
                    Thread.sleep(Math.max(0L, waitMillis));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }
        };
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

            @Override
            public boolean released(ResidentAddress address, long waitMillis) {
                throw new AssertionError("a program that is alive is not waited on to let go of its files");
            }
        };
    }

    private static int unusedLoopbackPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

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
        RandomAccessFile held = new RandomAccessFile(oldCopy.toFile(), "r");
        try {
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
                        try {
                            held.close();
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                        letGoAt.set(ticker.elapsedMillis());
                    });
                }

                @Override
                public boolean released(ResidentAddress address, long waitMillis) {
                    if (!old.equals(address)) {
                        return real.released(address, waitMillis);
                    }
                    // the wait of the product: it looks until the process lets go, or its time is up
                    for (long waited = 0; waited < waitMillis && letGoAt.get() < 0; waited += 10) {
                        ticker.advance(10);
                    }
                    return letGoAt.get() >= 0;
                }
            };

            assertThatThrownBy(() -> parts.launcher(endingProcess, ticker, starts).ensureRunning(2_000))
                    .isInstanceOf(ResidentException.class)
                    .hasMessageStartingWith("the resident hook program did not get ready in time");

            assertThat(ended).as("the old program was ended").isTrue();
            assertThat(letGoAt).as("it let go of its files 400 ms after its end").hasValue(400);
            assertThat(oldCopy.getParent()).as("the copy of the old build is removed").doesNotExist();
            assertThat(starts).as("the program of this build was started after it").hasValue(1);
            assertThat(ticker.elapsedMillis()).as("the start waited the rest of the deadline").isEqualTo(2_000);
        } finally {
            held.close();
        }
    }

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

            @Override
            public boolean released(ResidentAddress address, long waitMillis) {
                return true;
            }
        };
        String expected = "the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the call "
                + "again in a few seconds (the log of the resident hook program is " + parts.state().logFile() + ")";
        try {
            assertThatThrownBy(() -> parts.launcher(slowToEnd, ticker, starts).ensureRunning(1_000))
                    .isInstanceOf(ResidentException.class).hasMessage(expected);

            assertThat(ticker.elapsedMillis()).as("it gave up with the deadline").isEqualTo(1_000);
            assertThat(endingSince.get()).as("the old program was asked to end").isNotZero();
            assertThat(parts.addressFile().read()).as("the address file still names the old program").contains(old);
            assertThat(oldCopy).as("the copy of the old build stays while its program runs").exists();
            assertThat(parts.state().logFile()).as("no program of this build was started beside it").doesNotExist();
            assertThat(starts).hasValue(0);
        } finally {
            HookClientStartDeadlineTest.endStubs(parts.state());
        }
    }

    @Test
    @DisplayName("RHS-20 an old program that ended but does not let go of its files is not pruned: the replacement says so, and with the deadline spent it says what to do")
    void anOldProgramThatDoesNotLetGoIsNotPruned(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        Path oldCopy = parts.oldCopy();
        ResidentAddress old = parts.oldProgram();
        AtomicLong asked = new AtomicLong();
        ResidentLauncher launcher = parts.launcher(holdingOn(old, asked), 200);

        assertThatThrownBy(() -> launcher.retire(old)).isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program (pid " + old.pid() + ") ended but did not let go of its files");
        assertThat(asked.get()).as("without a deadline it waits as long as for the end itself").isEqualTo(200);

        // the wait of the second phase is counted apart: a value of the first phase (200) left over would be read as the wait of
        // this one whenever the deadline is spent before the old program is asked about its files
        AtomicLong askedWithDeadline = new AtomicLong(NOT_ASKED);
        ResidentLauncher withDeadline = parts.launcher(holdingOn(old, askedWithDeadline), 200);
        assertThatThrownBy(() -> withDeadline.ensureRunning(150)).isInstanceOf(ResidentException.class)
                .hasMessageStartingWith("the resident hook program of another build (pid " + old.pid() + ") did not end in time; ");
        // not asked at all (the deadline was spent before the question) is a wait of nothing, inside what was left as well
        assertThat(askedWithDeadline.get()).as("with a deadline it waits what is left of it, at most")
                .isBetween(NOT_ASKED, 150L);
        assertThat(oldCopy).as("the copy of the old build stays").exists();
        assertThat(parts.addressFile().read()).contains(old);
    }

    @Test
    @DisplayName("RES-01 an old program that ended but still holds its files when the deadline cuts the wait for them is reported as out of time, even with half a millisecond of the deadline left after the wait; a wait that ran its own length is reported as files held")
    void aWaitForTheFilesCutByTheDeadlineIsOutOfTime(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        Path oldCopy = parts.oldCopy();
        ResidentAddress old = parts.oldProgram();
        AtomicLong asked = new AtomicLong(-1L);
        ResidentLauncher launcher = parts.launcher(holdingOn(old, asked), 200);

        assertThatThrownBy(() -> launcher.retire(old, DeadlineTest.stopsHalfAMilliShort(150)))
                .isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the call "
                        + "again in a few seconds (the log of the resident hook program is " + parts.state().logFile() + ")");
        assertThat(asked.get()).as("the wait was what was left of the deadline, in whole milliseconds").isBetween(0L, 149L);

        assertThatThrownBy(() -> launcher.retire(old, Deadline.after(60_000))).isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program (pid " + old.pid() + ") ended but did not let go of its files");
        assertThat(asked.get()).as("a deadline longer than the wait leaves the wait its own length").isEqualTo(200);
        assertThat(oldCopy).as("the copy of the old build stays").exists();
        assertThat(parts.addressFile().read()).contains(old);
    }

    @Test
    @DisplayName("RES-02 an old program that does not end when the deadline cuts the waits for its end is reported as out of time, even with half a millisecond of the deadline left after the waits; waits that ran their own length report a program that survived its forced end")
    void aWaitForTheEndCutByTheDeadlineIsOutOfTime(@TempDir Path dir) throws Exception {
        Parts parts = Parts.in(dir);
        ResidentAddress old = parts.oldProgram();
        AtomicInteger destroyed = new AtomicInteger();
        ResidentLauncher launcher = parts.launcher(neverEnding(old, destroyed), 100);

        assertThatThrownBy(() -> launcher.retire(old, DeadlineTest.stopsHalfAMilliShort(100)))
                .isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program of another build (pid " + old.pid() + ") did not end in time; try the call "
                        + "again in a few seconds (the log of the resident hook program is " + parts.state().logFile() + ")");
        assertThat(destroyed.get()).as("it was ended by force after the stop was refused").isPositive();

        destroyed.set(0);
        assertThatThrownBy(() -> launcher.retire(old, Deadline.after(60_000))).isInstanceOf(ResidentException.class)
                .hasMessage("the resident hook program (pid " + old.pid() + ") did not exit after stop and forced termination");
        assertThat(destroyed.get()).as("the refused stop and the wait that ran its length each end it by force").isEqualTo(2);
        assertThat(parts.addressFile().read()).contains(old);
    }

    @Test
    @DisplayName("RHS-21 a real process that is seen ended has let go of the file that it held once the process control says so (on Windows that is the process object, not the exit code)")
    void aRealEndedProcessHasLetGoOfItsFileOnceReleased(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "only Windows keeps a file held after the exit code is set");
        ResidentProcess processes = new ResidentProcess();
        for (int round = 0; round < 5; round++) {
            Path held = Files.write(dir.resolve("held-" + round + ".jar"), new byte[64]);
            Process holder = new ProcessBuilder(Path.of(ProcessHandle.current().info().command().orElseThrow()).toString(),
                    "-XX:+UseSerialGC", "-Xmx32m", "-cp", System.getProperty("java.class.path"), FileHolder.class.getName(),
                    held.toString()).redirectErrorStream(true).start();
            try (InputStream output = holder.getInputStream()) {
                assertThat(output.read()).as("the holder has the file open").isEqualTo('o');
                ResidentAddress address = new ResidentAddress(1, holder.pid(),
                        holder.info().startInstant().map(Instant::toEpochMilli).orElse(0L), "b", SECRET);
                processes.destroy(address);
                while (processes.isLive(address)) {
                    Thread.onSpinWait();
                }

                assertThat(processes.released(address, 10_000)).as("the ended holder let go within the wait").isTrue();
                Files.delete(held);
                assertThat(processes.released(address, 0)).as("a process that is gone in full").isTrue();
            } finally {
                holder.destroyForcibly().waitFor();
            }
        }
    }

    @Test
    @DisplayName("RHS-23 the test helper that ends a real process returns only once the process has let go of the file that it held, whether it ends the process itself or finds it seen ended (on Windows that is the process object, not the exit code), so the file can be removed at once")
    void theHelperThatEndsAProcessReturnsOnceItsFilesAreLetGo(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(WindowsIsolatedProcess.isSupported(), "only Windows keeps a file held after the exit code is set");
        for (int round = 0; round < 10; round++) {
            Path held = Files.write(dir.resolve("held-" + round + ".jar"), new byte[64]);
            Process holder = new ProcessBuilder(Path.of(ProcessHandle.current().info().command().orElseThrow()).toString(),
                    "-XX:+UseSerialGC", "-Xmx32m", "-cp", System.getProperty("java.class.path"), FileHolder.class.getName(),
                    held.toString()).redirectErrorStream(true).start();
            try (InputStream output = holder.getInputStream()) {
                assertThat(output.read()).as("the holder has the file open").isEqualTo('o');
                if (round % 2 == 1) {
                    // a stub that is already seen ended (its exit code is set) when the helper comes to it
                    holder.toHandle().destroyForcibly();
                    while (holder.toHandle().isAlive()) {
                        Thread.onSpinWait();
                    }
                }

                ResidentLauncherLifecycleTest.terminatePid(holder.pid());
                Files.delete(held);
            } finally {
                holder.destroyForcibly().waitFor();
            }
        }
    }

    /** Holds the file named by its argument open, says so with one byte on its output, and waits to be ended. */
    public static final class FileHolder {

        private FileHolder() {}

        public static void main(String[] args) throws IOException, InterruptedException {
            try (RandomAccessFile file = new RandomAccessFile(args[0], "r")) {
                file.read();
                System.out.print('o');
                System.out.flush();
                Thread.sleep(TimeUnit.MINUTES.toMillis(5));
            }
        }
    }
}
