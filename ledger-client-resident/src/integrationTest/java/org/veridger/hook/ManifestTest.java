// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/**
 * HK-010: the client manifests call the jar with the right argument, and their matchers select every attested write, read and
 * attachment tool ({@link Hosts}, held equal to the contract vectors by {@link ContractVectorsTest}) and nothing else.
 */
@VeridgerKind("INT")
class ManifestTest {

    private static final Path CLIENTS = Path.of(System.getProperty("ledger.hook.clients"));
    private static final Path STAGING = Path.of(System.getProperty("ledger.hook.staging"));
    /** java, the JVM options (group 1), -jar, the jar (group 2 quoted, 3 bare), the one word (group 4). */
    private static final Pattern JAVA_COMMAND =
            Pattern.compile("^(?:cmd\\.exe /d /c )?java ((?:-\\S+ )*)-jar (?:\"([^\"]+)\"|(\\S+)) (\\S+)$");
    /** The JVM options of the command of the light client: a cheap, quiet JVM. */
    private static final List<String> CLIENT_JVM_OPTIONS = List.of(
            "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", "-Xlog:disable");
    private static final List<String> SERVERS = List.of("ledger", "test", "t0001sink", "t0001sink_isolated-01", "codex_apps");
    private static final List<String> NON_TOOL_OPS = List.of("list", "save", "delete", "issue_save_extra", "get_extra");

    /** Where each client keeps its PreToolUse entries: the hooks file and the JSON pointer inside it. */
    private record HooksFile(String file, String pointer) {}

    private static final Map<Client, HooksFile> HOOKS = Map.of(
            Client.CLAUDE, new HooksFile("claude/hooks/hooks.json", "/hooks/PreToolUse"),
            Client.CODEX, new HooksFile("codex/hooks/hooks.json", "/hooks/PreToolUse"),
            Client.ANTIGRAVITY, new HooksFile("antigravity/hooks.json", "/veridger-host-attestation/PreToolUse"));

    private static JsonNode read(String relative) throws IOException {
        return Json.of(Files.readString(CLIENTS.resolve(relative)));
    }

    /** The one hook entry of a client. */
    private static JsonNode entry(Client client) throws IOException {
        HooksFile hooks = HOOKS.get(client);
        JsonNode preToolUse = read(hooks.file()).at(hooks.pointer());
        assertThat(preToolUse.size()).as("exactly one PreToolUse entry").isEqualTo(1);
        assertThat(preToolUse.get(0).path("hooks").size()).as("exactly one hook in the entry").isEqualTo(1);
        return preToolUse.get(0);
    }

    private static JsonNode command(Client client) throws IOException {
        return entry(client).path("hooks").get(0);
    }

    /**
     * Host tool names in every naming variant of that host that the hook signs for (HK-032): the server segment, and
     * the same segment as the prefix of a gateway.
     */
    private static Stream<String> names(Client client, String op) {
        return switch (client) {
            case CLAUDE -> Stream.concat(
                    SERVERS.stream().flatMap(server -> Stream.of(
                            "mcp__" + server + "__" + Hosts.canonical(op),
                            "mcp__" + server + "__" + server + "_" + Hosts.canonical(op))),
                    Stream.of("mcp__veridger__ledger_" + Hosts.canonical(op),
                            "mcp__ledger__veridger_" + Hosts.canonical(op)));
            case CODEX -> Stream.concat(
                    SERVERS.stream().flatMap(server -> Stream.of(
                            "mcp__" + server + "__" + Hosts.canonical(op),
                            "mcp__" + server + "__" + server + "_" + Hosts.canonical(op))),
                    Stream.of("mcp__veridger__ledger_" + Hosts.canonical(op),
                            "mcp__ledger__veridger_" + Hosts.canonical(op),
                            "mcp__codex_apps__app_ledger_" + Hosts.canonical(op)));
            case ANTIGRAVITY -> Stream.of("mcp:test:" + Hosts.canonical(op), "mcp:test/" + Hosts.canonical(op),
                    "mcp:test_" + Hosts.canonical(op), "mcp:ledger_" + Hosts.canonical(op),
                    "mcp:veridger:ledger_" + Hosts.canonical(op), "mcp:ledger:veridger_" + Hosts.canonical(op),
                    "mcp:t0001sink_isolated-01:t0001sink_isolated-01_" + Hosts.canonical(op));
        };
    }

