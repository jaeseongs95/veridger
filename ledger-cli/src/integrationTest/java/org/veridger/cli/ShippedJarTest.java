// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;

/** CLI-002: what {@code ledger-cli.jar} packs and how its applications start. */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, ProgramExtension.class, EnglishMessages.class })
class ShippedJarTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9075")
    @Test
    @DisplayName("CLI-002 the application is web-less: no web application type, no server port, the shipped jar packs no servlet, Tomcat or reactive classes, context closed on exit; a start with a refused line prints the usage of its command")
    void cli002_applicationIsWebLess(Program program, CapturedOutput captured) throws IOException {
        for (CliCommand command : List.of(CliCommand.MCP_CHECK, CliCommand.SECRET_SET)) {
            Outcome result = program.run(tmp.resolve("secrets"), new RecordingOutput(), command.cliName(), "one", "too-many");

            assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(captured.getAll()).contains(Bundles.ENGLISH.load().getProperty(command.usageKey()));
            var context = Objects.requireNonNull(result.context());
            assertThat(context.getEnvironment().getProperty("spring.main.web-application-type")).isEqualTo("none");
            assertThat(context.getEnvironment().getProperty("local.server.port")).isNull();
            assertThat(context.getClass().getName()).doesNotContain("Web");
            assertThat(context.isActive()).isFalse();
        }
        // The jar, not the class path of this test JVM: the integration tests add Tomcat for the test MCP server of mcp-check.
        assertThat(classesOfTheShippedJar())
                .contains("BOOT-INF/classes/org/veridger/cli/LedgerCliApplication.class",
                        "org/springframework/boot/SpringApplication.class")
                .doesNotContain("jakarta/servlet/Servlet.class", "org/apache/catalina/startup/Tomcat.class",
                        "org/springframework/web/reactive/DispatcherHandler.class");
    }

    /** The entries of the shipped command line jar and of every library it packs below BOOT-INF/lib. */
    private static Set<String> classesOfTheShippedJar() throws IOException {
        Path jar = Path.of(Objects.requireNonNull(System.getProperty("ledger.test.cli-jar"),
                "ledger.test.cli-jar is set by the integration test task of ledger-cli"));
        Set<String> names = new HashSet<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (JarEntry entry : Collections.list(file.entries())) {
                names.add(entry.getName());
                if (entry.getName().startsWith("BOOT-INF/lib/") && entry.getName().endsWith(".jar")) {
                    try (JarInputStream library = new JarInputStream(file.getInputStream(entry))) {
                        for (JarEntry packed = library.getNextJarEntry(); packed != null; packed = library.getNextJarEntry()) {
                            names.add(packed.getName());
                        }
                    }
                }
            }
        }
        return names;
    }
}
