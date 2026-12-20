// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.HostShells;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;

/**
 * Verifies that both host updaters ({@code deploy/veridger-updater.sh} and {@code deploy/veridger-updater.cmd}) capture
 * stderr from {@code host-update plan}, keep echoing the raw stderr to the host log, and propagate a sanitized, bounded
 * preflight failure detail into {@code status.properties}.
 */
class HostUpdaterPreflightTest {

    private static final String SH_UPDATER = "deploy/veridger-updater.sh";
    private static final String CMD_UPDATER = "deploy/veridger-updater.cmd";
    private static final String PREFLIGHT_BEGIN = "# --- begin schema preflight ---";
    private static final String PREFLIGHT_END = "# --- end schema preflight ---";
    private static final String PINNED_BEGIN = "# --- begin pinned file helpers";
    private static final String PINNED_END = "# --- end pinned file helpers";
    private static final String FALLBACK = "Schema preflight failed; see the host updater log";

    @Test
    @DisplayName("Both host updaters wire schema preflight stderr capture and bounded detail propagation")
    void bothUpdatersWirePreflightDetailPropagation() {
        String sh = Repository.read(SH_UPDATER).replace("\r\n", "\n");
        String shBlock = extractBlock(sh, PREFLIGHT_BEGIN, PREFLIGHT_END);
        assertThat(shBlock).contains("plan_err=\"$WORK/plan.err\"", "cat \"$plan_err\" >&2",
                "host-update: ", "length(out) > 200", "Schema preflight failed: %s", FALLBACK);
        assertThat(sh).contains("run_schema_preflight || fail_and_cleanup \"$TARGET_VER\" \"$PREFLIGHT_FAILURE\"");

        String cmd = Repository.read(CMD_UPDATER).replace("\r\n", "\n");
        String cmdBlock = extractBlock(cmd, PREFLIGHT_BEGIN, PREFLIGHT_END);
        assertThat(cmdBlock).contains("Join-Path $workDir 'plan.err'", "[Console]::Error.Write($errText)",
                "host-update: ", "$detail.Length -gt 200", "'Schema preflight failed: ' + $detail", FALLBACK);
        assertThat(cmd).contains("$plan = Invoke-SchemaPreflight $java $cli $lib $work $etcDir");
    }

    @Test
    @DisplayName("veridger-updater.sh propagates host-update preflight detail, sanitizes/truncates it, and keeps full stderr")
    void linuxUpdaterPropagatesAndSanitizesPreflightFailure(@TempDir Path tmp) throws Exception {
        String shExecutable = findPosixShell();
        Assumptions.assumeTrue(shExecutable != null, "needs a POSIX sh");

        String script = Repository.read(SH_UPDATER).replace("\r\n", "\n");
        String preflightBlock = extractBlock(script, PREFLIGHT_BEGIN, PREFLIGHT_END);
        Path blockFile = Files.writeString(tmp.resolve("preflight.sh"), preflightBlock, StandardCharsets.UTF_8);

        // Case 1: prefers 'host-update: ' line over earlier JVM noise, strips prefix, preserves full stderr
        ShOutcome prefixed = runShPreflight(shExecutable, tmp.resolve("case1"), blockFile, 1, "",
                """
                Picked up JAVA_TOOL_OPTIONS: -Xmx512m
                host-update: Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml
                """);
        assertThat(prefixed.exit()).isEqualTo(1);
        assertThat(prefixed.detail()).isEqualTo(
                "Schema preflight failed: Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml");
        assertThat(prefixed.stderr()).contains("Picked up JAVA_TOOL_OPTIONS",
                "host-update: Refused conflicting duplicate setting 'ledger.jdbc.username'");

        // Case 2: falls back to first non-empty line when no 'host-update: ' line is present
        ShOutcome firstLine = runShPreflight(shExecutable, tmp.resolve("case2"), blockFile, 1, "",
                "\n   \nError: Unable to access jarfile /opt/veridger/ledger-cli.jar\nSecond line\n");
        assertThat(firstLine.exit()).isEqualTo(1);
        assertThat(firstLine.detail()).isEqualTo(
                "Schema preflight failed: Error: Unable to access jarfile /opt/veridger/ledger-cli.jar");

        // Case 3: sanitizes control characters and truncates detail to 200 characters
        String longDetail = "bad\tsetting\u001b[31m\u0007" + "x".repeat(250);
        ShOutcome truncated = runShPreflight(shExecutable, tmp.resolve("case3"), blockFile, 1, "",
                "host-update: " + longDetail + "\r\nsecond line\n");
        assertThat(truncated.exit()).isEqualTo(1);
        assertThat(truncated.detail()).startsWith("Schema preflight failed: bad setting [31m ");
        assertThat(truncated.detail().length()).isEqualTo("Schema preflight failed: ".length() + 200);
        assertThat(truncated.detail().chars().noneMatch(ch -> ch < 0x20 || ch == 0x7F)).isTrue();

        // Case 4: empty or control-only stderr uses the fallback message
        ShOutcome empty = runShPreflight(shExecutable, tmp.resolve("case4"), blockFile, 1, "", "  \t\r\n");
        assertThat(empty.exit()).isEqualTo(1);
        assertThat(empty.detail()).isEqualTo(FALLBACK);

        // Case 5: successful preflight captures plan and still forwards any stderr warning
        ShOutcome ok = runShPreflight(shExecutable, tmp.resolve("case5"), blockFile, 0, "MIGRATE\n",
                "JVM warning line\n");
        assertThat(ok.exit()).isZero();
        assertThat(ok.plan()).isEqualTo("MIGRATE");
        assertThat(ok.stderr()).contains("JVM warning line");
        // the plan is asked for with the named options of host-update, each one argument
        Path case5 = tmp.resolve("case5");
        assertThat(Files.readAllLines(case5.resolve("java.args"), StandardCharsets.UTF_8)).containsExactly("-jar",
                slash(case5.resolve("lib")) + "/ledger-cli.jar", "host-update", "plan", "--lib=" + slash(case5.resolve("lib")),
                "--candidate=" + slash(case5.resolve("work")), "--etc=" + slash(case5.resolve("etc")));
    }

