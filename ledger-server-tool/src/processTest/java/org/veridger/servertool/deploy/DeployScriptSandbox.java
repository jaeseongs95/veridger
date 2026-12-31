// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.Assumptions;
import org.veridger.release.TestSshSignatures;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * Runs copies of the scripts in {@code deploy/} so that a run touches nothing outside a folder of the test and installs nothing:
 * the copy downloads with a stand-in for curl that takes the files from {@link #served} (and names a closed port of this machine)
 * and pins the release key of the test, the JARs are a program that prints its arguments, every folder variable of the environment
 * names a folder of the test, and no Java is on the PATH. Each run also checks that the script left no folder of its own behind and
 * that no argument ran as a command.
 *
 * <p>With administrator rights a Windows script stages in the Windows folder. That only happens on a host that is thrown away
 * afterward, which the variable {@value #DISPOSABLE_HOST} says; elsewhere the tests of the Windows scripts are skipped with such
 * rights. With the variable they are never skipped. What a script does for a user without such rights is tested on every host with
 * the copy of {@link #withoutAdministratorRights}.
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

    private static final String DISPOSABLE_HOST = "VERIDGER_DISPOSABLE_HOST";
    private static final String ARGUMENT = "ARG=";
    private static final String TIME_ZONE = "ZONE=";
    private static final String ACCEPTED = "ACCEPTED=";
    private static final String FAKE_JAR_SOURCE = """
            import java.nio.file.*;
            import java.nio.file.attribute.*;
            import java.util.List;
            public class FakeJar {
                public static void main(String[] args) throws Exception {
                    System.out.println("ZONE=" + System.getProperty("user.timezone"));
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
    /** The start of the name of the private folder of a Windows script. */
    private static final Pattern STAGE_NAME = Pattern.compile("=(veridger-[a-z-]+-)%RANDOM%");
    private static final Pattern WINDOWS_CURL = Pattern.compile("\"%V[IH]_CURL%\" -");
    private static final Pattern WINDOWS_WHOAMI = Pattern.compile("%V[IHU]_SYS32%\\\\whoami\\.exe");
    /** The place in the Windows folder where a script first tries to make its private folder, which only an administrator can. */
    private static final Pattern IN_WINDOWS_FOLDER =
            Pattern.compile("set \"(V[IHU]_OUTER)=%SystemRoot%(\\\\%V[IHU]_(?:NAME|ID)%)\"");
    private static final Pattern URL = Pattern.compile("https://[^\\s\"]+");
    /** The place in a script where its functions can be called and nothing of the command line is read yet. */
    private static final Pattern BEFORE_ARGUMENTS = Pattern.compile("(?m)^call :make_stage \\|\\| exit /b 1\\r\\n"
            + "|^(?=PENDING(?:_OPT)?=$|if \\[ \"\\$#\" -eq 0 ]; then$)");
    /** What a Windows program needs to start at all. */
    private static final List<String> WINDOWS_VARIABLES =
            List.of("SystemRoot", "SystemDrive", "ComSpec", "PATHEXT", "ProgramData");

    /** The code page in which cmd.exe reads a batch file. */
    private static final Charset NATIVE = Charset.forName(System.getProperty("native.encoding"));

    /** The two forms of every script. */
    @RequiredArgsConstructor
    enum Shell {
        CMD(".cmd"), SH(".sh");

        private final String extension;
    }

    /** A rule that is a function of a script, and how each form of the script asks it about the text in {@code FILE}. */
    @RequiredArgsConstructor
    enum Check {
        REPOSITORY("set /p \"V?_CHK=\" < \"FILE\" & call :check_repo", "is_repo \"$(cat 'FILE')\""),
        TAG("set /p \"V?_CHK=\" < \"FILE\" & call :check_tag", "is_release_tag \"$(cat 'FILE')\""),
        SUMS("copy /b /y \"FILE\" \"%V?_STAGE%\\SHA256SUMS\" >nul & call :read_manifest", "sums_entry 'FILE' ledger-cli.jar"),
        UPDATER_REPOSITORY("set /p \"VU_REPO=\" < \"FILE\" & call :check_repo", "is_repo \"$(cat 'FILE')\""),
        UPDATER_PORT("set /p \"VU_N=\" < \"FILE\" & call :check_port", "is_port \"$(cat 'FILE')\""),
        UPDATER_NUMBER("set /p \"VU_N=\" < \"FILE\" & call :check_positive", "is_positive \"$(cat 'FILE')\"");

        private final String windows;
        private final String posix;
    }

    record Result(int exitCode, String output) {

        /** The time zone that the script gave to Java. */
        String timeZone() {
            return output.lines().filter(line -> line.startsWith(TIME_ZONE)).map(line -> line.substring(TIME_ZONE.length()))
                    .collect(Collectors.joining());
        }

        /** The arguments that the JAR got. */
        List<String> arguments() {
            return output.lines().filter(line -> line.startsWith(ARGUMENT)).map(line -> line.substring(ARGUMENT.length())).toList();
        }
    }

    @Getter(AccessLevel.PACKAGE)
    private final Path root;
    private final Path work;
    private final Path local;
    private final Path temporary;
    @Getter(AccessLevel.PACKAGE)
    private final Path fakeJar;
    /** The folder with the files that a download finds, by their names. */
    @Getter(AccessLevel.PACKAGE)
    private final Path served;
    private final Path requests;
    /** Tells the private folders of this sandbox from those of a test that runs at the same time. */
    private final String id = UUID.randomUUID().toString().substring(0, 8);
    @Getter(AccessLevel.PACKAGE)
    private final KeyPair releaseKey = TestSshSignatures.newKey();

    DeployScriptSandbox(Path directory) throws IOException {
        root = directory.toRealPath();
        work = Files.createDirectories(root.resolve("work folder"));
        local = Files.createDirectories(root.resolve("local (x86)"));
        temporary = Files.createDirectories(root.resolve("temporary"));
        served = Files.createDirectories(root.resolve("served"));
        requests = root.resolve("requests");
        fakeJar = Files.write(root.resolve("fake.jar"), FakeJar.BYTES);
    }

    /** The folder of the test in which a script makes its private folder, unless it {@linkplain #stagesInWindowsFolder does not}. */
    Path stagingParent(Shell shell) {
        return switch (shell) {
            case CMD -> local;
            case SH -> temporary;
        };
    }

    /** Whether this process has the administrator rights with which a script makes its private folder in the Windows folder. */
    static boolean stagesInWindowsFolder(Shell shell) {
        return shell == Shell.CMD && Files.isWritable(Path.of(System.getenv("SystemRoot")));
    }

    /** The command line of each download so far. */
    List<String> requests() throws IOException {
        return Files.exists(requests) ? Files.readAllLines(requests, StandardCharsets.ISO_8859_1) : List.of();
    }

    /** The addresses of the downloads so far. */
    List<String> requestedUrls() throws IOException {
        return requests().stream().flatMap(line -> URL.matcher(line).results()).map(MatchResult::group).toList();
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
        text = switch (shell) {
            case CMD -> {
                assertThat(STAGE_NAME.matcher(text).results().count()).as("private folders of %s", source).isEqualTo(1);
                yield WINDOWS_CURL.matcher(STAGE_NAME.matcher(text).replaceFirst("=$1" + id + "-%RANDOM%"))
                        .replaceAll(Matcher.quoteReplacement("call \"" + fakeCurl(shell) + "\" -"));
            }
            case SH -> text.replace("\nPATH=/usr/local/sbin:", "\nPATH='" + fakeCurl(shell).getParent() + "':/usr/local/sbin:");
        };
        Path copy = Files.createDirectories(root.resolve("script " + name)).resolve(name + shell.extension);
        Files.writeString(copy, PINNED_KEY.matcher(text).replaceFirst(Matcher.quoteReplacement(key)), StandardCharsets.US_ASCII);
        return copy;
    }

    /** The texts, of those given, that a function of the copied script accepts: one run of the script, which reads no arguments. */
    List<String> accepted(Shell shell, Path script, Check check, List<String> texts) throws Exception {
        Path folder = Files.createTempDirectory(root, "texts");
        StringBuilder calls = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            Path file = Files.writeString(folder.resolve("text" + i), texts.get(i), StandardCharsets.UTF_8);
            String call = switch (shell) {
                case CMD -> "setlocal\r\n" + check.windows + " && echo " + ACCEPTED + i + "\r\nendlocal\r\n";
                case SH -> "(" + check.posix + ") && echo " + ACCEPTED + i + "\n";
            };
            calls.append(call.replace("FILE", file.toString()));
        }
        calls.append(shell == Shell.CMD ? "goto :done\r\n" : "exit 1\n");
        String text = Files.readString(script, StandardCharsets.US_ASCII);
        assertThat(BEFORE_ARGUMENTS.matcher(text).results().count()).as("places for the calls in %s", script).isEqualTo(1);
        String prefix = text.contains("VH_") ? "VH_" : "VI_";
        Path calling = script.resolveSibling("calling-" + script.getFileName());
        Files.writeString(calling, BEFORE_ARGUMENTS.matcher(text)
                .replaceFirst("$0" + Matcher.quoteReplacement(calls.toString().replace("V?_", prefix))), NATIVE);
        Result result = run(shell, calling, List.of());
        assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
        return result.output().lines().filter(line -> line.startsWith(ACCEPTED))
                .map(line -> texts.get(Integer.parseInt(line.substring(ACCEPTED.length())))).toList();
    }

    /**
     * A copy of the copied Windows script that runs as for a user without administrator rights, whoever runs the tests: it cannot make
     * a folder in the place of the Windows folder, which is a file here.
     */
    Path withoutAdministratorRights(Path script) throws IOException {
        String text = Files.readString(script, NATIVE);
        assertThat(IN_WINDOWS_FOLDER.matcher(text).results().count()).as("folders in the Windows folder of %s", script).isEqualTo(1);
        return Files.writeString(script.resolveSibling("user-" + script.getFileName()), IN_WINDOWS_FOLDER.matcher(text)
                .replaceFirst("set \"$1=" + Matcher.quoteReplacement(fakeJar.toString()) + "$2\""), NATIVE);
    }

    /** Lets the copied Windows script take the user of this process for one whose name has a comma. */
    void nameUserWithComma(Path script) throws IOException {
        Path whoami = Files.writeString(root.resolve("whoami.cmd"), "@for /f tokens^=3^ delims^=^\" %%S in "
                + "('%SystemRoot%\\System32\\whoami.exe /user /fo csv /nh') do @echo \"DOMAIN\\Doe, John\",\"%%S\"\r\n");
        String text = Files.readString(script, StandardCharsets.US_ASCII);
        assertThat(WINDOWS_WHOAMI.matcher(text).results().count()).as("whoami in %s", script).isEqualTo(1);
        Files.writeString(script, WINDOWS_WHOAMI.matcher(text).replaceFirst(Matcher.quoteReplacement(whoami.toString())),
                NATIVE);
    }

    /** A stand-in for curl that writes its command line down and copies the file of {@link #served} with the name in the address. */
    private Path fakeCurl(Shell shell) throws IOException {
        Path tools = Files.createDirectories(root.resolve("tools"));
        return switch (shell) {
            case CMD -> Files.writeString(tools.resolve("curl.cmd"), """
                    @echo off
                    echo %%*>>"%s"
                    :next
                    if "%%~1"=="" exit /b 2
                    if "%%~2"=="-o" goto :copy
                    shift
                    goto :next
                    :copy
                    if not exist "%s\\%%~nx1" exit /b 22
                    copy /b "%s\\%%~nx1" "%%~3" >nul
                    """.formatted(requests, served, served).replace("\n", "\r\n"), NATIVE);
            case SH -> {
                Path curl = Files.writeString(tools.resolve("curl"), """
                        #!/bin/sh
                        printf '%%s\\n' "$*" >> '%s'
                        while [ "$2" != -o ]; do shift; done
                        cp '%s'/"${1##*/}" "$3" || exit 22
                        """.formatted(requests, served));
                assertThat(curl.toFile().setExecutable(true)).isTrue();
                yield curl;
            }
        };
    }

    /** Runs the script with the arguments as they are and with the given variables besides those of the sandbox. */
    Result run(Shell shell, Path script, Collection<String> arguments, Map<String, String> variables) throws Exception {
        Path marker = work.resolve("marker");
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
        environment.put("PATH", shell == Shell.SH ? fakeCurl(shell).getParent() + ":/usr/bin:/bin" : root.resolve("absent").toString());
        environment.put("JAVA_HOME", root.resolve("absent").toString());
        environment.put("LOCALAPPDATA", local.toString());
        for (String name : List.of("HOME", "USERPROFILE", "APPDATA", "XDG_DATA_HOME", "XDG_CONFIG_HOME")) {
            environment.put(name, work.toString());
        }
        for (String name : List.of("TMPDIR", "TEMP", "TMP")) {
            environment.put(name, temporary.toString());
        }
        environment.putAll(variables);

        Process process;
        boolean ended;
        try (ChildProcesses children = new ChildProcesses()) {
            process = children.start(builder);
            process.getOutputStream().close();
            ended = process.waitFor(60, TimeUnit.SECONDS);
        }
        // The tests look for ASCII only; a message of Windows is in the code page of the machine.
        String output = Files.readString(outputFile, StandardCharsets.ISO_8859_1);
        List<Path> left = removeFoldersOfTheMachine();
        assertThat(ended).as("%s ended in time: %s", arguments, output).isTrue();
        assertThat(marker).as("no part of %s ran as a command", arguments).doesNotExist();
        assertThat(entries(local, "*")).as("private folders left by %s: %s", arguments, output).isEmpty();
        // The JVM keeps its own performance data here.
        assertThat(entries(temporary, "*")).as("temporary folders left by %s: %s", arguments, output)
                .allMatch(name -> name.startsWith("hsperfdata"));
        assertThat(left).as("folders left outside the sandbox by %s: %s", arguments, output).isEmpty();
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
                Files.newOutputStream(caller), NATIVE)) {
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
                if ("true".equals(System.getenv(DISPOSABLE_HOST))) {
                    assertThat(HostShells.hasCmdExe()).as("%s promises cmd.exe", DISPOSABLE_HOST).isTrue();
                } else {
                    Assumptions.assumeTrue(HostShells.hasCmdExe(), "needs cmd.exe");
                    Assumptions.assumeFalse(stagesInWindowsFolder(shell), "does not run with administrator rights");
                }
            }
            case SH -> Assumptions.assumeTrue(HostShells.hasPosixShell(), "needs /bin/sh");
        }
    }

    /** Removes the private folders of the scripts of this sandbox from the places of this machine, and returns them. */
    private List<Path> removeFoldersOfTheMachine() throws IOException {
        List<Path> folders = new ArrayList<>();
        for (String variable : List.of("SystemRoot", "ProgramData", "LOCALAPPDATA")) {
            String place = System.getenv(variable);
            if (place != null) {
                entries(Path.of(place), "veridger-*-" + id + "-*").forEach(name -> folders.add(Path.of(place, name)));
            }
        }
        for (Path folder : folders) {
            List<Path> tree;
            try (Stream<Path> walk = Files.walk(folder)) {
                tree = walk.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path entry : tree) {
                Files.delete(entry);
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

    /** The fake JAR, which is the same in every sandbox, so the tests of one JVM compile it once. */
    private static final class FakeJar {

        private static final byte[] BYTES = build();

        private static byte[] build() {
            try {
                Path folder = Files.createTempDirectory("fake-jar");
                try {
                    return build(folder);
                } finally {
                    for (String file : List.of("FakeJar.java", "FakeJar.class")) {
                        Files.deleteIfExists(folder.resolve(file));
                    }
                    Files.delete(folder);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private static byte[] build(Path folder) throws IOException {
            Path source = Files.writeString(folder.resolve("FakeJar.java"), FAKE_JAR_SOURCE, StandardCharsets.UTF_8);
            int status = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "tests require a JDK with javac")
                    .run(null, null, null, "-d", folder.toString(), source.toString());
            assertThat(status).as("the fake JAR compiles").isZero();
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "FakeJar");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (JarOutputStream jar = new JarOutputStream(bytes, manifest)) {
                jar.putNextEntry(new JarEntry("FakeJar.class"));
                jar.write(Files.readAllBytes(folder.resolve("FakeJar.class")));
                jar.closeEntry();
            }
            return bytes.toByteArray();
        }
    }
}
