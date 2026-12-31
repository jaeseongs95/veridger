// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.hook;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/**
 * The built client hook ({@code java -jar ledger-client-hook.jar ...}, the light client; the resident program lies next to
 * it) started with the JDK that runs the tests, as a host would start it. Its key folder is passed in through the environment
 * variable of the hook and its home folder is a folder of the test ({@code -Duser.home}), so a test never touches the real home
 * folder: {@link #start} starts the resident program of the test, which lives in that home folder and which {@link #stop} ends.
 * The path of the jar comes from the build ({@code ledger.hook.jar}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class HookProcess {

    private static final Path JAR = Path.of(System.getProperty("ledger.hook.jar"));
    private static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", "java");

    /** What one start wrote and how it ended. */
    public record Result(int exit, String out, String err) {
    }

    /**
     * Starts the hook with the arguments, the text on its standard input and {@code keys} as its key folder.
     *
     * @param work an empty directory the process may use for its standard streams and as its working directory; the resident
     *             program of the call keeps its state in {@code work/hook-home} (end it with {@link #stop})
     */
    public static Result run(Path work, Path keys, String stdin, String... arguments) throws IOException {
        Path in = Files.createTempFile(work, "stdin", ".json");
        Path out = Files.createTempFile(work, "stdout", ".out");
        Path err = Files.createTempFile(work, "stderr", ".out");
        Files.writeString(in, stdin, StandardCharsets.UTF_8);
        Path cwd = Files.createTempDirectory(work, "cwd");
        List<String> command = new java.util.ArrayList<>();
        command.add(JAVA.toString());
        command.add("-Duser.home=" + work.resolve("hook-home"));
        command.add("-jar");
        command.add(JAR.toString());
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile()).redirectInput(in.toFile())
                .redirectOutput(out.toFile()).redirectError(err.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), "LEDGER_HOOK_KEY_DIR", keys.toString());
        Process process = builder.start();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                throw new AssertionError("the hook jar did not finish in 60 seconds");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for the hook", failure);
        } finally {
            // the resident program that the hook starts goes on; a hook that hangs is ended with all it started
            ChildProcesses.endIfRunning(process);
        }
        return new Result(process.exitValue(), Files.readString(out, StandardCharsets.UTF_8),
                Files.readString(err, StandardCharsets.UTF_8));
    }

    /**
     * Starts the resident program of this work directory and key folder the way the installation does (the word {@code start}),
     * and returns when it is ready: the calls of a test then find it running, so their result does not depend on how long a cold
     * start takes on a loaded machine (a call that finds no program has the deadline of a host call for the start).
     */
    public static void start(Path work, Path keys) throws IOException {
        Result started = run(work, keys, "", "start");
        if (started.exit() != 0) {
            throw new AssertionError("the resident hook program could not be started: " + started.err());
        }
    }

    /**
     * Ends the resident program that the calls of this work directory and key folder started (nothing happens if there is none)
     * and returns when its files can be deleted: Windows lets go of the jar of a process a moment after the process has ended.
     */
    public static void stop(Path work, Path keys) throws IOException, InterruptedException {
        Result stopped = run(work, keys, "", "stop");
        if (stopped.exit() != 0) {
            throw new AssertionError("the resident hook program could not be stopped: " + stopped.err());
        }
        Path home = work.resolve("hook-home");
        Waits.untilOrFail("the jars below " + home + " can be deleted", Waits.STUCK, () -> deletedJars(home));
    }

    /** Deletes the jars that the resident program ran from; false while one of them is still held. */
    private static boolean deletedJars(Path home) throws IOException {
        List<Path> jars;
        try (Stream<Path> files = Files.walk(home)) {
            jars = files.filter(file -> file.toString().endsWith(".jar")).toList();
        }
        for (Path jar : jars) {
            try {
                Files.delete(jar);
            } catch (FileSystemException held) {
                return false;
            }
        }
        return true;
    }
}
