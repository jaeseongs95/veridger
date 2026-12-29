// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.Client;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class HookConfigMergerTest {

    private static final JsonMapper JSON = JsonMapper.builder(
                    JsonFactory.builder()
                            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(256).build())
                            .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();
    private static final HookConfigMerger MERGER = new HookConfigMerger(JSON);
    private static final HostHookCommand COMMAND = new HostHookCommand("cmd", List.of());
    private static final String PS_EXE = "C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6807")
    @Test
    @DisplayName("a new Claude config is written without a backup and without a UTF-8 BOM, and a second run replaces its entry")
    void createsNewFlatConfig() throws IOException {
        Path config = temp.resolve(".claude").resolve("settings.json");
        HostHookCommand command = HostHookCommand.withoutShell(
                "/usr/bin/java", "/opt/veridger-hook/18.0.0/ledger-client-hook.jar", Client.CLAUDE);

        MERGER.mergeHostConfig(config, Client.CLAUDE, command);

        byte[] raw = Files.readAllBytes(config);
        assertThat(hasUtf8Bom(raw)).isFalse();
        assertThat(config.resolveSibling("settings.json.bak")).doesNotExist();

        JsonNode root = JSON.readTree(raw);
        JsonNode entries = root.path("hooks").path("PreToolUse");
        assertThat(entries.size()).isEqualTo(1);
        assertThat(entries.get(0).path("matcher").stringValue()).isEqualTo(HookConfigMerger.FLAT_MATCHER);
        assertThat(entries.get(0).path("hooks").get(0).path("type").stringValue()).isEqualTo("command");
        JsonNode hook = entries.get(0).path("hooks").get(0);
        assertThat(hook.path("command").stringValue()).isEqualTo("/usr/bin/java");
        assertThat(hook.path("args").valueStream().map(JsonNode::stringValue)).containsExactly(
                "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", "-Xlog:disable",
                "-jar", "/opt/veridger-hook/18.0.0/ledger-client-hook.jar", "claude");
        assertThat(entries.get(0).path("hooks").get(0).path("timeout").intValue()).isEqualTo(10);
        assertThat(MERGER.readStoredCommand(config, Client.CLAUDE)).contains(command);

        MERGER.mergeHostConfig(config, Client.CLAUDE, command);
        assertThat(JSON.readTree(Files.readAllBytes(config)).path("hooks").path("PreToolUse").size())
                .as("the entry of the first run is replaced, not doubled").isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6808")
    @Test
    @DisplayName("preserves unrelated keys, replaces plain and encoded prior entries, strips input BOM, and writes .bak")
    void mergesExistingAndDecodesEncodedCommands() throws IOException {
        Path config = temp.resolve(".codex").resolve("hooks.json");
        Files.createDirectories(config.getParent());
        String encodedOldScript = "& 'C:/Java/bin/java.exe' -jar 'C:/old/ledger-client-hook.jar' codex; exit $LASTEXITCODE";
        String encodedOldCommand = PS_EXE + " -NoProfile -NonInteractive -EncodedCommand "
                + Base64.getEncoder().encodeToString(encodedOldScript.getBytes(StandardCharsets.UTF_16LE));
        String brokenEncodedCommand = PS_EXE + " -NoProfile -NonInteractive -EncodedCommand !!!not-base64!!!";
        String originalJson = existingCodexConfig(encodedOldCommand, brokenEncodedCommand);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = originalJson.getBytes(StandardCharsets.UTF_8);
        byte[] originalWithBom = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, originalWithBom, 0, bom.length);
        System.arraycopy(body, 0, originalWithBom, bom.length, body.length);
        Files.write(config, originalWithBom);

        HostHookCommand newCommand = HostHookCommand.powerShellLine(
                "C:\\Java 25\\bin\\java.exe",
                "C:\\Users\\Alice's\\veridger-hook\\18.0.0\\ledger-client-hook.jar", Client.CODEX);
        MERGER.mergeHostConfig(config, Client.CODEX, newCommand);

        assertThat(Files.readAllBytes(config.resolveSibling("hooks.json.bak"))).isEqualTo(originalWithBom);
        byte[] written = Files.readAllBytes(config);
        assertThat(hasUtf8Bom(written)).isFalse();

        JsonNode root = JSON.readTree(written);
        assertThat(root.path("theme").stringValue()).isEqualTo("dark");
        assertThat(root.path("ratio").toString()).isEqualTo("1.20");
        assertThat(root.path("hooks").path("PostToolUse").size()).isEqualTo(1);
        JsonNode preToolUse = root.path("hooks").path("PreToolUse");
        assertThat(preToolUse.size()).isEqualTo(3);
        assertThat(preToolUse.get(0).path("matcher").stringValue()).isEqualTo("keep");
        assertThat(preToolUse.get(1).path("matcher").stringValue()).isEqualTo("broken");
        JsonNode written2 = preToolUse.get(2).path("hooks").get(0);
        assertThat(written2.path("command").stringValue()).isEqualTo(newCommand.command());
        assertThat(written2.has("args")).isFalse();
        assertThat(MERGER.readStoredCommand(config, Client.CODEX)).contains(newCommand);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7853")
    @Test
    @DisplayName("replaces only the Veridger hook and keeps every hook of the user, in the same entry or in another one")
    void keepsTheHooksOfTheUserBesideTheVeridgerHook() throws IOException {
        Path config = temp.resolve("settings.json");
        Files.writeString(config, """
                {"hooks": {"PreToolUse": [
                  {"matcher": "mcp__.*", "hooks": [
                    {"type": "command", "command": "my-log.sh"},
                    {"type": "command", "command": "java -jar /old/ledger-client-hook.jar claude"},
                    {"type": "command", "command": "my-audit.sh"}
                  ]},
                  {"matcher": "Bash", "hooks": [{"type": "command", "command": "my-guard.sh"}]}
                ]}}
                """, StandardCharsets.UTF_8);

        MERGER.mergeHostConfig(config, Client.CLAUDE, HostHookCommand.withoutShell(
                "/usr/bin/java", "/opt/veridger-hook/18.0.0/ledger-client-hook.jar", Client.CLAUDE));

        List<String> commands = new ArrayList<>();
        for (JsonNode entry : JSON.readTree(Files.readAllBytes(config)).path("hooks").path("PreToolUse")) {
            for (JsonNode hook : entry.path("hooks")) {
                commands.add(entry.path("matcher").stringValue() + " runs " + hook.path("command").stringValue());
            }
        }
        assertThat(commands).containsExactlyInAnyOrder("mcp__.* runs my-log.sh", "mcp__.* runs my-audit.sh",
                "Bash runs my-guard.sh", HookConfigMerger.FLAT_MATCHER + " runs /usr/bin/java");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6809")
    @Test
    @DisplayName("merges Antigravity config and removes old section names")
    void mergesAntigravityConfig() throws IOException {
        Path config = temp.resolve(".gemini").resolve("config").resolve("hooks.json");
        Files.createDirectories(config.getParent());
        String original = """
                {
                  "other": true,
                  "pg-ledger-host-attestation": {"enabled": true},
                  "agent-ledger-host-attestation": {"enabled": true}
                }
                """;
        Files.writeString(config, original, StandardCharsets.UTF_8);

        HostHookCommand command = HostHookCommand.cmdLine(
                "C:\\Java\\bin\\java.exe", "C:\\hook\\ledger-client-hook.jar", Client.ANTIGRAVITY);
        MERGER.mergeHostConfig(config, Client.ANTIGRAVITY, command);

        assertThat(Files.readString(config.resolveSibling("hooks.json.bak"), StandardCharsets.UTF_8))
                .isEqualTo(original);
        byte[] written = Files.readAllBytes(config);
        assertThat(hasUtf8Bom(written)).isFalse();

        JsonNode root = JSON.readTree(written);
        assertThat(root.path("other").booleanValue()).isTrue();
        assertThat(root.has("pg-ledger-host-attestation")).isFalse();
        assertThat(root.has("agent-ledger-host-attestation")).isFalse();
        JsonNode section = root.path("veridger-host-attestation");
        assertThat(section.path("enabled").booleanValue()).isTrue();
        assertThat(section.path("PreToolUse").get(0).path("matcher").stringValue())
                .isEqualTo(HookConfigMerger.ANTIGRAVITY_MATCHER);
        assertThat(section.path("PreToolUse").get(0).path("hooks").get(0).path("command").stringValue())
                .isEqualTo(command.command());
        assertThat(MERGER.readStoredCommand(config, Client.ANTIGRAVITY)).contains(command);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6810")
    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"text\"", "42", "true", "null"})
    @DisplayName("rejects non-object top-level JSON without modifying original or creating backup")
    void rejectsNonObjectTopLevelJson(String nonObject) throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, nonObject, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CODEX, COMMAND))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("expected top-level JSON object");
        assertThat(Files.readString(config, StandardCharsets.UTF_8)).isEqualTo(nonObject);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6811")
    @ParameterizedTest
    @ValueSource(strings = {"{broken", "{} {}", "{\"hooks\": []}", "{\"hooks\": {\"PreToolUse\": {}}}"})
    @DisplayName("rejects malformed JSON and invalid hooks shape without overwriting original")
    void rejectsMalformedOrWrongShape(String invalid) throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, invalid, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CLAUDE, COMMAND))
                .isInstanceOf(HookInstallException.class);
        assertThat(Files.readString(config, StandardCharsets.UTF_8)).isEqualTo(invalid);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6812")
    @Test
    @DisplayName("rejects invalid UTF-8 bytes without modifying original or creating backup")
    void rejectsInvalidUtf8() throws IOException {
        Path config = temp.resolve("hooks.json");
        byte[] bad = {(byte) 0xFF, (byte) 0xFE, (byte) 0x80};
        Files.write(config, bad);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CODEX, COMMAND))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid UTF-8");
        assertThat(Files.readAllBytes(config)).isEqualTo(bad);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6813")
    @Test
    @DisplayName("treats whitespace-only file as empty object and backs up original bytes")
    void handlesWhitespaceOnlyFile() throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, "   \n", StandardCharsets.UTF_8);

        MERGER.mergeHostConfig(config, Client.CODEX, COMMAND);

        assertThat(Files.readString(config.resolveSibling("hooks.json.bak"), StandardCharsets.UTF_8)).isEqualTo("   \n");
        assertThat(JSON.readTree(Files.readAllBytes(config)).path("hooks").path("PreToolUse").size()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6923")
    @Test
    @DisplayName("validates _hostAttestation JSON tokens in smoke output")
    void validatesSmokeAttestation() {
        String authorPart = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("codex:install-smoke".getBytes(StandardCharsets.UTF_8));
        String validJson = "{\"hookSpecificOutput\":{\"updatedInput\":{\"_hostAttestation\":\"ala5.1."
                + authorPart + ".sig\"}}}";
        assertThat(MERGER.containsValidAttestation(validJson, authorPart)).isTrue();
        assertThat(MERGER.containsValidAttestation(
                "{\"_hostAttestation\":\"ala5.1.other.sig\"}", authorPart)).isFalse();
        assertThat(MERGER.containsValidAttestation(
                "{\"_hostAttestation\":\"ala5..%s.sig\"}".formatted(authorPart), authorPart)).isFalse();
        assertThat(MERGER.containsValidAttestation(
                "{\"_hostAttestation\":\"ala5.1.%s.\"}".formatted(authorPart), authorPart)).isFalse();
        assertThat(MERGER.containsValidAttestation("not-json", authorPart)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6924")
    @Test
    @DisplayName("refuses symlink or junction parent directory when merging host config")
    void refusesLinkedConfigDirectory() throws IOException {
        Path realDir = Files.createDirectories(temp.resolve("real"));
        Path linkDir = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(linkDir, realDir);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(
                linkDir.resolve("hooks.json"), Client.CODEX, COMMAND))
                .isInstanceOf(FileSystemException.class);
        assertThat(realDir.resolve("hooks.json")).doesNotExist();
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF;
    }

    private static String existingCodexConfig(String encodedOldCommand, String brokenEncodedCommand) {
        return """
                {
                  "theme": "dark",
                  "ratio": 1.20,
                  "hooks": {
                    "PostToolUse": [{"matcher": ".*", "hooks": []}],
                    "PreToolUse": [
                      {"matcher": "keep", "hooks": [{"type": "command", "command": "echo keep"}]},
                      {"matcher": "plain", "hooks": [{"type": "command", "command": "java -jar /old/ledger-client-hook.jar codex"}]},
                      {"matcher": "quoted", "hooks": [{"type": "command", "command": "cmd.exe /c \\"C:/old/ledger-client-hook.jar\\""}]},
                      {"matcher": "encoded", "hooks": [{"type": "command", "command": "%s"}]},
                      {"matcher": "broken", "hooks": [{"type": "command", "command": "%s"}]}
                    ]
                  }
                }
                """.formatted(encodedOldCommand.replace("\\", "\\\\"), brokenEncodedCommand.replace("\\", "\\\\"));
    }
}
