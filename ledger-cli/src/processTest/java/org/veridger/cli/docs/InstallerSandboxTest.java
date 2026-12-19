// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.CodingScan;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;

/**
 * the runs of the installers of Windows in a test never reach the {@code schtasks.exe} of the machine, and the PATH of
 * such a run is one variable. The integration run of 2026-11-30 of 20d58bc8 registered a real Scheduled Task ("Veridger Hook
 * Resident") on the machine that ran the tests (two tests ran {@code install-hook.cmd} with no fake {@code schtasks}) and
 * seven tests stopped in Windows PowerShell 5.1 ("Key in dictionary: 'PATH' Key being added: 'Path'": the test had added
 * {@code PATH} next to the {@code Path} that the environment already had). {@link InstallerSandbox} is the one place that makes
 * the environment of such a run; this class tests it and holds the rule that every test that runs an installer uses it.
 */
class InstallerSandboxTest {

    private static final Pattern PROCESS = Pattern.compile("\\bProcessBuilder\\b|\\.\\s*exec\\s*\\(");
    private static final Pattern MAKES_SANDBOX = Pattern.compile("\\bInstallerSandbox\\s*\\.\\s*in\\s*\\(");
    private static final Pattern APPLIES_SANDBOX = Pattern.compile("\\.\\s*apply\\s*\\(");
    private static final Pattern COPIES_HOOK_INSTALLER = Pattern.compile("\\.\\s*hookInstaller\\s*\\(");

    private static void requireWindows(Path tmp) {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs the cmd.exe of Windows");
    }

    private static List<String> pathNames(ProcessBuilder builder) {
        return builder.environment().keySet().stream().filter("PATH"::equalsIgnoreCase).sorted().toList();
    }

    @Test
    @DisplayName("the environment of an installer run has one PATH variable whatever the case of the names that it had (PATH and Path, or none), its value starts with the folder of the schtasks of the test and keeps the rest, and the variables of the script are set")
    void onePathVariableTheFakeFolderFirst(@TempDir Path tmp) throws IOException {
        InstallerSandbox sandbox = InstallerSandbox.in(tmp).createExitCode(5).queryExitCode(0);
        Path folder = sandbox.folder();
        assertThat(folder.resolve("schtasks.cmd")).isRegularFile();

        ProcessBuilder both = new ProcessBuilder("cmd.exe");
        ChildEnvironment.remove(both.environment(), "PATH");
        both.environment().put("PATH", "C:/one");
        both.environment().put("Path", "C:/two");
        both.environment().put("path", "C:/three");
        sandbox.apply(both);

        assertThat(pathNames(both)).as("the names of the PATH after the run of apply").hasSize(1);
        String kept = pathNames(both).getFirst();
        assertThat(both.environment().get(kept)).as("the value of one of the names that it had, behind the folder")
                .startsWith(folder + ";C:/");
        assertThat(both.environment()).containsEntry("FAKE_SCHTASKS_LOG", tmp.resolve("schtasks.log").toString())
                .containsEntry("FAKE_SCHTASKS_CREATE", "5").containsEntry("FAKE_SCHTASKS_QUERY", "0");

        ProcessBuilder none = new ProcessBuilder("cmd.exe");
        ChildEnvironment.remove(none.environment(), "PATH");
        sandbox.apply(none);
        assertThat(pathNames(none)).hasSize(1);
        assertThat(none.environment().get(pathNames(none).getFirst())).startsWith(folder.toString());

        ProcessBuilder inherited = new ProcessBuilder("cmd.exe");
        sandbox.createExitCode(0).queryExitCode(1).apply(inherited);
        assertThat(pathNames(inherited)).as("the environment that the process had, as it is").hasSize(1);
        assertThat(inherited.environment().get(pathNames(inherited).getFirst())).startsWith(folder + ";");
        assertThat(inherited.environment()).containsEntry("FAKE_SCHTASKS_CREATE", "0").containsEntry("FAKE_SCHTASKS_QUERY", "1");
    }