    @Test
    @DisplayName("veridger-updater.cmd propagates host-update preflight detail into status.properties, sanitizes/truncates it, and keeps full stderr")
    void windowsUpdaterPropagatesAndSanitizesPreflightFailure(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");

        String script = Repository.read(CMD_UPDATER).replace("\r\n", "\n");
        String pinnedBlock = extractBlock(script, PINNED_BEGIN, PINNED_END);
        String preflightBlock = extractBlock(script, PREFLIGHT_BEGIN, PREFLIGHT_END);
        String childBlock = WindowsChildBlock.of("deploy/veridger-updater.cmd");

        Path lib = Files.createDirectories(tmp.resolve("lib"));
        Path work = Files.createDirectories(tmp.resolve("work"));
        Path etc = Files.createDirectories(tmp.resolve("etc"));
        Path upd = Files.createDirectories(etc.resolve("update"));
        Path cliJar = buildPreflightStubJar(lib);
        Path javaExe = Path.of(System.getProperty("java.home"), "bin", "java.exe");

        String harness = "$ErrorActionPreference = 'Stop'\r\n"
                + pinnedBlock.replace("\n", "\r\n") + "\r\n"
                + childBlock.replace("\n", "\r\n") + "\r\n"
                + preflightBlock.replace("\n", "\r\n") + "\r\n"
                + """
                        $work = $args[0]
                        $upd = $args[1]
                        $java = $args[2]
                        $cli = $args[3]
                        $lib = $args[4]
                        $etc = $args[5]
                        $mode = $args[6]
                        $env:STUB_MODE = $mode
                        Initialize-PinnedHelper $work
                        $updPin = Open-PinnedFolder $upd
                        try {
                          try {
                            $plan = Invoke-SchemaPreflight $java $cli $lib $work $etc
                            Write-Output ('PLAN=' + $plan)
                          } catch {
                            Write-Status 'FAILED' '15.0.2' $_.Exception.Message
                            Write-Output ('THROWN=' + $_.Exception.Message)
                          }
                        } finally {
                          $updPin.Dispose()
                        }
                        """.replace("\n", "\r\n");
        Path harnessFile = Files.writeString(tmp.resolve("preflight-harness.ps1"), harness, StandardCharsets.UTF_8);

        // Case 1: prefers 'host-update: ' line over JVM noise and writes detail into status.properties
        PsOutcome prefixed = runPsPreflight(harnessFile, work, upd, javaExe, cliJar, lib, etc, "prefixed");
        assertThat(prefixed.stdout()).contains(
                "THROWN=Schema preflight failed: Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml");
        assertThat(prefixed.stderr()).contains("Picked up JAVA_TOOL_OPTIONS",
                "host-update: Refused conflicting duplicate setting 'ledger.jdbc.username'");
        assertThat(prefixed.statusDetail()).isEqualTo(
                "Schema preflight failed: Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml");
        assertThat(work.resolve("plan.out")).doesNotExist();
        assertThat(work.resolve("plan.err")).doesNotExist();

        // Case 2: falls back to first non-empty line when no 'host-update: ' prefix exists
        PsOutcome firstLine = runPsPreflight(harnessFile, work, upd, javaExe, cliJar, lib, etc, "first");
        assertThat(firstLine.statusDetail()).isEqualTo("Schema preflight failed: Error: Unable to access jarfile");

        // Case 3: sanitizes control chars and truncates detail to 200 chars
        PsOutcome truncated = runPsPreflight(harnessFile, work, upd, javaExe, cliJar, lib, etc, "truncate");
        assertThat(truncated.statusDetail()).startsWith("Schema preflight failed: bad setting [31m ");
        assertThat(truncated.statusDetail().length()).isEqualTo("Schema preflight failed: ".length() + 200);
        assertThat(truncated.statusDetail().chars().noneMatch(ch -> ch < 0x20 || ch == 0x7F)).isTrue();
        assertThat(Files.readAllLines(upd.resolve("status.properties"), StandardCharsets.UTF_8)).hasSize(4);

        // Case 4: empty stderr falls back cleanly
        PsOutcome empty = runPsPreflight(harnessFile, work, upd, javaExe, cliJar, lib, etc, "empty");
        assertThat(empty.statusDetail()).isEqualTo(FALLBACK);

        // Case 5: success returns MIGRATE and forwards stderr warning
        PsOutcome ok = runPsPreflight(harnessFile, work, upd, javaExe, cliJar, lib, etc, "ok");
        assertThat(ok.stdout()).contains("PLAN=MIGRATE");
        assertThat(ok.stderr()).contains("JVM warning line");
        // the plan is asked for with the named options of host-update, each one argument however the path is written
        assertThat(ok.stderr()).contains("ARGS=host-update|plan|--lib=" + lib + "|--candidate=" + work + "|--etc=" + etc)
                .doesNotContain("--etc=" + etc + "|");
    }

