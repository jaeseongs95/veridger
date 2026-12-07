// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentJar;
import org.veridger.hookclient.StateFolder;
import tools.jackson.databind.JsonNode;
import org.veridger.testing.ChildEnvironment;

/**
 * The light client jar of the staged plugin folder (the resident program lies next to it), started the way a host starts it:
 * {@code java <the JVM options of the command of hooks.json> -jar ledger-client-hook.jar <words>} of the JDK that runs the
 * tests, from an empty working directory with the class path variables removed. Files of one fixture live in its own directory.
 * The key folder of the test is handed to the process through {@code LEDGER_HOOK_KEY_DIR} and its home folder is the {@code home}
 * folder of the workspace ({@code -Duser.home}), so the real home folder is never touched and the resident program that the
 * first call starts is the test's own (it is ended with the workspace, {@link TestWorkspace}); the resident program uses the
 * real system clock, so the issue time of a token is checked against a window around the run ({@link #stamp}).
 */
final class HookJar {

    static final Path JAR = Path.of(System.getProperty("ledger.hook.jar"));
    static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", "java");

    /** The environment variable that names the key folder (the hook's contract). */
    static final String KEY_DIR_VARIABLE = "LEDGER_HOOK_KEY_DIR";

    /** One start: what the process wrote and how long it took from start to exit. */
    record Timed(Run run, long millis) {}

    private final Path work;
    private final Path home;
    private final Path keyDirectory;
    private final Path clientJar;
    private final Clock clock = Clock.systemUTC();
    private long startedAt;
    private long finishedAt;

    HookJar(Path work, Path home, Path keyDirectory) {
        this(work, home, keyDirectory, JAR);
    }

    private HookJar(Path work, Path home, Path keyDirectory, Path clientJar) {
        this.work = work;
        this.home = home;
        this.keyDirectory = keyDirectory;
        this.clientJar = clientJar;
    }

    /** The same workspace, started from another copy of the client jar (a test of a plugin folder of its own). */
    HookJar using(Path otherClientJar) {
        return new HookJar(work, home, keyDirectory, otherClientJar);
    }

    /** The home folder of the processes this jar starts. */
    Path home() {
        return home;
    }

    Path keyDirectory() {
        return keyDirectory;
    }

    Timed start(Path javaExecutable, List<String> jvmArgs, Map<String, String> env, byte[] stdin, String... args) throws IOException {
        return start(javaExecutable, jvmArgs, env, Map.of(), stdin, args);
    }

    /**
     * Like the start with an empty working directory, but the working directory holds the files given (relative path to
     * text): the way a host starts the hook in the directory of a project that has files of its own.
     */
    Timed start(Path javaExecutable, List<String> jvmArgs, Map<String, String> env, Map<String, String> workingFiles,
            byte[] stdin, String... args) throws IOException {
        Path in = Files.createTempFile(work, "stdin", ".json");
        Path out = Files.createTempFile(work, "stdout", ".out");
        Path err = Files.createTempFile(work, "stderr", ".out");
        Files.write(in, stdin);
        Path cwd = projectDirectory(workingFiles);
        ProcessBuilder builder = builder(javaExecutable, jvmArgs, env, cwd, args).redirectInput(in.toFile())
                .redirectOutput(out.toFile()).redirectError(err.toFile());
        long start = System.nanoTime();
        startedAt = clock.instant().getEpochSecond();
        Process process = builder.start();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("hook jar did not finish in 60 s");
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
        finishedAt = clock.instant().getEpochSecond();
        long millis = (System.nanoTime() - start) / 1_000_000;
        return new Timed(new Run(process.exitValue(), Files.readAllBytes(out), Files.readAllBytes(err)), millis);
    }

