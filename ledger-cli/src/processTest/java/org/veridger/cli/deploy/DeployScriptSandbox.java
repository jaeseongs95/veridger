// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Assumptions;
import org.veridger.release.TestSshSignatures;
import org.veridger.testing.HostShells;

/**
 * Runs copies of the scripts in {@code deploy/} so that a run touches nothing outside a folder of the test and installs nothing:
 * the copy downloads from a closed port of this machine and pins the release key of the test, the JARs are a program that prints
 * its arguments, every folder variable of the environment names a folder of the test, no Java is on the PATH, and a Windows
 * script does not run with administrator rights, with which it would stage in the Windows folder. Each run also checks that the
 * script left no folder of its own behind and that no argument ran as a command.
 */
final class DeployScriptSandbox {

    /** The variable with the exit code of the fake JAR. */
    static final String EXIT_CODE = "FAKE_EXIT_CODE";
    /** The variable with a file that the fake JAR replaces, while it runs, by the file of the same name with {@code .new}. */
    static final String REPLACE = "FAKE_REPLACE";
    /** The variable with a file into which the fake JAR writes, line by line, who may access the folder that it runs in. */
    static final String ACCESS = "FAKE_ACCESS";
    /** A command that a test puts into an argument: it writes the file that {@link #run} looks for. */
    static final String MARKER_COMMAND = "echo x>marker";

    private static final String ARGUMENT = "ARG=";
    private static final String FAKE_JAR_SOURCE = """
            import java.nio.file.*;
            import java.nio.file.attribute.*;
            import java.util.List;
            public class FakeJar {
                public static void main(String[] args) throws Exception {
                    for (String arg : args) {
                        System.out.println("ARG=" + arg);
                    }
                    String replaced = System.getenv("FAKE_REPLACE");
                    if (replaced != null) {
                        Files.move(Path.of(replaced + ".new"), Path.of(replaced), StandardCopyOption.REPLACE_EXISTING);
                        System.out.println("REPLACED");
                    }
                    String access = System.getenv("FAKE_ACCESS");
                    if (access != null) {
                        Path folder = Path.of(FakeJar.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
                        AclFileAttributeView acl = Files.getFileAttributeView(folder, AclFileAttributeView.class);
                        Files.write(Path.of(access), acl == null
                                ? List.of(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)))
                                : acl.getAcl().stream().map(entry -> entry.principal().getName()).toList());
                    }
                    String code = System.getenv("FAKE_EXIT_CODE");
                    System.exit(code == null ? 0 : Integer.parseInt(code));
                }
            }
            """;
    private static final Pattern PINNED_KEY = Pattern.compile("ssh-ed25519 \\S+ veridger-release-signing");
    /** What a Windows program needs to start at all. */
    private static final List<String> WINDOWS_VARIABLES =
            List.of("SystemRoot", "SystemDrive", "ComSpec", "PATHEXT", "ProgramData");

    /** The two forms of every script. */
    enum Shell {
        CMD(".cmd"), SH(".sh");

        private final String extension;

        Shell(String extension) {
            this.extension = extension;
        }
    }

    record Result(int exitCode, String output) {

        /** The arguments that the JAR got. */
        List<String> arguments() {
            return output.lines().filter(line -> line.startsWith(ARGUMENT)).map(line -> line.substring(ARGUMENT.length())).toList();
        }
    }

    private final Path root;
    private final Path work;
    private final Path local;
    private final Path temporary;
    private final Path fakeJar;
    private final KeyPair releaseKey = TestSshSignatures.newKey();

    DeployScriptSandbox(Path directory) throws IOException {
        root = directory.toRealPath();
        work = Files.createDirectories(root.resolve("work folder"));
        local = Files.createDirectories(root.resolve("local (x86)"));
        temporary = Files.createDirectories(root.resolve("temporary"));
        fakeJar = root.resolve("fake.jar");
        buildFakeJar();
    }

    Path root() {
        return root;
    }

    Path fakeJar() {
        return fakeJar;
    }

    /** The folder in which a script without administrator rights makes its private folder: on Windows, or elsewhere. */
    Path stagingParent(Shell shell) {
        return switch (shell) {
            case CMD -> local;
            case SH -> temporary;
        };
    }

    KeyPair releaseKey() {
        return releaseKey;
    }

