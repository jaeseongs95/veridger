// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.StateFolder;
import tools.jackson.databind.JsonNode;

/**
 * Tests that start the light client of the staged plugin folder, the way a host does, with the resident program next to it. What
 * the hook answers is tested in process ({@link HookFixture}); these tests check what needs the real processes: that the bytes of
 * the answers are the same through both of them, the start path and the startup lock between processes. The deadlines of a host
 * call are tested on the clock of the test in {@code HookCallTimingTest} of the client module (HTD), the start and the stop of the
 * program in {@link ResidentProgramTest}.
 */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class JarProcessTest {

    private static final JsonNode KOREAN_INPUT =
            Json.tree(Map.of("note", "한글 😀 é", "n", 9007199254740991L));

    /** A default charset and a locale of the JVM that differ from the ones of the hook wherever a default could slip in. */
    private static final List<String> NON_DEFAULT_JVM = List.of(
            "-Dfile.encoding=windows-949", "-Dstdout.encoding=windows-949", "-Dstderr.encoding=windows-949",
            "-Dsun.jnu.encoding=windows-949", "-Dstdin.encoding=windows-949", "-Duser.language=tr", "-Duser.country=TR");

    /** How many runs of the client start at once in the tests of concurrent starts. */
    private static final int CONCURRENT_RUNS = 4;

    /** One call of the client: its words and its standard input. */
    private record Call(String name, byte[] stdin, String... words) {}

    /** One call for every channel and exit code that an answer of the hook uses. */
    private static List<Call> calls(byte[] stamped) {
        ClaudeHost claude = new ClaudeHost();
        CodexHost codex = new CodexHost();
        JsonNode reserved = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
        // a ledger tool that the hook does not sign: the program answers it with nothing to change
        String unsigned = "artifact_download_chunk";
        return List.of(
                new Call("a signed call of 1 MB", stamped, "claude"),
                new Call("a refused call", claude.event(claude.toolName("issue_save"), reserved), "claude"),
                new Call("a call with nothing to change", claude.event(claude.toolName(unsigned), Json.of("{}")), "claude"),
                new Call("a call with nothing to say", codex.event(codex.toolName(unsigned), Json.of("{}")), "codex"),
                new Call("malformed input", "{".getBytes(StandardCharsets.UTF_8), "claude"),
                new Call("a wrong word", stamped, "Claude"),
                new Call("the public key", new byte[0], "host-key", claude.server()));
    }

    /** What a run gives, with the attestation token replaced: it differs with every signing time. */
    private static List<Object> channels(Run run) {
        return List.of(run.exit(), run.out().replaceAll("ala5\\.[^\"]+", "<token>"), run.err());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1373")
    @Test
    @DisplayName("HK-014 HK-015 HK-016 HK-050 HK-052 real jar, with another default charset and locale, LC_ALL=C and every logger at DEBUG: a signed call of 1 MB with Korean text, a refused call, calls with nothing to change, malformed input, a wrong word and host-key give the exit code, the stdout and the stderr of the hook in process and not one byte more; the token verifies with the key in the key folder; the log lines are in the log file of the state folder, without the private key")
    void theProcessesGiveTheAnswersOfTheHook(HookJar jar, HookFixture hook) throws IOException {
        ClaudeHost claude = new ClaudeHost();
        JsonNode input = Json.tree(Map.of("body", "한글 😀 é".repeat(80_000), "operationKey", "req-15"));
        byte[] stamped = claude.event(claude.toolName("issue_save"), input);
        assertThat(stamped.length).isGreaterThan(1_000_000);
        // the resident program gets the environment of the client that starts it
        Map<String, String> environment = Map.of("LC_ALL", "C", "LANG", "C", "LOGGING_LEVEL_ROOT", "DEBUG");
        jar.prepareResident(NON_DEFAULT_JVM, environment);

        for (Call call : calls(stamped)) {
            Run run = jar.start(HookJar.JAVA, NON_DEFAULT_JVM, environment, call.stdin(), call.words()).run();
            assertThat(channels(run)).as(call.name()).isEqualTo(channels(hook.run(call.words(), call.stdin())));
        }
        Run signed = jar.run(stamped, "claude");
        Attestations.Stamp stamp = jar.stamp(claude, input, signed);
        assertThat(signed.document()).isEqualTo(claude.allowed(input, stamp.token()));

        String log = Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log"));
        assertThat(log).contains("DEBUG").contains("the hook input is not valid JSON");
        String privateKey = Files.readAllLines(jar.keyDirectory().resolve(Attestations.keyFileName(claude.server()))).get(1);
        assertThat(privateKey).startsWith("private-key=");
        assertThat(log.contains(privateKey.substring("private-key=".length()))).as("the private key is in the log").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1378")
    @Test
    @DisplayName("HK-021 on a JDK older than 25 the JVM refuses the client jar with UnsupportedClassVersionError (69.0), and the call is not answered (needs LEDGER_HOOK_OLDER_JAVA)")
    void olderJdkFailsClearly(HookJar jar) throws IOException {
        // The path of a JDK older than 25 is a property of the build machine, not of the product: the test reads it
        // from the environment of the machine and is skipped (NOT_RUN) where there is none.
        String olderJava = System.getenv("LEDGER_HOOK_OLDER_JAVA");
        Assumptions.assumeTrue(olderJava != null && !olderJava.isBlank(),
                "NOT_RUN: no JDK older than 25 on this host (set LEDGER_HOOK_OLDER_JAVA to its java executable)");
        CodexHost codex = new CodexHost();
        Run run = jar.start(Path.of(olderJava), List.of(), Map.of(), codex.event(codex.toolName("issue_save"), Json.of("{}")), "codex").run();
        assertThat(run.exit()).isNotZero();
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).contains("UnsupportedClassVersionError").containsPattern("class file version 69\\.0");
    }

    /** Starts {@link #CONCURRENT_RUNS} runs of the client with these words at once and returns the result of each. */
    private static List<HookJar.Timed> concurrentRuns(HookJar jar, byte[] stdin, String... words) throws Exception {
        int starts = CONCURRENT_RUNS;
        CyclicBarrier ready = new CyclicBarrier(starts);
        try (var pool = Executors.newFixedThreadPool(starts)) {
            List<Future<HookJar.Timed>> futures = new ArrayList<>();
            for (int i = 0; i < starts; i++) {
                futures.add(pool.submit(() -> {
                    ready.await();
                    return jar.start(stdin, words);
                }));
            }
            List<HookJar.Timed> results = new ArrayList<>();
            for (Future<HookJar.Timed> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1379")
    @Test
    @DisplayName("REM-008 (changed in 15.0.0: four concurrent host calls that find no program start one, on the clock of the test, is HTD-05): four light clients started at once as separate processes, with no resident program running and the address file of an earlier one left behind, its pid taken by another process (the recovery after a restart of the PC), take the start path (the word start) and start exactly one resident program through the startup lock between processes; then 4 concurrent calls are each answered with a valid attested answer by that same program")
    void rem008_concurrentStartsStartOneResidentProgram(HookJar jar) throws Exception {
        CodexHost codex = new CodexHost();
        byte[] stdin = codex.event(codex.toolName("issue_save"), KOREAN_INPUT);
        StateFolder state = StateFolder.locate(jar.home().toString(), jar.keyDirectory().toString());
        Files.createDirectories(state.directory());
        Files.writeString(state.addressFile(), "port=1\npid=" + ProcessHandle.current().pid() + "\nprocessStart=1\nbuild=1-1-1\nsecret="
                + ResidentAddress.newSecret() + "\n");

        for (HookJar.Timed timed : concurrentRuns(jar, new byte[0], "start")) {
            assertThat(timed.run().err()).isEmpty();
            assertThat(timed.run().exit()).isZero();
        }
        List<ResidentAddress> running = Residents.running(jar.home());
        assertThat(running).as("one resident program, found by its address file").hasSize(1);
        assertThat(Residents.startsOf(jar.home())).as("the four clients started one resident program, counted by the start line of its log").isEqualTo(1);

        for (HookJar.Timed timed : concurrentRuns(jar, stdin, "codex")) {
            assertThat(timed.run().err()).isEmpty();
            assertThat(timed.run().exit()).isZero();
            assertThat(timed.run().json().path("hookSpecificOutput").path("updatedInput").path(Json.RESERVED_KEY).isString())
                    .as("a valid attested answer: %s", timed.run().out()).isTrue();
        }
        assertThat(Residents.running(jar.home())).as("the same program answered the calls").isEqualTo(running);
        assertThat(Residents.startsOf(jar.home())).isEqualTo(1);
    }
}
