// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/** HK-001 to HK-006, HK-009, HK-020: the stamping rules (a token signed with the host key of the PC for the server), identical for the two clients. */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class StampingTest {

    /** The operation key of the nested input: a text of any content, blanks and Korean included. */
    private static final String KEY = "작업 키 1/a.b";

    /** Nested data, Korean text, a {@code __proto__} key, an {@code operationKey} and a deprecated {@code author_id}. */
    private static final JsonNode NESTED_INPUT = Json.of("""
            {"project": "TEST", "nested": {"items": [1, null, false]}, "note": "한글", "__proto__": {"sentinel": true},
             "author_id": "other:declared", "operationKey": "%s"}""".formatted(KEY));

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9430")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#withWriteOps")
    @DisplayName("HK-001 each write tool: _hostAttestation is an ala5 token signed by the host key of the server (client version = the version of the hook build (CMP-04), author <vendor>:<host id>, tool ledger_<op>, operation key = the operationKey argument (empty for whoami), keyId = the key's fingerprint, fixed issue time), every other field unchanged, exactly the host's answer shape")
    void stampsWriteTool(HostScenario host, String op, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(host.toolName(op), NESTED_INPUT));
        Attestations.Stamp stamp = fixture.stamp(host, op, NESTED_INPUT, run);
        assertThat(stamp.claims().author()).isEqualTo(host.author(HookFixture.HOST_ID));
        assertThat(stamp.claims().tool()).isEqualTo("ledger_" + op);
        assertThat(stamp.claims().operationKey()).isEqualTo(Hosts.carriesOperationKey(op) ? KEY : "");
        assertThat(stamp.claims().issuedAt()).isEqualTo(HookFixture.NOW.getEpochSecond());
        assertThat(stamp.token()).startsWith("ala5.");
        assertThat(run.document()).isEqualTo(host.allowed(NESTED_INPUT, stamp.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9431")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-002 an absent author_id is not created")
    void doesNotCreateAuthorId(HostScenario host, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("project", "TEST"));
        Run run = fixture.runClean(host, host.event(host.toolName("whoami"), input));
        Attestations.Stamp stamp = fixture.stamp(host, "whoami", input, run);
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9432")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#withWriteOps")
    @DisplayName("HK-003 an existing author_id (cached connector schema) is kept and never copied into _hostAttestation (no operationKey in it: the claim's key is empty and none is added, OPK-009)")
    void keepsExistingAuthorId(HostScenario host, String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("author_id", "other:declared", "marker", "cached-schema"));
        Run run = fixture.runClean(host, host.event(host.toolName(op), input));
        Attestations.Stamp stamp = fixture.stamp(host, op, input, run);
        assertThat(stamp.claims().author()).isEqualTo(host.author(HookFixture.HOST_ID));
        assertThat(stamp.claims().operationKey()).isEmpty();
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

    /** A text in the form of a token (nine parts, the format prefix); it is a forgery attempt like any other value. */
    private static final String TOKEN_LOOKALIKE = "ala5.MTUuMC4w.Y2xhdWRlOnBhcmVudA.bGVkZ2VyX3NhdmU.cmVxLTE."
            + "0".repeat(64) + ".1794387600." + "1".repeat(64) + "." + "A".repeat(86);

    /** Reserved values: every JSON type, the value the hook would write itself, a token-like text and another id. */
    static Stream<Arguments> reservedValues() {
        return Hosts.ALL.stream().flatMap(host -> Stream.of(
                        Json.of("null"), Json.text(""), Json.of("false"), Json.of("0"), Json.of("{}"), Json.of("[]"),
                        Json.text(host.author(HookFixture.HOST_ID)), Json.text("other:forged"), Json.text(TOKEN_LOOKALIKE))
                .flatMap(value -> Hosts.WRITE_OPS.stream()
                        .map(op -> Arguments.argumentSet(host + " " + op + " " + value, host, op, value))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9433")
    @ParameterizedTest
    @MethodSource("reservedValues")
    @DisplayName("HK-004 a model-supplied _hostAttestation of any value (token look-alikes included) is denied as reserved, nothing is rewritten or signed, no key is created")
    void deniesReservedKey(HostScenario host, String op, JsonNode value, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, value));
        Run run = fixture.runClean(host, host.event(host.toolName(op), input));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.RESERVED_FIELD));
        assertThat(run.out()).contains("reserved").doesNotContain("updatedInput").doesNotContain("overwrite")
                .doesNotContain("ala5");
        assertThat(fixture.keyDirectory()).as("no key folder, so no key was created").doesNotExist();
    }

    static final List<JsonNode> INVALID_IDS = List.of(
            Json.of("null"), Json.text(""), Json.of("3"), Json.of("{}"), Json.of("[]"), Json.of("true"),
            Json.text("x".repeat(129)), Json.text("white space"), Json.text(" "), Json.text("other:id"), Json.text("bad:id"),
            Json.text("x\n"), Json.text("x\r\n"), Json.text("x\r"), Json.text("한글"), Json.text("a/b"));

    static Stream<Arguments> invalidIds() {
        return Hosts.cross(INVALID_IDS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9434")
    @ParameterizedTest
    @MethodSource("invalidIds")
    @DisplayName("HK-005 an invalid host id is denied, with no fallback to an agent id or author_id")
    void deniesInvalidHostId(HostScenario host, JsonNode hostId, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("author_id", host.author("fallback")));
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), input, hostId));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.HOST_ID_INVALID));
        assertThat(run.out()).doesNotContain("fallback").doesNotContain("child-");
        assertThat(fixture.keyDirectory()).as("nothing was signed, so no key was created").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9435")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-005 a missing host id is denied, with no fallback to an agent id")
    void deniesMissingHostId(HostScenario host, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(host.toolName("whoami"), Json.of("{}"), null));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.HOST_ID_INVALID));
        assertThat(run.out()).doesNotContain("child-");
        assertThat(fixture.keyDirectory()).as("nothing was signed, so no key was created").doesNotExist();
    }

    static Stream<Arguments> validIds() {
        return Hosts.cross(List.of("x", "a._-Z9", "x".repeat(128)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9436")
    @ParameterizedTest
    @MethodSource("validIds")
    @DisplayName("HK-006 ids of 1 char, the full character set and 128 chars are used as they are")
    void acceptsValidIds(HostScenario host, String id, HookFixture fixture) {
        JsonNode input = Json.of("{}");
        Run run = fixture.runClean(host, host.event(host.toolName("whoami"), input, Json.text(id)));
        Attestations.Stamp stamp = fixture.stamp(host, id, "whoami", input, run);
        assertThat(stamp.claims().author()).isEqualTo(host.author(id));
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

    /** Two ids one after the other, the second equal to the first or not. */
    static Stream<Arguments> idSequences() {
        return Hosts.ALL.stream().flatMap(host -> Stream.of(
                Arguments.argumentSet(host + " A then B", host, "parent-A", "parent-B"),
                Arguments.argumentSet(host + " B then A", host, "parent-B", "parent-A"),
                Arguments.argumentSet(host + " A then A", host, "parent-A", "parent-A")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9437")
    @ParameterizedTest
    @MethodSource("idSequences")
    @DisplayName("HK-009 each invocation uses the id it is given (A, B, A), no state between runs")
    void keepsNoStateBetweenRuns(HostScenario host, String first, String second, HookFixture fixture) {
        JsonNode input = Json.of("{}");
        fixture.runClean(host, host.event(host.toolName("issue_save"), input, Json.text(first)));
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), input, Json.text(second)));
        Attestations.Stamp stamp = fixture.stamp(host, second, "issue_save", input, run);
        assertThat(stamp.claims().author()).isEqualTo(host.author(second));
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

    static Stream<Arguments> vendorPrefixes() {
        return Stream.of(
                Arguments.of(Hosts.ALL.get(0), "claude"),
                Arguments.of(Hosts.ALL.get(1), "codex"),
                Arguments.of(Hosts.ALL.get(2), "gemini"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9438")
    @ParameterizedTest
    @MethodSource("vendorPrefixes")
    @DisplayName("HK-020 the vendor prefix of the stamped author follows the client enum (claude:, codex:, gemini:)")
    void vendorPrefixFollowsClient(HostScenario host, String prefix, HookFixture fixture) {
        JsonNode input = Json.of("{}");
        Run run = fixture.runClean(host, host.event(host.toolName("whoami"), input));
        Attestations.Stamp stamp = fixture.stamp(host, "whoami", input, run);
        assertThat(stamp.claims().author()).isEqualTo(prefix + ":" + HookFixture.HOST_ID);
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));
    }

}
