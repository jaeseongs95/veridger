// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Claude Code and Codex: the same event ({@code tool_name}, {@code tool_input}, {@code session_id}) and answer frame. */
abstract class FlatHost implements HostScenario {

    /** The host event; a null {@code session_id} is left out, the sub-agent id is there to be ignored. */
    record Event(@Nullable JsonNode session_id, String tool_name, Object tool_input) {}

    /** The {@code hookSpecificOutput} of an answer, which names the event; null components are not written. */
    record Specific(@Nullable String permissionDecision, @Nullable String permissionDecisionReason,
            @Nullable JsonNode updatedInput) {}

    record Answer(JsonNode hookSpecificOutput) {}

    @Override
    public byte[] event(String toolName, Object arguments, @Nullable JsonNode hostId) {
        return Json.bytes(Json.with(new Event(hostId, toolName, arguments), "agent_id", "child-ignored"));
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
        return Optional.of(Json.tree(new Answer(Json.with(specific, "hookEventName", "PreToolUse"))));
    }

    @Override
    public String toString() {
        return client().argument();
    }
}
