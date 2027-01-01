// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.StateFolder;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildJvm;
import org.veridger.testing.ChildProcesses;

/**
 * The built {@code ledger-cli.jar} on a PC of its own: the home folder and the key folder are in the folder of the test, so the
 * resident program that the first command starts is the test's own. A command has the coverage agent of the test JVM, as every
 * {@link ChildJvm} has.
 *
 * @param folder the folder that the commands are started in
 */
record InstalledCli(Path home, Path keys, Path folder) {

    private static final Pattern SETTING_VARIABLE = Pattern.compile("(LEDGER|VERIDGER|SPRING|LOGGING)_.*|DEBUG|TRACE",
            Pattern.CASE_INSENSITIVE);

    static final Path CLI = Path.of(System.getProperty("ledger.test.cli-jar"));
    private static final Path HOOK = Path.of(System.getProperty("ledger.test.hook-jar"));

    /** What a command wrote and how it ended. */
    record Run(int exit, List<String> out, List<String> err) {
    }

    static InstalledCli in(Path directory) throws IOException {
        return new InstalledCli(Files.createDirectories(directory.resolve("home")), Files.createDirectories(directory.resolve("keys")),
                Files.createDirectories(directory.resolve("작업 폴더")));
    }

    /** Runs a command to its end. */
    Run run(Map<String, String> variables, String... arguments) throws IOException, InterruptedException {
        return run(CLI, variables, arguments);
    }

    /** The word of the light client of the hook, whose plugin holds the same resident program. */
    Run hook(String word) throws IOException, InterruptedException {
        return run(HOOK, Map.of(), word);
    }

    /** Runs a command of another jar to its end. */
    Run run(Path jar, Map<String, String> variables, String... arguments) throws IOException, InterruptedException {
        Path out = Files.createTempFile(home, "out", ".txt");
        Path err = Files.createTempFile(home, "err", ".txt");
        Process process = builder(jar, variables, arguments).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            process.getOutputStream().close();
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the command ends").isTrue();
        } finally {
            // the resident program that a command starts goes on; a command that hangs is ended with all it started
            ChildProcesses.endIfRunning(process);
        }
        return new Run(process.exitValue(), Files.readAllLines(out), Files.readAllLines(err));
    }

    /**
     * The process of a command of {@code ledger-cli}, which speaks Korean, on a computer whose code page is not UTF-8. Its output goes to
     * no terminal, so it is UTF-8 all the same.
     */
    ProcessBuilder builder(Map<String, String> variables, String... arguments) {
        return builder(CLI, variables, arguments);
    }

    private ProcessBuilder builder(Path jar, Map<String, String> variables, String... arguments) {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        ChildJvm.coverageAgent().ifPresent(command::add);
        command.addAll(List.of("-Duser.home=" + home, "-Duser.language=ko", "-Dstdout.encoding=windows-949",
                "-Dstderr.encoding=windows-949",
                "-Dledger.secrets.home=" + home.resolve("no-installation"), "-jar", jar.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(folder.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        // the settings and the secrets the program reads come from the test alone, not from the machine that runs it
        builder.environment().keySet().removeIf(name -> SETTING_VARIABLE.matcher(name).matches());
        ChildEnvironment.put(builder.environment(), "LEDGER_HOOK_KEY_DIR", keys.toString());
        ChildEnvironment.putAll(builder.environment(), variables);
        return builder;
    }

    private StateFolder state() {
        return StateFolder.locate(home.toString(), keys.toString());
    }

    /** The resident program that runs. */
    ResidentAddress program() throws IOException {
        return AddressFile.of(state().addressFile()).read().orElseThrow(() -> new AssertionError("no resident program runs"));
    }

    String logOfTheProgram() throws IOException {
        return Files.readString(state().logFile(), StandardCharsets.UTF_8);
    }

    /**
     * Ends the resident program and removes its copies of the jar. The program answers {@code stop} before its JVM is gone, and
     * on Windows a process that ended holds its files a moment longer, so only the files tell when they are free.
     */
    void endTheProgram() throws IOException, InterruptedException {
        assertThat(hook("stop").exit()).as("the resident program ends").isZero();
        try (ChildProcesses ended = new ChildProcesses()) {
            ended.release(home.resolve(".veridger").resolve("resident-runtime"));
        }
    }
}
