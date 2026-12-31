// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PinnedDirectory;
import org.veridger.hook.Client;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Safely merges Veridger PreToolUse hook entries into host JSON configurations (Claude Code, Codex, and Antigravity).
 * Unrelated settings are preserved and prior Veridger entries are removed. A configuration is backed up ({@code .bak}) and
 * replaced atomically through {@link PinnedDirectory}, as UTF-8 without a byte-order mark. An entry whose command is Base64
 * text of PowerShell is decoded only to recognize and remove it; no text of a configuration is ever run.
 */
@Slf4j
public final class HookConfigMerger {

    /** Exact tool matcher written into Claude Code and Codex configurations. */
    public static final String FLAT_MATCHER =
            "^mcp__[A-Za-z0-9_-]+__(?:[A-Za-z0-9_-]+_)?(?:ledger_(issue_save|spec_save|task_save|"
                    + "transition|record_deliverable|record_case|record_verification|link|correct|batch|review|"
                    + "review_correct|whoami|adr_save|test_case_save|test_sync|test_results|rule_propose|rules_ack|"
                    + "rule_drafts|rule_decide|rules_publish|get|issue|spec|task|history|search|issues|"
                    + "specs|tasks|attention|stats|projects|codes|adr|adrs|verifications|verification|tests|"
                    + "rules|review_guidelines)|artifact_(begin|chunk|finish|status|read|upload|download))$";

    /** Exact tool matcher written into Antigravity configurations. */
    public static final String ANTIGRAVITY_MATCHER =
            "^(call_mcp_tool|mcp:[A-Za-z0-9._-]+[:/_](?:[A-Za-z0-9._-]+[:/_])?(?:ledger_(issue_save|spec_save|"
                    + "task_save|transition|record_deliverable|record_case|record_verification|link|"
                    + "correct|batch|review|review_correct|whoami|adr_save|test_case_save|test_sync|test_results|"
                    + "rule_propose|rules_ack|rule_drafts|rule_decide|rules_publish|get|issue|spec|task|"
                    + "history|search|issues|specs|tasks|attention|stats|projects|codes|adr|adrs|"
                    + "verifications|verification|tests|rules|review_guidelines)|"
                    + "artifact_(begin|chunk|finish|status|read|upload|download)))$";
    private static final String HOOK_JAR_MARKER = "ledger-client-hook.jar";
    private static final String ANTIGRAVITY_SECTION = "veridger-host-attestation";
    private static final String PRIOR_PG_SECTION = "pg-ledger-host-attestation";
    private static final String PRIOR_AGENT_SECTION = "agent-ledger-host-attestation";
    private static final int HOOK_TIMEOUT_SECONDS = 10;
    private static final int MAX_CONFIG_BYTES = 16 * 1024 * 1024;
    private static final Pattern ENCODED_POWERSHELL_COMMAND = Pattern.compile(
            "^(?:[A-Za-z]:[\\\\/][^\\s\"]+?[\\\\/])?(?i:powershell\\.exe) -NoProfile -NonInteractive -EncodedCommand "
                    + "([A-Za-z0-9+/=]+)$");

    private final JsonMapper mapper;

