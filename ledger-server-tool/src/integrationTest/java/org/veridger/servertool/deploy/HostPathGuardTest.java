// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;

/**
 * CLI-PRN-03 (plan 2, F8): without {@code --root} a file is written at its own path, so a platform whose paths are not paths
 * of this host (a Windows drive path on a host without drives, a path of the root of a Linux file system on a host without
 * one) used to be written below the working directory. The three installer commands refuse it before they read or change
 * anything. Which platform is the foreign one depends on the host the test runs on, and the test asks the file system of the
 * host (is the path absolute?), never the name of the operating system (ARC-033); each host has exactly one foreign platform
 * of the two. Only {@code --check} and commands that cannot change anything are run without a root: a platform that is the
 * platform of the host would otherwise change the real folders of the host.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class HostPathGuardTest {

    private static final String[] LINUX = { "--java=/usr/lib/jvm/java-25/bin/java",
            "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app" };
    private static final String[] WINDOWS = { "--platform=windows", "--home=C:/ProgramData/veridger",
            "--java=C:/Program Files/Java/jdk-25/bin/java.exe", "--jdbc-url=jdbc:postgresql://localhost:5432/ledger",
            "--app-account=ledger_app" };

    @TempDir
    Path tmp;

    private static Outcome run(OpenCli program, String command, String[] options, String... more) {
        List<String> args = new ArrayList<>(List.of(command));
        args.addAll(List.of(options));
        args.addAll(List.of(more));
        return program.run(new RecordingOutput(), args.toArray(String[]::new));
    }

    /** Whether the paths of that platform are absolute paths of the host that runs this test. */
    private static boolean ownsThisHost(DeployLayout layout) {
        return Path.of(layout.etc()).isAbsolute();
    }

    private static void assertRefusedAsAPlatform(Outcome outcome) {
        assertThat(outcome.code()).contains(ServerErrorCode.INVALID_DEPLOY_VALUE);
        assertThat(outcome.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(outcome.refusal().orElseThrow().arguments()).containsExactly(DeployOptions.PLATFORM);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9169")
    @Test
    @DisplayName("CLI-PRN-03 render-deploy --check without a root refuses the platform whose paths are not paths of this host (naming platform, no value) and accepts the platform of the host; with a root both are accepted; nothing is written")
    void renderDeployCheck(OpenCli program) {
        String[][] platforms = { LINUX, WINDOWS };
        DeployLayout[] layouts = { DeployLayout.linux(DeployTestBeans.defaults().instanceName()),
                DeployLayout.windows(DeployTestBeans.defaults().instanceName(), "C:/ProgramData/veridger") };
        int refused = 0;
        for (int index = 0; index < platforms.length; index++) {
            Outcome withoutRoot = run(program, "render-deploy", platforms[index], "--check");
            Outcome withRoot = run(program, "render-deploy", platforms[index], "--check", "--root=" + tmp.resolve("root"));

            if (ownsThisHost(layouts[index])) {
                assertThat(withoutRoot.failure()).as(layouts[index].platform().name()).isNull();
                assertThat(withoutRoot.exitCode()).isZero();
            } else {
                refused++;
                assertRefusedAsAPlatform(withoutRoot);
            }
            assertThat(withRoot.failure()).as("with a root: " + layouts[index].platform().name()).isNull();
        }
        assertThat(refused).as("one of the two platforms is not the platform of this host").isEqualTo(1);
        assertThat(Files.exists(tmp.resolve("root"))).as("--check writes nothing").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9170")
    @Test
    @DisplayName("CLI-PRN-03 prepare-host without a root refuses the platform that is not the platform of the host before it reads or changes anything (the jars do not exist, so nothing could be written either)")
    void prepareHost(OpenCli program) {
        String[][] platforms = { LINUX, WINDOWS };
        DeployLayout[] layouts = { DeployLayout.linux(DeployTestBeans.defaults().instanceName()),
                DeployLayout.windows(DeployTestBeans.defaults().instanceName(), "C:/ProgramData/veridger") };
        for (int index = 0; index < platforms.length; index++) {
            if (ownsThisHost(layouts[index])) {
                continue;
            }
            Outcome prepare = run(program, "prepare-host", platforms[index], "--jars=" + tmp.resolve("no-jars"),
                    "--driver-jar=" + tmp.resolve("no-driver.jar"), "--winsw=" + tmp.resolve("no-winsw.exe"));

            assertRefusedAsAPlatform(prepare);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9723")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_PATHS")
    @DisplayName("render-deploy and prepare-host refuse a path that every other entry point refuses, for each option that takes one, and write nothing")
    void refusesInvalidPaths(String path, OpenCli program) {
        String root = "--root=" + tmp.resolve("root");
        String jars = "--jars=" + tmp.resolve("no-jars");
        String driver = "--driver-jar=" + tmp.resolve("no-driver.jar");
        for (String command : List.of("render-deploy", "prepare-host")) {
            Outcome outcome = run(program, command, WINDOWS, "prepare-host".equals(command)
                    ? new String[] { "--root=" + path, jars, driver, "--winsw=" + tmp.resolve("no-winsw.exe") }
                    : new String[] { "--root=" + path });
            assertThat(outcome.code()).as(command).contains(ServerErrorCode.INVALID_DEPLOY_VALUE);
            assertThat(outcome.refusal().orElseThrow().arguments()).containsExactly(DeployOptions.ROOT);
        }
        for (String[] options : new String[][] {
                { root, "--jars=" + path, driver, "--winsw=" + tmp.resolve("no-winsw.exe") },
                { root, jars, "--driver-jar=" + path, "--winsw=" + tmp.resolve("no-winsw.exe") },
                { root, jars, driver, "--winsw=" + path } }) {
            Outcome outcome = run(program, "prepare-host", WINDOWS, options);
            assertThat(outcome.code()).as(String.join(" ", options)).contains(ErrorCode.INVALID_OPTION_VALUE);
            assertThat(outcome.refusal().orElseThrow().arguments()).containsExactly(path);
        }
        assertThat(tmp.resolve("root")).doesNotExist();
    }
}