    private record ShOutcome(int exit, String plan, String detail, String stderr) {
    }

    private record PsOutcome(String stdout, String stderr, String statusDetail) {
    }

    private static ShOutcome runShPreflight(String shExecutable, Path caseDir, Path blockFile, int javaExit,
            String javaStdout, String javaStderr) throws Exception {
        Files.createDirectories(caseDir);
        Path work = Files.createDirectories(caseDir.resolve("work"));
        Path lib = Files.createDirectories(caseDir.resolve("lib"));
        Path etc = Files.createDirectories(caseDir.resolve("etc"));
        Path outFixture = Files.writeString(caseDir.resolve("java.out"), javaStdout, StandardCharsets.UTF_8);
        Path errFixture = Files.writeString(caseDir.resolve("java.err"), javaStderr, StandardCharsets.UTF_8);
        Path fakeJava = Files.writeString(caseDir.resolve("fake-java.sh"),
                "#!/bin/sh\nprintf '%s\\n' \"$@\" > '" + slash(caseDir.resolve("java.args")) + "'\ncat '" + slash(outFixture)
                        + "'\ncat '" + slash(errFixture) + "' >&2\nexit " + javaExit + "\n",
                StandardCharsets.UTF_8);
        assertThat(fakeJava.toFile().setExecutable(true)).isTrue();

        String harness = """
                set -eu
                WORK='%s'
                LIB='%s'
                ETC='%s'
                JAVA='%s'
                PREFLIGHT_FAILURE=
                PLAN=
                . '%s'
                if run_schema_preflight; then
                  rc=0
                else
                  rc=$?
                fi
                printf 'EXIT=%%s\\nPLAN=%%s\\nDETAIL=%%s\\n' "$rc" "$PLAN" "$PREFLIGHT_FAILURE"
                """.formatted(slash(work), slash(lib), slash(etc), slash(fakeJava), slash(blockFile));
        Path harnessFile = Files.writeString(caseDir.resolve("harness.sh"), harness, StandardCharsets.UTF_8);
        Path stderrFile = caseDir.resolve("stderr.log");

        Process process = new ProcessBuilder(shExecutable, slash(harnessFile))
                .redirectError(stderrFile.toFile()).start();
        String stdout = outputOnceEnded(process, 60);
        assertThat(process.exitValue()).as(stdout).isZero();
        String stderr = Files.readString(stderrFile, StandardCharsets.UTF_8);

        Map<String, String> values = new LinkedHashMap<>();
        for (String line : stdout.lines().toList()) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                values.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        return new ShOutcome(Integer.parseInt(values.get("EXIT")), values.getOrDefault("PLAN", ""),
                values.getOrDefault("DETAIL", ""), stderr);
    }

