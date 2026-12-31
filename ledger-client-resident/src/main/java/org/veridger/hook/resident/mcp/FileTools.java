// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.veridger.client.attachment.AttachmentTransfers;
import org.veridger.client.attachment.PreparedFile;
import org.veridger.client.attachment.TransferException;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.hook.CallAttestations;
import org.veridger.hook.CallRefusedException;
import org.veridger.hook.WriteTool;
import org.veridger.hook.keys.PrivateFolders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The two tools for the files of this PC, which the server cannot reach: {@code artifact_upload} makes an attachment of files, and
 * {@code artifact_download} brings the files of an attachment into a folder. Each is one call for the agent and several calls to the
 * server, which this program signs for the session that has signed the one call. What the server refuses, it refuses with its own
 * answer. The agent sees no ticket and no address of a transfer.
 */
@Component
@Lazy
@Slf4j
@RequiredArgsConstructor
class FileTools {

    private static final Set<WriteTool> TOOLS = Set.of(WriteTool.ARTIFACT_UPLOAD, WriteTool.ARTIFACT_DOWNLOAD);
    /** The version of the envelope that every tool of the server answers in. */
    private static final String SCHEMA_VERSION = "1.0.0";
    private static final String FILE_INVALID = "ATTACHMENTS_FILE_INVALID";
    private static final String ATTACHMENT_ID = "attachmentId";
    private static final String FILES = "files";

    private final CallAttestations attestations;
    private final ServerCalls server;
    private final ServerConnections connections;
    private final PrivateFolders privateFolders;
    private final AttachmentTransfers transfers;
    private final JsonMapper mapper;

    /** The file tool that this message of an agent calls. */
    static Optional<WriteTool> called(JsonNode message) {
        String tool = Objects.equals("tools/call", message.path("method").asString("")) && message.hasNonNull("id")
                ? message.path("params").path("name").asString("") : "";
        return TOOLS.stream().filter(own -> Objects.equals(own.canonicalName(), tool)).findFirst();
    }

    /** One call of an agent on its way: its MCP session, and the session that has signed it. */
    private record Call(AgentSession agent, CallAttestations.Session session, JsonNode arguments) {
    }

    /**
     * Carries out the call and gives the message that answers it.
     *
     * @throws NoToolAnswerException   if the server did not carry out one of the calls to it, with its answer
     * @throws ResourceAccessException if the server gave no answer
     */
    JsonNode call(WriteTool tool, JsonNode message, AgentSession agent) throws IOException {
        JsonNode arguments = message.path("params").path("arguments");
        ObjectNode answer;
        try {
            Call call = new Call(agent, attestations.verified(tool, arguments), arguments);
            answer = (ObjectNode) (tool == WriteTool.ARTIFACT_UPLOAD ? upload(call) : download(call));
        } catch (CallRefusedException refused) {
            answer = refusal(refused.code(), String.valueOf(refused.getMessage()));
        } catch (TransferException failed) {
            LOG.warn("{} did not succeed: {}", tool.canonicalName(), failed.code());
            answer = refusal(failed.code(), String.valueOf(failed.getMessage()));
        }
        answer.set("id", message.path("id"));
        return answer;
    }

    // ---- the two tools ----

    private JsonNode upload(Call call) throws IOException {
        List<Path> files = new ArrayList<>();
        for (JsonNode file : call.arguments().path(FILES)) {
            files.add(path(file.asString("")));
        }
        if (files.isEmpty()) {
            throw new CallRefusedException("VALIDATION_FAILED", "files: give the absolute path of at least one file.", null);
        }
        ObjectNode bundle = mapper.createObjectNode();
        for (String given : List.of("operationKey", "purpose")) {
            if (call.arguments().hasNonNull(given)) {
                bundle.set(given, call.arguments().path(given));
            }
        }
        bundle.set(FILES, mapper.valueToTree(transfers.prepare(files)));
        JsonNode begun = ask(call, WriteTool.ARTIFACT_BEGIN, bundle);
        if (refused(begun)) {
            return begun;
        }
        transfers.send(files, data(begun).toString(), call.agent().connection().server());
        return askNext(call, WriteTool.ARTIFACT_FINISH, attachment(data(begun).path(ATTACHMENT_ID)));
    }

    private JsonNode download(Call call) throws IOException {
        Path folder = path(call.arguments().path("folder").asString(""));
        JsonNode status = ask(call, WriteTool.ARTIFACT_STATUS, attachment(call.arguments().path(ATTACHMENT_ID)));
        if (refused(status)) {
            return status;
        }
        List<Wanted> wanted = wanted(data(status).path(FILES), folder);
        ArrayNode files = mapper.createArrayNode();
        for (Wanted file : wanted) {
            if (!file.there()) {
                JsonNode plan = askNext(call, WriteTool.ARTIFACT_READ,
                        attachment(call.arguments().path(ATTACHMENT_ID)).put("seq", file.seq()));
                if (refused(plan)) {
                    return plan;
                }
                transfers.receive(data(plan).toString(), file.target(), call.agent().connection().server());
            }
            files.addObject().put("seq", file.seq()).put("path", file.target().toString()).put("size", file.size())
                    .put("sha256", file.sha256());
        }
        ObjectNode data = attachment(call.arguments().path(ATTACHMENT_ID));
        data.set(FILES, files);
        return envelope(true, "data", data);
    }

