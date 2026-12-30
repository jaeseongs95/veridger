// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.ChildProcesses;

/**
 * A packaged jar of the product started as a separate Java process ({@code java -jar <jar> <arguments>}), with the Java of
 * the running test JVM.
 *
 * <p>Why a process and not the classes in this JVM: the subject of the system test is the packaged jar and its startup
 * wiring (the Spring Boot loader, the configuration import of the rendered service, the registered JDBC driver that is
 * loaded from a jar at run time, the schema guard, the application account). A context inside the test JVM has the test class
 * path, no loader, and the {@code embedded} profile; it cannot show any of that. The launcher is the Java binary only: no
 * shell, no script, no other program.
 *
 * <p>The streams of a process are files of the work directory (a pipe that nobody reads would stop a process that writes a
 * lot). The standard input is a pipe: a secret that a process has to read from its standard input ({@code --stdin}) is never
 * written to a file. A password goes to a process only through {@code environment} or {@code stdin}, never as an argument.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class JavaProcess {

    /**
     * The limits of every child JVM of the system test (the resources of the test PC are shared): several classes run at a time,
     * with their servers and short command line runs, so each JVM sees two processors. With one, the start of a Spring Boot
     * program compiles, collects and loads on one thread, and each run of the command line took several times as long. No program
     * runs long enough for the second compiler to pay for itself: without it a run of the command line takes two fifths less
     * processor time.
     */
    private static final List<String> LIMITS = List.of("-Xmx512m", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1",
            "-XX:+UseSerialGC", "-Duser.timezone=UTC",
            // the messages the tests read are the English ones, whatever the language of the machine is
            "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8");

    /**
     * The options that the installed configurations of the hosts and the login services start the hook with (the hooks.json of each
     * client, the installer): a call of a test costs what the call of a host costs.
     */
    private static final List<String> HOOK_OPTIONS = List.of("-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData",
            "-Xlog:disable");

    /**
     * What a finished process wrote and how it ended.
     *
     * @param inputNotTaken why its input could not be written to the end, or {@code null}: a command that is refused ends before it
     *                      reads its input
     */
    record Result(int exit, String out, String err, @Nullable IOException inputNotTaken) {

        /** The streams as one text for the message of a failed check (a product message never holds a secret). */
        String streams() {
            return "exit " + exit + "\nstdout:\n" + tail(out) + "\nstderr:\n" + tail(err)
                    + (inputNotTaken == null ? "" : "\nits input was not taken: " + inputNotTaken);
        }
    }

    /** The Java binary that runs this test JVM. */
    static Path java() {
        return Path.of(ProcessHandle.current().info().command()
                .orElseThrow(() -> new IllegalStateException("the Java binary of the test JVM is not known")));
    }

    /**
     * Runs {@code java -jar <jar> <arguments>} to its end (at most {@code seconds}) and returns what it wrote.
     *
     * @param work        a directory for the two stream files of this run
     * @param environment variables added to the environment of this process (never inherited secrets: see {@link #builder})
     * @param stdin       the text written to the standard input and then closed, or {@code null} for none
     * @throws IOException if the process could not be started, or if it ended well without taking the input it was given: only a
     *                     process that fails may leave its input unread, and its {@link Result} then says so
     */
    static Result run(Path work, Map<String, String> environment, @Nullable String stdin, int seconds, Path jar,
            String... arguments) throws IOException {
        return run(work, List.of(), environment, stdin, seconds, jar, arguments);
    }

    /** Like {@link #run(Path, Map, String, int, Path, String...)}, with more options of the JVM (for example a home folder). */
    static Result run(Path work, List<String> jvmOptions, Map<String, String> environment, @Nullable String stdin, int seconds, Path jar,
            String... arguments) throws IOException {
        Path out = Files.createTempFile(work, "stdout", ".out");
        Path err = Files.createTempFile(work, "stderr", ".out");
        List<String> command = new ArrayList<>(List.of(java().toString()));
        command.addAll(LIMITS);
        command.addAll(jvmOptions);
        command.addAll(List.of("-jar", jar.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = builder(command, environment, work).redirectOutput(out.toFile())
                .redirectError(err.toFile());
        Process process = builder.start();
        IOException inputNotTaken = writeInput(process, stdin);
        try {
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                throw new AssertionError("the process of " + jar.getFileName() + " did not end in " + seconds + " seconds",
                        inputNotTaken);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for " + jar.getFileName(), interrupted);
        } finally {
            // a resident program that the command starts goes on; a command that hangs is ended with all it started
            ChildProcesses.endIfRunning(process);
        }
        if (inputNotTaken != null && process.exitValue() == 0) {
            throw new IOException("the process of " + jar.getFileName() + " ended well without taking its input", inputNotTaken);
        }
        return new Result(process.exitValue(), text(out), text(err), inputNotTaken);
    }

    /** Writes the input and closes it; answers what kept the process from taking it, which only its end can judge. */
    private static @Nullable IOException writeInput(Process process, @Nullable String stdin) {
        try (OutputStream input = process.getOutputStream()) {
            if (stdin != null) {
                input.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            return null;
        } catch (IOException notTaken) {
            return notTaken;
        }
    }

    /**
     * Runs the hook as a host does. {@code home} is the home folder that the process sees, so that the real one is never touched, and
     * {@code keys} the folder of its keys.
     */
    static Result runHook(Path work, Path home, Path keys, String stdin, int seconds, Path jar, String... arguments)
            throws IOException {
        return run(work, hookOptions(home), Map.of("LEDGER_HOOK_KEY_DIR", keys.toString()), stdin, seconds, jar, arguments);
    }

    /** The options of the JVM that a host gives the hook, with the home folder that the process sees. */
    static List<String> hookOptions(Path home) {
        List<String> options = new ArrayList<>(HOOK_OPTIONS);
        options.add("-Duser.home=" + home);
        return options;
    }

    /**
     * Runs {@code ledger-cli} on the PC of the hook: a command of the client side goes to the resident program of this home folder and
     * these keys, or starts it.
     */
    static Result runCli(Path work, Path home, Path keys, Map<String, String> environment, @Nullable String stdin, int seconds, Path jar,
            String... arguments) throws IOException {
        Map<String, String> all = new HashMap<>(environment);
        all.put("LEDGER_HOOK_KEY_DIR", keys.toString());
        return run(work, List.of("-Duser.home=" + home), all, stdin, seconds, jar, arguments);
    }

    /**
     * Starts {@code java <java arguments>} and leaves it running (the server). Its standard output and error are one file
     * of the work directory; the standard input is closed at once.
     */
    static Process start(Path work, Map<String, String> environment, Path log, List<String> javaArguments)
            throws IOException {
        List<String> command = new ArrayList<>(List.of(java().toString()));
        command.addAll(LIMITS);
        command.addAll(javaArguments);
        Process process = builder(command, environment, work).redirectErrorStream(true).redirectOutput(log.toFile())
                .start();
        process.getOutputStream().close();
        return process;
    }

    /** Ends a process: destroy, wait, and forcibly when it does not end. */
    static void stop(@Nullable Process process) {
        if (process == null || !process.isAlive()) {
            return;
        }
        try {
            process.destroy();
            process.waitFor(20, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            ChildProcesses.endIfRunning(process);
        }
    }

    /**
     * The builder: the working directory, and an environment of the process that has no option variable of the JVM and no
     * setting of the product from the environment of the test (the settings of a run are the ones it passes).
     */
    private static ProcessBuilder builder(List<String> command, Map<String, String> environment, Path work) {
        ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile());
        builder.environment().keySet().removeIf(name -> {
            String upper = name.toUpperCase(java.util.Locale.ROOT);
            return "CLASSPATH".equals(upper) || "JAVA_TOOL_OPTIONS".equals(upper) || "_JAVA_OPTIONS".equals(upper)
                    || "JDK_JAVA_OPTIONS".equals(upper) || upper.startsWith("LEDGER_") || upper.startsWith("SPRING_");
        });
        builder.environment().putAll(environment);
        return builder;
    }

    /** The first and the last lines of a stream, for a message (the error is at the head, the cause chain at the end). */
    static String tail(String text) {
        List<String> lines = text.lines().toList();
        if (lines.size() <= 45) {
            return String.join("\n", lines);
        }
        return String.join("\n", lines.subList(0, 25)) + "\n... " + (lines.size() - 45) + " lines left out ...\n"
                + String.join("\n", lines.subList(lines.size() - 20, lines.size()));
    }

    /** A file the process wrote, as text; a byte that is not UTF-8 is replaced, never an exception (a message is read, not parsed). */
    static String text(Path file) throws IOException {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
    }
}
