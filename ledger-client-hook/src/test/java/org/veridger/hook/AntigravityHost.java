// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Antigravity: {@code toolCall.name}/{@code toolCall.args}, {@code conversationId}; an {@code overwrite} that is
 * merged into the tool args of the host. A direct call overwrites only {@code _hostAttestation}
 * (the hook generates no key); a {@code call_mcp_tool} call overwrites only {@code Arguments}.
 */
final class AntigravityHost implements HostScenario {

    static final AntigravityHost INSTANCE = new AntigravityHost();

    record Call(String name, Object args) {}

    /** The host event; a null id is left out, the {@code agent_id} is there to be ignored. */
    record Event(Call toolCall, @Nullable JsonNode conversationId, @Nullable JsonNode rootConversationId) {

        @JsonProperty("agent_id")
        String agentId() {
            return "child-9999";
        }
    }

    /** The {@code args} of a {@code call_mcp_tool} call; null components are left out (a missing field). */
    record Envelope(@Nullable Object ServerName, Object ToolName, Object Arguments, @Nullable Object extra) {}

    record Answer(String decision, @Nullable String reason, @Nullable Object overwrite) {}

    private AntigravityHost() {}

    @Override
    public Client client() {
        return Client.ANTIGRAVITY;
    }

    @Override
    public String author(String hostId) {
        return "gemini:" + hostId;
    }

    @Override
    public String toolName(String operation) {
        return "mcp:test:" + Hosts.canonical(operation);
    }

    @Override
    public String server() {
        return "test";
    }

    @Override
    public byte[] event(String toolName, Object arguments, @Nullable JsonNode hostId) {
        return event(toolName, arguments, hostId, null);
    }

    /** An event of a conversation whose root the host names; a null id is left out. */
    byte[] event(String toolName, Object arguments, @Nullable JsonNode conversationId, @Nullable JsonNode rootConversationId) {
        return Json.bytes(new Event(new Call(toolName, arguments), conversationId, rootConversationId));
    }

    /** A {@code call_mcp_tool} event whose {@code args} are the given envelope. */
    byte[] wrapperEvent(Object envelope) {
        return event("call_mcp_tool", envelope);
    }

    @Override
    public byte[] echoEvent(String operation, Object arguments) {
        return wrapperEvent(new Envelope("test", Hosts.canonical(operation), arguments, null));
    }

    @Override
    public JsonNode echoed(Run run) {
        return run.json().at("/overwrite/Arguments");
    }

    @Override
    public JsonNode stampedPart(Run run) {
        return run.json().path("overwrite");
    }

    @Override
    public Optional<JsonNode> allowed(JsonNode sent, String token) {
        // OPK-009: a direct call overwrites only _hostAttestation (it used to carry a generated request_id too)
        return Optional.of(Json.tree(new Answer("allow", null, Map.of(Json.RESERVED_KEY, token))));
    }

    /** The answer to a wrapped call whose {@code Arguments} are the given value (an object, or its JSON text). */
    Optional<JsonNode> allowedWrapped(Object arguments) {
        return Optional.of(Json.tree(new Answer("allow", null, Map.of("Arguments", arguments))));
    }

    @Override
    public Optional<JsonNode> denied(Refusal reason) {
        return Optional.of(Json.tree(new Answer("deny", reason.message(), null)));
    }

    @Override
    public Optional<JsonNode> untouched() {
        return Optional.empty();
    }

    @Override
    public Malformed malformedInput() {
        return new Malformed(0, denied(Refusal.MALFORMED_INPUT), "");
    }

    @Override
    public String toString() {
        return client().argument();
    }
}