    /** A file of an attachment and where it goes; {@code there} when an earlier call has brought it already. */
    private record Wanted(int seq, Path target, long size, String sha256, boolean there) {
    }

    /** The files of the attachment, all looked at before the first is written. */
    private List<Wanted> wanted(JsonNode files, Path folder) {
        List<Wanted> wanted = new ArrayList<>();
        Set<Path> targets = new HashSet<>();
        for (JsonNode file : files) {
            String name = file.path("fileName").asString("");
            Path target;
            try {
                target = folder.resolve(PinnedDirectory.requireChildName(name));
            } catch (InvalidPathException refused) {
                throw invalid(name, refused.getReason(), refused);
            }
            if (!targets.add(target)) {
                throw new CallRefusedException(FILE_INVALID, "The attachment has more than one file with the name " + name
                        + ", and one folder cannot take them. Use artifact_read and ledger-cli attachments-download for each.", null);
            }
            long size = file.path("size").asLong(-1);
            String sha256 = file.path("sha256").asString("");
            wanted.add(new Wanted(file.path("seq").asInt(-1), target, size, sha256, there(target, size, sha256)));
        }
        return wanted;
    }

    /** Whether the file is in its place, so that a call that broke off can be made again. Another file there is never replaced. */
    private boolean there(Path target, long size, String sha256) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        PreparedFile found = transfers.prepare(List.of(target)).getFirst();
        if (found.size() != size || !Objects.equals(sha256, found.sha256())) {
            throw new CallRefusedException(FILE_INVALID, "Another file is already at " + target
                    + ", and it is not replaced. Nothing was written. Give another folder.", null);
        }
        return true;
    }

    /** The path that an agent gave, which is a path of this PC and leads to nothing that the program keeps private. */
    private Path path(String given) {
        Path path;
        try {
            path = PathGuards.userPath(given);
        } catch (InvalidPathException refused) {
            throw invalid(given, refused.getReason(), refused);
        }
        if (!path.isAbsolute()) {
            throw new CallRefusedException(FILE_INVALID, "The path " + given + " cannot be used: it has to be absolute.", null);
        }
        try {
            if (privateFolders.hold(path, connections.folder().directory())) {
                throw new CallRefusedException(FILE_INVALID, "The path " + given
                        + " cannot be used: it is in a folder where the client hook keeps its keys and tokens.", null);
            }
        } catch (IOException unreadable) {
            throw invalid(given, "the folders above it cannot be read", unreadable);
        }
        return path;
    }

    private static CallRefusedException invalid(String given, String reason, Exception cause) {
        return new CallRefusedException(FILE_INVALID, "The path " + given + " cannot be used: " + reason + ".", cause);
    }

    // ---- the calls to the server ----

    private JsonNode ask(Call call, WriteTool tool, ObjectNode arguments) throws IOException {
        return server.call(call.agent(), tool, call.session().signed(tool, arguments));
    }

    /** As {@link #ask}, after a call that the server has answered: that a later one cannot be sent is not "nothing was sent". */
    private JsonNode askNext(Call call, WriteTool tool, ObjectNode arguments) throws IOException {
        try {
            return ask(call, tool, arguments);
        } catch (ResourceAccessException noAnswer) {
            LOG.debug("the server has not answered {}", tool.canonicalName(), noAnswer);
            throw new ResourceAccessException("the server went away after the first of the calls to it");
        }
    }

    private ObjectNode attachment(JsonNode id) {
        ObjectNode arguments = mapper.createObjectNode();
        arguments.set(ATTACHMENT_ID, id.isMissingNode() ? NullNode.getInstance() : id);
        return arguments;
    }

    private static boolean refused(JsonNode answer) {
        return !answer.path("result").path("structuredContent").path("ok").asBoolean(false);
    }

    private static JsonNode data(JsonNode answer) {
        return answer.path("result").path("structuredContent").path("data");
    }

    // ---- the answers of this program ----

    private ObjectNode refusal(String code, String message) {
        return envelope(false, "error", mapper.createObjectNode().put("code", code).put("message", message));
    }

    /** The result of a tool in the form that the tools of the server have. */
    private ObjectNode envelope(boolean ok, String member, ObjectNode value) {
        ObjectNode structured = mapper.createObjectNode().put("schemaVersion", SCHEMA_VERSION).put("ok", ok);
        structured.set(member, value);
        ObjectNode result = mapper.createObjectNode().put("isError", !ok);
        result.putArray("content").addObject().put("type", "text").put("text", ok ? structured.toString()
                : value.path("code").asString() + ": " + value.path("message").asString());
        result.set("structuredContent", structured);
        ObjectNode answer = mapper.createObjectNode().put("jsonrpc", "2.0");
        answer.set("result", result);
        return answer;
    }
}
