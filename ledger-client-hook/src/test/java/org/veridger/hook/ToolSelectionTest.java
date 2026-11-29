// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.hook.AntigravityHost.Envelope;
import tools.jackson.databind.JsonNode;

/** HK-007, HK-011, HK-012, HK-013: which calls are stamped and which pass untouched. */
@ExtendWith(HookExtension.class)
class ToolSelectionTest {

    private static final AntigravityHost AGY = AntigravityHost.INSTANCE;
    private static final ClaudeHost CLAUDE = new ClaudeHost();
    private static final String ID = HookFixture.HOST_ID;
    private static final JsonNode EMPTY = Json.of("{}");

    private static final List<String> READ_OPS = List.of(
            "get", "issue", "spec", "task", "criterion", "history", "list", "search", "issues", "specs", "tasks",
            "criteria", "save", "record_fix", "issue_save_extra", "whoami_x", "Issue_save", "ISSUE_SAVE", "xissue_save");
    private static final List<String> OTHER_NAMES = List.of(
            "run_command", "ledger_issue_save", "ledger_get", "mcp__other__read", "mcp__other__save", "mcp__test__other_save", "Bash");

    /** Names the hook must not touch: read tools in the naming of each host, and names of other tools. */
    static Stream<Arguments> untouchedNames() {
        return Hosts.ALL.stream().flatMap(host -> Stream.concat(
                        READ_OPS.stream().map(host::toolName), OTHER_NAMES.stream())
                .map(name -> Arguments.argumentSet(host + " " + name, host, name)));
    }

