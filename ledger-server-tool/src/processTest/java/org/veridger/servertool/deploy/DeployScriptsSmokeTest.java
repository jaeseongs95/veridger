// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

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
import java.util.ArrayList;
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
import org.veridger.testing.HostShells;

/**
 * Lean bootstrap smoke tests for the shipped thin server installer and host updater scripts
 * ({@code deploy/install.sh}, {@code deploy/install.cmd}, {@code deploy/veridger-updater.sh},
 * {@code deploy/veridger-updater.cmd}). Each test invokes the real script with an available host shell
 * (detected via {@link HostShells}) and a tiny fake {@code ledger-cli.jar} executed by the real JDK JVM
 * to verify the handoff contract without depending on script internals or comments.
 */
@VeridgerKind("CLI")
class DeployScriptsSmokeTest {

    private static final String FAKE_CLI_SOURCE = """
            import java.util.TimeZone;

            public class FakeCli {
                public static void main(String[] args) {
                    System.out.println("FAKE_CLI_USER_TZ=" + System.getProperty("user.timezone", ""));
                    System.out.println("FAKE_CLI_DEFAULT_TZ=" + TimeZone.getDefault().getID());
                    System.out.println("FAKE_CLI_ARG_COUNT=" + args.length);
                    for (String arg : args) {
                        System.out.println("FAKE_CLI_ARG=" + arg);
                    }
                }
            }
            """;

    private static final String ARG_PREFIX = "FAKE_CLI_ARG=";
    private static final String USER_TZ_UTC = "FAKE_CLI_USER_TZ=UTC";
    private static final String REPO = "jaeseongs95/veridger";

