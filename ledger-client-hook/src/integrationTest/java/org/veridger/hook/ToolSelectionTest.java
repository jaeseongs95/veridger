// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.AntigravityHost.Envelope;
import tools.jackson.databind.JsonNode;

/** HK-007, HK-011, HK-012, HK-013: which calls are stamped and which pass untouched. */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class ToolSelectionTest {

    private static final AntigravityHost AGY = AntigravityHost.INSTANCE;
    private static final CodexHost CODEX = new CodexHost();
    private static final String ID = HookFixture.HOST_ID;
    private static final JsonNode EMPTY = Json.of("{}");

    private static final List<String> UNKNOWN_OPS = List.of(
            "list", "save", "record_fix", "issue_save_extra", "get_extra", "whoami_x", "Issue_save", "ISSUE_SAVE",
            "xissue_save", "Get", "PROJECTS");
    private static final List<String> OTHER_NAMES = List.of(
            "run_command", "ledger_issue_save", "ledger_get", "mcp__other__read", "mcp__other__save",
            "mcp__test__other_save", "mcp__ledger__artifact_download_chunk", "Bash");

    /** Names the hook must not touch: unknown ops, download tool, near misses, and names of other tools. */
    static Stream<Arguments> untouchedNames() {
        return Hosts.ALL.stream().flatMap(host -> Stream.concat(
                        UNKNOWN_OPS.stream().map(host::toolName), OTHER_NAMES.stream())
                .map(name -> Arguments.argumentSet(host + " " + name, host, name)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9439")
    @ParameterizedTest
    @MethodSource("untouchedNames")
    @DisplayName("HK-007 unknown ops, artifact_download_chunk, near misses, other tools and unprefixed names are not touched")
    void leavesOtherToolsAlone(HostScenario host, String name, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, "model:value"));
        Run run = fixture.runClean(host, host.event(name, input, Json.of("null")));
        assertThat(run.document()).isEqualTo(host.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9440")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#withReadOps")
    @DisplayName("HK-007 read tools are stamped with empty operationKey across all three hosts and deny model-supplied _hostAttestation")
    void stampsReadToolsAndDeniesReservedKey(HostScenario host, String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("project", "DEMO"));
        Run run = fixture.runClean(host, host.event(host.toolName(op), input));
        Attestations.Stamp stamp = fixture.stamp(host, op, input, run);
        assertThat(stamp.claims().tool()).isEqualTo("ledger_" + op);
        assertThat(stamp.claims().operationKey()).isEmpty();
        assertThat(run.document()).isEqualTo(host.allowed(input, stamp.token()));

        JsonNode forged = Json.tree(Map.of(Json.RESERVED_KEY, "model:forged"));
        Run denied = fixture.runClean(host, host.event(host.toolName(op), forged));
        assertThat(denied.document()).isEqualTo(host.denied(Refusal.RESERVED_FIELD));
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9441")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9442")
    @ParameterizedTest
    @ValueSource(strings = {"mcp:xledger_issue_save", "mcp:test:ledger_list", "ledger_issue_save", "mcp:ledger_issue_save",
            "mcp:test:other_ledger_issue_save", "mcp:veridger:other_ledger_issue_save", "mcp:a b:ledger_issue_save",
            "mcp::ledger_issue_save", "mcp:test:ledger_save"})
    @DisplayName("HK-011 Antigravity names that are no ledger tool, name no server, or have an unrecognised prefix are not touched")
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
                Arguments.argumentSet("codex look-alike prefix", CODEX, "mcp__test__other_artifact_begin"),
                Arguments.argumentSet("codex unrelated upstream on portal", CODEX, "mcp__veridger__sennard_artifact_begin"),
                Arguments.argumentSet("codex no server", CODEX, "mcp__artifact_chunk"),
                Arguments.argumentSet("codex another tool", CODEX, "mcp__test__artifact_delete"),
                Arguments.argumentSet("codex a suffix", CODEX, "mcp__test__artifact_read_extra"),
                Arguments.argumentSet("codex apps: no app", CODEX, "mcp__codex_apps__app_artifact_begin"),
                Arguments.argumentSet("codex apps: another tool", CODEX, "mcp__codex_apps__app_ledger_artifact_delete"),
                Arguments.argumentSet("codex apps: another pseudo server", CODEX, "mcp__other__app_ledger_artifact_begin"),
                Arguments.argumentSet("antigravity look-alike prefix", AGY, "mcp:test:other_artifact_begin"),
                Arguments.argumentSet("antigravity unrelated upstream on portal", AGY, "mcp:veridger:sennard_artifact_begin"),
                Arguments.argumentSet("antigravity no server", AGY, "mcp:artifact_begin"),
                Arguments.argumentSet("antigravity another tool", AGY, "mcp:test:artifact_delete"),
                Arguments.argumentSet("antigravity a suffix", AGY, "mcp:test:artifact_finish_extra"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9443")
    @ParameterizedTest
    @MethodSource("otherArtifactNames")
    @DisplayName("HK-011 ATA-021 an attachment tool name with a look-alike server prefix, without a server, with another tool name or a suffix is not touched, even with a reserved key")
    void otherArtifactNamesAreNotTouched(HostScenario host, String name, HookFixture fixture) {
        Run run = fixture.runClean(host, host.event(name, Json.tree(Map.of(Json.RESERVED_KEY, "model:value"))));
        assertThat(run.document()).isEqualTo(host.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9444")
    @ParameterizedTest
    @ValueSource(strings = {"other_artifact_begin", "sennard_artifact_begin", "artifact_delete", "artifact_begin_extra", "artifact-begin"})
    @DisplayName("HK-012 ATA-021 call_mcp_tool: a ToolName that is no attachment tool, or has an unrecognised prefix, passes, even with a reserved key")
    void wrapperOtherArtifactToolPasses(String toolName, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope(toolName, Map.of(Json.RESERVED_KEY, Json.of("null")))));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9445")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9446")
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

    /** The gateway form of Codex: the tool name carries the name of its upstream, which is the server segment. */
    private static String codexGateway(String op) {
        return "mcp__test__test_ledger_" + op;
    }

    /** The Codex Apps namespace (a real path): the audience is the app, so the server identity is codex_apps.<app>. */
    private static String codexAppsNamespace(String op) {
        return "mcp__codex_apps__app_ledger_ledger_" + op;
    }

    private static final String CODEX_APP_SERVER = "codex_apps.ledger";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9447")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 Codex gateway name mcp__test__test_ledger_<op> (prefix = server segment): every write tool is stamped")
    void codexGatewayIsStamped(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("marker", "namespace"));
        Run run = fixture.runClean(CODEX, CODEX.event(codexGateway(op), input));
        Attestations.Stamp stamp = fixture.stamp(CODEX, op, input, run);
        assertThat(stamp.claims().tool()).isEqualTo("ledger_" + op);
        assertThat(run.document()).isEqualTo(CODEX.allowed(input, stamp.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9448")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 Codex gateway name: a reserved key is denied for every write tool")
    void codexGatewayDeniesReservedKey(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
        Run run = fixture.runClean(CODEX, CODEX.event(codexGateway(op), input));
        assertThat(run.document()).isEqualTo(CODEX.denied(Refusal.RESERVED_FIELD));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9449")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 Codex Apps namespace mcp__codex_apps__app_ledger_ledger_<op>: every write tool is stamped, with the key of the server identity codex_apps.ledger")
    void codexAppsNamespaceIsStamped(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("marker", "codex apps"));
        Run run = fixture.runClean(CODEX, CODEX.event(codexAppsNamespace(op), input));
        Attestations.Stamp stamp = fixture.stampCarrier(CODEX_APP_SERVER, CODEX.author(ID), op, input, CODEX.stampedPart(run));
        assertThat(run.document()).isEqualTo(CODEX.allowed(input, stamp.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9450")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 Codex Apps namespace: a reserved key is denied for every write tool")
    void codexAppsNamespaceDeniesReservedKey(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
        Run run = fixture.runClean(CODEX, CODEX.event(codexAppsNamespace(op), input));
        assertThat(run.document()).isEqualTo(CODEX.denied(Refusal.RESERVED_FIELD));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9451")
    @ParameterizedTest
    @ValueSource(strings = {"mcp__codex_apps__app_ledger_ledger_list", "mcp__codex_apps__app_ledger_ledger_save",
            "mcp__codex_apps__app_ledger_ledger_issue_save_extra", "mcp__codex_apps__app_ledger_issue_save",
            "mcp__codex_apps__app_ledger_ledger_Issue_save", "mcp__codex_apps__app_.ledger_issue_save",
            "mcp__other__app_ledger_ledger_issue_save", "mcp__codex_apps__app_ledger_artifact_download_chunk",
            "mcp__codex_apps__ledger_artifact_download_chunk", "mcp__codex_apps__apps_ledger_ledger_issue_save"})
    @DisplayName("HK-013 Codex Apps namespace: a non-ledger operation, a malformed app segment, or another pseudo server is not touched")
    void codexAppsNamespaceOtherNamesAreUntouched(String name, HookFixture fixture) {
        Run run = fixture.runClean(CODEX, CODEX.event(name, EMPTY));
        assertThat(run.document()).isEqualTo(CODEX.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9452")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-013 Codex gateway name with mismatched server alias (mcp__veridger__ledger_ledger_<op> and mcp__portal__veridger_ledger_<op>): all write tools are stamped and deny reserved key")
    void codexGatewayCanonicalPrefixIsStamped(String op, HookFixture fixture) {
        JsonNode input = Json.tree(Map.of("marker", "portal"));
        for (String toolName : List.of("mcp__veridger__ledger_ledger_" + op, "mcp__portal__veridger_ledger_" + op)) {
            String server = toolName.split("__")[1];
            Run run = fixture.runClean(CODEX, CODEX.event(toolName, input));
            Attestations.Stamp stamp = fixture.stampCarrier(server, CODEX.author(ID), op, input,
                    CODEX.stampedPart(run));
            assertThat(run.document()).as(toolName).isEqualTo(CODEX.allowed(input, stamp.token()));

            JsonNode forged = Json.tree(Map.of(Json.RESERVED_KEY, Json.of("null")));
            Run denied = fixture.runClean(CODEX, CODEX.event(toolName, forged));
            assertThat(denied.document()).as(toolName + " reserved key").isEqualTo(CODEX.denied(Refusal.RESERVED_FIELD));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9453")
    @ParameterizedTest
    @ValueSource(strings = {"mcp__veridger__other_ledger_whoami", "mcp__veridger__other_ledger_issue_save",
            "mcp__veridger__other_ledger_get", "mcp__veridger__ledger_ledger_list"})
    @DisplayName("HK-013 Codex gateway name: unrecognised upstream prefixes and non-contract tools are untouched")
    void codexGatewayUnrecognisedPrefixAndReadToolsUntouched(String name, HookFixture fixture) {
        Run run = fixture.runClean(CODEX, CODEX.event(name, EMPTY));
        assertThat(run.document()).isEqualTo(CODEX.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9454")
    @ParameterizedTest
    @ValueSource(strings = {"get", "history", "search", "issues", "specs"})
    @DisplayName("HK-013 Codex gateway name: read tools are stamped with empty operationKey")
    void codexGatewayStampsReadTools(String op, HookFixture fixture) {
        Run run = fixture.runClean(CODEX, CODEX.event(codexGateway(op), EMPTY));
        Attestations.Stamp stamp = fixture.stamp(CODEX, op, EMPTY, run);
        assertThat(stamp.claims().tool()).isEqualTo("ledger_" + op);
        assertThat(stamp.claims().operationKey()).isEmpty();
        assertThat(run.document()).isEqualTo(CODEX.allowed(EMPTY, stamp.token()));
    }

    // ---- HK-012: call_mcp_tool envelope ----

    private static final JsonNode INPUT = Json.of("""
            {"marker": "wrapper", "author_id": "model:declared", "nested": {"keep": [1, null, false]}}""");

    private static Envelope envelope(String toolName, Object arguments) {
        return new Envelope("t0001sink", toolName, arguments, Json.of("{\"keep\": true}"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9455")
    @ParameterizedTest
    @MethodSource("writeOps")
    @DisplayName("HK-012 call_mcp_tool with Arguments as an object: only Arguments is overwritten, still an object, envelope untouched")
    void wrapperObjectArguments(String op, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("t0001sink_ledger_" + op, INPUT)));
        Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), op, INPUT, AGY.echoed(run));
        assertThat(run.document()).isEqualTo(AGY.allowedWrapped(Json.stamped(INPUT, stamp.token())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9456")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9457")
    @ParameterizedTest
    @MethodSource("reservedValues")
    @DisplayName("HK-012 call_mcp_tool: a reserved key in Arguments given as an object is denied")
    void wrapperReservedKeyInObject(JsonNode value, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", Map.of(Json.RESERVED_KEY, value))));
        assertThat(run.document()).isEqualTo(AGY.denied(Refusal.RESERVED_FIELD));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9458")
    @ParameterizedTest
    @MethodSource("reservedValues")
    @DisplayName("HK-012 call_mcp_tool: a reserved key in Arguments given as JSON text is denied")
    void wrapperReservedKeyInText(JsonNode value, HookFixture fixture) {
        String text = Json.MAPPER.writeValueAsString(Map.of(Json.RESERVED_KEY, value));
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", text)));
        assertThat(run.document()).isEqualTo(AGY.denied(Refusal.RESERVED_FIELD));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9459")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9460")
    @ParameterizedTest
    @MethodSource("invalidArguments")
    @DisplayName("HK-012 call_mcp_tool: invalid Arguments (null, [], 7, missing, unparsable or non-object text) are denied")
    void wrapperInvalidArguments(Object arguments, Refusal reason, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_issue_save", arguments)));
        assertThat(run.document()).isEqualTo(AGY.denied(reason));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9461")
    @ParameterizedTest
    @ValueSource(strings = {"ledger_list", "unrelated_save", "ledger_issue_save_extra", "ledger_get_extra", "ledger_save"})
    @DisplayName("HK-012 call_mcp_tool: a ToolName that is no ledger tool passes, even with a reserved key")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9462")
    @ParameterizedTest
    @MethodSource("brokenEnvelopes")
    @DisplayName("HK-012 call_mcp_tool: a missing or empty ServerName, a non-text name or a non-object envelope passes")
    void wrapperBrokenEnvelopePasses(Object envelope, HookFixture fixture) {
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope));
        assertThat(run.document()).isEqualTo(AGY.untouched());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9463")
    @Test
    @DisplayName("HK-012 call_mcp_tool keeps unknown fields and Korean text of Arguments")
    void wrapperUnknownFieldsSurvive(HookFixture fixture) {
        JsonNode input = Json.of("""
                {"unknown": {"a": [1, 2, {"b": null}]}, "note": "한글"}""");
        Run run = fixture.runClean(AGY, AGY.wrapperEvent(envelope("ledger_batch", input)));
        Attestations.Stamp stamp = fixture.stampCarrier("t0001sink", AGY.author(ID), "batch", input, AGY.echoed(run));
        assertThat(run.document()).isEqualTo(AGY.allowedWrapped(Json.stamped(input, stamp.token())));
    }
}
