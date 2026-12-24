// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-052: the hook logs with SLF4J (Spring Boot's Logback), to stderr and from the level WARN on, so a call that goes well
 * leaves stderr empty (HK-016) and a log line, when the level asks for it, never lands on stdout, which is the answer to
 * the host. That malformed input at the default level leaves nothing but the answer of HK-008 on stderr is tested by
 * {@code JarProcessTest.malformedThroughTheJar}.
 */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class LoggingTest {

    private static final byte[] MALFORMED = "{".getBytes(StandardCharsets.UTF_8);

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1380")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-052 (changed by the user decision of 2026-11-22) resident program at the DEBUG level of the hook's loggers (LOGGING_LEVEL_ORG_VERIDGER_HOOK): the log line of malformed input is in the log file of the state folder, and the answer, the stdout, the stderr and the exit code of the call are exactly those of HK-008: a log line reaches neither stdout nor stderr of a call")
    void debugLineGoesToTheLogFile(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident(Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK", "DEBUG"));
        Run run = jar.start(HookJar.JAVA, List.of(), Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK", "DEBUG"), MALFORMED,
                host.client().argument()).run();
        HostScenario.Malformed expected = host.malformedInput();
        assertThat(run.exit()).as("exit code").isEqualTo(expected.exit());
        assertThat(run.document()).as("stdout").isEqualTo(expected.stdout());
        assertThat(run.err()).as("stderr").isEqualTo(expected.stderr()).doesNotContain("DEBUG");
        String log = Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log"));
        assertThat(log).contains("DEBUG").contains("the hook input is not valid JSON");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1381")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-052 stdin that cannot be read: exit 2 and nothing written to the host's streams (the failure is logged at ERROR, not printed)")
    void unreadableStdinIsExitTwo(HostScenario host, HookFixture fixture) {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("stdin is gone");
            }
        };
        Run run = fixture.run(new String[] {host.client().argument()}, broken);
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.stderr()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1466")
    @Test
    @DisplayName("HK-052 a level variable whose value is not a log level (LOGGING_LEVEL_ORG_VERIDGER_HOOK=VERBOSE) stops the start of the resident program: the word start fails, and the log file of the state folder names the variable, its value and the accepted levels")
    void invalidLevelStopsTheStart(HookJar jar) throws IOException {
        Run started = jar.startResident(Map.of("LOGGING_LEVEL_ORG_VERIDGER_HOOK", "VERBOSE"));

        assertThat(started.exit()).as("exit code of the word start").isNotZero();
        String log = Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log"));
        assertThat(log).contains("LOGGING_LEVEL_ORG_VERIDGER_HOOK").contains("'VERBOSE'")
                .contains("TRACE, DEBUG, INFO, WARN, ERROR, OFF, ALL");
    }
}
