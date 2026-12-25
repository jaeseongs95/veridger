// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/** HK-008: broken input. */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class InputErrorTest {

    /** Text that is not one valid JSON document; it cannot be produced by a JSON writer, so it is written out. */
    private static final List<String> MALFORMED = List.of(
            "{", "{\"a\":", "not json", "{} {}", "{\"a\":1,}", "[1,", "'{}'", "{\"a\":NaN}", "{\"a\":01}");

    /** Every text on one host (one JSON reader reads for all), and one text on the others (each answers in its own shape). */
    static Stream<Arguments> malformedTexts() {
        String first = MALFORMED.getFirst();
        return Stream.concat(Hosts.cross(List.of(first)), MALFORMED.stream().skip(1)
                .map(text -> Arguments.argumentSet("claude " + text, new ClaudeHost(), text)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9368")
    @ParameterizedTest
    @MethodSource("malformedTexts")
    @DisplayName("HK-008 malformed JSON: Claude exits 2 with a message on stderr and nothing on stdout; Codex and Antigravity deny explicitly and exit 0")
    void malformedJson(HostScenario host, String stdin, HookFixture fixture) {
        MalformedAnswers.assertMalformedAnswer(host, fixture.run(host, stdin.getBytes(StandardCharsets.UTF_8)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9369")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-008 invalid UTF-8 bytes are malformed input, not a crash")
    void invalidUtf8(HostScenario host, HookFixture fixture) {
        byte[] bytes = {'{', '"', 'a', '"', ':', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
        MalformedAnswers.assertMalformedAnswer(host, fixture.run(host, bytes));
    }

    static Stream<Arguments> blankTexts() {
        return Hosts.cross(List.of("", " ", "\r\n\t "));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9370")
    @ParameterizedTest
    @MethodSource("blankTexts")
    @DisplayName("HK-008 empty or blank stdin: no output, exit 0")
    void emptyStdin(HostScenario host, String stdin, HookFixture fixture) {
        Run run = fixture.runClean(host, stdin.getBytes(StandardCharsets.UTF_8));
        assertThat(run.stdout()).isEmpty();
    }

    static Stream<Arguments> nonObjectArguments() {
        return Hosts.cross(Stream.of("null", "[]", "\"text\"", "7", "true", "1.5").map(Json::of).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9371")
    @ParameterizedTest
    @MethodSource("nonObjectArguments")
    @DisplayName("HK-008 non-object arguments (null, [], \"text\", 7, true, 1.5) of a ledger tool are denied")
    void nonObjectArguments(HostScenario host, JsonNode arguments, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), arguments));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.ARGUMENTS_NOT_OBJECT));
        assertThat(run.out()).contains("object");
    }

    static Stream<Arguments> notEvents() {
        return Hosts.cross(List.of("null", "[]", "7", "\"x\"", "{}"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9372")
    @ParameterizedTest
    @MethodSource("notEvents")
    @DisplayName("HK-008 valid JSON that is not a host event (null, [], 7, \"x\", {}) is not a ledger call: untouched")
    void notAnEvent(HostScenario host, String stdin, HookFixture fixture) {
        Run run = fixture.runClean(host, stdin.getBytes(StandardCharsets.UTF_8));
        assertThat(run.document()).isEqualTo(host.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9373")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-008 a leading UTF-8 byte order mark does not break parsing")
    void byteOrderMark(HostScenario host, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("note", "한글"));
        byte[] json = host.event(host.toolName("whoami"), input);
        byte[] withBom = new byte[json.length + 3];
        System.arraycopy(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, 0, withBom, 0, 3);
        System.arraycopy(json, 0, withBom, 3, json.length);
        Run run = fixture.runClean(host, withBom);
        Attestations.Stamp stamp = fixture.stamp(host, "whoami", input, run);
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }
}