    /** Creates a merger backed by the application-configured {@link JsonMapper}. */
    public HookConfigMerger(JsonMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * Decodes a PowerShell {@code -EncodedCommand} hook line into UTF-16LE text so prior Veridger entries are
     * recognized during replacement. Unreadable Base64 payloads are logged and returned unchanged.
     */
    static String decodeCommandText(String command) {
        Matcher matcher = ENCODED_POWERSHELL_COMMAND.matcher(command);
        if (!matcher.matches()) {
            return command;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(matcher.group(1));
            return decodeStrict(decoded, StandardCharsets.UTF_16LE);
        } catch (IllegalArgumentException | CharacterCodingException unreadable) {
            LOG.warn("skipped unreadable encoded hook command: {}", unreadable.getMessage());
            return command;
        }
    }

    /**
     * Validates, backs up (to {@code <file>.bak} when existing), merges, and atomically writes the host config JSON
     * without a UTF-8 BOM.
     */
    public void mergeHostConfig(Path configFile, Client client, HostHookCommand command) throws IOException {
        Objects.requireNonNull(configFile, "configFile");
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(command, "command");

        Path parent = PinnedDirs.requireParent(configFile);
        String fileName = PinnedDirs.requireFileName(configFile);
        try (PinnedDirectory dir = PinnedDirs.openOrCreate(parent)) {
            byte[] existingBytes = readIfPresent(dir, fileName, configFile);
            ObjectNode root = parseTopLevelObject(existingBytes, configFile);
            ObjectNode merged = client == Client.ANTIGRAVITY
                    ? mergeAntigravityObject(root, command)
                    : mergePreToolUseObject(root, command, configFile);
            byte[] output = serializeUtf8NoBom(merged);
            if (existingBytes != null) {
                dir.writeAtomic(fileName + ".bak", existingBytes);
            }
            dir.writeAtomic(fileName, output);
        }
    }

    /**
     * Reads the stored Veridger hook command back from {@code configFile}, so that the installation can compare it with the
     * command it wrote.
     */
    public Optional<HostHookCommand> readStoredCommand(Path configFile, Client client) throws IOException {
        Objects.requireNonNull(configFile, "configFile");
        Objects.requireNonNull(client, "client");
        Path parent = PinnedDirs.requireParent(configFile);
        String fileName = PinnedDirs.requireFileName(configFile);
        byte[] existingBytes;
        try (PinnedDirectory dir = PinnedDirs.openExisting(parent)) {
            existingBytes = dir.readAllBytes(fileName, MAX_CONFIG_BYTES);
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
        ObjectNode root = parseTopLevelObject(existingBytes, configFile);
        JsonNode section = client == Client.ANTIGRAVITY
                ? root.get(ANTIGRAVITY_SECTION)
                : root.get("hooks");
        if (!(section instanceof ObjectNode sectionObj)) {
            return Optional.empty();
        }
        JsonNode entries = sectionObj.get("PreToolUse");
        if (!(entries instanceof ArrayNode array)) {
            return Optional.empty();
        }
        for (JsonNode entry : array) {
            HostHookCommand found = findVeridgerCommand(entry);
            if (found != null) {
                return Optional.of(found);
            }
        }
        return Optional.empty();
    }

    private ObjectNode mergePreToolUseObject(ObjectNode root, HostHookCommand command, Path configFile) {
        JsonNode existingHooks = root.get("hooks");
        ObjectNode hooksObj;
        if (existingHooks == null || existingHooks.isNull()) {
            hooksObj = mapper.createObjectNode();
        } else if (existingHooks instanceof ObjectNode obj) {
            hooksObj = obj;
        } else {
            throw new HookInstallException(configFile + ": expected \"hooks\" to be a JSON object", null);
        }

        JsonNode existingPreToolUse = hooksObj.get("PreToolUse");
        ArrayNode kept = mapper.createArrayNode();
        if (existingPreToolUse != null && !existingPreToolUse.isNull()) {
            if (!(existingPreToolUse instanceof ArrayNode existingArray)) {
                throw new HookInstallException(configFile + ": expected \"hooks.PreToolUse\" to be a JSON array", null);
            }
            for (JsonNode entry : existingArray) {
                if (removeVeridgerHooks(entry)) {
                    kept.add(entry);
                }
            }
        }
        kept.add(createHookEntry(FLAT_MATCHER, command));
        hooksObj.set("PreToolUse", kept);
        root.set("hooks", hooksObj);
        return root;
    }

    private ObjectNode mergeAntigravityObject(ObjectNode root, HostHookCommand command) {
        root.remove(PRIOR_PG_SECTION);
        root.remove(PRIOR_AGENT_SECTION);
        ObjectNode section = mapper.createObjectNode();
        section.put("enabled", true);
        ArrayNode preToolUse = section.putArray("PreToolUse");
        preToolUse.add(createHookEntry(ANTIGRAVITY_MATCHER, command));
        root.set(ANTIGRAVITY_SECTION, section);
        return root;
    }

    private ObjectNode createHookEntry(String matcher, HostHookCommand command) {
        ObjectNode entry = mapper.createObjectNode();
        entry.put("matcher", matcher);
        ArrayNode hooks = entry.putArray("hooks");
        ObjectNode commandHook = hooks.addObject();
        commandHook.put("type", "command");
        commandHook.put("command", command.command());
        if (!command.arguments().isEmpty()) {
            ArrayNode arguments = commandHook.putArray("args");
            command.arguments().forEach(arguments::add);
        }
        commandHook.put("timeout", HOOK_TIMEOUT_SECONDS);
        return entry;
    }

    /**
     * Checks whether smoke-check JSON output contains a {@code _hostAttestation} token signed for
     * {@code expectedAuthorPart} ({@code ala5.<version>.<expectedAuthorPart>.<rest>}).
     */
    boolean containsValidAttestation(String output, String expectedAuthorPart) {
        if (output.isBlank()) {
            return false;
        }
        JsonNode root;
        try {
            root = mapper.readTree(output);
        } catch (JacksonException malformed) {
            return false;
        }
        String marker = "ala5.";
        String segment = "." + expectedAuthorPart + ".";
        return findAttestation(root, marker, segment);
    }

    private static boolean findAttestation(JsonNode node, String marker, String segment) {
        if (node instanceof ObjectNode obj) {
            for (Map.Entry<String, JsonNode> entry : obj.properties()) {
                JsonNode value = entry.getValue();
                if ("_hostAttestation".equals(entry.getKey()) && value.isString()) {
                    String token = value.stringValue();
                    int versionDot = token.indexOf('.', marker.length());
                    if (token.startsWith(marker) && versionDot > marker.length()) {
                        int segmentIndex = token.indexOf(segment, versionDot);
                        if (segmentIndex == versionDot && token.length() > versionDot + segment.length()) {
                            return true;
                        }
                    }
                }
                if (findAttestation(value, marker, segment)) {
                    return true;
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode child : array) {
                if (findAttestation(child, marker, segment)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static @Nullable HostHookCommand findVeridgerCommand(JsonNode entry) {
        if (!(entry instanceof ObjectNode entryObj)) {
            return null;
        }
        JsonNode hooksNode = entryObj.get("hooks");
        if (!(hooksNode instanceof ArrayNode hooksArray)) {
            return null;
        }
        for (JsonNode hookNode : hooksArray) {
            HostHookCommand command = veridgerCommand(hookNode);
            if (command != null) {
                return command;
            }
        }
        return null;
    }

    /** The command of one hook when it runs the Veridger hook, else null. */
    private static @Nullable HostHookCommand veridgerCommand(JsonNode hook) {
        JsonNode command = hook.get("command");
        if (command == null || !command.isString()) {
            return null;
        }
        List<String> arguments = textItems(hook.get("args"));
        return decodeCommandText(command.stringValue()).contains(HOOK_JAR_MARKER)
                || arguments.stream().anyMatch(argument -> argument.contains(HOOK_JAR_MARKER))
                        ? new HostHookCommand(command.stringValue(), arguments) : null;
    }

    /** Takes the Veridger hooks out of the entry; answers whether the entry stays, because it held none or holds others too. */
    private static boolean removeVeridgerHooks(JsonNode entry) {
        if (findVeridgerCommand(entry) == null) {
            return true;
        }
        ArrayNode hooks = (ArrayNode) entry.get("hooks");
        for (int i = hooks.size() - 1; i >= 0; i--) {
            if (veridgerCommand(hooks.get(i)) != null) {
                hooks.remove(i);
            }
        }
        return !hooks.isEmpty();
    }

    private static List<String> textItems(@Nullable JsonNode node) {
        List<String> items = new ArrayList<>();
        if (node instanceof ArrayNode array) {
            for (JsonNode item : array) {
                if (item.isString()) {
                    items.add(item.stringValue());
                }
            }
        }
        return items;
    }

    private static byte @Nullable [] readIfPresent(PinnedDirectory dir, String fileName, Path configFile)
            throws IOException {
        try {
            return dir.readAllBytes(fileName, MAX_CONFIG_BYTES);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException readFailure) {
            throw new IOException("cannot read " + configFile + ": " + readFailure.getMessage(), readFailure);
        }
    }

    private ObjectNode parseTopLevelObject(byte @Nullable [] existingBytes, Path configFile) {
        if (existingBytes == null || existingBytes.length == 0) {
            return mapper.createObjectNode();
        }
        byte[] withoutBom = stripUtf8Bom(existingBytes);
        String text;
        try {
            text = decodeStrict(withoutBom, StandardCharsets.UTF_8);
        } catch (CharacterCodingException badUtf8) {
            throw new HookInstallException(configFile + ": invalid UTF-8 content", badUtf8);
        }
        if (text.isBlank()) {
            return mapper.createObjectNode();
        }
        JsonNode parsed;
        try {
            parsed = mapper.readTree(text);
        } catch (JacksonException malformed) {
            throw new HookInstallException(configFile + ": invalid JSON content", malformed);
        }
        if (!(parsed instanceof ObjectNode obj)) {
            throw new HookInstallException(configFile + ": expected top-level JSON object", null);
        }
        return obj;
    }

    private static byte[] stripUtf8Bom(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return Arrays.copyOfRange(bytes, 3, bytes.length);
        }
        return bytes;
    }

    private byte[] serializeUtf8NoBom(ObjectNode root) {
        String text = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root).replace("\r\n", "\n");
        if (!text.endsWith("\n")) {
            text = text + "\n";
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String decodeStrict(byte[] bytes, java.nio.charset.Charset charset) throws CharacterCodingException {
        return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }
}