    private record RunResult(int exitCode, String output) {
    }

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1509")
    @Test
    @DisplayName("deploy/install.sh --help exits 0 and prints usage mentioning --jars")
    void installShHelpExitsZero() throws Exception {
        Path sh = requirePosixShell();
        RunResult result = runScript(List.of(sh.toString(), script("deploy/install.sh").toString(), "--help"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).containsIgnoringCase("usage").contains("--jars");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1510")
    @Test
    @DisplayName("deploy/install.sh hands off --jars to java -Duser.timezone=UTC -jar ledger-cli.jar install")
    void installShHandsOffToCliInstall() throws Exception {
        Path sh = requirePosixShell();
        Path jarsDir = buildFakeServerJars(tmp.resolve("jars-sh"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                sh.toString(),
                script("deploy/install.sh").toString(),
                "--jars=" + jarsDir,
                "--java=" + javaExe,
                "--non-interactive"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertInstallHandoff(result.output());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1511")
    @Test
    @DisplayName("deploy/install.cmd --help exits 0 and prints usage mentioning --jars")
    void installCmdHelpExitsZero() throws Exception {
        Path cmd = requireCmdExe();
        RunResult result = runScript(List.of(cmd.toString(), "/d", "/c", script("deploy/install.cmd").toString(), "--help"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).containsIgnoringCase("usage").contains("--jars");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1512")
    @Test
    @DisplayName("deploy/install.cmd hands off --jars to java -Duser.timezone=UTC -jar ledger-cli.jar install")
    void installCmdHandsOffToCliInstall() throws Exception {
        Path cmd = requireCmdExe();
        Path jarsDir = buildFakeServerJars(tmp.resolve("jars-cmd"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                cmd.toString(),
                "/d",
                "/c",
                script("deploy/install.cmd").toString(),
                "--jars=" + jarsDir,
                "--java=" + javaExe,
                "--non-interactive"));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertInstallHandoff(result.output());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1513")
    @Test
    @DisplayName("deploy/veridger-updater.sh exits 2 when required arguments are missing")
    void updaterShMissingArgsExitsTwo() throws Exception {
        Path sh = requirePosixShell();
        RunResult result = runScript(List.of(sh.toString(), script("deploy/veridger-updater.sh").toString()));

        assertThat(result.exitCode()).as(result.output()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1514")
    @Test
    @DisplayName("deploy/veridger-updater.sh hands off to ledger-cli.jar host-update apply")
    void updaterShHandsOffToHostUpdateApply() throws Exception {
        Path sh = requirePosixShell();
        Path lib = buildFakeServerJars(tmp.resolve("updater-lib-sh"));
        Path etc = Files.createDirectories(tmp.resolve("updater-etc-sh"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                sh.toString(),
                script("deploy/veridger-updater.sh").toString(),
                "--name=veridger",
                "--lib=" + lib,
                "--etc=" + etc,
                "--mcp-port=8765",
                "--admin-port=8865",
                "--repo=" + REPO,
                "--java=" + javaExe));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertHostUpdateApplyHandoff(result.output());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1515")
    @Test
    @DisplayName("deploy/veridger-updater.cmd exits 2 when required arguments are missing")
    void updaterCmdMissingArgsExitsTwo() throws Exception {
        Path cmd = requireCmdExe();
        RunResult result = runScript(List.of(cmd.toString(), "/d", "/c", script("deploy/veridger-updater.cmd").toString()));

        assertThat(result.exitCode()).as(result.output()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1516")
    @Test
    @DisplayName("deploy/veridger-updater.cmd hands off to ledger-cli.jar host-update apply")
    void updaterCmdHandsOffToHostUpdateApply() throws Exception {
        Path cmd = requireCmdExe();
        Path lib = buildFakeServerJars(tmp.resolve("updater-lib-cmd"));
        Path etc = Files.createDirectories(tmp.resolve("updater-etc-cmd"));
        Path javaExe = javaExecutable();

        RunResult result = runScript(List.of(
                cmd.toString(),
                "/d",
                "/c",
                script("deploy/veridger-updater.cmd").toString(),
                "--name=veridger",
                "--lib=" + lib,
                "--etc=" + etc,
                "--mcp-port=8765",
                "--admin-port=8865",
                "--repo=" + REPO,
                "--java=" + javaExe));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertHostUpdateApplyHandoff(result.output());
    }

    private static void assertInstallHandoff(String output) {
        assertThat(output).contains(USER_TZ_UTC);
        List<String> forwardedArgs = forwardedArgs(output);
        assertThat(forwardedArgs).isNotEmpty();
        assertThat(forwardedArgs.getFirst()).isEqualTo("install");
        assertThat(forwardedArgs).anyMatch(arg -> arg.startsWith("--jars="));
    }

    private static void assertHostUpdateApplyHandoff(String output) {
        assertThat(output).contains(USER_TZ_UTC);
        List<String> forwardedArgs = forwardedArgs(output);
        assertThat(forwardedArgs).startsWith("host-update", "apply");
        assertThat(forwardedArgs).contains(
                "--name=veridger",
                "--mcp-port=8765",
                "--admin-port=8865",
                "--repo=" + REPO,
                "--health-ceiling=600");
        assertThat(forwardedArgs).anyMatch(arg -> arg.startsWith("--lib="));
        assertThat(forwardedArgs).anyMatch(arg -> arg.startsWith("--etc="));
    }

    private static List<String> forwardedArgs(String output) {
        return output.lines()
                .filter(line -> line.startsWith(ARG_PREFIX))
                .map(line -> line.substring(ARG_PREFIX.length()))
                .toList();
    }

    private RunResult runScript(List<String> command) throws IOException, InterruptedException {
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path localAppData = Files.createDirectories(tmp.resolve("local"));
        Path xdgData = Files.createDirectories(tmp.resolve("xdg-data"));
        Path xdgConfig = Files.createDirectories(tmp.resolve("xdg-config"));
        Path tempDir = Files.createDirectories(tmp.resolve("scratch"));
        Path outputFile = Files.createTempFile(tmp, "script-out-", ".log");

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

        Process process = builder.start();
        process.getOutputStream().close();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        String output = readLossyUtf8(outputFile);
        assertThat(finished).as("script finished within timeout; output=%s", output).isTrue();
        return new RunResult(process.exitValue(), output);
    }

    private static String readLossyUtf8(Path file) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file), decoder))) {
            return reader.lines().collect(Collectors.joining("\n"));
        }
    }

    private Path buildFakeServerJars(Path dir) throws IOException {
        Files.createDirectories(dir);
        compileFakeCliJar(dir.resolve("ledger-cli.jar"));
        Files.write(dir.resolve("ledger-mcp-server.jar"), new byte[0]);
        Files.write(dir.resolve("ledger-admin-web.jar"), new byte[0]);
        return dir;
    }

    private void compileFakeCliJar(Path jarPath) throws IOException {
        String mainClass = "FakeCli";
        JavaCompiler compiler = Objects.requireNonNull(
                ToolProvider.getSystemJavaCompiler(), "tests require a JDK with javac");
        Path buildDir = Files.createTempDirectory(tmp, "fake-jar-");
        Path sourceFile = buildDir.resolve(mainClass + ".java");
        Path classFile = buildDir.resolve(mainClass + ".class");
        try {
            Files.writeString(sourceFile, FAKE_CLI_SOURCE, StandardCharsets.UTF_8);
            int status = compiler.run(null, null, null, "-d", buildDir.toString(), sourceFile.toString());
            assertThat(status).as("fake jar source compiles").isZero();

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

    private static Path script(String relativePath) {
        Path root = Path.of(Objects.requireNonNull(
                System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
        return root.resolve(relativePath);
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
        List<Path> candidates = new ArrayList<>();
        candidates.add(bin.resolve("java.exe"));
        candidates.add(bin.resolve("java"));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot locate java executable under " + bin);
    }
}
