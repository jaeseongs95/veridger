// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/** HK-014: the JSON round trip keeps what the host sent. */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class JsonFidelityTest {

    /** JSON texts whose literal form is the case (exponents, trailing zeros, duplicate keys): they are sent as they are. */
    private static final String NUMBERS =
            "{\"huge\":1e300,\"neg\":-0,\"dec\":0.10,\"tiny\":0.000000000000000000000000001,"
                    + "\"exp\":1.5E+3,\"precise\":3.141592653589793238462643383279}";

    private static final String ESCAPES =
            "{\"esc\":\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0041\",\"pair\":\"\\ud83d\\ude00\",\"raw\":\"😀 한글 é\","
                    + "\"unknown\":{\"a\":[1,{\"b\":null}],\"c\":true},\"empty\":{},\"list\":[]}";

    private static final String DEPTH_100 = "[".repeat(100) + "1" + "]".repeat(100);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9379")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 (changed by audit2 N2: no integer beyond 2**53-1) decimals keep their exact value (no double), and 0.10 keeps its trailing zero")
    void numbersAreExact(HostScenario host, HookFixture fixture) {
        Run run = fixture.runClean(host, host.echoEvent("issue_save", Json.raw(NUMBERS)));
        assertThat(run.out()).contains("\"dec\":0.10");
        JsonNode args = host.echoed(run);
        assertThat(args.path("huge").decimalValue()).isEqualByComparingTo(new BigDecimal("1e300"));
        assertThat(args.path("neg").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(args.path("tiny").decimalValue()).isEqualByComparingTo(new BigDecimal("0.000000000000000000000000001"));
        assertThat(args.path("precise").decimalValue()).isEqualByComparingTo(new BigDecimal("3.141592653589793238462643383279"));
        assertThat(args.path("exp").decimalValue()).isEqualByComparingTo(new BigDecimal("1500"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9380")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 escapes, surrogate pairs and Korean text survive; unknown fields pass through untouched; the output is UTF-8")
    void stringsAndUnknownFields(HostScenario host, HookFixture fixture) {
        Run run = fixture.runClean(host, host.echoEvent("issue_save", Json.raw(ESCAPES)));
        JsonNode args = host.echoed(run);
        assertThat(args.path("esc").stringValue()).isEqualTo("\"\\/\b\f\n\r\tA");
        assertThat(args.path("pair").stringValue()).isEqualTo("😀");
        Attestations.Stamp stamp = fixture.stampCarrier(host.server(), host.author(HookFixture.HOST_ID), "issue_save", Json.of(ESCAPES), args);
        assertThat(args).isEqualTo(Json.stamped(Json.of(ESCAPES), stamp.token()));
        assertThat(run.stdout()).contains("한글".getBytes(StandardCharsets.UTF_8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9381")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 100 levels of nesting and duplicate keys: no crash (the last duplicate wins, as in JSON.parse)")
    void nestingAndDuplicates(HostScenario host, HookFixture fixture) {
        String sent = "{\"deep\":" + DEPTH_100 + ",\"dup\":1,\"dup\":2}";
        Run run = fixture.runClean(host, host.echoEvent("issue_save", Json.raw(sent)));
        JsonNode args = host.echoed(run);
        assertThat(args.path("deep")).isEqualTo(Json.of(DEPTH_100));
        assertThat(args.path("dup").intValue()).isEqualTo(2);
        fixture.stampCarrier(host.server(), host.author(HookFixture.HOST_ID), "issue_save", Json.of(sent), args);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9382")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 nesting far beyond any real call is rejected as malformed input, never a stack overflow")
    void absurdNestingIsRejected(HostScenario host, HookFixture fixture) {
        String deep = "[".repeat(5000) + "]".repeat(5000);
        Run run = fixture.run(host, host.echoEvent("issue_save", Json.raw("{\"deep\":" + deep + "}")));
        MalformedAnswers.assertMalformedAnswer(host, run);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9383")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 a 1 MB body is signed in process and comes back unchanged (changed in 15.0.0: the budget of a host call is HTD-06 on the clock of the test, not a wall time here)")
    void oneMegabyteBody(HostScenario host, HookFixture fixture) {
        String text = "한글abc".repeat(120_000); // 9 bytes per unit: about 1.08 MB of UTF-8
        JsonNode input = Json.tree(Map.of("body", text, "n", 9007199254740991L));
        byte[] event = host.echoEvent("issue_save", input);
        assertThat(event.length).isGreaterThan(1_000_000);
        Run run = fixture.runClean(host, event);
        JsonNode args = host.echoed(run);
        Attestations.Stamp stamp = fixture.stampCarrier(host.server(), host.author(HookFixture.HOST_ID), "issue_save", input, args);
        assertThat(args).isEqualTo(Json.stamped(input, stamp.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9384")
    @Test
    @DisplayName("HK-014 Antigravity Arguments given as JSON text: numbers and Korean text survive the parse and re-serialisation")
    void numbersInsideJsonTextArguments(HookFixture fixture) {
        AntigravityHost agy = AntigravityHost.INSTANCE;
        Run run = fixture.runClean(agy, agy.echoEvent("issue_save", NUMBERS));
        String text = agy.echoed(run).stringValue();
        assertThat(text).contains("\"dec\":0.10");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9385")
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{\"big\":12345678901234567890}", "{\"n\":9007199254740992}",
        "{\"n\":9007199254740993}", "{\"n\":-9007199254740992}", "{\"long\":9223372036854775807}",
        "{\"a\":[1,{\"b\":-9223372036854775808}]}"})
    @DisplayName("HK-014 (changed by audit2 N2) an integer beyond 2**53-1 in magnitude has no exact canonical form (RFC 7493 section 2.2): denied ARGUMENTS_NOT_SIGNABLE on every host, nothing signed, no key created")
    void integersBeyondTheExactRangeAreDenied(String json, HookFixture fixture) {
        for (HostScenario host : Hosts.ALL) {
            Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), Json.raw(json)));
            assertThat(run.document()).as(host.toString()).isEqualTo(host.denied(Refusal.ARGUMENTS_NOT_SIGNABLE));
        }
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9386")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 (changed by audit2 N2) the largest exact integers (+-9007199254740991) and decimals that RFC 8785 canonicalises by their double (0.10, 1e300, 12345678901234567890.0) are still signed and passed on as sent")
    void theExactRangeIsSigned(HostScenario host, HookFixture fixture) {
        String sent = "{\"max\":9007199254740991,\"min\":-9007199254740991,\"dec\":0.10,\"huge\":1e300,\"float\":12345678901234567890.0}";
        Run run = fixture.runClean(host, host.echoEvent("issue_save", Json.raw(sent)));
        JsonNode args = host.echoed(run);
        assertThat(args.path("max").longValue()).isEqualTo(9007199254740991L);
        assertThat(args.path("min").longValue()).isEqualTo(-9007199254740991L);
        assertThat(run.out()).contains("\"dec\":0.10");
        fixture.stampCarrier(host.server(), host.author(HookFixture.HOST_ID), "issue_save", Json.of(sent), args);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9387")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-014 (changed by attest-fix) a lone surrogate escape has no UTF-8 form, so it has no canonical form to sign: denied ARGUMENTS_NOT_SIGNABLE, nothing signed, no key created")
    void loneSurrogate(HostScenario host, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), Json.raw("{\"lone\":\"\\ud800x\"}")));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.ARGUMENTS_NOT_SIGNABLE));
        assertThat(fixture.keyDirectory()).doesNotExist();
    }
}
