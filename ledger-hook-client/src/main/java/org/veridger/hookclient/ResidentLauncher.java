// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileLocks;

/**
 * Starts the resident program when there is none, and replaces it when it is of another build.
 *
 * <p>Many clients can find no program at the same moment (a host runs several hooks at once); exactly one starts it. The state
 * folder has the startup lock, a lock on a file that {@link org.veridger.files.FileLocks} waits for: the client that holds it starts the
 * program and waits until its address file shows it ready; the others poll the address file. Nobody starts a program before
 * looking again under the lock, so clients that come after the winner is done find it ready and start nothing. A process that
 * ends releases its lock, so a client that was killed in the middle leaves no lock behind. The program itself holds the
 * instance lock for its whole life, a second guard that makes a second program on the same state folder end at once.
 *
 * <p>The program is started from a copy ({@link ResidentRuntime}), with its standard streams away from the client: no input,
 * its output and error in the log file of the state folder. It outlives the client and the host call that started it.
 * Nothing kills a program because it is slow to start: a client that is out of time gives up waiting and the program goes on.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ResidentLauncher {

    /**
     * The options of the JVM of the resident program (see the measurements in the release notes of the change). The largest heap is
     * the default of the JVM, a quarter of the memory of the PC: the commands of ledger-cli read results and sources that need it.
     */
    static final List<String> JVM_OPTIONS = List.of("-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData",
            "-Xlog:disable", "-XX:+ExitOnOutOfMemoryError", "-Dspring.aot.enabled=true");

    /**
     * For a program that is started in a session of its own ({@link #detached}): it has no desktop. Opening one would tie it to the
     * session that started it (the library of X ends the process when the X server goes away) or give it a place in the Dock.
     */
    static final String WITHOUT_A_DESKTOP = "-Djava.awt.headless=true";

    /** The environment variables of the tokens that a command takes from its caller; they come with the command. */
    static final Set<String> TOKENS_OF_A_COMMAND = Set.of("VERIDGER_CI_TOKEN", "VERIDGER_OIDC_TOKEN", "LEDGER_MCP_TOKEN");

    /** How often a wait looks again at what it waits for. */
    static final long POLL_MILLIS = 20;
    /** How long a program that is asked to end, or that refused a call, is waited for until it is gone. */
    static final long GONE_WAIT_MILLIS = 5_000;
    private static final Path POSIX_SH = Path.of("/bin/sh");

    /** Process liveness and forced termination abstraction for lifecycle control and deterministic testing. */
    interface ProcessControl {

        boolean isLive(ResidentAddress address);

        void destroy(ResidentAddress address);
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
    /** The clock and the pause of every wait of the launcher. */
    private final Ticker ticker;
    /** The starter of a unit test; {@code null}: the program is a process of the operating system ({@link #spawn}). */
    private final @Nullable Starter starter;

    /** The launcher of a client: it starts processes of the operating system and waits on the clock of the JVM. */
    static ResidentLauncher of(StateFolder state, ClientEnvironment environment, ResidentJar jar, ResidentFinder finder,
            ResidentClient client, ResidentProcess processes, AddressFile addressFile) {
        return new ResidentLauncher(state, environment, jar, finder, client, processes, addressFile, GONE_WAIT_MILLIS,
                Ticker.SYSTEM, null);
    }

    /**
     * The address of a live program of this build: the one that runs, or one that this call starts (or waits for).
     *
     * @param deadlineMillis how long to wait for the start, from now
     */
    public ResidentAddress ensureRunning(long deadlineMillis) throws ResidentException {
        return ensureRunning(deadlineMillis, true);
    }

    /**
     * {@link #ensureRunning(long)} for a command of a person, beside a program of another build that goes on running from its copy,
     * so the copies of the other builds stay.
     */
    ResidentAddress ensureRunningBesideAnother() throws ResidentException {
        return ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS, false);
    }

    private ResidentAddress ensureRunning(long deadlineMillis, boolean alone) throws ResidentException {
        Deadline end = Deadline.after(deadlineMillis, ticker);
        try {
            OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(state.directory(), environment.userName());
            files.createDirectoriesBelow(environment.home(), state.directory());
            // the lock file is made private to its owner here; the lock is taken on it by the wait below
            files.openLockFile(state.startupLock()).close();
            if (finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable(ResidentAddress usable)) {
                return usable;
            }
            // another call that is starting the program lets go of the lock once its program is ready (or failed to start):
            // the wait sleeps until then, and the start below finds that program before it starts one
            Closeable lock;
            try {
                lock = ticker.awaitLock(state.startupLock(), end.remainingMillis(Long.MAX_VALUE));
            } catch (FileLocks.Busy stillStarting) {
                throw new ResidentException("the resident hook program is being started by another call and was not "
                        + "ready in time; it goes on starting: " + retryHint(state.logFile()), stillStarting);
            }
            try (lock) {
                return startUnderLock(files, end, alone);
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
     * Waits until a program that did not take a call is gone. One that is still alive after the whole wait is not ending, it is
     * broken (a program that ends leaves within seconds), so it is ended.
     *
     * @return false when the limit ended the wait: the program may still be ending, and nothing is ended for want of time
     */
    boolean awaitEndOf(ResidentAddress refused, Deadline limit) throws ResidentException {
        GoneWait gone = awaitGone(refused, limit);
        if (gone == GoneWait.WAITED_IN_FULL) {
            processes.destroy(refused);
            awaitGone(refused, limit);
        }
        return gone != GoneWait.OUT_OF_TIME;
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

    private ResidentAddress startUnderLock(OwnerOnlyFiles files, Deadline end, boolean alone) throws IOException, ResidentException {
        ResidentFinder.Lookup found = finder.find(jar.build());
        if (found instanceof ResidentFinder.Lookup.Usable(ResidentAddress usable)) {
            return usable;
        }
        if (found instanceof ResidentFinder.Lookup.OtherBuild(ResidentAddress other)) {
            retire(other, end);
        }
        ResidentRuntime runtime = new ResidentRuntime(environment.home(), files, ticker);
        Path copy = runtime.install(jar);
        if (alone) {
            runtime.pruneOtherBuilds(jar.build());
        }
        files.createIfMissing(state.logFile());
        try (StartedResident started = spawn(copy)) {
            while (!end.passed()) {
                if (finder.find(jar.build()) instanceof ResidentFinder.Lookup.Usable(ResidentAddress usable)) {
                    return usable;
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
        if (hasPosixShell(POSIX_SH)) {
            command.add(WITHOUT_A_DESKTOP);
        }
        command.add("-Duser.home=" + environment.home());
        command.add("-jar");
        command.add(copy.toString());
        command.add("start");
        command.add(state.directory().toString());
        command.add(jar.build());
        if (starter != null) {
            return starter.start(command);
        }
        if (hasPosixShell(POSIX_SH)) {
            return spawnDirect(detached(command));
        }
        if (WindowsIsolatedProcess.isSupported()) {
            return WindowsIsolatedProcess.spawn(command, withoutTokensOfACommand(new ProcessBuilder()).environment(),
                    environment.temporary(), state.logFile());
        }
        return spawnDirect(command);
    }

    /**
     * Whether {@code shell} is the POSIX shell of this host: an absolute path of this file system that names an executable file.
     * Where the file system has drives, {@code /bin/sh} names no file of its own: it would be read against the drive of the
     * current folder, where any user may have put a file of that name, so it is no shell of the host.
     */
    static boolean hasPosixShell(Path shell) {
        return shell.isAbsolute() && Files.isExecutable(shell);
    }

    /**
     * The tokens that a pipeline gives a command in its environment are for that one command. The program outlives the command, and
     * another process of the account could read them in its environment.
     */
    private static ProcessBuilder withoutTokensOfACommand(ProcessBuilder builder) {
        // Windows does not regard the case of a name
        builder.environment().keySet().removeIf(name -> TOKENS_OF_A_COMMAND.contains(name.toUpperCase(Locale.ROOT)));
        return builder;
    }

    private StartedResident spawnDirect(List<String> command) throws IOException {
        ProcessBuilder builder = withoutTokensOfACommand(new ProcessBuilder(command)).directory(environment.temporary().toFile())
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

    private void pause() throws ResidentException {
        try {
            ticker.sleep(POLL_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResidentException("the client was interrupted while waiting for the resident hook program", interrupted);
        }
    }
}