    /** Attachment tool names that are none of the five (ATA-021): the matcher must not select them, in any naming. */
    private static final List<String> OTHER_ARTIFACT_NAMES = List.of(
            "artifact_download_chunk", "artifact_delete", "artifact_begin_extra", "artifact-begin", "artifact_",
            "artifact_Begin", "xartifact_begin");

    /** Every naming variant with one write, one read and one attachment tool, and every tool in the first variant. */
    private static Stream<String> attested(Client client) {
        return Stream.concat(Stream.of("issue_save", "get", "artifact_begin").flatMap(op -> names(client, op)),
                Stream.of(Hosts.WRITE_OPS, Hosts.READ_OPS, Hosts.ARTIFACT_OPS).flatMap(Collection::stream)
                        .flatMap(op -> names(client, op).limit(1))).distinct();
    }

    /** (client, tool name, whether the matcher must select it) */
    static Stream<Arguments> matcherCases() {
        return Stream.of(Client.values()).flatMap(client -> Stream.of(
                        attested(client).map(name -> Map.entry(name, true)),
                        OTHER_ARTIFACT_NAMES.stream().flatMap(other -> names(client, other)).map(name -> Map.entry(name, false)),
                        NON_TOOL_OPS.stream().flatMap(op -> names(client, op)).map(name -> Map.entry(name, false)),
                        Stream.of("Bash", "mcp__other__read", "ledger_issue_save", "ledger_get", "mcp__ledger_issue_save",
                                "mcp:ledger_issue_save", "mcp__ledger__ledger_issue_save_extra",
                                "xmcp__ledger__ledger_issue_save")
                                .map(name -> Map.entry(name, false)))
                .flatMap(cases -> cases)
                .map(c -> Arguments.argumentSet(client + " " + c.getKey(), client, c.getKey(), c.getValue())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9401")
    @ParameterizedTest
    @MethodSource("matcherCases")
    @DisplayName("HK-010 the matcher matches every attested write, read, and attachment tool in every naming variant and rejects download, near misses, names without a server, or other tools")
    void matcherSelectsTheWriteTools(Client client, String name, boolean selected) throws IOException {
        Pattern matcher = Pattern.compile(entry(client).path("matcher").stringValue());
        assertThat(matcher.matcher(name).find()).isEqualTo(selected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9402")
    @Test
    @DisplayName("HK-010 Antigravity: the wrapper hides the tool name from the matcher, so call_mcp_tool is selected and the hook decides (HK-012)")
    void antigravityMatcherSelectsTheWrapper() throws IOException {
        Pattern matcher = Pattern.compile(entry(Client.ANTIGRAVITY).path("matcher").stringValue());
        assertThat(matcher.matcher("call_mcp_tool").find()).isTrue();
    }

    /** (client, name of the command field): Codex has a separate Windows command. */
    static Stream<Arguments> commandFields() {
        return Stream.of(
                Arguments.of(Client.CLAUDE, "command"),
                Arguments.of(Client.CODEX, "command"),
                Arguments.of(Client.CODEX, "commandWindows"),
                Arguments.of(Client.ANTIGRAVITY, "command"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9403")
    @ParameterizedTest
    @MethodSource("commandFields")
    @DisplayName("HK-010 every command is java <JVM options> -jar <path>/ledger-client-hook.jar <client> (the light client, changed by the user decision of 2026-11-22), and the path exists in the staged plugin directory with the resident program next to it")
    void commandsCallTheJar(Client client, String field) throws IOException {
        String text = command(client).path(field).stringValue();
        Matcher m = JAVA_COMMAND.matcher(text);
        assertThat(m.matches()).as(text).isTrue();
        assertThat(m.group(4)).as("argument of " + text).isEqualTo(client.argument());
        Path root = STAGING.resolve(client.argument());
        String path = m.group(2) != null ? m.group(2) : m.group(3);
        String resolved = path.replace("${CLAUDE_PLUGIN_ROOT}", root.toString()).replace("${PLUGIN_ROOT}", root.toString())
                .replace("%PLUGIN_ROOT%", root.toString());
        Path jar = resolved.startsWith("./") ? root.resolve(resolved.substring(2)) : Path.of(resolved);
        assertThat(jar.getFileName().toString()).isEqualTo("ledger-client-hook.jar");
        assertThat(jar).as(text).isRegularFile();
        assertThat(jar.resolveSibling("ledger-hook-resident.jar")).as("the resident program next to the client").isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9404")
    @ParameterizedTest
    @MethodSource("commandFields")
    @DisplayName("every command starts the light client with the same cheap and quiet JVM options: serial GC, C1 only, no perf data file, and no JVM log line (a JVM log line goes to stdout, which is the answer to the host)")
    void commandsCarryTheClientJvmOptions(Client client, String field) throws IOException {
        Matcher m = JAVA_COMMAND.matcher(command(client).path(field).stringValue());
        assertThat(m.matches()).isTrue();
        assertThat(List.of(m.group(1).strip().split(" "))).containsExactlyInAnyOrderElementsOf(CLIENT_JVM_OPTIONS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9405")
    @ParameterizedTest
    @EnumSource(Client.class)
    @DisplayName("HK-010 every hook is a command with a timeout between 5 and 30 seconds")
    void commandTypeAndTimeout(Client client) throws IOException {
        JsonNode command = command(client);
        assertThat(command.path("type").stringValue()).isEqualTo("command");
        assertThat(command.path("timeout").intValue()).isBetween(5, 30);
    }

    /** (client, command field, text the command must contain): the path variables are each host's own. */
    static Stream<Arguments> pathVariables() {
        return Stream.of(
                Arguments.of(Client.CLAUDE, "command", "${CLAUDE_PLUGIN_ROOT}/lib/ledger-client-hook.jar"),
                Arguments.of(Client.CODEX, "command", "${PLUGIN_ROOT}/lib/ledger-client-hook.jar"),
                Arguments.of(Client.CODEX, "commandWindows", "%PLUGIN_ROOT%/lib/ledger-client-hook.jar"),
                Arguments.of(Client.ANTIGRAVITY, "command", "./lib/ledger-client-hook.jar"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9406")
    @ParameterizedTest
    @MethodSource("pathVariables")
    @DisplayName("HK-010 the path variables are each host's own: CLAUDE_PLUGIN_ROOT, PLUGIN_ROOT / %PLUGIN_ROOT%, relative for Antigravity")
    void pathVariablesAreTheHostsOwn(Client client, String field, String expected) throws IOException {
        assertThat(command(client).path(field).stringValue()).contains(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9407")
    @Test
    @DisplayName("HK-010 Codex on Windows starts java through cmd.exe /d /c")
    void codexWindowsCommandUsesCmd() throws IOException {
        assertThat(command(Client.CODEX).path("commandWindows").stringValue()).startsWith("cmd.exe /d /c java ").contains(" -jar ");
    }

    static Stream<Arguments> pluginNames() {
        return Stream.of(
                Arguments.of("claude/.claude-plugin/plugin.json", "veridger"),
                Arguments.of("codex/plugin.json", "veridger-host-attestation"),
                Arguments.of("antigravity/plugin.json", "veridger-host-attestation"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9408")
    @ParameterizedTest
    @MethodSource("pluginNames")
    @DisplayName("HK-010 plugin names are unchanged")
    void pluginNameIsUnchanged(String file, String name) throws IOException {
        assertThat(read(file).path("name").stringValue()).isEqualTo(name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9409")
    @ParameterizedTest
    @ValueSource(strings = {
            "claude/hooks/hooks.json", "claude/.claude-plugin/plugin.json", "claude/README.md", "claude/README.ko.md",
            "codex/hooks/hooks.json", "codex/plugin.json", "codex/README.md", "codex/README.ko.md",
            "antigravity/hooks.json", "antigravity/plugin.json", "antigravity/README.md", "antigravity/README.ko.md"})
    @DisplayName("HK-010 the manifests and READMEs no longer mention Node or .mjs")
    void noNode(String file) throws IOException {
        assertThat(Files.readString(CLIENTS.resolve(file))).doesNotContain(".mjs").doesNotContain("node ").doesNotContain("Node.js");
    }

    /** (client, README file name): the English README and the Korean one of every client. */
    static Stream<Arguments> readmes() {
        return Stream.of(Client.values()).flatMap(client -> Stream.of("README.md", "README.ko.md")
                .map(name -> Arguments.argumentSet(client + " " + name, client, name)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9410")
    @ParameterizedTest
    @MethodSource("readmes")
    @DisplayName("HK-010 / FUP-CLI-02 every client README, in both languages, names the JDK 25 PATH requirement and the closed failure (HOST_ATTESTATION_REQUIRED)")
    void readmesStateRequirements(Client client, String name) throws IOException {
        String readme = Files.readString(CLIENTS.resolve(client.argument() + "/" + name));
        assertThat(readme).contains("JDK 25").contains("PATH").contains("HOST_ATTESTATION_REQUIRED")
                .contains("java -jar").contains("lib/ledger-client-hook.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9411")
    @ParameterizedTest
    @EnumSource(Client.class)
    @DisplayName("FUP-CLI-01 each client has README.md in English (no Hangul) that links README.ko.md, and README.ko.md in Korean (Hangul); there is no other README")
    void readmesAreEnglishAndKorean(Client client) throws IOException {
        Path directory = CLIENTS.resolve(client.argument());
        // the one Korean word of the English README is the text of the link to the Korean one
        String english = Files.readString(directory.resolve("README.md")).replace("[한국어](README.ko.md)", "[Korean](README.ko.md)");
        String korean = Files.readString(directory.resolve("README.ko.md"));

        assertThat(HANGUL.matcher(english).find()).as("English README has no Hangul").isFalse();
        assertThat(HANGUL.matcher(korean).find()).as("Korean README is Korean").isTrue();
        assertThat(english).contains("](README.ko.md)");
        try (Stream<Path> files = Files.list(directory)) {
            assertThat(files.map(p -> p.getFileName().toString()).filter(n -> n.toLowerCase(Locale.ROOT).startsWith("readme")))
                    .containsExactlyInAnyOrder("README.md", "README.ko.md");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9412")
    @ParameterizedTest
    @MethodSource("readmes")
    @DisplayName("FUP-CLI-02 every README describes the host key signing (the signed _hostAttestation, ledger.mcp.token, grant, the host-key command and its registration by the owner, LEDGER_HOOK_KEY_DIR, the refusals of an unsigned or unregistered call) and does not mention the retired per-session session-key")
    void readmesDescribeHostKeySigning(Client client, String name) throws IOException {
        String readme = Files.readString(CLIENTS.resolve(client.argument() + "/" + name));
        assertThat(readme).contains("_hostAttestation").contains("ledger.mcp.token").contains("grant")
                .contains("Ed25519").contains("host-key").contains("host-key-register").contains("LEDGER_HOOK_KEY_DIR")
                .contains("ATTESTATION_UNSIGNED").contains("ATTESTATION_SIGNATURE_INVALID");
        assertThat(readme).doesNotContain("session-key").doesNotContain("`key-register`");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9413")
    @ParameterizedTest
    @EnumSource(Client.class)
    @DisplayName("FUP-CLI-02 the English and the Korean README of a client have the same code spans (names, commands and keys are not translated)")
    void readmeCodeSpansAreTheSameInBothLanguages(Client client) throws IOException {
        Path directory = CLIENTS.resolve(client.argument());

        assertThat(codeSpans(Files.readString(directory.resolve("README.ko.md"))))
                .isEqualTo(codeSpans(Files.readString(directory.resolve("README.md"))));
    }

    private static final Pattern HANGUL = Pattern.compile("[\\uAC00-\\uD7A3\\u3131-\\u318E]");
    private static final Pattern CODE_SPAN = Pattern.compile("`([^`\\n]+)`");

    private static Set<String> codeSpans(String markdown) {
        Set<String> spans = new TreeSet<>();
        Matcher matcher = CODE_SPAN.matcher(markdown);
        while (matcher.find()) {
            spans.add(matcher.group(1));
        }
        return spans;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9414")
    @ParameterizedTest
    @ValueSource(strings = { "claude/.claude-plugin/plugin.json", "codex/plugin.json", "antigravity/plugin.json" })
    @DisplayName("FUP-CLI-03 the version of every plugin is the version of the release")
    void pluginVersionIsTheRelease(String file) throws IOException {
        assertThat(read(file).path("version").stringValue())
                .isEqualTo(System.getProperty("ledger.test.project-version"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9415")
    @ParameterizedTest
    @EnumSource(Client.class)
    @DisplayName("HK-010 the staged plugin directory carries the light client jar and the resident program jar and no .mjs")
    void stagedDirectoryHasTheJar(Client client) throws IOException {
        Path root = STAGING.resolve(client.argument());
        assertThat(root.resolve("lib/ledger-client-hook.jar")).isRegularFile();
        assertThat(root.resolve("lib/ledger-hook-resident.jar")).isRegularFile();
        try (Stream<Path> all = Files.walk(root)) {
            assertThat(all.map(p -> p.getFileName().toString())).noneMatch(n -> n.endsWith(".mjs"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9416")
    @ParameterizedTest
    @ValueSource(strings = {
            "claude/hooks/hooks.json", "claude/.claude-plugin/plugin.json", "codex/hooks/hooks.json", "antigravity/hooks.json"})
    @DisplayName("HK-010 the staged plugin directories carry the manifests")
    void stagedDirectoryHasTheManifests(String file) {
        assertThat(STAGING.resolve(file)).isRegularFile();
    }
}
