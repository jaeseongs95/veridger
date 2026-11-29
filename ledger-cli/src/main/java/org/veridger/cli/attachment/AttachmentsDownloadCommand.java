// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Content;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliOptions;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.mcp.McpCheckCommand;
import org.veridger.cli.mcp.McpToolNamespace;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Transfers a verified attachment to a caller-chosen file without putting its body on stdout. */
@Component
public class AttachmentsDownloadCommand implements Command {

    private static final String PLAN = "plan";
    private static final String OUT = "out";
    private static final String URL = "url";
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    private final McpCheckCommand mcp;
    private final JsonMapper json;
    private final CliOutput output;

    AttachmentsDownloadCommand(McpCheckCommand mcp, JsonMapper json, CliOutput output) {
        this.mcp = mcp;
        this.json = json;
        this.output = output;
    }

    @Override
    public CliCommand name() {
        return CliCommand.ATTACHMENTS_DOWNLOAD;
    }

    @Override
    public Set<String> options() {
        return Set.of(PLAN, OUT, URL, McpCheckCommand.OAUTH);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Path planPath = AttachmentsPrepareCommand.parsePath(CliOptions.required(arguments, PLAN));
        Path target = AttachmentsPrepareCommand.parsePath(CliOptions.required(arguments, OUT)).toAbsolutePath().normalize();
        if (target.getParent() == null || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw invalid(target, "output already exists or is not a file path");
        }
        DownloadPlan plan = readPlan(planPath);
        URI endpoint = mcp.resolveEndpoint(CliOptions.valueOrNull(arguments, URL));
        String bearer = mcp.accessToken(endpoint, CliOptions.flag(arguments, McpCheckCommand.OAUTH));
        save(plan, target, endpoint, bearer);
        output.info(json.writeValueAsString(new Saved(target.toString(), plan.size(), plan.sha256())));
    }

    private DownloadPlan readPlan(Path path) {
        DownloadPlan plan;
        try {
            String body = Files.readString(path);
            plan = json.readValue(body.startsWith("\uFEFF") ? body.substring(1) : body, DownloadPlan.class);
        } catch (IOException | JacksonException invalid) {
            throw invalid(path, "expected the artifact_read data object");
        }
        if (plan == null || plan.size() == null || plan.size() < 0 || plan.sha256() == null
                || !SHA256.matcher(plan.sha256()).matches() || plan.downloadTicket() == null
                || plan.downloadTicket().length() > 2048 || !TICKET.matcher(plan.downloadTicket()).matches()) {
            throw invalid(path, "expected a valid artifact_read plan");
        }
        return plan;
    }

    private void save(DownloadPlan plan, Path target, URI endpoint, String bearer) {
        try {
            Path temporary = Files.createTempFile(target.getParent(), ".veridger-download-", ".part");
            try {
                receive(plan, endpoint, bearer, temporary);
                var actual = PreparedFile.measure(temporary);
                if (plan.size() != actual.size() || !Objects.equals(plan.sha256(), actual.sha256())) {
                    throw invalid(target, "downloaded size or SHA-256 does not match");
                }
                Files.move(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException failure) {
            throw invalid(target, "could not store or complete the download");
        }
    }

    private void receive(DownloadPlan plan, URI endpoint, String bearer, Path temporary) throws IOException {
        String shown = mcp.shown(endpoint);
        try (McpSyncClient client = mcp.openClient(endpoint, bearer, TIMEOUT);
                var sink = Files.newOutputStream(temporary, StandardOpenOption.TRUNCATE_EXISTING)) {
            McpToolNamespace tools = mcp.requireTools(client, shown, List.of("artifact_download_chunk"));
            long offset = 0L;
            while (offset < plan.size()) {
                DownloadChunk page = readChunk(client, shown, tools.tool("artifact_download_chunk"),
                        new DownloadChunkRequest(plan.downloadTicket(), offset, 262_144));
                byte[] data;
                try {
                    data = Base64.getDecoder().decode(page.data());
                } catch (IllegalArgumentException invalid) {
                    throw new FailureException(ErrorCode.MCP_FAILED, shown, "InvalidBase64");
                }
                if (page.offsetBytes() == null || page.offsetBytes() != offset || page.totalBytes() == null
                        || !Objects.equals(page.totalBytes(), plan.size()) || page.size() == null
                        || page.size() != data.length || data.length < 1) {
                    throw new FailureException(ErrorCode.MCP_FAILED, shown, "InvalidDownloadPage");
                }
                sink.write(data);
                offset += data.length;
            }
        }
    }

    private DownloadChunk readChunk(McpSyncClient client, String shown, String tool, DownloadChunkRequest request) {
        CallToolResult result = mcp.callTool(client, shown,
                () -> client.callTool(CallToolRequest.builder(tool)
                        .arguments(new JacksonMcpJsonMapper(json), json.writeValueAsString(request)).build()));
        if (result == null || Boolean.TRUE.equals(result.isError())) {
            throw new FailureException(ErrorCode.ATTACHMENTS_TOOL_REFUSED, "DOWNLOAD_REFUSED",
                    "artifact_download_chunk failed");
        }
        String raw = result.structuredContent() == null ? firstText(result, shown)
                : json.writeValueAsString(result.structuredContent());
        try {
            DownloadEnvelope envelope = json.readValue(raw, DownloadEnvelope.class);
            if (Boolean.FALSE.equals(envelope.ok()) || envelope.error() != null || envelope.data() == null) {
                throw new FailureException(ErrorCode.ATTACHMENTS_TOOL_REFUSED,
                        envelope.error() == null ? "DOWNLOAD_REFUSED" : envelope.error().code(),
                        "artifact_download_chunk failed");
            }
            return envelope.data();
        } catch (JacksonException malformed) {
            throw new FailureException(ErrorCode.MCP_FAILED, malformed, shown, "JacksonException");
        }
    }

    private static String firstText(CallToolResult result, String shown) {
        if (result.content() != null) {
            for (Content content : result.content()) {
                if (content instanceof TextContent text) {
                    return text.text();
                }
            }
        }
        throw new FailureException(ErrorCode.MCP_FAILED, shown, "EmptyContent");
    }

    private static UsageException invalid(Path path, String reason) {
        return new UsageException(ErrorCode.ATTACHMENTS_FILE_INVALID, path.toString(), reason);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DownloadPlan(String downloadTicket, Long size, String sha256) {
    }

    private record DownloadChunkRequest(String downloadTicket, long offsetBytes, int maxBytes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DownloadChunk(Long offsetBytes, Long totalBytes, Integer size, String data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DownloadError(String code) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DownloadEnvelope(Boolean ok, DownloadChunk data, DownloadError error) {
    }

    private record Saved(String path, long size, String sha256) {
    }
}
