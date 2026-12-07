package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;

/**
 * The folder that install.cmd copies the release files to before it checks and runs them: pieces of the real file run by the
 * {@code cmd.exe} of Windows, without administrator rights. The owner the folder gets is the account of the test (the script
 * names Administrators, which a process without those rights cannot give); everything else is the code of the script.
 */
class InstallCmdStagingTest {

    private static final String VERIFY = "if not defined DL_DIR call :verify_local";
    private static final String USE = "set \"CLIJAR=";
    private static final String SWAPPED = "a jar that replaced the checked one";
    private static final String CHECKED = "the jar that was checked";
    private static final String SYSTEM = "S-1-5-18";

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

    private static int startingWith(List<String> lines, String prefix) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    /** The routine after its label (the label included), up to the next label; the last one runs to the end of the file. */
    private static List<String> routine(List<String> lines, String label) {
        int from = lines.indexOf(label);
        assertThat(from).as(label).isNotNegative();
        int to = from + 1;
        while (to < lines.size() && !lines.get(to).startsWith(":")) {
            to++;
        }
        return lines.subList(from, to);
    }

    private static void requireWindows(Path tmp) {
        var views = tmp.getFileSystem().supportedFileAttributeViews();
        Assumptions.assumeTrue(views.contains("acl") && !views.contains("posix"), "needs the cmd.exe of Windows");
    }

    /** The lines that set up the script: its accounts (the owner of the copies is the one of the test) and its system folder. */
    private static List<String> head(List<String> code, String owner) {
        List<String> script = new ArrayList<>(List.of("@echo off", "setlocal EnableExtensions DisableDelayedExpansion"));
        int trusted = startingWith(code, "set \"VI_TRUSTED=");
        if (trusted >= 0) {
            script.add(code.get(trusted));
        }
        script.add("set \"VI_STAGE_OWNER=" + owner + "\"");
        int from = startingWith(code, "set \"__APPDIR__=\"");
        int to = startingWith(code, "set \"windir=");
        script.addAll(code.subList(from, to + 1));
        return script;
    }

    /** The routines the lines of a case call, those of them that the script has. */
    private static List<String> routines(List<String> code, String... labels) {
        List<String> lines = new ArrayList<>();
        for (String label : labels) {
            if (code.contains(label)) {
                lines.addAll(routine(code, label));
            }
        }
        return lines;
    }

    private record Run(int exit, String output) {
    }

    private static Run cmd(Path tmp, List<String> script, Map<String, String> environment) throws Exception {
        Path harness = tmp.resolve("harness.cmd");
        Files.writeString(harness, String.join("\r\n", script) + "\r\n", StandardCharsets.US_ASCII);
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c", harness.toString())
                .redirectErrorStream(true);
        Map<String, String> all = new HashMap<>(environment);
        // the PowerShell part of the script is read from the script itself
        all.put("VI_SELF", harness.toString());
        ChildEnvironment.putAll(builder.environment(), all);
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        InstallerSandbox.in(tmp.resolve("sandbox")).apply(builder);
        Process process = builder.start();
        String output = process.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
        assertThat(process.waitFor(180, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    /** The SID of the account that runs the test. */
    private static String currentSid() throws Exception {
        Process process = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0",
                "powershell.exe").toString(), "-NoProfile", "-Command",
                "[System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value").redirectErrorStream(true).start();
        String sid = process.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining()).strip();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(sid).matches("S-1-5-[0-9-]+");
        return sid;
    }

