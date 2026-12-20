// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;
import org.veridger.testing.ShellBatch;

/**
 * The folder that install.cmd copies the release files to before it checks and runs them: pieces of the real file run by the
 * {@code cmd.exe} of Windows, without administrator rights. The owner the folder gets is the account of the test (the script
 * names Administrators, which a process without those rights cannot give); everything else is the code of the script.
 * The PowerShell part of the mode {@code stage} on its own runs in the one Windows PowerShell of the class ({@link ShellBatch});
 * the cases that go from the check to the use of the copies run the batch part with it in {@code cmd.exe}.
 */
class InstallCmdStagingTest {

    @RegisterExtension
    static final ShellBatch POWER_SHELL = ShellBatch.powerShell();

    private static final String VERIFY = "if not defined DL_DIR call :verify_local";
    private static final String USE = "set \"CLIJAR=";
    private static final String SWAPPED = "a jar that replaced the checked one";
    private static final String CHECKED = "the jar that was checked";
    private static final String SYSTEM = "S-1-5-18";
    private static final String STAGE_MODE = "if ($mode -eq 'stage') {";
    private static final String TEST_WINSW = "the WinSW of the test";
    private static final String DRIVER = "postgresql-42.7.4.jar";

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
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdAndPowerShell(), "needs the cmd.exe of Windows");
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

    /**
     * The routines the lines of a case call, those of them that the script has. The PowerShell part gets the WinSW of the test
     * as one more known executable (its SHA-256 is {@code VI_TEST_WINSW_SHA256}), the way the tests of the signature give the
     * script the key of the test; nothing else of the script changes.
     */
    private static List<String> routines(List<String> code, String... labels) {
        List<String> lines = new ArrayList<>();
        for (String label : labels) {
            if (code.contains(label)) {
                lines.addAll(routine(code, label));
            }
        }
        List<String> withTestWinsw = new ArrayList<>();
        for (String line : lines) {
            if (STAGE_MODE.equals(line)) {
                withTestWinsw.add("if ($winswSha256) { $winswSha256[$env:VI_TEST_WINSW_SHA256] = '" + TEST_WINSW + "' }");
            }
            withTestWinsw.add(line);
        }
        return withTestWinsw;
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    /** The WinSW executable and the JDBC driver of a case, and the variables that name them to the script. */
    private record Inputs(Path winsw, Path driver, Map<String, String> environment) {

        static Inputs in(Path dir) throws Exception {
            Files.createDirectories(dir);
            Path winsw = Files.writeString(dir.resolve("winsw.exe"), "a WinSW that the test knows", StandardCharsets.US_ASCII);
            Path driver = Files.writeString(dir.resolve(DRIVER), "a JDBC driver", StandardCharsets.US_ASCII);
            return new Inputs(winsw, driver, Map.of("VI_TEST_WINSW_SHA256", sha256(winsw)));
        }
    }

    /**
     * The lines of install.cmd from the check of the jars to the first use of a jar, with the routines they call; the lines of the
     * probe run in place of the rest of the installation.
     */
    private static Run fromCheckToUse(Path tmp, List<String> code, String owner, List<String> probe, Map<String, String> environment)
            throws Exception {
        List<String> script = head(code, owner);
        int from = index(code, VERIFY);
        int to = startingWith(code, USE);
        assertThat(from).isNotNegative().isLessThan(to);
        script.addAll(code.subList(from, to));
        script.addAll(probe);
        script.add("exit /b 0");
        script.addAll(routines(code, ":verify_local", ":stage", ":unstage", ":run_ps"));
        Files.createDirectories(tmp.resolve("script"));
        Map<String, String> all = new HashMap<>(environment);
        all.put("JAVA_ARG", "C:/jdk/bin/java.exe");
        all.put("SCRIPT_DIR", tmp.resolve("script") + "\\");
        return cmd(tmp, script, all);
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
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(180, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    /** The SID of the account that runs the test, from the JDK's Windows login module: no process is started to ask. */
    private static String currentSid() {
        String sid = new com.sun.security.auth.module.NTSystem().getUserSID();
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
    @DisplayName("install.cmd runs the jars from its own copies: a jar of the jars directory replaced after the check (by a process of the user, as the test does) is not the one that runs; the copies are in a new folder below ProgramData whose access list is its own and names only SYSTEM and its owner, and the folder is gone when the script ends")
    void aJarReplacedAfterTheCheckIsNotTheOneThatRuns(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        List<String> code = code();
        String owner = currentSid();
        Path source = jars(tmp.resolve("jars"), CHECKED);
        Path swap = Files.writeString(tmp.resolve("swap.jar"), SWAPPED, StandardCharsets.US_ASCII);
        Inputs inputs = Inputs.in(tmp.resolve("inputs"));

        // what the script runs from here on: a process of the user replaces the checked jar in the jars directory first
        List<String> probe = List.of("echo STAGED=%JARS_ARG%",
                "copy /y \"%VI_TEST_SWAP%\" \"%VI_TEST_SOURCE%\\ledger-cli.jar\" >nul || exit /b 9",
                "\"%VI_SYS32%\\WindowsPowerShell\\v1.0\\powershell.exe\" -NoProfile -Command \"$a = Get-Acl -LiteralPath $env:JARS_ARG; "
                        + "'PROTECTED=' + $a.AreAccessRulesProtected; 'OWNER=' + $a.GetOwner([System.Security.Principal.SecurityIdentifier]).Value; "
                        + "'RULES=' + (($a.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]) | ForEach-Object { "
                        + "$_.IdentityReference.Value + '/' + $_.IsInherited }) -join ' '); "
                        + "'RUNS=' + [System.IO.File]::ReadAllText((Join-Path $env:JARS_ARG 'ledger-cli.jar'))\"");
        Map<String, String> environment = new HashMap<>(inputs.environment());
        environment.putAll(Map.of("JARS_ARG", source.toString(), "VI_TEST_SWAP", swap.toString(), "VI_TEST_SOURCE", source.toString(),
                "WINSW_ARG", inputs.winsw().toString(), "DRV_JAR_ARG", inputs.driver().toString()));

        Run run = fromCheckToUse(tmp, code, owner, probe, environment);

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

    /**
     * The PowerShell part of the script in its mode {@code stage}, run on a jars directory into the folder of the case, in the one
     * Windows PowerShell of the class: the batch part only sets the mode and starts it, and everything that the mode reads is in
     * its environment.
     */
    private static Run stage(Path tmp, Path source, Path folder, Map<String, String> more) throws Exception {
        List<String> launcher = routines(code(), ":run_ps");
        int marker = launcher.indexOf("#__VERIDGER_INSTALL_PS__");
        assertThat(marker).as("the PowerShell part follows its marker").isPositive();
        Path part = Files.writeString(tmp.resolve("stage-" + System.nanoTime() + ".ps1"),
                String.join("\r\n", launcher.subList(marker + 1, launcher.size())) + "\r\n", StandardCharsets.UTF_8);
        Inputs inputs = Inputs.in(tmp.resolve("inputs"));
        Map<String, String> environment = new HashMap<>(inputs.environment());
        environment.put("VI_MODE", "stage");
        environment.put("VI_STAGE_OWNER", currentSid());
        environment.put("VI_WINSW", inputs.winsw().toString());
        environment.put("VI_DRIVER", inputs.driver().toString());
        environment.putAll(more);
        environment.put("VI_DIR", source.toString());
        environment.put("VI_STAGE", folder.toString());
        ShellBatch.Result result = POWER_SHELL.run(part, environment, List.of());
        return new Run(result.exitCode(), result.output());
    }

    private static void junction(Path link, Path target) throws Exception {
        Process process = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString(), "/d", "/c",
                "mklink /J \"" + link + "\" \"" + target + "\"").redirectErrorStream(true).start();
        String made;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            made = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(made).isZero();
    }

    @Test
    @DisplayName("the copies go only into a folder the script makes itself: a folder that is there already, a folder below a junction, a jars directory without a jar of the server and a download without SHA256SUMS are refused with exit 1 and the reason, and nothing is left of a refused copy; jars of your own and the host updater beside the script are copied")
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
        assertThat(existing.output()).contains("exists already");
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
        Path copies = tmp.resolve("stage-own");
        assertThat(Files.readString(copies.resolve("ledger-cli.jar"))).isEqualTo(CHECKED);
        assertThat(copies.resolve("ledger-mcp-server.jar")).isRegularFile();
        assertThat(copies.resolve("ledger-admin-web.jar")).isRegularFile();
        assertThat(copies.resolve("veridger-updater.cmd")).hasSameTextualContentAs(updater);
        assertThat(copies.resolve("SHA256SUMS")).doesNotExist();
        Files.delete(link);
    }

    @Test
    @DisplayName("install.cmd copies and checks the release files after the check of --java and before any jar runs, runs and installs every jar and the host updater from the copies, writes the answers of install-default there, and removes the copies (and a download) whether the installation succeeds or fails")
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

    @Test
    @DisplayName("install.cmd installs WinSW and the JDBC driver from its own copies: a WinSW and a driver replaced after the copy (by a process of the user, as the test does) are not the ones that are installed; the installer says which WinSW executable it took and shows the SHA-256 of the driver")
    void winswAndTheDriverComeFromTheCopies(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        List<String> code = code();
        Path source = jars(tmp.resolve("jars"), CHECKED);
        Inputs inputs = Inputs.in(tmp.resolve("inputs"));
        String driverHash = sha256(inputs.driver());
        Path swap = Files.writeString(tmp.resolve("swap"), SWAPPED, StandardCharsets.US_ASCII);

        List<String> probe = List.of("echo WINSW=%WINSW_ARG%", "echo DRIVER=%DRV_JAR_ARG%",
                "copy /y \"%VI_TEST_SWAP%\" \"%VI_TEST_WINSW%\" >nul || exit /b 9",
                "copy /y \"%VI_TEST_SWAP%\" \"%VI_TEST_DRIVER%\" >nul || exit /b 9",
                "\"%VI_SYS32%\\WindowsPowerShell\\v1.0\\powershell.exe\" -NoProfile -Command \"'WINSW-CONTENT=' + "
                        + "[System.IO.File]::ReadAllText($env:WINSW_ARG); 'DRIVER-CONTENT=' + [System.IO.File]::ReadAllText($env:DRV_JAR_ARG)\"");
        Map<String, String> environment = new HashMap<>(inputs.environment());
        environment.putAll(Map.of("JARS_ARG", source.toString(), "WINSW_ARG", inputs.winsw().toString(),
                "DRV_JAR_ARG", inputs.driver().toString(), "VI_TEST_SWAP", swap.toString(), "VI_TEST_WINSW", inputs.winsw().toString(),
                "VI_TEST_DRIVER", inputs.driver().toString()));

        Run run = fromCheckToUse(tmp, code, currentSid(), probe, environment);

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readString(inputs.winsw())).isEqualTo(SWAPPED);
        Path winsw = Path.of(value(run.output(), "WINSW"));
        Path driver = Path.of(value(run.output(), "DRIVER"));
        assertThat(winsw.getFileName()).hasToString("winsw.exe");
        assertThat(driver.getParent().getFileName()).hasToString("driver");
        assertThat(driver.getFileName()).hasToString(DRIVER);
        assertThat(winsw.getParent()).isEqualTo(driver.getParent().getParent());
        assertThat(winsw.getParent().getParent()).isEqualTo(Path.of(System.getenv("ProgramData")));
        assertThat(value(run.output(), "WINSW-CONTENT")).as("the WinSW that is installed").isEqualTo("a WinSW that the test knows");
        assertThat(value(run.output(), "DRIVER-CONTENT")).as("the driver that is installed").isEqualTo("a JDBC driver");
        assertThat(run.output()).contains("winsw.exe is " + TEST_WINSW + " of WinSW 2.12.0.")
                .contains("The JDBC driver " + DRIVER + " that is installed has SHA-256 " + driverHash + ".");
        assertThat(winsw.getParent()).as("the copies are removed at the end").doesNotExist();
    }

    @Test
    @DisplayName("a WinSW that is not one of the known executables, a missing WinSW or driver, a driver that is a link or junction and a driver whose name has a refused character are refused with exit 1 and the reason, and nothing is left of the copy")
    void anUnknownWinswOrAnUnfitDriverIsRefused(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path source = jars(tmp.resolve("jars"), CHECKED);
        Path other = Files.writeString(tmp.resolve("other-winsw.exe"), "a WinSW that nobody knows", StandardCharsets.US_ASCII);
        Path linkJar = tmp.resolve("link.jar");
        junction(linkJar, Files.createDirectories(tmp.resolve("somewhere")));
        Path spaced = Files.writeString(tmp.resolve("my driver.jar"), "a JDBC driver", StandardCharsets.US_ASCII);

        record Case(String name, Map<String, String> environment, String reason) {
        }
        List<Case> cases = List.of(
                new Case("unknown", Map.of("VI_WINSW", other.toString()), "winsw.exe is not one of the executables of WinSW 2.12.0"),
                new Case("no-winsw", Map.of("VI_WINSW", ""), "The path of winsw.exe is missing"),
                new Case("absent-winsw", Map.of("VI_WINSW", tmp.resolve("absent.exe").toString()), "is missing"),
                new Case("no-driver", Map.of("VI_DRIVER", ""), "The path of the JDBC driver jar is missing"),
                new Case("junction", Map.of("VI_DRIVER", linkJar.toString()), "is a link or junction"),
                new Case("name", Map.of("VI_DRIVER", spaced.toString()), "The name of the JDBC driver jar has a character that is refused"));
        for (Case each : cases) {
            Path folder = tmp.resolve("stage-" + each.name());
            Run run = stage(tmp, source, folder, each.environment());
            assertThat(run.exit()).as(each.name() + ": " + run.output()).isEqualTo(1);
            assertThat(run.output()).as(each.name()).contains(each.reason());
            assertThat(folder).as("nothing is left of the copy: " + each.name()).doesNotExist();
        }
        Files.delete(linkJar);
    }

    @Test
    @DisplayName("install.cmd hands WinSW and the driver to its copy step and gives prepare-host and the schema updates only the copies; it knows the five executables of WinSW 2.12.0, the version the service definitions are written for")
    void prepareHostGetsTheCopies() throws IOException {
        List<String> code = code();
        List<String> stage = routine(code, ":stage");
        int run = stage.indexOf("call :run_ps || exit /b 1");
        assertThat(stage.subList(0, run)).contains("set \"VI_WINSW=%WINSW_ARG%\"", "set \"VI_DRIVER=%DRV_JAR_ARG%\"");
        assertThat(stage.subList(run, stage.size())).contains("set \"WINSW_ARG=%VI_STAGE%\\winsw.exe\"",
                "for %%D in (\"%DRV_JAR_ARG%\") do set \"DRV_JAR_ARG=%VI_STAGE%\\driver\\%%~nxD\"");
        int copies = index(code, "call :stage ");
        for (String use : List.of("prepare-host \"--jars=%JARS_ARG%\" \"--winsw=%WINSW_ARG%\" \"--driver-jar=%DRV_JAR_ARG%\"",
                "host-update provision \"--lib=%WHOME%\\lib\" \"--etc=%WHOME%\\etc\" \"--driver-jar=%DRV_JAR_ARG%\"")) {
            assertThat(index(code, use)).as(use).isGreaterThan(copies);
        }
        assertThat(code).contains("$winswVersion = '2.12.0'");
        assertThat(code.stream().filter(line -> line.matches("  '[0-9a-f]{64}' = 'WinSW[-.][A-Za-z0-9]+\\.exe'"))).hasSize(5);
        Path root = Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root")));
        assertThat(Files.readString(root.resolve("ledger-cli/src/main/java/org/veridger/cli/deploy/WinswServices.java")))
                .as("the services are rendered for the same version").contains("winsw/winsw/blob/v2.12.0/");
    }

    @Test
    @DisplayName("INS-058 install.cmd rejects ancestor junctions on --jars, --winsw, --driver-jar, and the staging parent directory, leaving no copy behind")
    void ins058_ancestorJunctionsAreRefused(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path real = Files.createDirectories(tmp.resolve("real"));
        Path sub = Files.createDirectories(real.resolve("sub"));
        Path realJars = jars(sub.resolve("jars"), CHECKED);
        Inputs realInputs = Inputs.in(sub.resolve("inputs"));
        Path realParent = Files.createDirectories(sub.resolve("parent"));
        Path link = tmp.resolve("junc");
        junction(link, real);
        try {
            Path plainJars = jars(tmp.resolve("plain-jars"), CHECKED);

            // 1. --jars under an ancestor junction (leaf directory itself is plain)
            Path stageJars = tmp.resolve("stage-jars-junc");
            Run jarsUnderJunc = stage(tmp, link.resolve("sub/jars"), stageJars, Map.of());
            assertThat(jarsUnderJunc.exit()).as(jarsUnderJunc.output()).isEqualTo(1);
            assertThat(jarsUnderJunc.output()).contains("is a link or junction");
            assertThat(stageJars).doesNotExist();

            // 2. --winsw under an ancestor junction
            Path stageWinsw = tmp.resolve("stage-winsw-junc");
            Run winswUnderJunc = stage(tmp, plainJars, stageWinsw,
                    Map.of("VI_WINSW", link.resolve("sub/inputs/winsw.exe").toString(),
                            "VI_TEST_WINSW_SHA256", sha256(realInputs.winsw())));
            assertThat(winswUnderJunc.exit()).as(winswUnderJunc.output()).isEqualTo(1);
            assertThat(winswUnderJunc.output()).contains("is a link or junction");
            assertThat(stageWinsw).doesNotExist();

            // 3. --driver-jar under an ancestor junction
            Path stageDriver = tmp.resolve("stage-driver-junc");
            Run driverUnderJunc = stage(tmp, plainJars, stageDriver,
                    Map.of("VI_DRIVER", link.resolve("sub/inputs/" + DRIVER).toString()));
            assertThat(driverUnderJunc.exit()).as(driverUnderJunc.output()).isEqualTo(1);
            assertThat(driverUnderJunc.output()).contains("is a link or junction");
            assertThat(stageDriver).doesNotExist();

            // 4. staging folder below a grandparent junction (immediate parent is plain)
            Run grandparentJunc = stage(tmp, plainJars, link.resolve("sub/parent/stage"), Map.of());
            assertThat(grandparentJunc.exit()).as(grandparentJunc.output()).isEqualTo(1);
            assertThat(grandparentJunc.output()).contains("is a link or junction");
            assertThat(realParent.resolve("stage")).doesNotExist();

            // Control: real paths without junction pass
            Path ok = tmp.resolve("stage-ok");
            Run clean = stage(tmp, realJars, ok, Map.of());
            assertThat(clean.exit()).as(clean.output()).isZero();
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
