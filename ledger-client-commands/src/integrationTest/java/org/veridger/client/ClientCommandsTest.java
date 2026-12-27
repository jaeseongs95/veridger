// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.hookclient.CommandRequest;

/** The commands of more than one caller in one program. */
@VeridgerKind("INT")
class ClientCommandsTest {

    @TempDir
    Path directory;

    private CommandRequest convertIn(String folder, String language) {
        return new CommandRequest(List.of("tests-convert", "./" + folder + ".xml", "--out=out.ndjson", "--debug"), directory.resolve(folder).toString(),
                language, Map.of(), Map.of(), "");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10188")
    @Test
    @DisplayName("a command that runs while another one is on its way has its own folder, language and output, and changes nothing for the other one")
    void twoCallsAtOnceKeepWhatIsTheirs() throws Exception {
        for (String folder : List.of("first", "second")) {
            Files.writeString(Files.createDirectories(directory.resolve(folder)).resolve(folder + ".xml"), """
                    <testsuite name="t"><testcase name="a" classname="T"><properties>
                    <property name="veridger.case_id" value="%s-TC-UNIT-0001"/></properties></testcase></testsuite>
                    """.formatted(folder.toUpperCase(Locale.ROOT)));
        }
        CountDownLatch firstSpeaks = new CountDownLatch(1);
        CountDownLatch secondEnded = new CountDownLatch(1);
        RecordingOutput first = new RecordingOutput();
        RecordingOutput second = new RecordingOutput();
        CliOutput held = new CliOutput() {

            @Override
            public void info(String text) {
                firstSpeaks.countDown();
                try {
                    assertThat(secondEnded.await(60, TimeUnit.SECONDS)).as("the second command ends while the first one runs").isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                first.info(text);
            }

            @Override
            public void warn(String text) {
                first.warn(text);
            }
        };

        try (ClientCommands commands = new ClientCommands(new OAuthCallbacks(() -> 0), _ -> Optional.empty(), _ -> { });
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> running = pool.submit(() -> commands.run(convertIn("first", "en"), held));
            assertThat(firstSpeaks.await(60, TimeUnit.SECONDS)).as("%s", first.warnings()).isTrue();
            assertThat(commands.run(convertIn("second", "ko"), second)).isZero();
            secondEnded.countDown();
            assertThat(running.get(60, TimeUnit.SECONDS)).isZero();
        }

        for (String folder : List.of("first", "second")) {
            assertThat(directory.resolve(folder).resolve("out.ndjson")).content().contains(folder.toUpperCase(Locale.ROOT) + "-TC-UNIT-0001");
        }
        assertThat(first.info()).contains("FIRST-TC-UNIT-0001").doesNotContain("SECOND");
        assertThat(second.info()).contains("SECOND-TC-UNIT-0001").doesNotContain("FIRST");
        // both say that --debug has no effect
        assertThat(first.warnings()).singleElement().asString().startsWith("warning: ");
        assertThat(second.warnings()).singleElement().asString().startsWith("경고: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10223")
    @Test
    @DisplayName("java.net.useSystemProxies has no effect on one command, which the command says and goes on")
    void theProxiesOfTheSystemAreToldToHaveNoEffect() throws Exception {
        Files.writeString(directory.resolve("data.bin"), "data");
        RecordingOutput output = new RecordingOutput();

        try (ClientCommands commands = new ClientCommands(new OAuthCallbacks(() -> 0), _ -> Optional.empty(), _ -> { })) {
            assertThat(commands.run(new CommandRequest(List.of("attachments-prepare", "data.bin"), directory.toString(), "en", Map.of(),
                    Map.of("java.net.useSystemProxies", "true"), ""), output)).isZero();
        }

        assertThat(output.warnings()).singleElement().asString().startsWith("warning: the option -Djava.net.useSystemProxies has no effect");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10289")
    @Test
    @DisplayName("the certificates and the proxy that a caller gives start no other application: every command runs on the one that was made at the start")
    void connectionsOfACallerStartNoOtherApplication() throws Exception {
        Files.writeString(directory.resolve("data.bin"), "data");
        AtomicInteger applications = new AtomicInteger();

        try (ClientCommands commands = new ClientCommands(new OAuthCallbacks(() -> 0), _ -> Optional.empty(),
                _ -> applications.incrementAndGet())) {
            for (Map<String, String> given : List.of(Map.<String, String>of(), Map.of("https.proxyHost", "proxy.example"),
                    Map.of("javax.net.ssl.trustStoreType", "PKCS12"))) {
                RecordingOutput output = new RecordingOutput();
                assertThat(commands.run(new CommandRequest(List.of("attachments-prepare", "data.bin"), directory.toString(), "en",
                        Map.of(), given, ""), output)).as("%s: %s", given, output.warnings()).isZero();
            }
        }

        assertThat(applications).hasValue(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10320")
    @Test
    @DisplayName("a settings file that is missing or is no YAML refuses the command: the message names what is missing and shows nothing of the content, and the command does not run")
    void settingsFilesThatCannotBeRead() throws Exception {
        Files.writeString(directory.resolve("data.bin"), "data");
        Files.writeString(directory.resolve("broken.yaml"), "ledger.mcp.token: \"the-secret\n  - [");

        try (ClientCommands commands = new ClientCommands(new OAuthCallbacks(() -> 0), _ -> Optional.empty(), _ -> { })) {
            for (String file : List.of("absent.yaml", "broken.yaml")) {
                RecordingOutput output = new RecordingOutput();
                assertThat(commands.run(new CommandRequest(List.of("attachments-prepare", "data.bin", "--spring.config.location=" + file),
                        directory.toString(), "en", Map.of(), Map.of(), ""), output)).as(file).isEqualTo(1);
                assertThat(output.info()).as(file).isEmpty();
                assertThat(output.warnings()).singleElement().asString().startsWith("The settings files of this command cannot be read: ")
                        .doesNotContain("the-secret").satisfies(text -> assertThat(text.contains("absent.yaml"))
                                .isEqualTo("absent.yaml".equals(file)));
            }
        }
    }
}