    static Path java() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path windows = bin.resolve("java.exe");
        return Files.exists(windows) ? windows : bin.resolve("java");
    }

    /** A copy of the script in a folder of its own; skips the test when this host has no shell for it. */
    Path copy(Shell shell, String name) throws IOException {
        requireShell(shell);
        Path source = Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"), "set by the test task"), "deploy",
                name + shell.extension);
        String text = Files.readString(source, StandardCharsets.US_ASCII)
                .replace("https://github.com", "https://127.0.0.1:1")
                .replace("TMPDIR=/tmp\n", "TMPDIR='" + temporary + "'\n");
        assertThat(text).doesNotContain("github.com", "TMPDIR=/tmp");
        String key = TestSshSignatures.authorizedKey(releaseKey);
        assertThat(PINNED_KEY.matcher(text).results().count()).as("pinned keys in %s", source).isEqualTo(1);
        Path copy = Files.createDirectories(root.resolve("script " + name)).resolve(name + shell.extension);
        Files.writeString(copy, PINNED_KEY.matcher(text).replaceFirst(Matcher.quoteReplacement(key)), StandardCharsets.US_ASCII);
        return copy;
    }

    /** Runs the script with the arguments as they are and with the given variables besides those of the sandbox. */
    Result run(Shell shell, Path script, Collection<String> arguments, Map<String, String> variables) throws Exception {
        Path marker = work.resolve("marker");
        TreeSet<String> before = foldersOfTheMachine();
        Path outputFile = Files.createTempFile(root, "output", ".txt");
        ProcessBuilder builder = new ProcessBuilder(switch (shell) {
            case CMD -> List.of(HostShells.findCmdExe().orElseThrow().toString(), "/d", "/c", caller(script, arguments).toString());
            case SH -> shellCommand(script, arguments);
        }).directory(work.toFile()).redirectErrorStream(true).redirectOutput(outputFile.toFile());
        Map<String, String> environment = builder.environment();
        environment.clear();
        for (String name : WINDOWS_VARIABLES) {
            String value = System.getenv(name);
            if (value != null) {
                environment.put(name, value);
            }
        }
        environment.put("PATH", shell == Shell.SH ? "/usr/bin:/bin" : root.resolve("absent").toString());
        environment.put("JAVA_HOME", root.resolve("absent").toString());
        environment.put("LOCALAPPDATA", local.toString());
        for (String name : List.of("HOME", "USERPROFILE", "APPDATA", "XDG_DATA_HOME", "XDG_CONFIG_HOME")) {
            environment.put(name, work.toString());
        }
        for (String name : List.of("TMPDIR", "TEMP", "TMP")) {
            environment.put(name, temporary.toString());
        }
        environment.putAll(variables);

        Process process = builder.start();
        process.getOutputStream().close();
        boolean ended = process.waitFor(60, TimeUnit.SECONDS);
        if (!ended) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly().waitFor();
        }
        // The tests look for ASCII only; a message of Windows is in the code page of the machine.
        String output = Files.readString(outputFile, StandardCharsets.ISO_8859_1);
        assertThat(ended).as("%s ended in time: %s", arguments, output).isTrue();
        assertThat(marker).as("no part of %s ran as a command", arguments).doesNotExist();
        assertThat(entries(local, "*")).as("private folders left by %s: %s", arguments, output).isEmpty();
        // The JVM keeps its own performance data here.
        assertThat(entries(temporary, "*")).as("temporary folders left by %s: %s", arguments, output)
                .allMatch(name -> name.startsWith("hsperfdata"));
        assertThat(foldersOfTheMachine()).as("folders outside the sandbox").isEqualTo(before);
        return new Result(process.exitValue(), output);
    }

    Result run(Shell shell, Path script, Collection<String> arguments) throws Exception {
        return run(shell, script, arguments, Map.of());
    }

    private static List<String> shellCommand(Path script, Collection<String> arguments) {
        List<String> command = new ArrayList<>(List.of(HostShells.findPosixShell().orElseThrow().toString(), script.toString()));
        command.addAll(arguments);
        return command;
    }

    /** A batch file that calls the script with each argument in quotes, or as it is written when it has quotes of its own. */
    private Path caller(Path script, Collection<String> arguments) throws IOException {
        StringBuilder line = new StringBuilder("@echo off\r\n\"").append(script).append('"');
        for (String argument : arguments) {
            line.append(' ').append(escaped(argument.indexOf('"') >= 0 ? argument : '"' + argument + '"'));
        }
        Path caller = root.resolve("caller.cmd");
        // This writer puts a question mark for a character that the code page of the machine does not have.
        try (Writer out = new OutputStreamWriter(
                Files.newOutputStream(caller), Charset.forName(System.getProperty("native.encoding")))) {
            out.append(line).append("\r\n");
        }
        return caller;
    }

    /** Writes a text for a batch file so that the called script gets exactly this text. */
    private static String escaped(String text) {
        StringBuilder out = new StringBuilder();
        boolean quoted = false;
        for (char c : text.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            } else if (c == '%') {
                out.append('%');
            } else if (!quoted && "&|<>^".indexOf(c) >= 0) {
                out.append('^');
            }
            out.append(c);
        }
        return out.toString();
    }

    private static void requireShell(Shell shell) {
        switch (shell) {
            case CMD -> {
                Assumptions.assumeTrue(HostShells.hasCmdExe(), "needs cmd.exe");
                Assumptions.assumeFalse(Files.isWritable(Path.of(System.getenv("SystemRoot"))),
                        "does not run with administrator rights");
            }
            case SH -> Assumptions.assumeTrue(HostShells.hasPosixShell(), "needs /bin/sh");
        }
    }

    /** The folders with a name of the scripts in the places of this machine where a script could make one. */
    private static TreeSet<String> foldersOfTheMachine() throws IOException {
        TreeSet<String> folders = new TreeSet<>();
        for (String variable : List.of("SystemRoot", "ProgramData", "LOCALAPPDATA")) {
            String place = System.getenv(variable);
            if (place != null) {
                entries(Path.of(place), "veridger-*").forEach(name -> folders.add(variable + "/" + name));
            }
        }
        return folders;
    }

    private static List<String> entries(Path directory, String glob) throws IOException {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, glob)) {
            entries.forEach(entry -> names.add(String.valueOf(entry.getFileName())));
        }
        return names;
    }

    private void buildFakeJar() throws IOException {
        Path source = Files.writeString(root.resolve("FakeJar.java"), FAKE_JAR_SOURCE, StandardCharsets.UTF_8);
        int status = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "tests require a JDK with javac")
                .run(null, null, null, "-d", root.toString(), source.toString());
        assertThat(status).as("the fake JAR compiles").isZero();
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "FakeJar");
        try (OutputStream out = Files.newOutputStream(fakeJar); JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.putNextEntry(new JarEntry("FakeJar.class"));
            jar.write(Files.readAllBytes(root.resolve("FakeJar.class")));
            jar.closeEntry();
        }
    }
}