    @Test
    @DisplayName("the schtasks of the test, found first on the PATH by cmd.exe, records every call (/Create, /Query, /Delete and any other), keeps the task file of /Create, answers with the exit codes of the test and is the first schtasks that the PATH finds")
    void theFakeSchtasksRecordsEveryCall(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        InstallerSandbox sandbox = InstallerSandbox.in(tmp).createExitCode(5).queryExitCode(1);
        Path definition = Files.writeString(tmp.resolve("task.xml"), "<Task/>", StandardCharsets.US_ASCII);
        // the name of a task of the test: a call that reached the real program would find no such task
        String name = "\"Veridger Sandbox Test Task\"";
        Path runner = Files.writeString(tmp.resolve("run.cmd"), String.join("\r\n", "@echo off",
                "where schtasks",
                "call schtasks /Query /TN " + name,
                "echo query=%ERRORLEVEL%",
                "call schtasks /Create /TN " + name + " /XML \"" + definition + "\" /F",
                "echo create=%ERRORLEVEL%",
                "call schtasks /Delete /TN " + name + " /F",
                "echo delete=%ERRORLEVEL%",
                "call schtasks /Frobnicate 1 2",
                "echo other=%ERRORLEVEL%", ""), StandardCharsets.US_ASCII);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).redirectErrorStream(true);
        sandbox.apply(builder);

        Process process = builder.start();
        List<String> output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().toList();
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(String.join("\n", output)).isTrue();

