// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * The command line that the entry point of the container image gives to {@code java}. The script runs in the shell of this host with
 * a stand-in for {@code java} that prints its arguments one per line, and with the folder of the jars moved to the test folder, which
 * is the working folder. The arguments reach the entry point through a script and not on the command line of the shell: a shell on
 * Windows replaces a file name pattern on the command line it is started with before any script runs.
 */
@VeridgerKind("UNIT")
class ContainerEntrypointTest {

    private static final String LIB_DIR = "LIB_DIR=\"/opt/veridger/lib\"";

    @TempDir
    private Path work;

    private static String jar(String component) {
        return "./ledger-" + component + ".jar";
    }

    private List<String> javaArguments(String javaOpts, String... arguments) throws IOException, InterruptedException {
        Path shell = HostShells.findPosixShell().or(() -> HostShells.findOnPath("sh")).orElse(null);
        Assumptions.assumeTrue(shell != null, "no POSIX shell on this host");
        String script = Files.readString(BuildScriptRulesTest.repoRoot().resolve("deploy/docker/entrypoint.sh"));
        assertThat(script).contains(LIB_DIR);
        Files.writeString(work.resolve("entrypoint.sh"), script.replace(LIB_DIR, "LIB_DIR=\".\""));
        for (String component : List.of("mcp-server", "admin-web", "server-tool", "cli")) {
            Files.writeString(work.resolve("ledger-" + component + ".jar"), "jar");
        }
        Path java = Files.writeString(work.resolve("java"), "#!/bin/sh\nprintf '%s\\n' \"$@\"\n");
        assertThat(java.toFile().setExecutable(true) || Files.isExecutable(java)).isTrue();

        assertThat(arguments).as("arguments that single quotes can hold").noneMatch(argument -> argument.contains("'"));
        Files.writeString(work.resolve("start.sh"),
                "set -- '" + String.join("' '", arguments) + "'\n. ./entrypoint.sh\n");
        ProcessBuilder builder = new ProcessBuilder(shell.toString(), "start.sh").directory(work.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "VERIDGER_COMPONENT", "VERIDGER_CLI_STDIN_FILE");
        ChildEnvironment.put(builder.environment(), "PATH", work + File.pathSeparator + System.getenv("PATH"));
        ChildEnvironment.put(builder.environment(), "JAVA_OPTS", javaOpts);
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder);
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).as(output).isZero();
            return output.lines().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7008")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("Each word of JAVA_OPTS is one argument between the defaults and -jar, whatever white space separates the words, and a file name pattern or a quote in it is taken literally")
    void javaOptsAreSplitIntoLiteralWords() throws IOException, InterruptedException {
        assertThat(javaArguments("  -Xmx512m\t-Dfiles=* \n -Dquoted='a -Da=b$HOME  ", "mcp-server"))
                .containsExactly("-Duser.timezone=UTC", "-XX:+ExitOnOutOfMemoryError", "-XX:TieredStopAtLevel=1", "-Xmx512m",
                        "-Dfiles=*", "-Dquoted='a", "-Da=b$HOME", "-jar", jar("mcp-server"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7009")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("Without JAVA_OPTS only the defaults of the component come before -jar, and the arguments of the program stay whole")
    void theArgumentsOfTheProgramStayWhole() throws IOException, InterruptedException {
        assertThat(javaArguments("", "cli", "mcp-check", "--name=two words", "*"))
                .containsExactly("-Duser.timezone=UTC", "-XX:TieredStopAtLevel=1", "-Duser.home=/tmp/veridger-cli",
                        "-jar", jar("cli"),
                        "mcp-check", "--name=two words", "*");
        assertThat(javaArguments("", "server-tool", "migrate", "--stdin"))
                .containsExactly("-Duser.timezone=UTC", "-XX:TieredStopAtLevel=1", "-jar", jar("server-tool"), "migrate",
                        "--stdin");
        assertThat(javaArguments("   ", "admin-web")).containsExactly("-Duser.timezone=UTC", "-XX:+ExitOnOutOfMemoryError",
                "-XX:TieredStopAtLevel=1", "-jar", jar("admin-web"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWF23")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("A component that the image holds extracted starts from that copy with its AOT cache, whose refusal goes to the "
            + "standard error, and JAVA_OPTS comes after it; one without a cache starts from the copy alone")
    void anExtractedComponentStartsWithItsCache() throws IOException, InterruptedException {
        Path run = Files.createDirectories(work.resolve("run/admin-web"));
        Files.writeString(run.resolve("ledger-admin-web.jar"), "jar");
        List<String> withoutCache = javaArguments("", "admin-web");
        Files.writeString(run.resolve("app.aot"), "cache");

        assertThat(withoutCache).containsExactly("-Duser.timezone=UTC", "-XX:+ExitOnOutOfMemoryError", "-XX:TieredStopAtLevel=1",
                "-jar", "./run/admin-web/ledger-admin-web.jar");
        assertThat(javaArguments("-Xmx1g", "admin-web")).containsExactly("-Duser.timezone=UTC", "-XX:+ExitOnOutOfMemoryError",
                "-XX:TieredStopAtLevel=1", "-XX:AOTCache=./run/admin-web/app.aot", "-Xlog:disable", "-Xlog:all=warning:stderr",
                "-Xmx1g", "-jar", "./run/admin-web/ledger-admin-web.jar");
    }
}
