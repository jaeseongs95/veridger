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
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.hookclient.ResidentAddress;
import tools.jackson.databind.JsonNode;

/**
 * Tests that start the light client of the staged plugin folder, the way a host does, with the resident program next to it:
 * HK-015, HK-016, HK-017, HK-020, HK-021, REM-008 and the 1 MB body of HK-014. The resident program is a server: the
 * installation starts it (the word {@code start}) and it runs until it is stopped. These tests check what needs the real
 * processes: the bytes of the answers, the start path, the startup lock between processes. No wall time decides them: the
 * deadlines of a host call (when a call gives up, that it does not wait for a ready program, that concurrent calls start one
 * program) are tested on the clock of the test in {@code HookCallTimingTest} of the client module (HTD), and what a cold start
 * costs by {@link ColdStartCostTest}. The wall time of the starts and calls is written to the metrics folder of the build only.
 */
@ExtendWith(HookExtension.class)
class JarProcessTest {

    private static final JsonNode KOREAN_INPUT =
            Json.tree(Map.of("note", "한글 😀 é", "n", 9007199254740991L));

    /** How many runs of the client start at once in the tests of concurrent starts. */
    private static final int CONCURRENT_RUNS = 4;

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Three answers of every host that do not depend on the clock: denied, passed and silent for empty input (no document). */
    static Stream<Arguments> cleanChannelCases() {
        return Hosts.ALL.stream().flatMap(host -> Stream.of(
                Arguments.argumentSet(host + " deny", host,
                        host.event(host.toolName("issue_save"), Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")))),
                        host.denied(Refusal.RESERVED_FIELD).orElse(null)),
                Arguments.argumentSet(host + " pass-through", host,
                        host.event(host.toolName("get").replace("ledger_get", "artifact_download_chunk"), Json.of("{}")),
                        host.untouched().orElse(null)),
                Arguments.argumentSet(host + " empty input", host, new byte[0], null)));
    }

    @ParameterizedTest
    @MethodSource("cleanChannelCases")
    @DisplayName("HK-016 real jar: stdout is at most one line of JSON, stderr is empty, exit 0 (deny, pass-through, empty input)")
    void cleanChannels(HostScenario host, byte[] stdin, @Nullable JsonNode expected, HookJar jar) throws IOException {
        jar.prepareResident();
        Run run = jar.run(stdin, host.client().argument());
        assertThat(run.err()).as("stderr").isEmpty();
        assertThat(run.exit()).as("exit code").isZero();
        assertThat(run.out()).matches("(?s)|[^\\n]*\\n");
        assertThat(run.document()).isEqualTo(Optional.ofNullable(expected));
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-016 real jar: a stamped answer is one line of JSON, stderr is empty, exit 0, and its token verifies with the key in the key folder")
    void stampedChannelsAreClean(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident();
        Run run = jar.run(host.event(host.toolName("issue_save"), KOREAN_INPUT), host.client().argument());
        assertThat(run.err()).as("stderr").isEmpty();
        assertThat(run.exit()).as("exit code").isZero();
        assertThat(run.out()).matches("(?s)[^\\n]*\\n");
        Attestations.Stamp stamp = jar.stamp(host, "issue_save", KOREAN_INPUT, run);
        assertThat(run.document()).isEqualTo(host.allowed(KOREAN_INPUT, stamp.token()));
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-016 real jar: Claude malformed JSON exits 2 with a stderr message and empty stdout; Codex and Antigravity deny on stdout, exit 0")
    void malformedThroughTheJar(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident();
        MalformedAnswers.assertMalformedAnswer(host, jar.run(bytes("{"), host.client().argument()));
    }

    private static final List<String> NON_DEFAULT_JVM = List.of(
            "-Dfile.encoding=windows-949", "-Dstdout.encoding=windows-949", "-Dstderr.encoding=windows-949",
            "-Dsun.jnu.encoding=windows-949", "-Dstdin.encoding=windows-949", "-Duser.language=tr", "-Duser.country=TR");

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-015 with another JVM default charset, locale and LC_ALL=C the output is the same UTF-8 text (the token, which differs with every signing time, is masked)")
    void outputIsUtf8WhateverTheJvmDefaults(HostScenario host, HookJar jar, HookFixture fixture) throws IOException {
        // an own operation key (the hook generates none: the answer carries it unchanged)
        JsonNode input = Json.tree(Map.of("note", "한글 😀 é", "operationKey", "req-15"));
        byte[] stdin = host.echoEvent("issue_save", input);
        // the word start of a client with these defaults starts the resident program, which gets the environment of that
        // client (LC_ALL=C and LANG=C) as a program that a call of it starts would; the call then finds the program ready
        Map<String, String> cLocale = Map.of("LC_ALL", "C", "LANG", "C");
        jar.prepareResident(NON_DEFAULT_JVM, cLocale);
        Run other = jar.start(HookJar.JAVA, NON_DEFAULT_JVM, cLocale, stdin, host.client().argument()).run();
        assertThat(other.err()).as("stderr").isEmpty();
        assertThat(other.exit()).isZero();
        assertThat(other.stdout()).contains(bytes("한글 😀 é"));
        Run baseline = jar.run(stdin, host.client().argument());
        assertThat(baseline.exit()).isZero();
        assertThat(baseline.stdout()).contains(bytes("한글 😀 é"));
        Run inProcess = fixture.runClean(host, stdin);
        assertThat(inProcess.stdout()).contains(bytes("한글 😀 é"));
        assertThat(masked(host, other)).isEqualTo(masked(host, baseline));
        assertThat(masked(host, inProcess)).isEqualTo(masked(host, baseline));
    }

    /** The answer as text with the attestation token replaced: everything else must be identical between runs. */
    private static String masked(HostScenario host, Run run) {
        String token = host.echoed(run).path(Json.RESERVED_KEY).stringValue();
        return run.out().replace(token, "<token>");
    }

    /** The measured time of a run of the client, written to the metrics folder of the build (a metric, never a verdict). */
    private static void record(String name, int number, HookJar.Timed timed, String what) throws IOException {
        String report = "HK-017 " + what + " " + number + ": wall time of the client " + timed.millis() + " ms"
                + " ; client jar " + HookJar.JAR.toFile().length() + " bytes ; "
                + System.getProperty("java.vendor.version");
        Path dir = Path.of(System.getProperty("ledger.hook.metrics"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + "-" + number + ".txt"), report + "\n", StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    @DisplayName("HK-017 recovery start (changed in 15.0.0: when a call that finds no program gives up, and that it is answered at the first look after the program got ready, is HTD-01 and HTD-04 on the clock of the test): when no resident program is running (after a restart of the PC) the start path of the light client (the word start: the path that a call takes when it finds none, with the deadline of the word) starts it, the next call is answered with a valid attestation, the program is left running and logged one start; the wall time of the start is recorded as a metric only")
    void theStartPathStartsTheResidentProgramWhenNoneRuns(int start, HookJar jar) throws IOException {
        CodexHost codex = new CodexHost();
        assertThat(Residents.running(jar.home())).as("nothing runs before the start").isEmpty();
        HookJar.Timed started = jar.start(HookJar.JAVA, List.of(), Map.of(), new byte[0], "start");
        assertThat(started.run().err()).isEmpty();
        assertThat(started.run().exit()).isZero();
        Run run = jar.run(codex.event(codex.toolName("issue_save"), KOREAN_INPUT), "codex");
        assertThat(run.err()).isEmpty();
        Attestations.Stamp stamp = jar.stamp(codex, "issue_save", KOREAN_INPUT, run);
        assertThat(run.document()).isEqualTo(codex.allowed(KOREAN_INPUT, stamp.token()));
        assertThat(Residents.running(jar.home())).as("the resident program is left running").hasSize(1);
        assertThat(Residents.startsOf(jar.home())).as("one program was started").isEqualTo(1);
        record("hk-017-first-start", start, started, "recovery start (resident program started by the start path)");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    @DisplayName("HK-017 calls to the running resident program (changed by the installation starts the program with the word start and it keeps running; changed in 15.0.0: that such a call does not wait is HTD-03 on the clock of the test): a call is the light client and one request to the same program, answered with a valid attestation; the wall time of each call is recorded as a metric only")
    void callsToARunningResidentProgramAreAnswered(int call, HookJar jar) throws IOException {
        CodexHost codex = new CodexHost();
        byte[] stdin = codex.event(codex.toolName("issue_save"), KOREAN_INPUT);
        assertThat(jar.startResident().exit()).as("the program is started the way the installation starts it").isZero();
        ResidentAddress running = Residents.running(jar.home()).getFirst();
        HookJar.Timed timed = jar.start(stdin, "codex");
        assertThat(timed.run().err()).isEmpty();
        Attestations.Stamp stamp = jar.stamp(codex, "issue_save", KOREAN_INPUT, timed.run());
        assertThat(timed.run().document()).isEqualTo(codex.allowed(KOREAN_INPUT, stamp.token()));
        assertThat(Residents.running(jar.home())).as("the same program answered").containsExactly(running);
        record("hk-017-running", call, timed, "call to a running resident program");
    }

    @Test
    @DisplayName("HK-014 a 1 MB body through the real jar is signed and answered by the running program, twice (changed in 15.0.0: that the body is carried within the budget of a host call without a wait is HTD-06 on the clock of the test)")
    void oneMegabyteThroughTheJar(HookJar jar) throws IOException {
        ClaudeHost claude = new ClaudeHost();
        String text = "한글abc".repeat(120_000);
        JsonNode input = Json.tree(Map.of("body", text));
        byte[] stdin = claude.event(claude.toolName("issue_save"), input);
        assertThat(stdin.length).isGreaterThan(1_000_000);
        // the resident program runs (the installation started it)
        assertThat(jar.startResident().exit()).isZero();
        Run run = jar.run(stdin, "claude");
        assertThat(run.err()).isEmpty();
        Attestations.Stamp stamp = jar.stamp(claude, "issue_save", input, run);
        assertThat(run.document()).isEqualTo(claude.allowed(input, stamp.token()));
        // and again
        Run second = jar.run(stdin, "claude");
        assertThat(second.err()).isEmpty();
        assertThat(second.exit()).isZero();
        Attestations.Stamp again = jar.stamp(claude, "issue_save", input, second);
        assertThat(second.document()).isEqualTo(claude.allowed(input, again.token()));
    }

    static Stream<Arguments> invalidArguments() {
        return Stream.of(
                Arguments.argumentSet("Claude", List.of("Claude")),
                Arguments.argumentSet("gemini", List.of("gemini")),
                Arguments.argumentSet("empty", List.of("")),
                Arguments.argumentSet("none", List.of()),
                Arguments.argumentSet("two", List.of("claude", "codex")),
                Arguments.argumentSet("CODEX", List.of("CODEX")),
                Arguments.argumentSet("leading space", List.of(" claude")),
                Arguments.argumentSet("leading space before codex", List.of(" codex")),
                Arguments.argumentSet("host-key without operands", List.of("host-key")),
                Arguments.argumentSet("host-key with two operands", List.of("host-key", "ledger", "claude:a")),
                Arguments.argumentSet("host-key with three operands", List.of("host-key", "ledger", "claude:a", "claude:b")),
                Arguments.argumentSet("the retired session-key command", List.of("session-key", "ledger", "claude:abc")),
                Arguments.argumentSet("client with an operand", List.of("claude", "claude:abc")),
                Arguments.argumentSet("start with an operand", List.of("start", "claude")),
                Arguments.argumentSet("Start", List.of("Start")),
                Arguments.argumentSet("Host-Key", List.of("Host-Key", "ledger")));
    }

    static final String USAGE =
            "usage: java -jar ledger-client-hook.jar <claude|codex|antigravity> | host-key <server>";

    @ParameterizedTest
    @MethodSource("invalidArguments")
    @DisplayName("HK-020 the argument must be exactly claude, codex or antigravity (or host-key with a server): anything else exits 2 with the usage on stderr and nothing on stdout")
    void argumentIsAnEnum(List<String> arguments, HookJar jar, HookFixture fixture) throws IOException {
        jar.prepareResident();
        CodexHost codex = new CodexHost();
        byte[] stdin = codex.event(codex.toolName("issue_save"), Json.of("{}"));
        String[] args = arguments.toArray(String[]::new);
        Run process = jar.run(stdin, args);
        Run inProcess = fixture.run(args, stdin);
        assertThat(List.of(process, inProcess)).allSatisfy(run -> {
            assertThat(run.exit()).isEqualTo(2);
            assertThat(run.stdout()).isEmpty();
            assertThat(run.err()).isEqualTo(USAGE + "\n");
        });
        assertThat(jar.keyDirectory()).as("no key is created for a usage error").doesNotExist();
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-021 java -jar with nothing but the client jar and the resident program next to it (empty working directory, no CLASSPATH) runs on this JDK 25")
    void runsWithOnlyTheJar(HostScenario host, HookJar jar) throws IOException {
        jar.prepareResident();
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(25);
        JsonNode input = Json.of("{}");
        Run run = jar.run(host.event(host.toolName("whoami"), input), host.client().argument());
        assertThat(run.err()).isEmpty();
        Attestations.Stamp stamp = jar.stamp(host, "whoami", input, run);
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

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

    @Test
    @DisplayName("REM-008 ( / BLOCKING-L4; changed by; changed in 15.0.0: four concurrent host calls that find no program start one, on the clock of the test, is HTD-05): four light clients started at once as separate processes, with no resident program running (the recovery after a restart of the PC), take the start path (the word start) and start exactly one resident program through the startup lock between processes; then 4 concurrent calls are each answered with a valid attested answer by that same program")
    void rem008_concurrentStartsStartOneResidentProgram(HookJar jar) throws Exception {
        CodexHost codex = new CodexHost();
        byte[] stdin = codex.event(codex.toolName("issue_save"), KOREAN_INPUT);
        assertThat(Residents.startsOf(jar.home())).as("no resident program before the starts").isZero();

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