        assertThat(output.getFirst().toLowerCase(Locale.ROOT)).as("the first schtasks of the PATH: " + output)
                .endsWith("fake-schtasks\\schtasks.cmd");
        assertThat(output).contains("query=1", "create=5", "delete=0", "other=0");
        assertThat(sandbox.calls()).containsExactly("/Query /TN " + name, "/Create /TN " + name + " /XML \"" + definition + "\" /F",
                "/Delete /TN " + name + " /F", "/Frobnicate 1 2");
        assertThat(Files.readString(sandbox.taskFile(), StandardCharsets.US_ASCII)).isEqualTo("<Task/>");
        sandbox.reset();
        assertThat(sandbox.calls()).isEmpty();
    }

    @Test
    @DisplayName("PRT-07 a Windows PowerShell started in the environment of the sandbox, with a home folder of the test that has no "
            + "local application data folder, writes its module analysis cache to the file of the sandbox and leaves its current "
            + "directory (a working tree) empty")
    void prt07_thePowerShellOfARunKeepsItsModuleCacheInTheSandbox(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path powershell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        Assumptions.assumeTrue(Files.isRegularFile(powershell), "needs Windows PowerShell");
        InstallerSandbox sandbox = InstallerSandbox.in(Files.createDirectories(tmp.resolve("sandbox")));
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path work = Files.createDirectories(tmp.resolve("work"));
        // Looking up a command that no module has makes PowerShell analyse the modules of its path; it writes the cache a
        // while after the last analysis, so the script waits until the file is there (where PowerShell itself puts it) and
        // names it. A cache that is never written is a failure of the run, not a pass.
        // Where PowerShell puts it by itself: below the local application data folder, which is empty when the home folder has
        // none, and the path is then relative to the current directory.
        String script = String.join("\n", "$ErrorActionPreference = 'Stop'", "$ProgressPreference = 'SilentlyContinue'",
                "$cache = $env:PSModuleAnalysisCachePath",
                "if (-not $cache) { $cache = [IO.Path]::Combine([Environment]::GetFolderPath('LocalApplicationData'), "
                        + "'Microsoft\\Windows\\PowerShell\\ModuleAnalysisCache') }",
                "try { Get-VeridgerCommandThatNoModuleHas } catch { }",
                "$deadline = [DateTime]::UtcNow.AddSeconds(90)",
                "while (-not (Test-Path -LiteralPath $cache)) {",
                "  if ([DateTime]::UtcNow -gt $deadline) { 'NOT WRITTEN ' + $cache; exit 3 }",
                "  Start-Sleep -Milliseconds 200",
                "}",
                "'WRITTEN ' + [IO.Path]::GetFullPath($cache)", "");
        ProcessBuilder builder = new ProcessBuilder(powershell.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)))
                .directory(work.toFile()).redirectErrorStream(true);
        // as the runs of the installers: a home folder of the test, and the module path of Windows PowerShell
        ChildEnvironment.put(builder.environment(), "USERPROFILE", home.toString());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        sandbox.apply(builder);

        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();

        assertThat(process.exitValue()).as(output).isZero();
        assertThat(output).as("the cache is written to the file of the sandbox").contains("WRITTEN " + sandbox.moduleCache());
        assertThat(sandbox.moduleCache()).isRegularFile();
        try (Stream<Path> left = Files.list(work)) {
            assertThat(left.map(path -> work.relativize(path).toString())).as("what the run left in its working tree").isEmpty();
        }
    }

    // ---- the rule: every test that runs an installer uses the sandbox ---------------------------------------------------

    /** The sources of the test source sets of every module (the Gradle task of this module lists them as inputs). */
    private static List<Path> testSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> modules = Files.list(Repository.resolve("."))) {
            for (Path module : modules.filter(path -> path.getFileName().toString().startsWith("ledger-")).sorted().toList()) {
                Path src = module.resolve("src");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                try (Stream<Path> sets = Files.list(src)) {
                    for (Path set : sets.filter(InstallerSandboxTest::holdsTests).sorted().toList()) {
                        try (Stream<Path> walk = Files.walk(set)) {
                            walk.filter(path -> path.toString().endsWith(".java")).sorted().forEach(sources::add);
                        }
                    }
                }
            }
        }
        return sources;
    }

    /** True for a source that starts a process in its code and names {@code install-hook.cmd} or {@code install.cmd} in a string. */
    private static boolean runsAnInstaller(Path file) {
        return PROCESS.matcher(CodingScan.strip(file)).find() && CodingScan.stringLiterals(file).stream()
                .anyMatch(literal -> literal.contains("install-hook.cmd") || literal.contains("install.cmd"));
    }

    /** The sources of the list that run an installer and do not take their environment from the sandbox (in code, not in a comment). */
    private static List<String> withoutSandbox(List<Path> sources) {
        List<String> problems = new ArrayList<>();
        for (Path file : sources) {
            if ("InstallerSandbox.java".equals(file.getFileName().toString()) || !runsAnInstaller(file)) {
                continue;
            }
            String code = CodingScan.strip(file);
            if (!MAKES_SANDBOX.matcher(code).find() || !APPLIES_SANDBOX.matcher(code).find()) {
                problems.add(file.getFileName() + " runs install-hook.cmd or install.cmd and does not take its environment from"
                        + " InstallerSandbox (InstallerSandbox.in(..).apply(builder)): the run could reach the real schtasks.exe");
            } else if (namesTheHookInstaller(file) && !COPIES_HOOK_INSTALLER.matcher(code).find()
                    // this test names the hook installer only in the sample sources of the rule that it writes, and runs it nowhere
                    && !"InstallerSandboxTest.java".equals(file.getFileName().toString())) {
                problems.add(file.getFileName() + " runs install-hook.cmd and not the copy of the sandbox (sandbox.hookInstaller(..)):"
                        + " the script names the schtasks.exe of the system folder");
            }
        }
        return problems;
    }

    private static boolean namesTheHookInstaller(Path file) {
        return CodingScan.stringLiterals(file).stream().anyMatch(literal -> literal.contains("install-hook.cmd"));
    }

    @Test
    @DisplayName("every test source of every module that starts a process and names install-hook.cmd or install.cmd takes the environment of its runs from InstallerSandbox")
    void everyInstallerTestUsesTheSandbox() throws IOException {
        List<Path> sources = testSources();

        assertThat(sources).as("the test sources of the modules are found").hasSizeGreaterThan(100);
        assertThat(sources.stream().filter(InstallerSandboxTest::runsAnInstaller).map(file -> file.getFileName().toString()))
                .as("the scan sees the tests that run the installers").contains("InstallHookCmdTest.java", "InstallScriptsTest.java",
                        "ReleaseSignatureScriptsTest.java", "InstallScriptStartsResidentTest.java");
        assertThat(withoutSandbox(sources)).isEmpty();
    }

    @Test
    @DisplayName("the sandbox enforcement rule stops a test that runs an installer without the sandbox, and leaves one that uses it, a text that only reads the script, a comment and a string")
    void theRuleStopsATestWithoutTheSandbox(@TempDir Path tmp) throws IOException {
        Path without = Files.writeString(tmp.resolve("Without.java"), String.join("\n", "class Without {",
                "    void run() throws Exception { new ProcessBuilder(\"cmd.exe\", \"/c\", \"deploy/install-hook.cmd\").start(); }", "}", ""));
        Path comment = Files.writeString(tmp.resolve("OnlyComment.java"), String.join("\n", "class OnlyComment {",
                "    // InstallerSandbox.in(tmp).apply(builder) is what a test does", "    void run() throws Exception {",
                "        new ProcessBuilder(\"cmd.exe\", \"/c\", \"deploy/install.cmd\").start();", "        String s = \"InstallerSandbox.in(x).apply(y)\";",
                "    }", "}", ""));
        Path with = Files.writeString(tmp.resolve("With.java"), String.join("\n", "class With {",
                "    void run() throws Exception {", "        ProcessBuilder builder = new ProcessBuilder(\"cmd.exe\", \"/c\", \"deploy/install-hook.cmd\");",
                "        InstallerSandbox sandbox = InstallerSandbox.in(java.nio.file.Path.of(\"x\"));",
                "        sandbox.hookInstaller(java.nio.file.Path.of(\"deploy/install-hook.cmd\"));", "        sandbox.apply(builder);",
                "    }", "}", ""));
        Path noCopy = Files.writeString(tmp.resolve("NoCopy.java"), String.join("\n", "class NoCopy {",
                "    void run() throws Exception {", "        ProcessBuilder builder = new ProcessBuilder(\"cmd.exe\", \"/c\", \"deploy/install-hook.cmd\");",
                "        InstallerSandbox.in(java.nio.file.Path.of(\"x\")).apply(builder);", "    }", "}", ""));
        Path reads = Files.writeString(tmp.resolve("Reads.java"), String.join("\n", "class Reads {",
                "    String text() throws Exception { return java.nio.file.Files.readString(java.nio.file.Path.of(\"deploy/install.cmd\")); }", "}", ""));
        Path other = Files.writeString(tmp.resolve("Other.java"), String.join("\n", "class Other {",
                "    void run() throws Exception { new ProcessBuilder(\"sh\", \"deploy/install-hook.sh\").start(); }", "}", ""));

        assertThat(withoutSandbox(List.of(without, comment, with, reads, other, noCopy))).hasSize(3)
                .anyMatch(problem -> problem.startsWith("Without.java")).anyMatch(problem -> problem.startsWith("OnlyComment.java"))
                .anyMatch(problem -> problem.startsWith("NoCopy.java") && problem.contains("hookInstaller"));
        assertThat(Map.of("with", runsAnInstaller(with), "reads", runsAnInstaller(reads), "other", runsAnInstaller(other)))
                .containsEntry("with", true).containsEntry("reads", false).containsEntry("other", false);
    }

    /** A source set of tests: the built-in suite, the suites by size ({@code integrationTest}, {@code processTest}, ...) and the fixtures. */
    private static boolean holdsTests(Path set) {
        String name = set.getFileName().toString();
        return name.startsWith("test") || name.endsWith("Test");
    }
}