    /**
     * The process builder of a start, with the command of the host (the JVM options of hooks.json), the home folder of the
     * workspace and the key folder; the caller chooses the streams.
     */
    ProcessBuilder builder(Path javaExecutable, List<String> jvmArgs, Map<String, String> env, Path cwd, String... args) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable.toString());
        command.addAll(HostCommand.jvmOptions());
        command.add("-Duser.home=" + home);
        command.addAll(jvmArgs);
        command.add("-jar");
        command.add(clientJar.toString());
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), KEY_DIR_VARIABLE, keyDirectory.toString());
        // the start line of every resident program (INFO) is how the tests count the starts (Residents.startsOf)
        ChildEnvironment.put(builder.environment(), "LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT", "INFO");
        ChildEnvironment.putAll(builder.environment(), env);
        return builder;
    }

    /** The plain start with this JDK and the default environment (plus the key folder). */
    Timed start(byte[] stdin, String... args) throws IOException {
        return start(JAVA, List.of(), Map.of(), stdin, args);
    }

    Run run(byte[] stdin, String... args) throws IOException {
        return start(stdin, args).run();
    }

    /**
     * The word {@code start}, as the installation runs it: the resident program of this home and key folder runs and is ready
     * when the process returns. The tests that time a call to a running program prepare it with this word.
     */
    Run startResident() throws IOException {
        return startResident(Map.of());
    }

    /**
     * The word {@code start} with these variables in the environment of the light client (and so of the resident program that
     * it starts): a key folder of its own, or the logging level that a test asks of the program.
     */
    Run startResident(Map<String, String> env) throws IOException {
        return start(JAVA, List.of(), env, new byte[0], "start").run();
    }

    /**
     * Starts the resident program of this home and key folder the way the installation does (the word {@code start}, the
     * product path) for a test whose subject is not the start of the program: the calls of the test then reach a program that
     * runs, so the result does not depend on how long a cold start takes on a loaded machine. Whether a call that finds no
     * program starts one in time is the subject of HK-017 and REM-008, and the tests whose subject is a program started by a
     * call do not use this (TEST_CASES, section 72). Fails the test with what {@code start} printed when it does not succeed.
     */
    void prepareResident() throws IOException {
        prepareResident(Map.of());
    }

    /** {@link #prepareResident()} with these variables in the environment of the program ({@link #startResident(Map)}). */
    void prepareResident(Map<String, String> env) throws IOException {
        Run started = startResident(env);
        if (started.exit() != 0) {
            throw new AssertionError("the word start did not start the resident program (exit " + started.exit() + "): "
                    + started.err());
        }
    }

    /**
     * A working directory of the workspace with the files given (relative path to text), the way the directory of a project
     * holds files of its own; it is one of the {@link #workingDirectories()}.
     */
    Path projectDirectory(Map<String, String> files) throws IOException {
        Path cwd = Files.createTempDirectory(work, "cwd");
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path target = cwd.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, file.getValue());
        }
        return cwd;
    }

    /**
     * For HK-055 only: starts the resident program of this home and key folder directly in the working directory given (a
     * directory of a project with settings files of its own) and returns when it is ready. It is not the start of the product
     * and it is not a way to prepare a program for other tests ({@link #prepareResident()} is): the light client starts the
     * program with the JVM options of {@code ResidentLauncher.JVM_OPTIONS}, from its copy in {@code resident-runtime}, isolated
     * from the client (Windows: a process of its own without a console; POSIX: a session of its own) and in the temporary folder
     * of the system as working directory. This one runs the original program file next to the client jar with
     * {@code start <state-folder> <build>} (the build of that file, so a later call finds it as the program of its build),
     * without those options, without the copy, without that isolation, and in the project directory. That last one is the
     * point: the product never starts the program in a project directory, and HK-055 shows that even there the program reads
     * its settings from its jar only (a harsher condition than the product makes). The environment is the one of the calls of
     * this workspace. The wait is the bound of every process of a test (60 s).
     */
    void startResidentIn(Path cwd) throws IOException {
        ResidentJar program = ResidentJar.besideClient(clientJar);
        StateFolder state = StateFolder.locate(home.toString(), keyDirectory.toString());
        List<String> command = new ArrayList<>();
        command.add(JAVA.toString());
        command.add("-Duser.home=" + home);
        command.addAll(List.of("-jar", program.file().toString(), "start", state.directory().toString(), program.build()));
        Path log = Files.createTempFile(work, "resident", ".log");
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), KEY_DIR_VARIABLE, keyDirectory.toString());
        Process process = builder.start();
        process.getOutputStream().close();
        AddressFile addressFile = new AddressFile(state.addressFile());
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        try {
            while (process.isAlive() && System.nanoTime() < end) {
                Optional<ResidentAddress> address = addressFile.read();
                if (address.isPresent() && address.get().build().equals(program.build())) {
                    return;
                }
                Thread.sleep(20);
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
        if (!process.isAlive()) {
            throw new AssertionError("the resident program ended before it was ready (exit code " + process.exitValue()
                    + "; its output is in " + log + ")");
        }
        process.destroyForcibly();
        throw new AssertionError("the resident program did not get ready in 60 s (its output is in " + log + ")");
    }

    /** The working directories of the processes started so far (each one was empty when its process started). */
    List<Path> workingDirectories() throws IOException {
        try (var entries = Files.list(work)) {
            return entries.filter(path -> path.getFileName().toString().startsWith("cwd")).toList();
        }
    }

    /**
     * Checks the attestation of the last start of a direct call with the standard host id: the token is issued between
     * the start and the end of that process, and verified with the public key of the host key in the key folder.
     */
    Attestations.Stamp stamp(HostScenario host, String op, JsonNode sent, Run run) {
        return Attestations.verify(keyDirectory, new Attestations.Window(startedAt, finishedAt + 1), host.server(),
                host.author(HookFixture.HOST_ID), op, sent, host.stampedPart(run));
    }
}