    /** A directory of jars of your own (no SHA256SUMS): the three jars of the server. */
    private static Path jars(Path dir, String cliContent) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("ledger-cli.jar"), cliContent, StandardCharsets.US_ASCII);
        Files.writeString(dir.resolve("ledger-mcp-server.jar"), "mcp", StandardCharsets.US_ASCII);
        Files.writeString(dir.resolve("ledger-admin-web.jar"), "admin", StandardCharsets.US_ASCII);
        return dir;
    }

    private static String value(String output, String name) {
        return output.lines().filter(line -> line.startsWith(name + "=")).map(line -> line.substring(name.length() + 1))
                .findFirst().orElseThrow(() -> new AssertionError("no " + name + " in: " + output));
    }

    @Test
    @DisplayName("I0298-06 install.cmd runs the jars from its own copies: a jar of the jars directory replaced after the check (by a process of the user, as the test does) is not the one that runs; the copies are in a new folder below ProgramData whose access list is its own and names only SYSTEM and its owner, and the folder is gone when the script ends")
    void aJarReplacedAfterTheCheckIsNotTheOneThatRuns(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        List<String> code = code();
        String owner = currentSid();
        Path source = jars(tmp.resolve("jars"), CHECKED);
        Path swap = Files.writeString(tmp.resolve("swap.jar"), SWAPPED, StandardCharsets.US_ASCII);
        Files.createDirectories(tmp.resolve("script"));

        List<String> script = head(code, owner);
        int from = index(code, VERIFY);
        int to = startingWith(code, USE);
        assertThat(from).isNotNegative().isLessThan(to);
        script.addAll(code.subList(from, to));
        // what the script runs from here on: a process of the user replaces the checked jar in the jars directory first
        script.add("echo STAGED=%JARS_ARG%");
        script.add("copy /y \"%VI_TEST_SWAP%\" \"%VI_TEST_SOURCE%\\ledger-cli.jar\" >nul || exit /b 9");
        script.add("\"%VI_SYS32%\\WindowsPowerShell\\v1.0\\powershell.exe\" -NoProfile -Command \"$a = Get-Acl -LiteralPath $env:JARS_ARG; "
                + "'PROTECTED=' + $a.AreAccessRulesProtected; 'OWNER=' + $a.GetOwner([System.Security.Principal.SecurityIdentifier]).Value; "
                + "'RULES=' + (($a.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { "
                + "$_.IdentityReference.Value + '/' + $_.IsInherited }) -join ' '); "
                + "'RUNS=' + [System.IO.File]::ReadAllText((Join-Path $env:JARS_ARG 'ledger-cli.jar'))\"");
        script.add("exit /b 0");
        script.addAll(routines(code, ":verify_local", ":stage", ":unstage", ":run_ps"));

        Run run = cmd(tmp, script, Map.of("JARS_ARG", source.toString(), "JAVA_ARG", "C:/jdk/bin/java.exe",
                "SCRIPT_DIR", tmp.resolve("script") + "\\", "VI_TEST_SWAP", swap.toString(), "VI_TEST_SOURCE", source.toString()));

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readString(source.resolve("ledger-cli.jar"))).isEqualTo(SWAPPED);
        assertThat(value(run.output(), "RUNS")).as("the jar that runs is the checked one").isEqualTo(CHECKED);
        Path staged = Path.of(value(run.output(), "STAGED"));
        assertThat(staged.getParent()).isEqualTo(Path.of(System.getenv("ProgramData")));
        assertThat(staged.getFileName().toString()).matches("veridger-install-[0-9a-f]{32}");
        assertThat(value(run.output(), "PROTECTED")).as("no entry is inherited from ProgramData").isEqualTo("True");
        assertThat(value(run.output(), "OWNER")).isEqualTo(owner);
        assertThat(value(run.output(), "RULES").split(" ")).containsExactlyInAnyOrder(SYSTEM + "/False", owner + "/False");
        assertThat(staged).as("the copies are removed at the end").doesNotExist();
    }

    /** The PowerShell part of the script in its mode {@code stage}, run on a jars directory into the folder of the case. */
    private static Run stage(Path tmp, Path source, Path folder, Map<String, String> more) throws Exception {
        List<String> code = code();
        List<String> script = head(code, currentSid());
        script.add("set \"VI_MODE=stage\"");
        script.add("call :run_ps || exit /b 1");
        script.add("echo STAGE-PASSED");
        script.add("exit /b 0");
        script.addAll(routine(code, ":run_ps"));
        Map<String, String> environment = new HashMap<>(more);
        environment.put("VI_DIR", source.toString());
        environment.put("VI_STAGE", folder.toString());
        return cmd(tmp, script, environment);
    }

    private static void junction(Path link, Path target) throws Exception {
        Process process = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c",
                "mklink /J \"" + link + "\" \"" + target + "\"").redirectErrorStream(true).start();
        String made = process.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(made).isZero();
    }

    @Test
    @DisplayName("I0298-07 the copies go only into a folder the script makes itself: a folder that is there already, a folder below a junction, a jars directory without a jar of the server and a download without SHA256SUMS are refused with exit 1 and the reason, and nothing is left of a refused copy; jars of your own and the host updater beside the script are copied")
    void theFolderOfTheCopiesIsAlwaysANewOne(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path source = jars(tmp.resolve("jars"), CHECKED);
        Path there = Files.createDirectories(tmp.resolve("there"));
        Path real = Files.createDirectories(tmp.resolve("real"));
        Path link = tmp.resolve("link");
        junction(link, real);
        Path incomplete = jars(tmp.resolve("incomplete"), CHECKED);
        Files.delete(incomplete.resolve("ledger-admin-web.jar"));
        Path updater = Files.writeString(tmp.resolve("script-updater.cmd"), "@echo off\r\n", StandardCharsets.US_ASCII);

        Run existing = stage(tmp, source, there, Map.of());
        Run belowJunction = stage(tmp, source, link.resolve("stage"), Map.of());
        Run missing = stage(tmp, incomplete, tmp.resolve("stage-missing"), Map.of());
        Run unsignedDownload = stage(tmp, source, tmp.resolve("stage-download"), Map.of("DL_DIR", source.toString()));
        Run own = stage(tmp, source, tmp.resolve("stage-own"), Map.of("VI_UPDATER", updater.toString()));

        assertThat(existing.exit()).as(existing.output()).isEqualTo(1);
        assertThat(existing.output()).contains("exists already").doesNotContain("STAGE-PASSED");
        try (var left = Files.list(there)) {
            assertThat(left).as("nothing is copied into a folder that was there").isEmpty();
        }
        assertThat(belowJunction.exit()).as(belowJunction.output()).isEqualTo(1);
        assertThat(belowJunction.output()).contains("is a link or junction");
        assertThat(real.resolve("stage")).doesNotExist();
        assertThat(missing.exit()).as(missing.output()).isEqualTo(1);
        assertThat(missing.output()).contains("ledger-admin-web.jar is missing in");
        assertThat(tmp.resolve("stage-missing")).doesNotExist();
        assertThat(unsignedDownload.exit()).as(unsignedDownload.output()).isEqualTo(1);
        assertThat(unsignedDownload.output()).contains("has no SHA256SUMS: the release is not installed");
        assertThat(tmp.resolve("stage-download")).doesNotExist();
        assertThat(own.exit()).as(own.output()).isZero();
        assertThat(own.output()).contains("STAGE-PASSED");
        Path copies = tmp.resolve("stage-own");
        assertThat(Files.readString(copies.resolve("ledger-cli.jar"))).isEqualTo(CHECKED);
        assertThat(copies.resolve("ledger-mcp-server.jar")).isRegularFile();
        assertThat(copies.resolve("ledger-admin-web.jar")).isRegularFile();
        assertThat(copies.resolve("veridger-updater.cmd")).hasSameTextualContentAs(updater);
        assertThat(copies.resolve("SHA256SUMS")).doesNotExist();
        Files.delete(link);
    }

    @Test
    @DisplayName("I0298-08 install.cmd copies and checks the release files after the check of --java and before any jar runs, runs and installs every jar and the host updater from the copies, writes the answers of install-default there, and removes the copies (and a download) whether the installation succeeds or fails")
    void everyJarComesFromTheCopies() throws IOException {
        List<String> code = code();
        int stage = index(code, "call :stage ");
        assertThat(stage).isGreaterThan(index(code, VERIFY)).isGreaterThan(index(code, "call :check_trusted_file"));
        assertThat(code.get(stage)).isEqualTo("call :stage || (call :unstage & exit /b 1)");
        assertThat(code.subList(stage + 1, stage + 5)).containsExactly("call :install_staged", "set \"VI_RC=%ERRORLEVEL%\"",
                "call :unstage", "exit /b %VI_RC%");
        assertThat(code.get(stage + 5)).isEqualTo(":install_staged");
        assertThat(code.subList(0, stage)).as("no jar runs before the copies").noneMatch(line -> line.contains("-jar "));
        assertThat(routine(code, ":stage")).contains("set \"JARS_ARG=%VI_STAGE%\"")
                .anyMatch(line -> line.contains("GetFolderPath('CommonApplicationData')") && line.contains("veridger-install-"));
        assertThat(code).as("the host updater is the copy too").contains("if exist \"%JARS_ARG%\\veridger-updater.cmd\" set \"UPD_SRC=%JARS_ARG%\\veridger-updater.cmd\"")
                .noneMatch(line -> line.contains("%SCRIPT_DIR%veridger-updater.cmd") && line.contains("UPD_SRC"));
        assertThat(routine(code, ":ask")).anyMatch(line -> line.startsWith("set \"VI_ASK=%VI_STAGE%\\"))
                .noneMatch(line -> line.contains("%TEMP%"));
        assertThat(routine(code, ":unstage")).contains("if defined VI_STAGE if exist \"%VI_STAGE%\" rmdir /s /q \"%VI_STAGE%\"",
                "if defined DL_DIR if exist \"%DL_DIR%\" rmdir /s /q \"%DL_DIR%\"");
    }
}
