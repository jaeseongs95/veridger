// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;

/**
 * (e): {@code deploy/install.cmd --java <path-to-java.exe>}, a Java other than the first one of the PATH, which the
 * installer runs and with which it registers the services. The lines of the script that handle the option are cut out of the real
 * file and run by cmd.exe in a harness that stops right after them (nothing of the installation runs: no jar, no service, no
 * download), so the test needs the cmd.exe of Windows and is skipped elsewhere; the order of the steps is read as text everywhere.
 * The root of the repository is passed in by the Gradle test task of this module.
 */
class InstallCmdJavaOptionTest {

    private static final String OPTION_START = "set \"JAVA_ARG=\"";
    private static final String OPTION_END = ":args";
    private static final String ROUTINE = ":check_java_arg";
    private static final String SELECT_START = "set \"JAVA=%JAVA_ARG%\"";
    private static final String SELECT_END = "set \"JAVA=%JAVA:\\=/%\"";
    private static final String TRUST = ":check_trusted_file";
    private static final String VERIFY = "if not defined DL_DIR call :verify_local";
    private static final String REQUIRED = "if not defined JAVA_ARG (";

    private static List<String> code() throws IOException {
        Path root = Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"),
                "ledger.docs.root is set by the test task of ledger-cli"));
        return Files.readAllLines(root.resolve("deploy/install.cmd"), StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank() && !line.strip().toLowerCase(Locale.ROOT).startsWith("rem ")
                        && !"@echo off".equalsIgnoreCase(line.strip()))
                .toList();
    }

    private static int index(List<String> lines, String fragment) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }

    /** The lines from the first one that starts with {@code from} up to and with the first one that starts with {@code to}. */
    private static List<String> between(List<String> lines, String from, String to) {
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (start < 0 && lines.get(i).startsWith(from)) {
                start = i;
            }
            if (start >= 0 && lines.get(i).startsWith(to)) {
                return lines.subList(start, i + 1);
            }
        }
        throw new AssertionError("install.cmd has no lines from " + from + " to " + to);
    }

    /** The routine after its label (the label included), up to the next label. */
    private static List<String> routine(List<String> lines, String label) {
        int from = lines.indexOf(label);
        assertThat(from).as(label).isNotNegative();
        int to = from + 1;
        while (to < lines.size() && !lines.get(to).startsWith(":")) {
            to++;
        }
        return lines.subList(from, to);
    }

    // ---- cmd.exe: the option ----

    private record Run(int exit, String output) {
    }

    private static void requireWindows(Path tmp) {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdAndPowerShell(), "needs the cmd.exe of Windows");
        Assumptions.assumeTrue(tmp.toString().matches("[A-Za-z]:[\\\\/][A-Za-z0-9._+ -]+(?:[\\\\/][A-Za-z0-9._+ -]+)*[\\\\/]?"),
                "the temporary directory has a character that the installer refuses, so a path below it is no valid example");
    }

    private static Run cmd(Path tmp, List<String> script, Map<String, String> environment, String commandLine)
            throws Exception {
        Path harness = tmp.resolve("harness.cmd");
        Files.writeString(harness, String.join("\r\n", script) + "\r\n", StandardCharsets.US_ASCII);
        Path launcher = tmp.resolve("launcher.cmd");
        // chcp 65001: a name outside ASCII reaches the script and the screen unchanged (the launcher is ASCII, the path is in the
        // environment of the process)
        Files.writeString(launcher, "@echo off\r\nchcp 65001>nul\r\n\"" + harness + "\" " + commandLine + "\r\n",
                StandardCharsets.US_ASCII);
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c", launcher.toString())
                .redirectErrorStream(true);
        ChildEnvironment.putAll(builder.environment(), environment);
        // a run of a piece of the installer reaches no Scheduled Task of this machine either
        InstallerSandbox.in(tmp.resolve("sandbox")).apply(builder);
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
        return new Run(process.exitValue(), output);
    }

    /** The option lines of install.cmd, then a line that shows what they made, then the routine that checks the path. */
    private static Run option(Path tmp, String commandLine, String value) throws Exception {
        List<String> code = code();
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion"));
        // the lines that take the system folder from cmd.exe (VI_SYS32), which the routine runs PowerShell from
        script.addAll(between(code, "set \"__APPDIR__=\"", "set \"windir="));
        script.addAll(between(code, OPTION_START, OPTION_END));
        script.add("echo JAVA_ARG=[%JAVA_ARG%] NEXT=[%~1]");
        script.add("exit /b 0");
        script.addAll(routine(code, ROUTINE));
        // the form and the file are what these cases are about; which accounts may change the file has the cases
        script.add(TRUST);
        script.add("exit /b 0");
        return cmd(tmp, script, Map.of("VI_TEST_JAVA", value), commandLine);
    }

    private static Path file(Path tmp, String... names) throws IOException {
        Path file = tmp;
        for (String name : names) {
            file = file.resolve(name);
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not a java", StandardCharsets.US_ASCII);
        return file;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validPaths")
    @DisplayName("an existing java.exe is taken (a path with parentheses or letters outside ASCII too), written with / for the installer, and the options after it keep their place")
    void anExistingJavaIsTaken(String name, String[] directories, @TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path java = file(tmp, directories);

        Run run = option(tmp, "--java \"%VI_TEST_JAVA%\" dist other", java.toString());

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("JAVA_ARG=[" + java.toString().replace('\\', '/') + "] NEXT=[dist]");
    }

    static Stream<Arguments> validPaths() {
        return Stream.of(
                Arguments.of("a space in a name", new String[] { "jdk 25", "bin", "java.exe" }),
                Arguments.of("a hyphen and a dot", new String[] { "jdk-25.0.2", "bin", "java.exe" }),
                Arguments.of("a name with + and _", new String[] { "jdk_25+36", "bin", "java.exe" }),
                Arguments.of("parentheses (Program Files (x86))", new String[] { "Program Files (x86)", "jdk", "bin", "java.exe" }),
                Arguments.of("letters outside ASCII (a folder of Korean letters)", new String[] { "\ud55c\uae00 \ud3f4\ub354", "jdk", "bin", "java.exe" }),
                Arguments.of("accents and parentheses together", new String[] { "caf\u00e9 (2)", "j\u00fcrgen", "bin", "java.exe" }));
    }

    @Test
    @DisplayName("the name java.exe is taken in any case, and a path in forward slashes is as good as one in backslashes")
    void theCaseOfTheNameAndTheKindOfSlashDoNotMatter(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path java = file(tmp, "jdk", "bin", "java.exe");

        Run upper = option(tmp, "--java \"%VI_TEST_JAVA%\" dist", java.getParent().resolve("JAVA.EXE").toString());
        Run slashes = option(tmp, "--java \"%VI_TEST_JAVA%\" dist", java.toString().replace('\\', '/'));

        assertThat(upper.exit()).as(upper.output()).isZero();
        assertThat(slashes.exit()).as(slashes.output()).isZero();
        assertThat(slashes.output()).contains("JAVA_ARG=[" + java.toString().replace('\\', '/') + "] NEXT=[dist]");
    }

    @Test
    @DisplayName("without --java nothing changes: JAVA_ARG is empty and the first argument is still the first argument")
    void withoutTheOptionTheArgumentsAreUntouched(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);

        Run run = option(tmp, "dist other", "unused");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("JAVA_ARG=[] NEXT=[dist]");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("missingValues")
    @DisplayName("--java without a path (nothing after it, or an empty text) is refused with exit 1 and says so")
    void aMissingPathIsRefused(String name, String commandLine, @TempDir Path tmp) throws Exception {
        requireWindows(tmp);

        Run run = option(tmp, commandLine, "");

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("install.cmd: --java needs the path of java.exe").doesNotContain("JAVA_ARG=");
    }

    static Stream<Arguments> missingValues() {
        return Stream.of(Arguments.of("nothing after it", "--java"), Arguments.of("an empty text", "--java \"%VI_TEST_JAVA%\""));
    }

    /** A path that is no existing java.exe file: the answer is that it is not an existing file. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("missingFiles")
    @DisplayName("a java.exe that does not exist, and a directory with that name, are refused with exit 1 and the message about the file")
    void aPathThatIsNoFileIsRefused(String name, boolean directory, @TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path java = tmp.resolve("nojdk").resolve("bin").resolve("java.exe");
        if (directory) {
            Files.createDirectories(java);
        }

        Run run = option(tmp, "--java \"%VI_TEST_JAVA%\" dist", java.toString());

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("--java is not an existing file").doesNotContain("JAVA_ARG=");
    }

    static Stream<Arguments> missingFiles() {
        return Stream.of(Arguments.of("no such file", false), Arguments.of("a directory named java.exe", true));
    }

    /**
     * A path that the installer refuses by its form, whether the file is there or not (the file is made, so that the refusal
     * is the form and not the missing file): the answer is the message about the form, exit 1, and nothing else is run (a
     * command hidden in a name is no command).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedForms")
    @DisplayName("a path with an apostrophe, ! ; = , & ^ %, a dot segment, another file name, a relative path or a share is refused by its form with exit 1, and a hidden command is not run")
    void aRefusedFormIsRefused(String name, String[] names, @TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        String given;
        if (names.length == 0) {
            given = name.startsWith("a share") ? "\\\\server\\share\\java.exe" : "bin\\java.exe";
        } else {
            Path java = file(tmp, names);
            Path home = java.getParent().getParent();
            given = name.startsWith("a dot segment")
                    ? home + "\\..\\" + home.getFileName() + "\\bin\\java.exe"
                    : java.toString();
        }

        Run run = option(tmp, "--java \"%VI_TEST_JAVA%\" dist", given);

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("--java must be the path of java.exe below a drive")
                .doesNotContain("JAVA_ARG=").doesNotContain("PWNED").doesNotContain("is not an existing file");
    }

    static Stream<Arguments> refusedForms() {
        return Stream.of(
                Arguments.of("an apostrophe", new String[] { "o'dd", "bin", "java.exe" }),
                Arguments.of("an exclamation mark", new String[] { "a!b", "bin", "java.exe" }),
                Arguments.of("a semicolon", new String[] { "a;b", "bin", "java.exe" }),
                Arguments.of("an equals sign and a comma", new String[] { "a=b,c", "bin", "java.exe" }),
                Arguments.of("an ampersand that hides a command", new String[] { "x&echo PWNED&y", "bin", "java.exe" }),
                Arguments.of("a caret", new String[] { "a^b", "bin", "java.exe" }),
                Arguments.of("a percent sign", new String[] { "%TEMP%", "bin", "java.exe" }),
                Arguments.of("a dot segment", new String[] { "jdk", "bin", "java.exe" }),
                Arguments.of("another file name", new String[] { "jdk", "bin", "javaw.exe" }),
                Arguments.of("a relative path", new String[0]),
                Arguments.of("a share", new String[0]));
    }

    // ---- cmd.exe: the answers of the installer defaults ----

    /** A copy of cmd.exe named java.exe, in the directory of the names. {@code ask} runs it with the options of the test. */
    private static Path fakeJava(Path tmp, String... names) throws IOException {
        Path java = tmp;
        for (String name : names) {
            java = java.resolve(name);
        }
        Files.createDirectories(java.getParent());
        Files.copy(Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe"), java);
        return java;
    }

    private record Answer(Run run, String environmentTemp) {
    }

    /**
     * The routine {@code :ask} of install.cmd (cut out of the real file) with a JAVA that is a copy of cmd.exe: the options
     * {@code jvmOptions} make it print or fail instead of starting the CLI. JAVA is written with / as install.cmd does.
     */
    private static Run ask(Path tmp, Path java, String jvmOptions, String allowed) throws Exception {
        List<String> code = code();
        Path temp = Files.createDirectories(tmp.resolve("stage (x)"));
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion",
                "set \"JAVA=%VI_TEST_JAVA:\\=/%\"", "set \"JVMOPTS=" + jvmOptions + "\"",
                "set \"CLIJAR=C:/nonexistent/ledger-cli.jar\"",
                "call :ask instance-name NAME " + allowed + " || exit /b 1",
                "echo NAME=[%NAME%]", "set \"LEFT=0\"", "for %%F in (\"%VI_STAGE%\\veridger-ask-*.txt\") do set /a LEFT+=1",
                "echo LEFT=[%LEFT%]", "exit /b 0"));
        script.addAll(routine(code, ":ask"));
        return cmd(tmp, script, Map.of("VI_TEST_JAVA", java.toString(), "VI_STAGE", temp.toString()), "");
    }

    static Stream<Arguments> askJavas() {
        return Stream.of(
                Arguments.of("parentheses (Program Files (x86))", new String[] { "Program Files (x86)", "jdk", "bin", "java.exe" }),
                Arguments.of("letters outside ASCII", new String[] { "\ud55c\uae00 \ud3f4\ub354", "jdk", "bin", "java.exe" }),
                Arguments.of("a plain path", new String[] { "jdk", "bin", "java.exe" }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("askJavas")
    @DisplayName("the routine that asks the installer defaults runs a java whose path has parentheses or letters outside ASCII, takes its answer from a file in the folder of the copies of the release files (a path with parentheses too), and leaves no file behind")
    void theAnswerComesThroughAFile(String name, String[] names, @TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path java = fakeJava(tmp, names);

        Run run = ask(tmp, java, "/c echo veridger^&rem", "abcdefghijklmnopqrstuvwxyz0123456789-");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("NAME=[veridger]");
        assertThat(run.output()).as("no answer file is left in the folder").contains("LEFT=[0]");
    }

    @Test
    @DisplayName("a java that fails, and an answer with a character that the value does not have, stop the installer with exit 1 and a message (and leave no file behind)")
    void aFailureAndABadAnswerStopTheInstaller(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path java = fakeJava(tmp, "Program Files (x86)", "jdk", "bin", "java.exe");

        Run failed = ask(tmp, java, "/c exit 3^&rem", "abcdefghijklmnopqrstuvwxyz0123456789-");
        Run bad = ask(tmp, java, "/c echo Bad_Name^&rem", "abcdefghijklmnopqrstuvwxyz0123456789-");
        Run silent = ask(tmp, java, "/c rem^&rem", "abcdefghijklmnopqrstuvwxyz0123456789-");

        assertThat(failed.exit()).as(failed.output()).isEqualTo(1);
        assertThat(failed.output()).contains("install.cmd: install-default instance-name failed").doesNotContain("NAME=[");
        assertThat(bad.exit()).as(bad.output()).isEqualTo(1);
        assertThat(bad.output()).contains("install.cmd: install-default instance-name is not of the form its value has");
        assertThat(silent.exit()).as(silent.output()).isEqualTo(1);
        assertThat(silent.output()).contains("install.cmd: install-default instance-name gave no value");
    }

    // ---- the java of an installation that runs with administrator rights ----

    @Test
    @DisplayName("install.cmd checks the form of --java and then the accounts that may change it before it looks for --download or --stdin, never searches the PATH for a java, stops without --java before any jar runs, and runs the java of the option for every step")
    void theJavaIsTheOptionAndNeverOneOfThePath() throws IOException {
        List<String> code = code();
        int form = index(code, "call :check_java_arg");
        int trust = index(code, "call " + TRUST);

        assertThat(form).isNotNegative().isLessThan(index(code, "\"%~1\"==\"--download\""));
        assertThat(index(code, "\"%~1\"==\"--download\"")).isLessThan(index(code, "\"%~1\"==\"--stdin\""));
        assertThat(code.get(form)).as("a refusal ends the script").endsWith("|| exit /b 1");
        assertThat(code.get(trust)).as("a refusal ends the script").endsWith("|| exit /b 1");
        assertThat(trust).as("the accounts are checked right after the form").isEqualTo(form + 2);
        assertThat(code.get(form + 1)).isEqualTo("set \"VI_TRUST_FILE=%VI_JAVA_ARG%\"");
        assertThat(code).as("no line looks a program up on the PATH").noneMatch(line -> line.contains("~$PATH:"))
                .noneMatch(line -> line.contains("(java.exe) do"));
        for (String label : List.of(ROUTINE, TRUST)) {
            assertThat(routine(code, label)).as("the value of the option is never written to the screen: " + label)
                    .noneMatch(line -> line.contains("echo") && (line.contains("VI_JAVA_ARG") || line.contains("JAVA_ARG")
                            || line.contains("VI_TRUST_FILE")));
        }
        int required = index(code, REQUIRED);
        assertThat(required).as("without --java the script stops right after the checks of the release files, before any java runs")
                .isEqualTo(index(code, VERIFY) + 1).isLessThan(index(code, SELECT_START)).isLessThan(index(code, "call :stage"))
                .isLessThan(index(code, "install-default")).isLessThan(index(code, "render-deploy --check"));
        assertThat(code.subList(0, required)).as("no java runs before it").noneMatch(line -> line.contains("-jar ")
                || line.contains("%JAVA%"));
        assertThat(code.get(required + 1)).contains("--java", "the PATH is not searched");
        assertThat(code.get(required + 2).strip()).as("a download is removed").isEqualTo("call :unstage");
        assertThat(code.get(required + 3).strip()).isEqualTo("exit /b 1");
        assertThat(index(code, "--java=%JAVA%")).as("the service definitions are rendered with the same JAVA").isPositive();
        assertThat(index(code, "VI_JAVA=%JAVA%")).as("so is the java the host updater uses").isPositive();
    }

    /**
     * The lines that stop the script without --java (when it has them) and the lines that choose JAVA, run with a PATH of the test
     * and the variables the option leaves.
     */
    private static Run choose(Path tmp, Map<String, String> environment) throws Exception {
        List<String> code = code();
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion"));
        if (index(code, REQUIRED) >= 0) {
            script.addAll(between(code, REQUIRED, ")"));
        }
        script.addAll(between(code, SELECT_START, SELECT_END));
        script.add("echo JAVA=[%JAVA%]");
        script.add("exit /b 0");
        if (code.contains(":unstage")) {
            script.addAll(routine(code, ":unstage"));
        }
        return cmd(tmp, script, environment, "");
    }

    @Test
    @DisplayName("JAVA is the path of the option even when another java.exe is first on the PATH; without the option the script stops with exit 1 and names --java, whatever java.exe the PATH holds, and a JAVA of the environment is never taken")
    void withoutTheOptionNoJavaIsTakenFromThePath(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path onPath = file(tmp, "path dir", "java.exe");
        String chosen = "C:/chosen/jdk/bin/java.exe";

        Run option = choose(tmp, Map.of("JAVA_ARG", chosen, "PATH", onPath.getParent().toString()));
        Run path = choose(tmp, Map.of("PATH", onPath.getParent().toString(), "JAVA", "C:/stale/java.exe"));
        Run none = choose(tmp, Map.of("PATH", tmp.resolve("empty").toString(), "JAVA", "C:/stale/java.exe"));

        assertThat(option.exit()).as(option.output()).isZero();
        assertThat(option.output()).contains("JAVA=[" + chosen + "]");
        for (Run refused : List.of(path, none)) {
            assertThat(refused.exit()).as(refused.output()).isEqualTo(1);
            assertThat(refused.output()).contains("install.cmd: give the java.exe of a Java 25 with --java <path-to-java.exe>",
                    "the PATH is not searched").doesNotContain("JAVA=[").doesNotContain("stale")
                    .doesNotContain(onPath.getParent().toString());
        }
    }

    /** The routine that checks the accounts that may change a file, run on one file with the trusted accounts of the test. */
    private static Run trusted(Path tmp, String file, String extraTrusted) throws Exception {
        List<String> code = code();
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion"));
        // the script clears the module path that a PowerShell 7 of the caller hands down, so its Windows PowerShell loads Get-Acl
        script.add(code.get(code.indexOf("set \"PSModulePath=\"")));
        script.addAll(between(code, "set \"VI_TRUSTED=", "set \"VI_TRUSTED="));
        if (!extraTrusted.isEmpty()) {
            script.add("set \"VI_TRUSTED=%VI_TRUSTED% " + extraTrusted + "\"");
        }
        script.addAll(between(code, "set \"__APPDIR__=\"", "set \"windir="));
        script.add("call " + TRUST + " || exit /b 1");
        script.add("echo TRUSTED");
        script.add("exit /b 0");
        script.addAll(routine(code, TRUST));
        return cmd(tmp, script, Map.of("VI_TRUST_FILE", file), "");
    }

    /**
     * The non-administrator SIDs that own or may change {@code file} or any of its ancestor folders under the same masks that
     * {@code :check_trusted_file} checks. Different Windows hosts (such as a developer PC and a CI runner's temporary drive)
     * grant access to different non-administrator accounts on temporary paths, so reading the real ACLs on the path lets the
     * control run prove that those accounts — and nothing else — caused the refusal.
     */
    private static List<String> nonAdminAccountsOnPath(Path file) throws Exception {
        String ps = "$t = @('S-1-5-18','S-1-5-32-544','S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464'); "
                + "$strict = 0x2 -bor 0x4 -bor 0x10 -bor 0x40 -bor 0x100 -bor 0x10000 -bor 0x40000 -bor 0x80000 -bor 0x10000000 -bor 0x40000000; "
                + "$above = 0x40 -bor 0x10000 -bor 0x40000 -bor 0x80000 -bor 0x10000000 -bor 0x40000000; "
                + "$found = New-Object System.Collections.Generic.HashSet[string]; "
                + "$item = [System.IO.Path]::GetFullPath($env:VI_PROBE_FILE); $n = 0; "
                + "while ($item) { "
                + "$acl = Get-Acl -LiteralPath $item; "
                + "$own = $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value; "
                + "if ($t -notcontains $own) { [void]$found.Add($own) }; "
                + "$mask = if ($n -le 2) { $strict } else { $above }; "
                + "foreach ($r in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) { "
                + "if ($r.AccessControlType -eq 'Allow' -and -not ($r.PropagationFlags -band [System.Security.AccessControl.PropagationFlags]::InheritOnly) "
                + "-and $t -notcontains $r.IdentityReference.Value -and (([long]$r.FileSystemRights) -band $mask)) { "
                + "[void]$found.Add($r.IdentityReference.Value) } }; "
                + "$item = [System.IO.Path]::GetDirectoryName($item); $n++ }; "
                + "$found | Sort-Object";
        ProcessBuilder pb = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0",
                "powershell.exe").toString(), "-NoProfile", "-Command", ps).redirectErrorStream(true);
        ChildEnvironment.putAll(pb.environment(),
                Map.of("PSModulePath", "", "VI_PROBE_FILE", file.toAbsolutePath().toString()));
        Process process = pb.start();
        List<String> sids;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            sids = processReader.lines().map(String::strip)
                    .filter(line -> !line.isEmpty()).toList();
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as("probe output: %s", sids).isZero();
        assertThat(sids).isNotEmpty().allSatisfy(sid -> assertThat(sid).matches("S-1-[0-9-]+"));
        return sids;
    }

    @Test
    @DisplayName("a java.exe is accepted only when no account other than SYSTEM, Administrators and TrustedInstaller owns or may change it, its folder, the folder above it or replace a folder further up, and none of them is a link or junction: a file of Windows passes, a file of the user (Modify, owner) and a file reached through a junction are refused with exit 1 and a message that names no path")
    void onlyAFileThatOnlyAdministratorsCanChangeIsTaken(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        String system = Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString();
        Path own = file(tmp, "jdk", "bin", "java.exe");
        Path link = tmp.resolve("link");
        Process junction = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c",
                "mklink /J \"" + link + "\" \"" + Path.of(System.getenv("SystemRoot"), "System32") + "\"").redirectErrorStream(true)
                .start();
        String made;
        try (BufferedReader junctionReader = junction.inputReader(StandardCharsets.UTF_8)) {
            made = junctionReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(junction.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(junction.exitValue()).as(made).isZero();

        Run windows = trusted(tmp, system, "");
        Run user = trusted(tmp, own.toString(), "");
        Run throughJunction = trusted(tmp, link.resolve("cmd.exe").toString(), "");
        // trust the actual non-administrator accounts present on this temporary path: with them trusted the same file passes
        Run userTrusted = trusted(tmp, own.toString(), String.join(" ", nonAdminAccountsOnPath(own)));

        assertThat(windows.exit()).as(windows.output()).isZero();
        assertThat(windows.output()).contains("TRUSTED");
        assertThat(user.exit()).as(user.output()).isEqualTo(1);
        assertThat(user.output()).contains("install.cmd: --java can be changed by an account other than SYSTEM, Administrators and TrustedInstaller")
                .doesNotContain("TRUSTED").doesNotContain(own.toString());
        assertThat(throughJunction.exit()).as(throughJunction.output()).isEqualTo(1);
        assertThat(throughJunction.output()).contains("install.cmd: --java is in a link or junction, or is one").doesNotContain("TRUSTED");
        assertThat(userTrusted.exit()).as("the accounts of the user are the only reason of the refusal: " + userTrusted.output())
                .isZero();
        Files.delete(link);
    }
}
