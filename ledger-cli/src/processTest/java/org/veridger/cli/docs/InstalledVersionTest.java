// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/**
 * The version of the installation is the floor of each host updater: a release that is not newer is refused. The updaters read it
 * from {@code .installed-version}, else from the manifest of an installed jar, and know no version only when the folder holds
 * none of them. A version file that names no version and a jar whose manifest cannot be read are errors, never "no version": an
 * unknown floor would let an older release in. The code under test is the function of the Windows updater and the operation of
 * the Linux updater as the scripts have them, run on folders of the test.
 */
class InstalledVersionTest {

    private record Outcome(int exit, String output) {
    }

    /** A jar whose manifest names {@code version} as its Implementation-Version. */
    private static void jarOfVersion(Path jar, String version) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.flush();
        }
    }

    private static Outcome run(ProcessBuilder builder) throws Exception {
        Process process = builder.redirectErrorStream(true).start();
        String output;
        try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
            output = reader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(output).isTrue();
        return new Outcome(process.exitValue(), output);
    }

    /** The five folders of the cases, below {@code tmp}. */
    private record Folders(Path empty, Path versionFile, Path badVersionFile, Path badJar, Path goodJar) {

        static Folders in(Path tmp) throws IOException {
            Path empty = Files.createDirectories(tmp.resolve("empty"));
            Path versionFile = Files.createDirectories(tmp.resolve("version-file"));
            Files.writeString(versionFile.resolve(".installed-version"), "11.0.0\n", StandardCharsets.UTF_8);
            Path badVersionFile = Files.createDirectories(tmp.resolve("bad-version-file"));
            Files.writeString(badVersionFile.resolve(".installed-version"), "latest\n", StandardCharsets.UTF_8);
            jarOfVersion(badVersionFile.resolve("ledger-cli.jar"), "9.0.0");
            Path badJar = Files.createDirectories(tmp.resolve("bad-jar"));
            Files.writeString(badJar.resolve("ledger-cli.jar"), "no zip at all", StandardCharsets.US_ASCII);
            Path goodJar = Files.createDirectories(tmp.resolve("good-jar"));
            jarOfVersion(goodJar.resolve("ledger-cli.jar"), "12.1.0");
            return new Folders(empty, versionFile, badVersionFile, badJar, goodJar);
        }
    }

    // ---- Windows: Get-InstalledVersion of veridger-updater.cmd ----------------------------------------------------------

    private static String function(String text, String name) {
        Matcher function = Pattern.compile("(?ms)^function " + name + "\\b.*?^}").matcher(text);
        assertThat(function.find()).as("the updater has the function %s", name).isTrue();
        return function.group();
    }

    private static Outcome windows(Path harness, Path lib) throws Exception {
        Path powerShell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        ProcessBuilder builder = new ProcessBuilder(powerShell.toString(), "-NoProfile", "-NonInteractive", "-ExecutionPolicy",
                "Bypass", "-File", harness.toString(), lib.toString());
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        return run(builder);
    }

    @Test
    @DisplayName("Get-InstalledVersion of the Windows updater: no version in an empty folder, the version of .installed-version, else of the manifest of a jar; a version file that names no version and a jar that is no zip are errors that name the file")
    void theWindowsUpdaterKnowsTheVersionOrStops(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell");
        String text = Repository.read("deploy/veridger-updater.cmd");
        Path harness = Files.writeString(tmp.resolve("installed-version.ps1"), String.join("\r\n",
                "$ErrorActionPreference = 'Stop'",
                "Add-Type -AssemblyName System.IO.Compression.FileSystem",
                function(text, "Test-IsReparse").replace("\n", "\r\n"),
                function(text, "Get-InstalledVersion").replace("\n", "\r\n"),
                "try { $v = Get-InstalledVersion $args[0]; Write-Output ('VERSION=' + $v); exit 0 }",
                "catch { Write-Output ('FAIL:' + $_.Exception.Message); exit 1 }", ""), StandardCharsets.UTF_8);
        Folders folders = Folders.in(tmp.resolve("libs"));

        assertThat(windows(harness, folders.empty())).isEqualTo(new Outcome(0, "VERSION="));
        assertThat(windows(harness, folders.versionFile())).isEqualTo(new Outcome(0, "VERSION=11.0.0"));
        assertThat(windows(harness, folders.goodJar())).isEqualTo(new Outcome(0, "VERSION=12.1.0"));
        Outcome badVersion = windows(harness, folders.badVersionFile());
        assertThat(badVersion.exit()).as(badVersion.output()).isEqualTo(1);
        assertThat(badVersion.output()).startsWith("FAIL:").contains(".installed-version names no version X.Y.Z");
        Outcome badJar = windows(harness, folders.badJar());
        assertThat(badJar.exit()).as(badJar.output()).isEqualTo(1);
        assertThat(badJar.output()).startsWith("FAIL:The version of ").contains("ledger-cli.jar could not be read");
    }

    // ---- Linux: the operation installed-version of veridger-updater.sh --------------------------------------------------

    /** The Python program of the operations of the Linux updater (the here-document of fd_op), as the script has it. */
    private static String fdOperations() {
        String text = Repository.read("deploy/veridger-updater.sh");
        String opening = "python3 - \"$ETC\" \"$@\" <<'PY'\n";
        int start = text.indexOf(opening);
        assertThat(start).as("the operations of the updater").isPositive();
        int end = text.indexOf("\nPY\n", start);
        assertThat(end).isGreaterThan(start);
        return text.substring(start + opening.length(), end + 1);
    }

    private static boolean hasPython() {
        try {
            Process process = new ProcessBuilder("python3", "--version").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException | InterruptedException unavailable) {
            if (unavailable instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private static Outcome linux(Path program, Path lib) throws Exception {
        return run(new ProcessBuilder(List.of("python3", program.toString(), "/nonexistent", "installed-version", lib.toString())));
    }

    @Test
    @DisplayName("the operation installed-version of the Linux updater: no version in an empty folder, the version of .installed-version, else of the manifest of a jar; a version file that names no version and a jar that is no zip end with exit 3 and a message that names the file")
    void theLinuxUpdaterKnowsTheVersionOrStops(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(hasPython(), "needs python3");
        Path program = Files.writeString(tmp.resolve("fd-operations.py"), fdOperations(), StandardCharsets.UTF_8);
        Folders folders = Folders.in(tmp.resolve("libs"));

        assertThat(linux(program, folders.empty())).isEqualTo(new Outcome(0, ""));
        assertThat(linux(program, folders.versionFile())).isEqualTo(new Outcome(0, "11.0.0"));
        assertThat(linux(program, folders.goodJar())).isEqualTo(new Outcome(0, "12.1.0"));
        Outcome badVersion = linux(program, folders.badVersionFile());
        assertThat(badVersion.exit()).as(badVersion.output()).isEqualTo(3);
        assertThat(badVersion.output()).contains(".installed-version names no version X.Y.Z");
        Outcome badJar = linux(program, folders.badJar());
        assertThat(badJar.exit()).as(badJar.output()).isEqualTo(3);
        assertThat(badJar.output()).contains("the version of ").contains("ledger-cli.jar could not be read");
    }
}
