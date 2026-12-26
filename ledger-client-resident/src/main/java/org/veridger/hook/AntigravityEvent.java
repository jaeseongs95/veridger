// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import com.fasterxml.jackson.annotation.JsonCreator;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The Antigravity PreToolUse event, bound by Jackson. Fields of the wrong type are {@code null}; unknown fields are
 * ignored.
 *
 * @param conversationId     the conversation that makes the call; a subagent has one of its own
 * @param rootConversationId the conversation that the user started, at the root of all subagents; in that conversation it is
 *                           the {@code conversationId} itself. The host writes it next to {@code conversationId}, out of reach
 *                           of the model, but its hook reference does not list it: it may be absent
 */
record AntigravityEvent(@Nullable ToolCall toolCall,
        @JsonDeserialize(using = LenientTextDeserializer.class) @Nullable String conversationId,
        @JsonDeserialize(using = LenientTextDeserializer.class) @Nullable String rootConversationId) {

    /**
     * @param args the tool arguments of a direct call, or the {@link WrapperCall} of {@code call_mcp_tool}. The
     *             model's arguments are arbitrary JSON that must be given back unchanged except for the reserved
     *             key, so they stay a Jackson tree (see JsonFidelityTest).
     */
    record ToolCall(@JsonDeserialize(using = LenientTextDeserializer.class) @Nullable String name, @Nullable JsonNode args) {

        /** Called by Jackson alone: the hook reads this record from the event of the host and never makes one. */
        @JsonCreator
        ToolCall {
        }
    }
}
