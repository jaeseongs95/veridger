// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * HK-050: the real {@code main} of the jar, started as a process: the start of Spring Boot writes nothing on stdout (no
 * banner, no startup line, no log line), so the bytes on stdout are the answer to the host and nothing else, and a word of
 * the command line is never a Boot setting.
 */
@ExtendWith(HookExtension.class)
class StartupOutputTest {

    private static final byte[] NOTHING = new byte[0];

    /**
     * A call that the resident program answers and that has nothing to sign (a tool of the ledger that is not a write): the
     * light client answers only a blank input alone (HK-008, HEI-07), so this one goes to the program.
     */
    private static byte[] passThrough(HostScenario host) {
        return host.event(host.toolName("get").replace("ledger_get", "artifact_download_chunk"), Json.of("{}"));
    }

    /** The bytes of the pass-through answer of the host: its document and one line feed, or nothing. */
    private static String passThroughAnswer(HostScenario host) {
        return host.untouched().map(document -> document + "\n").orElse("");
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-050 real main (changed in 14.2.1: a blank input is answered by the light client alone, HK-008 and HEI-07): a call that the resident program answers with nothing to change gives on stdout the pass-through answer of the host and not one byte more (Claude {} and its line feed, Codex and Antigravity nothing), nothing on stderr, exit 0, for each host")
    void onlyTheAnswerOfAPassThroughCall(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident();
        Run run = jar.run(passThrough(host), host.client().argument());
        assertThat(run.out()).as("stdout").isEqualTo(passThroughAnswer(host));
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
    }

    @Test
    @DisplayName("HK-050 real main: host-key prints exactly its three lines and nothing before or after them")
    void hostKeyIsThreeLinesAlone(HookJar jar) throws IOException {
        jar.prepareResident();
        Run run = jar.run(NOTHING, "host-key", "ledger");
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(run.out()).matches("server: ledger\npublic-key: [A-Za-z0-9+/=]+\nfingerprint: [0-9a-f]{64}\n");
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-050 real main: a stamped answer on stdout is one JSON document and its line feed, from the first byte to the last")
    void stdoutIsTheAnswerAlone(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident();
        JsonNode input = Json.of("{\"note\":\"startup\"}");
        Run run = jar.run(host.event(host.toolName("issue_save"), input), host.client().argument());
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        byte[] stdout = run.stdout();
        assertThat(stdout).isNotEmpty();
        assertThat(stdout[0]).as("first byte").isEqualTo((byte) '{');
        assertThat(stdout[stdout.length - 1]).as("last byte").isEqualTo((byte) '\n');
        assertThat(run.out().chars().filter(c -> c == '\n').count()).as("line feeds").isEqualTo(1);
        // the whole of stdout is one JSON document (a banner or a log line in front of it would not parse)
        assertThat(Json.MAPPER.readTree(stdout).isObject()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"--debug", "--trace", "--spring.main.banner-mode=console", "--spring.main.log-startup-info=true",
            "--logging.level.root=DEBUG", "--spring.profiles.active=other"})
    @DisplayName("HK-050 real main: a word that Spring Boot would take as a setting is an unknown word of the hook: usage on stderr, exit 2, nothing on stdout")
    void commandLineWordsAreNeverSettings(String word, HookJar jar) throws IOException {
        jar.prepareResident();
        Run run = jar.run(NOTHING, word);
        assertThat(run.stdout()).as("stdout bytes").isEmpty();
        assertThat(run.err()).isEqualTo(JarProcessTest.USAGE + "\n");
        assertThat(run.exit()).isEqualTo(2);
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-050 real main (changed by the user decision of 2026-11-22, and in 14.2.1 to a call that the resident program answers): with the DEBUG level of Boot's own logging asked for (DEBUG=true, LOGGING_LEVEL_ROOT=DEBUG in the environment of the resident program), stdout and stderr of a pass-through call still hold only the answer (the log goes to the log file of the state folder)")
    void loggingNeverReachesStdout(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident(Map.of("DEBUG", "true", "LOGGING_LEVEL_ROOT", "DEBUG"));
        Run run = jar.start(HookJar.JAVA, List.of(), Map.of("DEBUG", "true", "LOGGING_LEVEL_ROOT", "DEBUG"), passThrough(host),
                host.client().argument()).run();
        assertThat(run.out()).as("stdout").isEqualTo(passThroughAnswer(host));
        assertThat(run.stderr()).as("stderr bytes").isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(java.nio.file.Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log")))
                .as("the log of the resident program").contains("DEBUG");
    }
}
