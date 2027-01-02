// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.StateFolder;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;

/**
 * The resident program and its light client as processes: what the hosts get when they run
 * {@code ledger-client-hook.jar}. Every test has its own home folder, key folder and resident program, and ends the program with
 * the workspace.
 */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class ResidentProgramTest {

    private static final JsonNode INPUT = Json.tree(Map.of("note", "한글 😀 é"));

    private final CodexHost codex = new CodexHost();
    private final byte[] stdin = codex.event(codex.toolName("issue_save"), INPUT);

    /** The bytes of a stream of a child process to its end; the stream is closed. */
    private static byte[] readAll(InputStream stream) throws IOException {
        try (stream) {
            return stream.readAllBytes();
        }
    }

    /** One call, which must be answered with a valid attestation. */
    private void answered(HookJar jar) throws IOException {
        Run run = jar.run(stdin, "codex");
        assertThat(run.err()).as("stderr").isEmpty();
        assertThat(run.exit()).as("exit code").isZero();
        Attestations.Stamp stamp = jar.stamp(codex, INPUT, run);
        assertThat(run.document()).isEqualTo(codex.allowed(INPUT, stamp.token()));
    }

    private static ResidentAddress theResident(HookJar jar) throws IOException {
        List<ResidentAddress> running = Residents.running(jar.home());
        assertThat(running).as("exactly one resident program is running").hasSize(1);
        return running.getFirst();
    }

    private static StateFolder stateOf(HookJar jar) {
        return StateFolder.locate(jar.home().toString(), jar.keyDirectory().toString());
    }

    /** A copy of the staged plugin folder inside the workspace: both jars next to each other, free to change and delete. */
    private static Path pluginCopy(TestWorkspace workspace) throws IOException {
        Path lib = workspace.root().resolve("plugin").resolve("lib");
        Files.createDirectories(lib);
        Files.copy(HookJar.JAR, lib.resolve("ledger-client-hook.jar"));
        Files.copy(ResidentProbe.RESIDENT_JAR, lib.resolve("ledger-hook-resident.jar"));
        return lib;
    }

    // ---- a call of the light client loads java.base, its own classes and ledger-files only ----

    private static final Pattern CLASS_LOAD = Pattern.compile("^\\[[^]]*]\\[[^]]*]\\[[^]]*] (\\S+) source: (.*)$");
    private static final Pattern FORBIDDEN_CLASS = Pattern.compile("org\\.springframework\\.|tools\\.jackson\\.|com\\.fasterxml\\."
            + "|org\\.slf4j\\.|ch\\.qos\\.logback\\.|jakarta\\.|org\\.apache\\.|java\\.util\\.logging\\.");
    /**
     * The JDK modules that a call loads: besides {@code java.base} only {@code jdk.net}, which the JDK itself loads for the socket
     * options of every {@code java.net} socket. The code of the client uses {@code java.base} only (ArchitectureTest of the client module).
     */
    private static final Set<String> JDK_MODULES = Set.of("jrt:/java.base", "jrt:/jdk.net");

    /**
     * The classes that a call of the light client loads: none of Spring, Jackson, SLF4J or Logback, none of a JDK module beyond
     * {@code java.base} (and the one the JDK itself needs for a connection), and from its jar only its own classes and the file
     * protection of ledger-files. Needs a running program that has answered a call.
     */
    private void theLightClientLoadsOnlyJavaBase(HookJar jar, TestWorkspace workspace) throws IOException {
        Path classLog = workspace.work().resolve("client-class-load.log");
        // -Xshare:off: every class names the module it comes from (jrt:/java.base), where the shared archive would hide it
        Run run = jar.start(List.of("-Xshare:off", "-Xlog:class+load:file=" + classLog), Map.of(), stdin, "codex")
                .run();
        assertThat(run.exit()).isZero();
        assertThat(run.err()).isEmpty();

        List<String> loaded = Files.readAllLines(classLog, StandardCharsets.UTF_8);
        assertThat(loaded).anyMatch(line -> line.contains(" org.veridger.hookclient.Main source:"));
        List<String> problems = new ArrayList<>();
        int classes = 0;
        for (String line : loaded) {
            Matcher matcher = CLASS_LOAD.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            classes++;
            String name = matcher.group(1);
            String source = matcher.group(2);
            if (FORBIDDEN_CLASS.matcher(name).find()) {
                problems.add("forbidden class " + name);
            } else if (source.startsWith("jrt:/")) {
                if (!JDK_MODULES.contains(source)) {
                    problems.add("a JDK module beyond java.base and jdk.net: " + name + " from " + source);
                }
            } else if (source.startsWith("file:")) {
                if (!name.startsWith("org.veridger.hookclient.") && !name.startsWith("org.veridger.files.")) {
                    problems.add("a class of the jar that is not the client's: " + name);
                }
            } else if (!source.startsWith("__") && !name.contains("$$Lambda")) {
                // a hidden class of a lambda has the class that made it as its source, one of a method handle a name with two
                // underscores; nothing else is expected
                problems.add("unexpected source: " + name + " from " + source);
            }
        }
        assertThat(classes).as("the log lists the loaded classes").isGreaterThan(300);
        assertThat(problems).isEmpty();
    }

    // ---- the resident program outlives the call ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1382")
    @Test
    @DisplayName("the words start and stop: a start through the shell of a host (Windows PowerShell where there is one, which hands its own pipes on to the client beside the streams of the client) starts the resident program and returns when it is ready, and the pipes of the host end although the program runs on (it holds no handle of a caller); start again changes nothing (exit 0, no output); the calls are answered by the same program without a second start; stop ends it (exit 0, no output, no address file) and does nothing when none runs")
    void startAndStop(HookJar jar, TestWorkspace workspace) throws Exception {
        assertThat(Residents.running(jar.home())).as("nothing runs before").isEmpty();
        startAsAHost(jar, workspace);

        ResidentAddress resident = theResident(jar);
        assertSilent(jar.startResident());
        answered(jar);
        answered(jar);
        assertThat(theResident(jar)).as("the same program answered").isEqualTo(resident);
        assertThat(Residents.startsOf(jar.home())).as("one start in all").isEqualTo(1);

        assertSilent(jar.run(new byte[0], "stop"));
        assertThat(Residents.isLive(resident)).isFalse();
        assertThat(stateOf(jar).addressFile()).doesNotExist();
        assertSilent(jar.run(new byte[0], "stop"));
    }

    private static void assertSilent(Run run) {
        assertThat(run.exit()).isZero();
        assertThat(run.stdout()).isEmpty();
        assertThat(run.stderr()).isEmpty();
    }

    /** The word start, called as a host calls it, with pipes: they end with the shell and the client. */
    private static void startAsAHost(HookJar jar, TestWorkspace workspace) throws Exception {
        Path cwd = Files.createTempDirectory(workspace.work(), "host-pipes");
        ProcessBuilder call = jar.builder(List.of(), Map.of(), cwd, "start");
        call.command(inTheShellOfAHost(call.command()));

        ExecutorService readers = Executors.newFixedThreadPool(2);
        Process host = call.start();
        boolean readersEnded;
        try {
            Future<byte[]> stdoutFuture = readers.submit(() -> readAll(host.getInputStream()));
            Future<byte[]> stderrFuture = readers.submit(() -> readAll(host.getErrorStream()));
            host.getOutputStream().close();

            // the streams end although the program never ends by itself: no process but the shell and the client held them
            // (the bound only keeps a held pipe from hanging the build; it is no limit of time)
            assertThat(stdoutFuture.get(90, TimeUnit.SECONDS)).as("stdout").isEmpty();
            assertThat(stderrFuture.get(90, TimeUnit.SECONDS)).as("stderr").isEmpty();
            assertThat(host.waitFor(30, TimeUnit.SECONDS)).as("the call ended").isTrue();
            assertThat(host.exitValue()).as("exit code").isZero();
        } finally {
            ChildProcesses.endIfRunning(host);
            readers.shutdownNow();
            readersEnded = readers.awaitTermination(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
        }
        // checked after the cleanup, so that a failure of the test itself is not hidden behind this one
        assertThat(readersEnded).as("the readers of the streams ended").isTrue();
    }

    /**
     * The command in Windows PowerShell, or as it is where there is none. PowerShell gives the client pipes of its own and lets it
     * inherit the pipes of the host too, which the JDK does not keep from a process that the client starts: it keeps back only
     * the standard streams of the client. A Java program or a plain {@code cmd /c} in between hands on nothing of the kind.
     */
    private static List<String> inTheShellOfAHost(List<String> command) {
        return HostShells.findPowerShellExe().map(powerShell -> List.of(powerShell.toString(), "-NoProfile", "-NonInteractive",
                "-Command", command.stream().map(word -> "'" + word.replace("'", "''") + "'")
                        .collect(Collectors.joining(" ", "& ", "; exit $LASTEXITCODE")))).orElse(command);
    }

    // ---- another build is replaced ----

    /** Makes the jar another file that runs as before: a comment of one byte, whose length stands before it at the end of the jar. */
    private static void withAComment(Path jar) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(jar.toFile(), "rw")) {
            file.seek(file.length() - 2);
            file.write(new byte[] {1, 0, '!'});
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1385")
    @Test
    @DisplayName("a client whose resident program file is another build (a plugin that was updated) replaces the running program (the word start, the start path of a call): the old one ends, a new one answers, only one runs, and the copy of the old build is removed; it does not hold the jars of the plugin folder: both can be overwritten and deleted, with the folder, while it runs (an update or an uninstall is never blocked)")
    void anotherBuildReplacesTheRunningProgram(HookJar original, TestWorkspace workspace) throws Exception {
        Path lib = pluginCopy(workspace);
        HookJar jar = original.using(lib.resolve("ledger-client-hook.jar"));
        jar.prepareResident();
        answered(jar);
        ResidentAddress old = theResident(jar);

        Path program = lib.resolve("ledger-hook-resident.jar");
        withAComment(program);
        jar.prepareResident();
        answered(jar);

        ResidentAddress replacement = theResident(jar);
        assertThat(replacement.pid()).isNotEqualTo(old.pid());
        assertThat(replacement.build()).isNotEqualTo(old.build());
        assertThat(Residents.awaitGone(old, 10_000)).as("the old program has ended").isTrue();
        assertThat(Residents.startsOf(jar.home())).as("one start for the old build and one for the new").isEqualTo(2);
        // a copy that is still held when it is pruned (Windows holds the files of an ended process a moment) stays until the next
        // start of the program
        Path runtime = workspace.home().resolve(".veridger").resolve("resident-runtime");
        Waits.until(Waits.STUCK, () -> {
            if (copies(runtime).equals(List.of(replacement.build()))) {
                return true;
            }
            assertSilent(jar.run(new byte[0], "stop"));
            jar.prepareResident();
            return false;
        });
        assertThat(copies(runtime)).as("the copy of the old build is removed").containsExactly(replacement.build());
        ResidentAddress running = theResident(jar);
        assertThat(running.build()).isEqualTo(replacement.build());

        Files.write(program, new byte[] {1, 2, 3});
        Files.move(lib.resolve("ledger-client-hook.jar"), lib.resolve("moved.jar"), StandardCopyOption.REPLACE_EXISTING);
        Files.delete(program);
        Files.delete(lib.resolve("moved.jar"));
        Files.delete(lib);
        Files.delete(lib.getParent());
        assertThat(Residents.isLive(running)).as("the program runs from its own copy").isTrue();
    }

    /** The builds that have a copy of the resident program. */
    private static List<String> copies(Path runtime) throws IOException {
        try (Stream<Path> builds = Files.list(runtime)) {
            return builds.map(path -> path.getFileName().toString()).toList();
        }
    }

    // ---- owner-only state, capability not operating system name ----

    private static FileProtection protectionOfThisFileSystem() throws IOException {
        var views = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews();
        if (views.contains("posix")) {
            return new FileProtection.Posix();
        }
        if (views.contains("acl")) {
            return new FileProtection.Acl(java.nio.file.FileSystems.getDefault().getUserPrincipalLookupService()
                    .lookupPrincipalByName(ProcessAccount.name().orElse("")));
        }
        return new FileProtection.Unprotected();
    }

    /**
     * The state folder, its address file, its lock files, its log and the folder of the program copy are open to no other
     * account. The POSIX modes are {@code rwx------} and {@code rw-------}; a file system that has ACLs names the owner only.
     */
    private static void theStateIsOwnerOnly(HookJar jar, TestWorkspace workspace) throws Exception {
        StateFolder state = stateOf(jar);
        Path runtime = workspace.home().resolve(".veridger").resolve("resident-runtime");
        List<Path> paths = List.of(workspace.home().resolve(".veridger"), state.directory().getParent(), state.directory(),
                state.addressFile(), state.startupLock(), state.instanceLock(), state.logFile(), runtime,
                runtime.resolve(theResident(jar).build()));
        FileProtection protection = protectionOfThisFileSystem();
        for (Path path : paths) {
            assertThat(path).exists();
            assertThat(protection.openExposure(path)).as("exposure of " + path).isEmpty();
        }
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            assertThat(Files.getPosixFilePermissions(state.addressFile())).containsExactlyInAnyOrder(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            assertThat(Files.getPosixFilePermissions(state.directory())).containsExactlyInAnyOrder(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
        }
    }

    // ---- the start command ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1388")
    @Test
    @DisplayName("a start with a resident program file that cannot run fails the way a call does (exit 2, the message names the log of the state folder, nothing on stdout) and leaves nothing running")
    void theStartCommandFailsWhenTheProgramCannotRun(HookJar original, TestWorkspace workspace) throws Exception {
        Path lib = pluginCopy(workspace);
        Files.writeString(lib.resolve("ledger-hook-resident.jar"), "this is not a jar");

        Run run = original.using(lib.resolve("ledger-client-hook.jar")).run(new byte[0], "start");

        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).contains("ended while starting").contains("resident.log");
        assertThat(Residents.running(original.home())).isEmpty();
    }

    // ---- no program, no start ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1389")
    @Test
    @DisplayName("with no resident program file next to the client the call fails the way every unanswerable call does (exit 2, a line on stderr, nothing on stdout) and starts nothing")
    void noProgramFileIsAFailedCall(HookJar original, TestWorkspace workspace) throws Exception {
        Path lib = pluginCopy(workspace);
        Files.delete(lib.resolve("ledger-hook-resident.jar"));
        Run run = original.using(lib.resolve("ledger-client-hook.jar")).run(stdin, "codex");

        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).startsWith("ledger: the hook program is not available").endsWith("\n");
        assertThat(Residents.startsOf(original.home())).as("nothing was started").isZero();
    }

    // ---- JVM warnings never reach stdout ----

    /**
     * A JVM that would print a log line of its own (a shared archive that cannot be used) prints none with the options of the
     * host command: stdout holds only the answer; without -Xlog:disable the same JVM puts that line on stdout, which is why the
     * option is there.
     */
    private void jvmLogLinesNeverReachStdout(HookJar jar, TestWorkspace workspace) throws Exception {
        Path missingArchive = workspace.root().resolve("no-such-archive.jsa");
        Run run = jar.start(List.of("-XX:SharedArchiveFile=" + missingArchive, "-Xshare:auto"), Map.of(), stdin, "codex")
                .run();
        assertThat(run.exit()).isZero();
        assertThat(run.err()).isEmpty();
        assertThat(run.out()).startsWith("{").doesNotContain("[error]").doesNotContain("[warning]");

        // the control: the same option without -Xlog:disable (what a command without it would do)
        String controlOut;
        try (ChildProcesses children = new ChildProcesses()) {
            Process control = children.start(
                    new ProcessBuilder(HookJar.JAVA.toString(), "-XX:SharedArchiveFile=" + missingArchive,
                    "-Xshare:auto", "-version").redirectError(ProcessBuilder.Redirect.DISCARD));
            controlOut = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(control.getInputStream().readAllBytes())).toString();
            control.waitFor(60, TimeUnit.SECONDS);
        }
        assertThat(controlOut).as("without -Xlog:disable a JVM log line lands on stdout").contains("[error][cds]");
    }

    /**
     * The processes change nothing outside their own files: the key folder with its key, the state and the program copy in the home
     * folder, and nothing in a working directory.
     */
    private static void nothingElseIsWritten(HookJar jar, TestWorkspace workspace) throws IOException {
        List<String> written = below(workspace.root()).stream().filter(path -> !path.startsWith("work")).toList();
        String key = Attestations.keyFileName(new CodexHost().server());
        assertThat(written.stream().filter(path -> !path.startsWith("home"))).containsExactlyInAnyOrder("keys", "keys/" + key);
        assertThat(written.stream().filter(path -> path.startsWith("home"))).allSatisfy(path -> assertThat(path)
                .matches("home(/\\.veridger(/(resident(/[0-9a-f]{16}(/[a-z.]+)?)?|resident-runtime(/[^/]+(/[^/]+)?)?))?)?"));
        for (Path cwd : jar.workingDirectories()) {
            assertThat(below(cwd)).as("working directory of a process").isEmpty();
        }
    }

    /** Every file and folder below the root, relative to it, with slashes. */
    private static List<String> below(Path root) throws IOException {
        try (Stream<Path> all = Files.walk(root)) {
            return all.filter(path -> !path.equals(root)).map(path -> root.relativize(path).toString().replace('\\', '/')).toList();
        }
    }

    // ---- one running program ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1468")
    @Test
    @DisplayName("one running resident program: its state folder, address file, lock files, log and program copy are open to no other account; a call of the light client loads only java.base classes and its own; a JVM log line of the client never reaches stdout; nothing is written but the key, the state folder and the program copy; its secret never appears in the log")
    void oneRunningResidentProgramAndItsClient(HookJar jar, TestWorkspace workspace) throws Exception {
        jar.prepareResident();
        answered(jar);
        ResidentAddress resident = theResident(jar);

        theStateIsOwnerOnly(jar, workspace);
        theLightClientLoadsOnlyJavaBase(jar, workspace);
        jvmLogLinesNeverReachStdout(jar, workspace);
        nothingElseIsWritten(jar, workspace);

        assertThat(theResident(jar)).as("the same program ran throughout").isEqualTo(resident);
        assertThat(Files.readString(stateOf(jar).logFile())).contains(Residents.START_LINE).doesNotContain(resident.secret());
        assertThat(resident.toString()).doesNotContain(resident.secret());
    }
}