    @ParameterizedTest
    @MethodSource("untouchedNames")
    @DisplayName("HK-007 read tools, near misses, other tools and unprefixed names are not touched (Claude answers {}, Antigravity stays silent)")
    void leavesOtherToolsAlone(HostScenario host, String name, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, "model:value"));
        Run run = fixture.runClean(host, host.event(name, input, Json.of("null")));
        assertThat(run.document()).isEqualTo(host.untouched());
    }

    static Stream<Arguments> antigravityNames() {
        return Stream.of(
                Arguments.of("mcp:test:ledger_issue_save", "test"), Arguments.of("mcp:test/ledger_issue_save", "test"),
                Arguments.of("mcp:test_ledger_issue_save", "test"), Arguments.of("mcp:ledger_ledger_issue_save", "ledger"),
                Arguments.of("mcp:test:test_ledger_issue_save", "test"), Arguments.of("mcp:my.server/ledger_issue_save", "my.server"),
                Arguments.of("mcp:veridger:ledger_ledger_issue_save", "veridger"),
                Arguments.of("mcp:veridger_ledger_ledger_issue_save", "veridger"),
                Arguments.of("mcp:my_server_ledger_issue_save", "my_server"),
                Arguments.of("mcp:ledger:veridger_ledger_issue_save", "ledger"));
    }

    @ParameterizedTest
    @MethodSource("antigravityNames")
    @DisplayName("HK-011 Antigravity MCP names mcp:<server><:|/|_>[<prefix>_]ledger_issue_save (prefix = server, ledger, or veridger) are stamped, signed with the host key of the server in the name")
    void antigravityNameCandidatesAreStamped(String name, String server, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.event(name, EMPTY));
        Attestations.Stamp stamp = fixture.stampCarrier(server, AGY.author(HookFixture.HOST_ID), "issue_save", EMPTY,
                AGY.stampedPart(run));
        assertThat(stamp.claims().tool()).isEqualTo("ledger_issue_save");
        assertThat(run.document()).isEqualTo(AGY.allowed(EMPTY, stamp.token()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mcp:xledger_issue_save", "mcp:test:ledger_get", "ledger_issue_save", "mcp:ledger_issue_save",
            "mcp:test:other_ledger_issue_save", "mcp:veridger:other_ledger_issue_save", "mcp:a b:ledger_issue_save",
            "mcp::ledger_issue_save", "mcp:test:ledger_save"})
    @DisplayName("HK-011 Antigravity names that are no ledger write tool, name no server, or have an unrecognised prefix are not touched")
    void antigravityOtherNamesAreNotTouched(String name, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.event(name, EMPTY));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    // ---- ATA-021: the five attachment tools ----

    /** (host, a name that is no signed attachment tool: look-alike prefix, no server, another tool, near miss). */
    static Stream<Arguments> otherArtifactNames() {
        return Stream.of(
                Arguments.argumentSet("claude look-alike prefix", new ClaudeHost(), "mcp__ledger__other_artifact_begin"),
                Arguments.argumentSet("claude prefix of another server", new ClaudeHost(), "mcp__a__b_artifact_chunk"),
                Arguments.argumentSet("claude no server", new ClaudeHost(), "mcp__artifact_begin"),
                Arguments.argumentSet("claude another tool", new ClaudeHost(), "mcp__ledger__artifact_delete"),
                Arguments.argumentSet("claude a list tool", new ClaudeHost(), "mcp__ledger__artifact_list"),
                Arguments.argumentSet("claude a suffix", new ClaudeHost(), "mcp__ledger__artifact_begin_extra"),
                Arguments.argumentSet("claude upper case", new ClaudeHost(), "mcp__ledger__artifact_Begin"),
                Arguments.argumentSet("claude hyphenated", new ClaudeHost(), "mcp__ledger__artifact-begin"),
                Arguments.argumentSet("claude codex apps namespace", new ClaudeHost(), "mcp__codex_apps__app_ledger_artifact_begin"),
                Arguments.argumentSet("claude unrelated upstream on portal", new ClaudeHost(), "mcp__veridger__sennard_artifact_begin"),
                Arguments.argumentSet("claude another pseudo server", new ClaudeHost(), "mcp__other__app_ledger_artifact_begin"),
                Arguments.argumentSet("antigravity look-alike prefix", AGY, "mcp:test:other_artifact_begin"),
                Arguments.argumentSet("antigravity unrelated upstream on portal", AGY, "mcp:veridger:sennard_artifact_begin"),
                Arguments.argumentSet("antigravity no server", AGY, "mcp:artifact_begin"),
                Arguments.argumentSet("antigravity another tool", AGY, "mcp:test:artifact_delete"),
                Arguments.argumentSet("antigravity a suffix", AGY, "mcp:test:artifact_finish_extra"));
    }

    @ParameterizedTest
    @MethodSource("otherArtifactNames")
    @DisplayName("HK-011 ATA-021 an attachment tool name with a look-alike server prefix, without a server, with another tool name or a suffix is not touched, even with a reserved key")
    void otherArtifactNamesAreNotTouched(HostScenario host, String name, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(name, Json.tree(Map.of(Json.RESERVED_KEY, "model:value"))));
        assertThat(run.document()).isEqualTo(host.untouched());
    }

    @ParameterizedTest
    @ValueSource(strings = {"other_artifact_begin", "sennard_artifact_begin", "artifact_delete", "artifact_begin_extra", "artifact-begin"})
    @DisplayName("HK-012 ATA-021 call_mcp_tool: a ToolName that is no attachment tool, or has an unrecognised prefix, passes, even with a reserved key")
    void wrapperOtherArtifactToolPasses(String toolName, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope(toolName, Map.of(Json.RESERVED_KEY, Json.of("null")))));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#withArtifactOps")
    @DisplayName("HK-013 ATA-021 an attachment tool: a reserved key is denied in every host")
    void attachmentToolDeniesReservedKey(HostScenario host, String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
        Run run = fixture.runClean(host, host.event(host.toolName(op), input));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.RESERVED_FIELD));
    }

    private static Stream<String> artifactOps() {
        return Hosts.ARTIFACT_OPS.stream();
    }

    @ParameterizedTest
    @MethodSource("artifactOps")
    @DisplayName("HK-012 ATA-021 call_mcp_tool with Arguments as an object: the five attachment tools are stamped for their own name, plain, with ServerName prefix, or with canonical gateway prefix (ledger/veridger), with the host key of the ServerName")
    void wrapperArtifactToolsAreStamped(String op, HookFixture fixture) {
        for (String toolName : List.of(op, "t0001sink_" + op, "ledger_" + op, "veridger_" + op)) {
            Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope(toolName, INPUT)));
            Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), op, INPUT, AGY.echoed(run));
            assertThat(stamp.claims().tool()).as(toolName).isEqualTo(op);
            assertThat(run.document()).as(toolName).isEqualTo(AGY.allowedWrapped(Json.stamped(INPUT, stamp.token())));
        }
    }

    private static Stream<String> writeOps() {
        return Hosts.WRITE_OPS.stream();
    }

    /** The gateway form: the tool name carries the name of its upstream, which is the server segment. */
    private static String gateway(String op) {
        return "mcp__ledger__ledger_ledger_" + op;
    }

    /** The namespace of the Codex Apps, which the hook no longer knows: the name is no ledger tool of any host. */
    private static String formerCodexAppsNamespace(String op) {
        return "mcp__codex_apps__app_ledger_ledger_" + op;
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 gateway name mcp__ledger__ledger_ledger_<op> (prefix = server segment): all ten are stamped")
    void gatewayIsStamped(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("marker", "namespace"));
        Run run = fixture.runClean(CLAUDE, CLAUDE.event(gateway(op), input));
        Attestations.Stamp stamp = fixture.stamp(CLAUDE, op, input, run);
        assertThat(stamp.claims().tool()).isEqualTo("ledger_" + op);
        assertThat(run.document()).isEqualTo(CLAUDE.allowed(input, stamp.token()));
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 gateway name: a reserved key is denied for all ten")
    void gatewayDeniesReservedKey(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
        Run run = fixture.runClean(CLAUDE, CLAUDE.event(gateway(op), input));
        assertThat(run.document()).isEqualTo(CLAUDE.denied(Refusal.RESERVED_FIELD));
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 the former Codex Apps namespace mcp__codex_apps__app_ledger_ledger_<op> is no ledger tool any more: not stamped, even with a reserved key")
    void formerCodexAppsNamespaceIsNotStamped(String op, HookFixture fixture) {
        for (JsonNode input : List.of(Json.tree(Map.of("marker", "codex apps")),
                Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null"))))) {
            Run run = fixture.runClean(CLAUDE, CLAUDE.event(formerCodexAppsNamespace(op), input));
            assertThat(run.document()).isEqualTo(CLAUDE.untouched());
        }
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 the former Codex client is refused as an unknown client, so its Codex Apps calls are never stamped: exit 2, the usage on stderr, nothing on stdout")
    void formerCodexClientStampsNothing(String op, HookFixture fixture) {
        byte[] event = CLAUDE.event(formerCodexAppsNamespace(op), Json.tree(Map.of("marker", "codex apps")));
        Run run = fixture.run(new String[] {"codex"}, event);
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).startsWith("usage: java -jar ledger-client-hook.jar <claude|antigravity>");
        assertThat(run.out()).doesNotContain(Json.RESERVED_KEY);
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 gateway name with mismatched server alias (mcp__veridger__ledger_ledger_<op> and mcp__portal__veridger_ledger_<op>): all write tools are stamped and deny reserved key")
    void gatewayCanonicalPrefixIsStamped(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("marker", "portal"));
        for (String toolName : List.of("mcp__veridger__ledger_ledger_" + op, "mcp__portal__veridger_ledger_" + op)) {
            String server = toolName.split("__")[1];
            Run run = fixture.runClean(CLAUDE, CLAUDE.event(toolName, input));
            Attestations.Stamp stamp = fixture.stampCarrier(server, CLAUDE.author(ID), op, input,
                    CLAUDE.stampedPart(run));
            assertThat(run.document()).as(toolName).isEqualTo(CLAUDE.allowed(input, stamp.token()));

            JsonNode forged = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
            Run denied = fixture.runClean(CLAUDE, CLAUDE.event(toolName, forged));
            assertThat(denied.document()).as(toolName + " reserved key").isEqualTo(CLAUDE.denied(Refusal.RESERVED_FIELD));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mcp__veridger__other_ledger_whoami", "mcp__veridger__other_ledger_issue_save",
            "mcp__veridger__ledger_ledger_get", "mcp__veridger__ledger_ledger_issues"})
    @DisplayName("HK-013 gateway name: unrecognised upstream prefixes and gateway-prefixed read tools are untouched")
    void gatewayUnrecognisedPrefixAndReadToolsUntouched(String name, HookFixture fixture) {
        Run run = fixture.runClean(CLAUDE, CLAUDE.event(name, EMPTY));
        assertThat(run.document()).isEqualTo(CLAUDE.untouched());
    }

    @ParameterizedTest
    @ValueSource(strings = {"get", "history", "search", "issues", "specs"})
    @DisplayName("HK-013 gateway name: read tool names are not handled")
    void gatewayLeavesReadToolsAlone(String op, HookFixture fixture) {
        Run run = fixture.runClean(CLAUDE, CLAUDE.event(gateway(op), EMPTY));
        assertThat(run.document()).isEqualTo(CLAUDE.untouched());
    }

    // ---- HK-012: call_mcp_tool envelope ----

    record Keep(boolean keep) {}

    record Deep(List<Object> keep) {}

    record WrapperInput(String marker, String author_id, Deep nested) {}

    private static final JsonNode INPUT = Json.tree(new WrapperInput(
            "wrapper", "model:declared", new Deep(java.util.Arrays.asList(1, null, false))));

    private static Envelope envelope(String toolName, Object arguments) {
        return new Envelope("t0001sink", toolName, arguments, new Keep(true));
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-012 call_mcp_tool with Arguments as an object: only Arguments is overwritten, still an object, envelope untouched")
    void wrapperObjectArguments(String op, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("t0001sink_ledger_" + op, INPUT)));
        Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), op, INPUT, AGY.echoed(run));
        assertThat(run.document()).isEqualTo(AGY.allowedWrapped(Json.stamped(INPUT, stamp.token())));
    }

    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-012 call_mcp_tool with Arguments as JSON text: only Arguments is overwritten, still JSON text, envelope untouched")
    void wrapperTextArguments(String op, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("t0001sink_ledger_" + op, Json.MAPPER.writeValueAsString(INPUT))));
        JsonNode text = AGY.echoed(run);
        assertThat(text.isString()).as("Arguments stays JSON text").isTrue();
        Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), op, INPUT, Json.of(text.stringValue()));
        assertThat(run.document()).isEqualTo(AGY.allowedWrapped(
                Json.MAPPER.writeValueAsString(Json.stamped(INPUT, stamp.token()))));
    }

    private static final List<JsonNode> RESERVED_VALUES = List.of(
            Json.of("null"), Json.text(""), Json.of("false"), Json.of("{}"), Json.of("[]"), Json.text("gemini:" + ID));

    private static Stream<JsonNode> reservedValues() {
        return RESERVED_VALUES.stream();
    }

    @ParameterizedTest
    @MethodSource("reservedValues")
    @DisplayName("HK-012 call_mcp_tool: a reserved key in Arguments given as an object is denied")
    void wrapperReservedKeyInObject(JsonNode value, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", Map.of(Json.RESERVED_KEY, value))));
        assertThat(run.document()).isEqualTo(AGY.denied(Refusal.RESERVED_FIELD));
    }

    @ParameterizedTest
    @MethodSource("reservedValues")
    @DisplayName("HK-012 call_mcp_tool: a reserved key in Arguments given as JSON text is denied")
    void wrapperReservedKeyInText(JsonNode value, HookFixture fixture) {
        String text = Json.MAPPER.writeValueAsString(Map.of(Json.RESERVED_KEY, value));
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", text)));
        assertThat(run.document()).isEqualTo(AGY.denied(Refusal.RESERVED_FIELD));
    }

    @Test
    @DisplayName("HK-012 call_mcp_tool: a reserved key on the envelope itself is denied")
    void wrapperReservedKeyOnEnvelope(HookFixture fixture) {
        Map<String, Object> envelope = Map.of(
                "ServerName", "s", "ToolName", "ledger_issue_save", "Arguments", EMPTY, Json.RESERVED_KEY, 1);
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope));
        assertThat(run.document()).isEqualTo(AGY.denied(Refusal.RESERVED_FIELD));
    }

    /** Invalid Arguments with the reason the hook must give: not an object, or not JSON text of an object. */
    static Stream<Arguments> invalidArguments() {
        return Stream.of(
                Arguments.argumentSet("null", Json.of("null"), Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("[]", Json.of("[]"), Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("7", Json.of("7"), Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("missing", null, Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("text {", "{", Refusal.ARGUMENTS_NOT_JSON_OBJECT),
                Arguments.argumentSet("text {} {}", "{} {}", Refusal.ARGUMENTS_NOT_JSON_OBJECT),
                Arguments.argumentSet("text \"text\"", "\"text\"", Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("text []", "[]", Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("text null", "null", Refusal.ARGUMENTS_NOT_OBJECT),
                Arguments.argumentSet("text empty", "", Refusal.ARGUMENTS_NOT_OBJECT));
    }

    @ParameterizedTest
    @MethodSource("invalidArguments")
    @DisplayName("HK-012 call_mcp_tool: invalid Arguments (null, [], 7, missing, unparsable or non-object text) are denied")
    void wrapperInvalidArguments(Object arguments, Refusal reason, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", arguments)));
        assertThat(run.document()).isEqualTo(AGY.denied(reason));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ledger_get", "unrelated_save", "ledger_issue_save_extra", "ledger_history", "ledger_save"})
    @DisplayName("HK-012 call_mcp_tool: a ToolName that is no ledger write tool passes, even with a reserved key")
    void wrapperOtherToolPasses(String toolName, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope(toolName, Map.of(Json.RESERVED_KEY, Json.of("null")))));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    /** Envelopes that are not a ledger call: ServerName missing, empty or not text, ToolName not text, not an object. */
    static Stream<Arguments> brokenEnvelopes() {
        return Stream.of(
                Arguments.argumentSet("no ServerName", new Envelope(null, "ledger_issue_save", EMPTY, null)),
                Arguments.argumentSet("empty ServerName", new Envelope("", "ledger_issue_save", EMPTY, null)),
                Arguments.argumentSet("numeric ServerName", new Envelope(3, "ledger_issue_save", EMPTY, null)),
                Arguments.argumentSet("numeric ToolName", new Envelope("s", 7, EMPTY, null)),
                Arguments.argumentSet("array envelope", Json.of("[]")),
                Arguments.argumentSet("null envelope", Json.of("null")),
                Arguments.argumentSet("text envelope", Json.text("text")));
    }

    @ParameterizedTest
    @MethodSource("brokenEnvelopes")
    @DisplayName("HK-012 call_mcp_tool: a missing or empty ServerName, a non-text name or a non-object envelope passes")
    void wrapperBrokenEnvelopePasses(Object envelope, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    record Unknown(List<Object> a) {}

    record UnknownFields(Unknown unknown, String note) {}

    @Test
    @DisplayName("HK-012 call_mcp_tool keeps unknown fields and Korean text of Arguments")
    void wrapperUnknownFieldsSurvive(HookFixture fixture) {
        JsonNode input = Json.tree(new UnknownFields(new Unknown(List.of(1, 2, Map.of("b", Json.of("null")))), "한글"));
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_batch", input)));
        Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), "batch", input, AGY.echoed(run));
        assertThat(run.document()).isEqualTo(AGY.allowedWrapped(Json.stamped(input, stamp.token())));
    }
}
