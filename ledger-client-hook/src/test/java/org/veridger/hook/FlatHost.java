// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Claude Code and Codex: the same event ({@code tool_name}, {@code tool_input}, {@code session_id}) and answer frame. */
abstract class FlatHost implements HostScenario {

    /** The host event; a null {@code session_id} is left out, the sub-agent id is there to be ignored. */
    record Event(@Nullable JsonNode session_id, String tool_name, Object tool_input) {

        @JsonProperty("agent_id")
        String agentId() {
            return "child-ignored";
        }
    }

    /** The {@code hookSpecificOutput} of an answer, which names the event; null components are not written. */
    record Specific(@Nullable String permissionDecision, @Nullable String permissionDecisionReason,
            @Nullable JsonNode updatedInput) {

        @JsonProperty("hookEventName")
        String hookEventName() {
            return "PreToolUse";
        }
    }

    record Answer(Specific hookSpecificOutput) {}

    @Override
    public byte[] event(String toolName, Object arguments, @Nullable JsonNode hostId) {
        return Json.bytes(new Event(hostId, toolName, arguments));
    }

    @Override
    public byte[] echoEvent(String operation, Object arguments) {
        return event(toolName(operation), arguments);
    }

    @Override
    public JsonNode echoed(Run run) {
        return run.json().at("/hookSpecificOutput/updatedInput");
    }

    @Override
    public JsonNode stampedPart(Run run) {
        return echoed(run);
    }

    protected static Optional<JsonNode> answer(Specific specific) {
        return Optional.of(Json.tree(new Answer(specific)));
    }

    @Override
    public String toString() {
        return client().argument();
    }
}
