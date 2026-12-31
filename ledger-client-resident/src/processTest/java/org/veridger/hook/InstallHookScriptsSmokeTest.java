// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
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
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * Lean bootstrap smoke tests for {@code deploy/install-hook.sh} and {@code deploy/install-hook.cmd}.
 * Each test invokes the real script with an available host shell (detected via {@link HostShells})
 * and a tiny fake {@code ledger-hook-resident.jar} executed by the real JDK JVM to verify delegation
 * to {@code install-hook} without depending on script internals or comments.
 */
@VeridgerKind("CLI")
class InstallHookScriptsSmokeTest {

    private static final String FAKE_RESIDENT_SOURCE = """
            public class FakeHookResident {
                public static void main(String[] args) {
                    System.out.println("FAKE_HOOK_USER_TZ=" + System.getProperty("user.timezone", ""));
                    System.out.println("FAKE_HOOK_ARG_COUNT=" + args.length);
                    for (String arg : args) {
                        System.out.println("FAKE_HOOK_ARG=" + arg);
                    }
                }
            }
            """;

    private static final String ARG_PREFIX = "FAKE_HOOK_ARG=";

    private record RunResult(int exitCode, String output) {
    }

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1461")
    @Test
    @DisplayName("deploy/install-hook.sh --help exits 0 and prints usage mentioning --jars")
    void installHookShHelpExitsZero() throws Exception {
        Path sh = requirePosixShell();
        RunResult result = runScript(List.of(sh.toString(), deployScript("install-hook.sh").toString(), "--help"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).containsIgnoringCase("usage").contains("--jars");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1462")
    @Test
    @DisplayName("deploy/install-hook.sh hands off --jars to ledger-hook-resident.jar install-hook")
    void installHookShHandsOffToResidentInstallHook() throws Exception {
        Path sh = requirePosixShell();
        Path jarsDir = buildFakeHookJars(tmp.resolve("hook-jars-sh"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                sh.toString(),
                deployScript("install-hook.sh").toString(),
                "--jars=" + jarsDir,
                "--java=" + javaExe,
                "--hosts=codex,claude,antigravity",
                "--no-autostart",
                "--no-cli",
                "--no-smoke"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertInstallHookHandoff(result.output());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1463")
    @Test
    @DisplayName("deploy/install-hook.cmd --help exits 0 and prints usage mentioning --jars")
    void installHookCmdHelpExitsZero() throws Exception {
        Path cmd = requireCmdExe();
        RunResult result = runScript(List.of(cmd.toString(), "/d", "/c", deployScript("install-hook.cmd").toString(), "--help"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).containsIgnoringCase("usage").contains("--jars");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1464")
    @Test
    @DisplayName("deploy/install-hook.cmd hands off --jars to ledger-hook-resident.jar install-hook")
    void installHookCmdHandsOffToResidentInstallHook() throws Exception {
        Path cmd = requireCmdExe();
        Path jarsDir = buildFakeHookJars(tmp.resolve("hook-jars-cmd"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                cmd.toString(),
                "/d",
                "/c",
                deployScript("install-hook.cmd").toString(),
                "--jars=" + jarsDir,
                "--java=" + javaExe,
                "--hosts=codex,claude,antigravity",
                "--no-autostart",
                "--no-cli",
                "--no-smoke"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertInstallHookHandoff(result.output());
    }

    private static void assertInstallHookHandoff(String output) {
        List<String> forwardedArgs = output.lines()
                .filter(line -> line.startsWith(ARG_PREFIX))
                .map(line -> line.substring(ARG_PREFIX.length()))
                .toList();
        assertThat(forwardedArgs).isNotEmpty();
        assertThat(forwardedArgs.getFirst()).isEqualTo("install-hook");
        assertThat(forwardedArgs).contains("--hosts=codex,claude,antigravity", "--no-autostart", "--no-cli", "--no-smoke");
        assertThat(forwardedArgs).anyMatch(arg -> arg.startsWith("--jars="));
    }

    private RunResult runScript(List<String> command) throws IOException, InterruptedException {
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path localAppData = Files.createDirectories(tmp.resolve("local"));
        Path xdgData = Files.createDirectories(tmp.resolve("xdg-data"));
        Path xdgConfig = Files.createDirectories(tmp.resolve("xdg-config"));
        Path tempDir = Files.createDirectories(tmp.resolve("scratch"));
        Path outputFile = Files.createTempFile(tmp, "hook-script-out-", ".log");

        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(tmp.toFile())
                .redirectErrorStream(true)
                .redirectOutput(outputFile.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), "HOME", home.toString());
        ChildEnvironment.put(builder.environment(), "USERPROFILE", home.toString());
        ChildEnvironment.put(builder.environment(), "LOCALAPPDATA", localAppData.toString());
        ChildEnvironment.put(builder.environment(), "XDG_DATA_HOME", xdgData.toString());
        ChildEnvironment.put(builder.environment(), "XDG_CONFIG_HOME", xdgConfig.toString());
        ChildEnvironment.put(builder.environment(), "TMPDIR", tempDir.toString());
        ChildEnvironment.put(builder.environment(), "TEMP", tempDir.toString());
        ChildEnvironment.put(builder.environment(), "TMP", tempDir.toString());

        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder);
            process.getOutputStream().close();
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            String output = readLossyUtf8(outputFile);
            assertThat(finished).as("script finished within timeout; output=%s", output).isTrue();
            return new RunResult(process.exitValue(), output);
        }
    }

    private static String readLossyUtf8(Path file) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file), decoder))) {
            return reader.lines().collect(Collectors.joining("\n"));
        }
    }

    private Path buildFakeHookJars(Path dir) throws IOException {
        Files.createDirectories(dir);
        compileFakeResidentJar(dir.resolve("ledger-hook-resident.jar"));
        Files.write(dir.resolve("ledger-client-hook.jar"), new byte[0]);
        return dir;
    }

    private void compileFakeResidentJar(Path jarPath) throws IOException {
        String mainClass = "FakeHookResident";
        JavaCompiler compiler = Objects.requireNonNull(
                ToolProvider.getSystemJavaCompiler(), "tests require a JDK with javac");
        Path buildDir = Files.createTempDirectory(tmp, "fake-hook-jar-");
        Path sourceFile = buildDir.resolve(mainClass + ".java");
        Path classFile = buildDir.resolve(mainClass + ".class");
        try {
            Files.writeString(sourceFile, FAKE_RESIDENT_SOURCE, StandardCharsets.UTF_8);
            int status = compiler.run(null, null, null, "-d", buildDir.toString(), sourceFile.toString());
            assertThat(status).as("fake resident jar source compiles").isZero();

            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, mainClass);
            try (OutputStream out = Files.newOutputStream(jarPath);
                    JarOutputStream jar = new JarOutputStream(out, manifest)) {
                jar.putNextEntry(new JarEntry(mainClass + ".class"));
                jar.write(Files.readAllBytes(classFile));
                jar.closeEntry();
            }
        } finally {
            Files.deleteIfExists(classFile);
            Files.deleteIfExists(sourceFile);
            Files.deleteIfExists(buildDir);
        }
    }

    private static Path deployScript(String fileName) {
        Path deployDir = Path.of(Objects.requireNonNull(
                System.getProperty("ledger.deploy.dir"), "ledger.deploy.dir is set by the test task"));
        return deployDir.resolve(fileName);
    }

    private static Path requirePosixShell() {
        Assumptions.assumeTrue(HostShells.hasPosixShell(), "needs /bin/sh");
        return HostShells.findPosixShell().orElseThrow();
    }

    private static Path requireCmdExe() {
        Assumptions.assumeTrue(HostShells.hasCmdExe(), "needs cmd.exe");
        return HostShells.findCmdExe().orElseThrow();
    }

    private static Path javaExecutable() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        for (String name : List.of("java.exe", "java")) {
            Path candidate = bin.resolve(name);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot locate java executable under " + bin);
    }
}
