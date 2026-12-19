// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.veridger.cli.CliHelp;
import org.veridger.migrate1x.tool.ToolCommand;
import org.veridger.testing.ChildJvm;

/**
 * CLH-07: the main method of {@code ledger-migrate-1x}, run in a JVM of its own as {@code java -jar ledger-migrate-1x.jar} runs
 * it, answers a request for help like {@code ledger-cli} does (the same {@link CliHelp}, the bundles of the tool). The
 * installation it would read is a folder of the test that does not exist.
 */
class HelpEntryPointTest {

    @TempDir
    Path tmp;

    private record Run(int exit, List<String> out, String err) {
    }

    private Run run(String... args) throws IOException, InterruptedException {
        ProcessBuilder builder = ChildJvm.of(tmp, Migrate1xApplication.class,
                List.of("-Duser.language=en", "-Duser.country=", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-Dledger.secrets.home=" + tmp.resolve("no-installation")),
                args);
        Path out = Files.createTempFile(tmp, "out", ".txt");
        Path err = Files.createTempFile(tmp, "err", ".txt");
        Process process = builder.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
        return new Run(process.exitValue(), Files.readAllLines(out, StandardCharsets.UTF_8),
                Files.readString(err, StandardCharsets.UTF_8));
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (var stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    private static List<String> usage(ToolCommand... commands) throws IOException {
        Properties messages = bundle("messages/migrate-1x.properties");
        List<String> lines = new ArrayList<>(List.of(messages.getProperty("usage.header.migrate-1x")));
        for (ToolCommand command : commands) {
            lines.add(messages.getProperty(command.usageKey()));
        }
        return lines;
    }

    @Test
    @DisplayName("CLH-07 ledger-migrate-1x --help prints the usage of the four commands to standard output and ends with exit code 0, stop-1x --help shows its line only, --version names the tool, and a word that is no command is still refused with exit code 2")
    void helpOfTheMigrationTool() throws Exception {
        Run help = run("--help");
        assertThat(help.err()).isEmpty();
        assertThat(help.out()).containsExactlyElementsOf(usage(ToolCommand.values()));
        assertThat(help.exit()).as(String.join("\n", help.out())).isZero();

        Run one = run("stop-1x", "--help");
        assertThat(one.exit()).isZero();
        assertThat(one.out()).containsExactlyElementsOf(usage(ToolCommand.STOP_1X));

        Run version = run("--version");
        assertThat(version.exit()).isZero();
        assertThat(version.out()).containsExactly("ledger-migrate-1x (version unknown: not started from its release jar)");

        Run unknown = run("no-such-command");
        assertThat(unknown.exit()).isEqualTo(2);
        assertThat(String.join("\n", unknown.out()) + unknown.err()).contains("Unknown command.");
    }

    @Test
    @DisplayName("CLH-07 the help of the tool reads the bundles of spring.messages.basename of the tool and lists its four commands")
    void theProgramOfTheTool() throws IOException {
        CliHelp.Program program = Migrate1xApplication.program();

        assertThat(program.name()).isEqualTo("ledger-migrate-1x");
        assertThat(program.basenames())
                .containsExactly(bundle("application.properties").getProperty("spring.messages.basename").split(","));
        assertThat(program.commands()).isEqualTo(List.of(ToolCommand.values()));
    }
}