    private static PsOutcome runPsPreflight(Path harnessFile, Path work, Path upd, Path javaExe, Path cliJar,
            Path lib, Path etc, String mode) throws Exception {
        Path stderrFile = Files.createTempFile(harnessFile.getParent(), "ps-err-", ".log");
        List<String> command = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", harnessFile.toString(), work.toString(), upd.toString(), javaExe.toString(), cliJar.toString(),
                lib.toString(), etc.toString(), mode));
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(stderrFile.toFile());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        Process process = builder.start();
        String stdout = outputOnceEnded(process, 120);
        String stderr = Files.readString(stderrFile, StandardCharsets.UTF_8);
        assertThat(process.exitValue()).as("stdout:\n%s\nstderr:\n%s", stdout, stderr).isZero();

        String detail = "";
        Path statusFile = upd.resolve("status.properties");
        if (Files.exists(statusFile)) {
            for (String line : Files.readAllLines(statusFile, StandardCharsets.UTF_8)) {
                if (line.startsWith("detail=")) {
                    detail = line.substring("detail=".length());
                }
            }
        }
        return new PsOutcome(stdout, stderr, detail);
    }

    /** The standard output of {@code process}, read to its end; the process must then end within {@code seconds}. */
    private static String outputOnceEnded(Process process, int seconds) throws IOException, InterruptedException {
        String stdout;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            stdout = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(seconds, TimeUnit.SECONDS)).as(stdout).isTrue();
        return stdout;
    }

    private static Path buildPreflightStubJar(Path lib) throws IOException {
        String source = """
                public class PreflightStub {
                    public static void main(String[] args) {
                        String mode = System.getenv("STUB_MODE");
                        if ("ok".equals(mode)) {
                            System.err.println("ARGS=" + String.join("|", args));
                            System.err.println("JVM warning line");
                            System.out.println("MIGRATE");
                            return;
                        }
                        if ("prefixed".equals(mode)) {
                            System.err.println("Picked up JAVA_TOOL_OPTIONS: -Xmx512m");
                            System.err.println("host-update: Refused conflicting duplicate setting 'ledger.jdbc.username' across YAML documents in local.yaml");
                        } else if ("first".equals(mode)) {
                            System.err.println();
                            System.err.println("   ");
                            System.err.println("Error: Unable to access jarfile");
                            System.err.println("Second line");
                        } else if ("truncate".equals(mode)) {
                            System.err.print("host-update: bad\\tsetting\\u001b[31m\\u0007" + "x".repeat(250) + "\\r\\nsecond line\\n");
                        } else if ("empty".equals(mode)) {
                            System.err.print("  \\t\\r\\n");
                        }
                        System.exit(1);
                    }
                }
                """;
        Path buildDir = Files.createTempDirectory(lib, "stub-build-");
        Path javaFile = buildDir.resolve("PreflightStub.java");
        Files.writeString(javaFile, source, StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        assertThat(compiler.run(null, null, null, "-d", buildDir.toString(), javaFile.toString())).isZero();

        Path jarPath = lib.resolve("ledger-cli.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "PreflightStub");
        try (OutputStream out = Files.newOutputStream(jarPath);
                JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.putNextEntry(new JarEntry("PreflightStub.class"));
            jar.write(Files.readAllBytes(buildDir.resolve("PreflightStub.class")));
            jar.closeEntry();
        }
        Files.deleteIfExists(javaFile);
        Files.deleteIfExists(buildDir.resolve("PreflightStub.class"));
        Files.deleteIfExists(buildDir);
        return jarPath;
    }

    private static String extractBlock(String script, String beginMarker, String endMarker) {
        int begin = script.indexOf(beginMarker);
        int end = script.indexOf(endMarker);
        assertThat(begin).as("begin marker %s", beginMarker).isNotNegative();
        assertThat(end).as("end marker %s", endMarker).isGreaterThan(begin);
        return script.substring(script.indexOf('\n', begin) + 1, end);
    }

    /**
     * The /bin/sh of this machine when it has awk and tr, or null: the updater of Linux is tested where it runs. An interrupted wait
     * fails the test, it is no skip.
     */
    private static String findPosixShell() throws InterruptedException {
        for (String candidate : org.veridger.testing.HostShells.findPosixShell().map(Path::toString).stream().toList()) {
            Process probe;
            try {
                probe = new ProcessBuilder(candidate, "-c", "command -v awk >/dev/null && command -v tr >/dev/null").start();
            } catch (IOException notInstalled) {
                // the shell is not on this machine: the next candidate is tried
                continue;
            }
            if (probe.waitFor(20, TimeUnit.SECONDS) && probe.exitValue() == 0) {
                return candidate;
            }
            probe.destroyForcibly();
        }
        return null;
    }

    private static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
