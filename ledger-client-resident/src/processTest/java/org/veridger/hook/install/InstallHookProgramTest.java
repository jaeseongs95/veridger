// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.TestWorkspace;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;

/** The word {@code install-hook} of the built resident program, started as the scripts of {@code deploy/} start it. */
@VeridgerKind("CLI")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class InstallHookProgramTest {

    private static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", "java");
    /** The two jars of the hook beside each other, as a release has them. */
    private static final Path JARS = Path.of(System.getProperty("ledger.hook.jar")).getParent();

    /** The name of a folder that is not ASCII, and that this system can give to a program as an argument. */
    private static final String NOT_ASCII = Stream.of("빈 폴더", "dossier privé")
            .filter(Charset.forName(System.getProperty("sun.jnu.encoding")).newEncoder()::canEncode).findFirst().orElseThrow();

    /** Its end waits for the files of the ended resident program, which Windows can keep locked for a moment. */
    private final TestWorkspace workspace = new TestWorkspace();

    private Path temp;
    private Path home;

    private record Result(int exit, String out, String err) {}

    @BeforeEach
    void makeTheHome() throws IOException {
        temp = workspace.work();
        home = Files.createDirectory(workspace.home()).toRealPath();
    }

    @AfterEach
    void endTheProgramAndDeleteTheFiles() throws IOException {
        workspace.close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1646")
    @Test
    @DisplayName("install-hook of the built program prints its usage on the standard output and its log and its refusals on the standard error, and changes nothing when the jars are not there")
    void theAnswerAndTheLogAreApart() throws Exception {
        Result help = installHook(Map.of("LOGGING_LEVEL_ROOT", "DEBUG"), "--help");
        assertThat(help.exit()).as(help.err()).isZero();
        assertThat(help.out().strip()).isEqualTo(HookInstallOptions.USAGE);
        assertThat(help.err()).contains("DEBUG");

        Path empty = Files.createDirectory(temp.resolve(NOT_ASCII));
        Result refused = installHook(Map.of(), "--jars=" + empty);
        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.out()).isEmpty();
        assertThat(refused.err()).contains("install-hook: " + HookInstallWorkflow.HOOK_JAR_NAME + " not found in " + empty);
        // the folder of the jars was opened by a native call on Windows, which the manifest of the jar allows
        assertThat(refused.err()).doesNotContain("restricted method");
        assertThat(home).isEmptyDirectory();
    }

    /**
     * The installation without a start at login takes away the one that the account has, so this runs only on the account of a CI
     * job, which nobody uses.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1647")
    @Test
    @EnabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = "it takes away the start at login of the account")
    @ResourceLock(RealSchedulerProcessTest.START_AT_LOGIN)
    @DisplayName("install-hook of the built program installs the built jars for the three hosts, starts the resident program and verifies a signed call of each host")
    void theBuiltJarsAreInstalled() throws Exception {
        Path data = home.resolve("data");
        Result installed = installHook(Map.of(), "--jars=" + JARS, "--no-autostart", "--no-cli");
        Path jar;
        try (var tags = Files.list(data.resolve("veridger-hook"))) {
            jar = tags.toList().getFirst().resolve(HookInstallWorkflow.HOOK_JAR_NAME);
        }
        try {
            assertThat(installed.exit()).as(installed.toString()).isZero();
            assertThat(installed.out()).contains("install-hook: verified (" + jar + ").");
            assertThat(home.resolve(".claude/settings.json")).content().contains(HookInstallWorkflow.HOOK_JAR_NAME);
            assertThat(home.resolve(".codex/hooks.json")).content().contains(HookInstallWorkflow.HOOK_JAR_NAME);
            assertThat(home.resolve(".gemini/config/hooks.json")).content().contains(HookInstallWorkflow.HOOK_JAR_NAME);
        } finally {
            assertThat(run(Map.of(), jar, "stop").exit()).isZero();
        }
    }

    private Result installHook(Map<String, String> variables, String... options) throws IOException, InterruptedException {
        List<String> words = new ArrayList<>(List.of(HookInstallCommand.COMMAND));
        words.addAll(Arrays.asList(options));
        return run(variables, JARS.resolve(HookInstallWorkflow.RESIDENT_JAR_NAME), words.toArray(String[]::new));
    }

    /**
     * Runs a jar whose account has the home folder of the test, for the processes that it starts too. The code page of the computer is
     * not UTF-8; the output goes to no terminal, so it is UTF-8 all the same.
     */
    private Result run(Map<String, String> variables, Path jar, String... words) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(JAVA.toString(), "-Dstdout.encoding=windows-949",
                "-Dstderr.encoding=windows-949", "-jar", jar.toString()));
        command.addAll(Arrays.asList(words));
        Path out = Files.createTempFile(temp, "out", ".txt");
        Path err = Files.createTempFile(temp, "err", ".txt");
        ProcessBuilder builder = new ProcessBuilder(command).directory(temp.toFile()).redirectOutput(out.toFile())
                .redirectError(err.toFile());
        Map<String, String> environment = builder.environment();
        ChildEnvironment.remove(environment, ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(environment, "JAVA_TOOL_OPTIONS", "\"-Duser.home=" + home + "\"");
        ChildEnvironment.put(environment, "HOME", home.toString());
        ChildEnvironment.put(environment, "USERPROFILE", home.toString());
        ChildEnvironment.put(environment, "LOCALAPPDATA", home.resolve("local").toString());
        ChildEnvironment.put(environment, "XDG_DATA_HOME", home.resolve("data").toString());
        ChildEnvironment.put(environment, "XDG_CONFIG_HOME", home.resolve("config").toString());
        ChildEnvironment.put(environment, "LEDGER_HOOK_KEY_DIR", home.resolve("keys").toString());
        ChildEnvironment.putAll(environment, variables);
        Process process = builder.start();
        int exit;
        try {
            process.getOutputStream().close();
            exit = process.waitFor();
        } finally {
            // an install may leave the resident program running; a run that is given up is ended with all it started
            ChildProcesses.endIfRunning(process);
        }
        return new Result(exit, Files.readString(out), Files.readString(err));
    }
}
