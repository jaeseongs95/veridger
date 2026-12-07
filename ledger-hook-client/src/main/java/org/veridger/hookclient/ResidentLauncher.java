// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts the resident program when there is none, and replaces it when it is of another build.
 *
 * <p>Many clients can find no program at the same moment (a host runs several hooks at once); exactly one starts it. The state
 * folder has the startup lock, a lock on a file that {@link FileChannel#tryLock} takes: the client that holds it starts the
 * program and waits until its address file shows it ready; the others poll the address file. Nobody starts a program before
 * looking again under the lock, so clients that come after the winner is done find it ready and start nothing. A process that
 * ends releases its lock, so a client that was killed in the middle leaves no lock behind. The program itself holds the
 * instance lock for its whole life, a second guard that makes a second program on the same state folder end at once.
 *
 * <p>The program is started from a copy ({@link ResidentRuntime}), with its standard streams away from the client: no input,
 * its output and error in the log file of the state folder. It outlives the client and the host call that started it.
 * Nothing kills a program because it is slow to start: a client that is out of time gives up waiting and the program goes on.
 */
public final class ResidentLauncher {

    /** The options of the JVM of the resident program (see the measurements in the release notes of the change). */
    static final List<String> JVM_OPTIONS = List.of("-XX:+UseSerialGC", "-Xmx512m", "-XX:TieredStopAtLevel=1",
            "-XX:-UsePerfData", "-Xlog:disable");

    /** How often a wait looks again at what it waits for. */
    static final long POLL_MILLIS = 20;
    /** How long a program that is asked to end, or that refused a call, is waited for until it is gone. */
    static final long GONE_WAIT_MILLIS = 5_000;

    /** Process liveness and forced termination abstraction for lifecycle control and deterministic testing. */
    interface ProcessControl {

        boolean isLive(ResidentAddress address);

        void destroy(ResidentAddress address);

        /** Whether the process of this address, seen ended, has let go of its files; waits up to {@code waitMillis} for it. */
        boolean released(ResidentAddress address, long waitMillis);
    }

    /**
     * What starts the program by its command: a process of the operating system, unless a unit test gives a program of its own
     * (one that gets ready, or ends, when the test says), so that the waits for it are tested on the clock of the test.
     */
    interface Starter {

        StartedResident start(List<String> command) throws IOException;
    }

    private final StateFolder state;
    private final ClientEnvironment environment;
    private final ResidentJar jar;
    private final ResidentFinder finder;
    private final ResidentClient client;
    private final ProcessControl processes;
    private final AddressFile addressFile;
    private final long goneWaitMillis;
    private final Ticker ticker;
    /** The starter of a unit test; {@code null}: the program is a process of the operating system ({@link #spawn}). */
    private final Starter starter;

    public ResidentLauncher(StateFolder state, ClientEnvironment environment, ResidentJar jar, ResidentFinder finder,
            ResidentClient client, ResidentProcess processes, AddressFile addressFile) {
        this(state, environment, jar, finder, client, (ProcessControl) processes, addressFile, GONE_WAIT_MILLIS);
    }

    ResidentLauncher(StateFolder state, ClientEnvironment environment, ResidentJar jar, ResidentFinder finder,
            ResidentClient client, ProcessControl processes, AddressFile addressFile, long goneWaitMillis) {
        this(state, environment, jar, finder, client, processes, addressFile, goneWaitMillis, Ticker.SYSTEM, null);
    }

    /**
     * @param ticker  the clock and the pause of every wait of the launcher
     * @param starter what starts the program by its command; {@code null} for a process of the operating system
     */
    ResidentLauncher(StateFolder state, ClientEnvironment environment, ResidentJar jar, ResidentFinder finder,
            ResidentClient client, ProcessControl processes, AddressFile addressFile, long goneWaitMillis, Ticker ticker,
            Starter starter) {
        this.state = state;
        this.environment = environment;
        this.jar = jar;
        this.finder = finder;
        this.client = client;
        this.processes = processes;
        this.addressFile = addressFile;
        this.goneWaitMillis = goneWaitMillis;
        this.ticker = ticker;
        this.starter = starter;
    }

    /**
     * The address of a live program of this build: the one that runs, or one that this call starts (or waits for).
     *
     * @param deadlineMillis how long to wait for the start, from now
     */
    public ResidentAddress ensureRunning(long deadlineMillis) throws ResidentException {
        Deadline end = Deadline.after(deadlineMillis, ticker);
        try {
            OwnerOnlyFiles files = OwnerOnlyFiles.forFileSystem(FileSystems.getDefault(), environment.userName());
            files.createDirectories(state.directory());
            try (FileChannel channel = files.openLockFile(state.startupLock())) {
                while (true) {
                    if (finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable usable) {
                        return usable.address();
                    }
                    FileLock lock = tryLock(channel);
                    if (lock != null) {
                        try {
                            return startUnderLock(files, end);
                        } finally {
                            lock.release();
                        }
                    }
                    if (end.passed()) {
                        throw new ResidentException("the resident hook program is being started by another call and was not "
                                + "ready in time; it goes on starting: " + retryHint(state.logFile()));
                    }
                    pause();
                }
            }
        } catch (IOException failure) {
            throw new ResidentException("the resident hook program cannot be started: " + failure.getMessage(), failure);
        }
    }

    /** How a wait for the end of a program ended ({@link #awaitGone(ResidentAddress, Deadline)}). */
    enum GoneWait {
        /** The program is gone. */
        GONE,
        /** The program is still alive after the whole wait of its own length: it does not end by itself. */
        WAITED_IN_FULL,
        /** The program is still alive when the limit cut the wait short: it may still be ending, and the time is out. */
        OUT_OF_TIME
    }

    /** Waits until the program of this address is gone (it was refused because it is ending); gives up after five seconds. */
    public void awaitGone(ResidentAddress address) throws ResidentException {
        awaitGone(address, Deadline.none());
    }

    /**
     * {@link #awaitGone(ResidentAddress)}, giving up sooner when the limit (the budget of a host call) ends first. The answer
     * says which of the two ended a wait for a program that is still alive, as the wait itself saw it, so that the caller does
     * not read the clock again to guess it.
     */
    GoneWait awaitGone(ResidentAddress address, Deadline limit) throws ResidentException {
        Deadline.Wait wait = limit.waitUpTo(goneWaitMillis);
        long end = ticker.nanoTime() + wait.millis() * 1_000_000L;
        while (processes.isLive(address)) {
            if (ticker.nanoTime() - end >= 0) {
                return wait.cutByBudget() ? GoneWait.OUT_OF_TIME : GoneWait.WAITED_IN_FULL;
            }
            pause();
        }
        return GoneWait.GONE;
    }

    /**
     * Whether the process with this pid, seen ended, has let go of all it held, waiting up to {@code waitMillis} for it: on Windows
     * the process object tells ({@link WindowsIsolatedProcess#awaitReleased}); elsewhere a file that is open can be removed, and
     * nothing is waited for.
     */
    static boolean processReleased(long pid, long waitMillis) {
        return !WindowsIsolatedProcess.isSupported() || WindowsIsolatedProcess.awaitReleased(pid, waitMillis);
    }

    /** The log file of the program of this key folder, which the messages of a failed start name. */
    Path logFile() {
        return state.logFile();
    }

    /**
     * What the user can do when a start or a call ran out of time: nothing kills the program for being slow, so the call can be
     * tried again in a few seconds, and the log of the program says what it did.
     */
    static String retryHint(Path logFile) {
        return "try the call again in a few seconds (the log of the resident hook program is " + logFile + ")";
    }

    private ResidentAddress startUnderLock(OwnerOnlyFiles files, Deadline end) throws IOException, ResidentException {
        ResidentFinder.Lookup found = finder.find(jar.build());
        if (found instanceof ResidentFinder.Lookup.Usable usable) {
            return usable.address();
        }
        if (found instanceof ResidentFinder.Lookup.OtherBuild other) {
            retire(other.address(), end);
        }
        ResidentRuntime runtime = new ResidentRuntime(Path.of(environment.userHome()), files);
        Path copy = runtime.install(jar);
        runtime.pruneOtherBuilds(jar.build());
        files.createIfMissing(state.logFile());
        try (StartedResident started = spawn(copy)) {
            while (!end.passed()) {
                if (finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable usable) {
                    return usable.address();
                }
                if (!started.isAlive()) {
                    throw new ResidentException("the resident hook program ended while starting (exit code " + started.exitValue()
                            + "); its log is " + state.logFile());
                }
                pause();
            }
            throw new ResidentException("the resident hook program did not get ready in time; it goes on starting: "
                    + retryHint(state.logFile()));
        }
    }

    /** Replaces or stops a resident program: asks it to stop, forcibly terminates if still alive, and removes its address file. */
    void retire(ResidentAddress old) throws IOException, ResidentException {
        retire(old, Deadline.none());
    }

    /** {@link #retire(ResidentAddress)} within a limit: the waits for the old program end when the limit does. */
    void retire(ResidentAddress old, Deadline limit) throws IOException, ResidentException {
        if (limit.passed()) {
            throw notEndedInTime(old);
        }
        try {
            client.stop(old, limit);
        } catch (ResidentException refused) {
            // it did not take the request (it is ending, hung, or returned an error): the process itself is ended below
            processes.destroy(old);
        }
        GoneWait gone = awaitGone(old, limit);
        if (gone != GoneWait.GONE) {
            processes.destroy(old);
            gone = awaitGone(old, limit);
        }
        if (gone == GoneWait.OUT_OF_TIME) {
            throw notEndedInTime(old);
        }
        if (gone == GoneWait.WAITED_IN_FULL) {
            throw new ResidentException(
                    "the resident hook program (pid " + old.pid() + ") did not exit after stop and forced termination");
        }
        // the copy of its jar is removed next (pruneOtherBuilds): on Windows the ended process holds it until it is gone in full
        Deadline.Wait release = limit.waitUpTo(goneWaitMillis);
        if (!processes.released(old, release.millis())) {
            throw release.cutByBudget() ? notEndedInTime(old) : new ResidentException("the resident hook program (pid "
                    + old.pid() + ") ended but did not let go of its files");
        }
        addressFile.remove();
    }

    private ResidentException notEndedInTime(ResidentAddress old) {
        return new ResidentException("the resident hook program of another build (pid " + old.pid() + ") did not end in time; "
                + retryHint(state.logFile()));
    }

    private StartedResident spawn(Path copy) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(environment.java().toString());
        command.addAll(JVM_OPTIONS);
        command.add("-Duser.home=" + environment.userHome());
        command.add("-jar");
        command.add(copy.toString());
        command.add("start");
        command.add(state.directory().toString());
        command.add(jar.build());
        if (starter != null) {
            return starter.start(command);
        }
        if (WindowsIsolatedProcess.isSupported()) {
            return WindowsIsolatedProcess.spawn(command, environment.temporary(), state.logFile());
        }
        ProcessBuilder builder = new ProcessBuilder(detached(command)).directory(environment.temporary().toFile())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(state.logFile().toFile()));
        Process process = builder.start();
        // no input: the program reads nothing from the client, and an open pipe would tie it to this process
        process.getOutputStream().close();
        return StartedResident.ofProcess(process);
    }

    /**
     * The shell script that starts the program on a POSIX host without the session and the process group of the client
     * ({@link #detached}). A program that stays in the session of its starter ends with it when a terminal is closed (the
     * terminal hangs up its session: SIGHUP): an installer that ran in a terminal would take the program with it. The script
     * is the arguments of {@code sh -c}; the command follows as {@code "$@"}. In this order: {@code setsid} (util-linux: the
     * program becomes the leader of a session of its own; the process of the shell is no process group leader, so setsid
     * does not fork and the process that the client watches is the program), the {@code setsid} of Perl's POSIX module (the
     * same call, where there is no command of that name: macOS has none), and last the program that ignores SIGHUP (an
     * ignored signal stays ignored through {@code exec}, and the JVM leaves a signal that it finds ignored as it is), which
     * is the one that remains of the three when the host has neither.
     */
    static final String DETACH_SCRIPT = "if command -v setsid >/dev/null 2>&1; then exec setsid \"$@\"; "
            + "elif command -v perl >/dev/null 2>&1; then exec perl -MPOSIX -e 'defined POSIX::setsid() or die; exec @ARGV or die' \"$@\"; "
            + "else trap '' HUP; exec \"$@\"; fi";

    /** The command that starts the program in a session of its own: {@code sh -c <script> sh <command>} ({@link #DETACH_SCRIPT}). */
    static List<String> detached(List<String> command) {
        List<String> shell = new ArrayList<>(List.of("/bin/sh", "-c", DETACH_SCRIPT, "sh"));
        shell.addAll(command);
        return shell;
    }

    /** Minimal handle to a spawned resident process for startup liveness and exit-code checks. */
    interface StartedResident extends AutoCloseable {

        boolean isAlive();

        int exitValue();

        @Override
        void close();

        static StartedResident ofProcess(Process process) {
            return new StartedResident() {
                @Override
                public boolean isAlive() {
                    return process.isAlive();
                }

                @Override
                public int exitValue() {
                    return process.exitValue();
                }

                @Override
                public void close() {
                    // POSIX Process carries no external native handle that close() must release here
                }
            };
        }
    }

    private static FileLock tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException sameProcess) {
            // this process holds the lock already (another thread of it is the starter): treat it as held by another
            return null;
        }
    }

    private void pause() throws ResidentException {
        try {
            ticker.sleep(POLL_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResidentException("the client was interrupted while waiting for the resident hook program", interrupted);
        }
    }
}
