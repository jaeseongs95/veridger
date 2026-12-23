// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Antigravity PreToolUse. The host conversation id is {@code conversationId}; a call of a subagent that only reads is signed
 * for {@code rootConversationId} instead (see {@link #author}). MCP calls arrive either directly
 * (tool name {@code mcp:<server><sep>...}, arguments in {@code toolCall.args}) or wrapped in {@code call_mcp_tool},
 * whose {@code args} carry {@code ServerName}, {@code ToolName} and {@code Arguments} (an object or a JSON object
 * text). The server is the audience of the signature: only the shapes below are signed, for the server in the name or
 * in {@code ServerName}.
 * {@code overwrite} is merged into the host's tool args, so a direct call overwrites only {@code _hostAttestation}
 * and a wrapped call overwrites only {@code Arguments},
 * in its original form. Only {@code allow} is used: no
 * auto-approval, the host's permission policy stays in force. The host ignores a failing hook process, so
 * malformed input is denied explicitly with exit 0.
 *
 * <p>The tool names that are stamped:
 * <ul>
 * <li>Direct: {@code mcp:<server><sep><tool>} or {@code mcp:<server><sep><prefix>_<tool>} with a separator of
 *     {@code :}, {@code /} or {@code _}; a name without a server ({@code mcp:ledger_issue_save}) names no server and is
 *     not stamped. The prefix before the tool must be the server itself or one of Veridger's canonical gateway prefixes
 *     ({@code ledger} or {@code veridger}).
 * <li>{@code call_mcp_tool}: the {@code ServerName} of the envelope, and a {@code ToolName} of {@code <tool>} or
 *     {@code <prefix>_<tool>} where {@code <prefix>} is {@code ServerName}, {@code ledger}, or {@code veridger}.
 * </ul>
 * The {@code <tool>} is {@code ledger_<op>} or one of the attachment tools {@code artifact_begin} ... {@code artifact_read};
 * it is one of the twenty known ones, exactly.
 */
@Component
record AntigravityDialect(JsonCodec codec) implements HostDialect {

    // SLF4J at DEBUG, like the rest of the hook: see HookCli for why.
    private static final Logger LOG = LoggerFactory.getLogger(AntigravityDialect.class);
    private static final String WRAPPER_TOOL = "call_mcp_tool";
    private static final String DIRECT_PREFIX = "mcp:";
    /** Group 1 is the server, group 2 the canonical tool name; compiled once. */
    private static final Pattern DIRECT_TOOL_NAME = Pattern.compile("^mcp:([" + McpToolName.SERVER_CHARACTERS + "]{1,"
            + McpToolName.MAX_SERVER_LENGTH + "}?)[:/_](?:(?:\\1|" + McpToolName.gatewayPrefixAlternation() + ")_)?"
            + WriteTool.alternation() + "$");
    /**
     * Group 1 is the prefix, if the tool name has one, group 2 the canonical tool name; the prefix must be allowed for
     * the {@code ServerName} of the envelope by {@link McpToolName#isAllowedGatewayPrefix}, which {@link #envelopeName}
     * checks. Compiled once, not per call.
     */
    private static final Pattern ENVELOPE_TOOL_NAME = Pattern.compile("^(?:([" + McpToolName.SERVER_CHARACTERS + "]{1,"
            + McpToolName.MAX_SERVER_LENGTH + "})_)?" + WriteTool.alternation() + "$");

    @Override
    public Client client() {
        return Client.ANTIGRAVITY;
    }

    @Override
    public Intake read(byte[] stdin) throws JacksonException {
        AntigravityEvent event = codec.readEvent(stdin, AntigravityEvent.class);
        if (event == null || event.toolCall() == null || event.toolCall().name() == null) {
            return new Intake.Skip();
        }
        String toolName = event.toolCall().name();
        JsonNode args = event.toolCall().args();
        if (WRAPPER_TOOL.equals(toolName)) {
            return readWrapped(args, event);
        }
        if (toolName.startsWith(DIRECT_PREFIX)) {
            return directName(toolName)
                    .<Intake>map(called -> new Intake.Attest(args, author(event, called.tool()), Intake.ArgumentForm.DIRECT,
                            called.tool(), called.server()))
                    .orElseGet(Intake.Skip::new);
        }
        return new Intake.Skip();
    }

    /**
     * The conversation that the call is signed for. A subagent has its own {@code conversationId}, to which nobody grants
     * anything, so its reads use the grants of the root conversation; the direct parent would not do, as it can be a subagent
     * too. Everything else stays with the conversation that makes the call: the server keeps apart who wrote and who reviewed,
     * and a subagent must not act as its root. An event without a valid root is signed for the calling conversation, and one
     * without a valid {@code conversationId} is refused whatever its root says.
     */
    private static HostIdentity author(AntigravityEvent event, WriteTool tool) {
        HostIdentity own = HostIdentity.of(event.conversationId());
        return switch (tool.subagentAuthor()) {
            case OWN -> own;
            case ROOT -> own instanceof HostId && HostIdentity.of(event.rootConversationId()) instanceof HostId root
                    ? root : own;
        };
    }

    /** A direct MCP call: {@code mcp:<server><sep>[<server>_]<tool>}. */
    private static Optional<McpToolName> directName(String hostToolName) {
        Matcher matcher = DIRECT_TOOL_NAME.matcher(hostToolName);
        return matcher.matches() ? McpToolName.ofName(matcher.group(1), matcher.group(2)) : Optional.empty();
    }

    /** {@code call_mcp_tool}: the {@code ServerName} and the {@code ToolName} of the envelope. */
    private static Optional<McpToolName> envelopeName(@Nullable String serverName, @Nullable String toolName) {
        if (McpToolName.notServerName(serverName) || toolName == null) {
            return Optional.empty();
        }
        Matcher matcher = ENVELOPE_TOOL_NAME.matcher(toolName);
        // no prefix, the ServerName itself, or a canonical Veridger gateway prefix (ledger/veridger)
        if (!matcher.matches() || !McpToolName.isAllowedGatewayPrefix(serverName, matcher.group(1))) {
            return Optional.empty();
        }
        return McpToolName.ofName(serverName, matcher.group(2));
    }

    private Intake readWrapped(@Nullable JsonNode args, AntigravityEvent event) {
        if (args == null || !args.isObject()) {
            return new Intake.Skip();
        }
        // Fast-path skip for non-Veridger call_mcp_tool calls before full Jackson record binding.
        JsonNode serverNode = args.get("ServerName");
        JsonNode toolNode = args.get("ToolName");
        if (serverNode == null || !serverNode.isString() || toolNode == null || !toolNode.isString()) {
            return new Intake.Skip();
        }
        return envelopeName(serverNode.stringValue(), toolNode.stringValue())
                .flatMap(called -> codec.bindWrapper(args)
                        .map(wrapper -> attestEnvelope(wrapper, called, author(event, called.tool()))))
                .orElseGet(Intake.Skip::new);
    }

    private Intake attestEnvelope(WrapperCall wrapper, McpToolName called, HostIdentity host) {
        if (wrapper.hostAttestation() != null) {
            return new Intake.Refuse(Refusal.RESERVED_FIELD);
        }
        WriteTool tool = called.tool();
        String server = called.server();
        JsonNode arguments = wrapper.arguments();
        if (arguments == null || !arguments.isString()) {
            return new Intake.Attest(arguments, host, Intake.ArgumentForm.EMBEDDED_OBJECT, tool, server);
        }
        try {
            return new Intake.Attest(codec.read(arguments.stringValue().getBytes(StandardCharsets.UTF_8)), host,
                    Intake.ArgumentForm.EMBEDDED_TEXT, tool, server);
        } catch (JacksonException notJson) {
            LOG.debug("the Arguments text is not JSON", notJson);
            return new Intake.Refuse(Refusal.ARGUMENTS_NOT_JSON_OBJECT);
        }
    }

    @Override
    public Response malformedInput() {
        return deny(Refusal.MALFORMED_INPUT);
    }

    @Override
    public Response notLedgerCall() {
        return new Response.Silent();
    }

    @Override
    public Response deny(Refusal reason) {
        return new Response.Document(new HostDocument.Decision("deny", reason.message(), null));
    }

    @Override
    public Response allow(Intake.Attest call, Verdict.Stamped stamped) {
        HostDocument.Overwrite overwrite = switch (call.form()) {
            case DIRECT -> new HostDocument.Overwrite.Attestation(stamped.attestation());
            case EMBEDDED_OBJECT -> new HostDocument.Overwrite.ObjectArguments(stamped.arguments());
            case EMBEDDED_TEXT -> new HostDocument.Overwrite.TextArguments(codec.writeText(stamped.arguments()));
        };
        return new Response.Document(new HostDocument.Decision("allow", null, overwrite));
    }
}
