// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.hook.Client;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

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
    private static final String PS_EXE = "C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";

    @TempDir
    Path temp;

    @Test
    @DisplayName("creates new Claude and Codex config without backup and without UTF-8 BOM")
    void createsNewFlatConfig() throws IOException {
        Path config = temp.resolve(".claude").resolve("settings.json");
        String command = "/usr/bin/java -jar /opt/veridger-hook/18.0.0/ledger-client-hook.jar claude";

        MERGER.mergeHostConfig(config, Client.CLAUDE, command);

        byte[] raw = Files.readAllBytes(config);
        assertThat(hasUtf8Bom(raw)).isFalse();
        assertThat(config.resolveSibling("settings.json.bak")).doesNotExist();

        JsonNode root = JSON.readTree(raw);
        JsonNode entries = root.path("hooks").path("PreToolUse");
        assertThat(entries.size()).isEqualTo(1);
        assertThat(entries.get(0).path("matcher").stringValue()).isEqualTo(HookConfigMerger.FLAT_MATCHER);
        assertThat(entries.get(0).path("hooks").get(0).path("type").stringValue()).isEqualTo("command");
        assertThat(entries.get(0).path("hooks").get(0).path("command").stringValue()).isEqualTo(command);
        assertThat(entries.get(0).path("hooks").get(0).path("timeout").intValue()).isEqualTo(10);
        assertThat(MERGER.readStoredCommand(config, Client.CLAUDE)).contains(command);
    }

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

        String newCommand = HookConfigMerger.powerShellEncodedHookCommand(
                PS_EXE, "C:\\Java 25\\bin\\java.exe",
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
        assertThat(preToolUse.get(2).path("hooks").get(0).path("command").stringValue()).isEqualTo(newCommand);
        assertThat(MERGER.readStoredCommand(config, Client.CODEX)).contains(newCommand);
    }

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

        String command = HookConfigMerger.antigravityWindowsHookCommand(
                PS_EXE, "C:\\Java\\bin\\java.exe", "C:\\hook\\ledger-client-hook.jar");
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
                .isEqualTo(command);
        assertThat(MERGER.readStoredCommand(config, Client.ANTIGRAVITY)).contains(command);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"text\"", "42", "true", "null"})
    @DisplayName("rejects non-object top-level JSON without modifying original or creating backup")
    void rejectsNonObjectTopLevelJson(String nonObject) throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, nonObject, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CODEX, "cmd"))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("expected top-level JSON object");
        assertThat(Files.readString(config, StandardCharsets.UTF_8)).isEqualTo(nonObject);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken", "{} {}", "{\"hooks\": []}", "{\"hooks\": {\"PreToolUse\": {}}}"})
    @DisplayName("rejects malformed JSON and invalid hooks shape without overwriting original")
    void rejectsMalformedOrWrongShape(String invalid) throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, invalid, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CLAUDE, "cmd"))
                .isInstanceOf(HookInstallException.class);
        assertThat(Files.readString(config, StandardCharsets.UTF_8)).isEqualTo(invalid);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @Test
    @DisplayName("rejects invalid UTF-8 bytes without modifying original or creating backup")
    void rejectsInvalidUtf8() throws IOException {
        Path config = temp.resolve("hooks.json");
        byte[] bad = {(byte) 0xFF, (byte) 0xFE, (byte) 0x80};
        Files.write(config, bad);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(config, Client.CODEX, "cmd"))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("invalid UTF-8");
        assertThat(Files.readAllBytes(config)).isEqualTo(bad);
        assertThat(config.resolveSibling("hooks.json.bak")).doesNotExist();
    }

    @Test
    @DisplayName("treats whitespace-only file as empty object and backs up original bytes")
    void handlesWhitespaceOnlyFile() throws IOException {
        Path config = temp.resolve("hooks.json");
        Files.writeString(config, "   \n", StandardCharsets.UTF_8);

        MERGER.mergeHostConfig(config, Client.CODEX, "cmd");

        assertThat(Files.readString(config.resolveSibling("hooks.json.bak"), StandardCharsets.UTF_8)).isEqualTo("   \n");
        assertThat(JSON.readTree(Files.readAllBytes(config)).path("hooks").path("PreToolUse").size()).isEqualTo(1);
    }

    @Test
    @DisplayName("quotes POSIX words, Bash words, and falls back to encoded PowerShell when Antigravity path has %")
    void quotingRules() {
        assertThat(HookConfigMerger.posixWord("/usr/bin/java")).isEqualTo("/usr/bin/java");
        assertThat(HookConfigMerger.posixWord("/opt/my app/it's$here"))
                .isEqualTo("'/opt/my app/it'\\''s$here'");
        assertThat(HookConfigMerger.posixWord("")).isEqualTo("''");

        assertThat(HookConfigMerger.bashWord("C:/Program Files/Java/java.exe"))
                .isEqualTo("\"C:/Program Files/Java/java.exe\"");
        assertThat(HookConfigMerger.bashWord("C:/a$b/it's/java.exe"))
                .isEqualTo("'C:/a$b/it'\\''s/java.exe'");

        String plainAgy = HookConfigMerger.antigravityWindowsHookCommand(
                PS_EXE, "C:\\Program Files\\Java\\java.exe", "C:\\app\\ledger-client-hook.jar");
        assertThat(plainAgy).startsWith("\"C:/Program Files/Java/java.exe\" ")
                .endsWith(" -jar \"C:/app/ledger-client-hook.jar\" antigravity");

        String percentAgy = HookConfigMerger.antigravityWindowsHookCommand(
                PS_EXE, "C:\\Java\\java.exe", "C:\\100%dir\\ledger-client-hook.jar");
        assertThat(percentAgy).contains("-EncodedCommand ");
        assertThat(HookConfigMerger.decodeCommandText(percentAgy))
                .contains("C:/100%dir/ledger-client-hook.jar");

        String quoteAgy = HookConfigMerger.antigravityWindowsHookCommand(
                PS_EXE, "C:\\Java\\java.exe", "/opt/dir\"name/ledger-client-hook.jar");
        assertThat(quoteAgy).contains("-EncodedCommand ");
        assertThat(HookConfigMerger.decodeCommandText(quoteAgy))
                .contains("dir\"name/ledger-client-hook.jar");
    }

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

    @Test
    @DisplayName("refuses symlink or junction parent directory when merging host config")
    void refusesLinkedConfigDirectory() throws IOException {
        Path realDir = Files.createDirectories(temp.resolve("real"));
        Path linkDir = temp.resolve("link");
        DirectoryLinks.createDirectoryLink(linkDir, realDir);

        assertThatThrownBy(() -> MERGER.mergeHostConfig(
                linkDir.resolve("hooks.json"), Client.CODEX, "cmd"))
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
