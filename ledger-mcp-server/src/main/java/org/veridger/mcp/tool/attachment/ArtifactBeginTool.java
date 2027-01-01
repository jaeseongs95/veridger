// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.attachment;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.BeginFileInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.upload.AttachmentUploadTickets;

/** MCP attachment tool {@code artifact_begin}. */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class ArtifactBeginTool implements ToolAdapter {

    private final AttachmentFlow flow;
    private final AttachmentTransferProperties transfer;
    private final AttachmentUploadTickets uploads;

    @Override
    public String toolName() {
        return "artifact_begin";
    }

    @McpTool(name = "artifact_begin", description = "tool.artifact_begin", generateOutputSchema = true)
    public AttachmentOutputs.Begun begin(
            @McpToolParam(description = "param.artifact_operation_key") String operationKey,
            @McpToolParam(description = "param.artifact_files") List<BeginFileInput> files,
            @McpToolParam(description = "param.artifact_purpose", required = false) @Nullable String purpose,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return AttachmentOutputs.begun(
                flow.start(_hostAttestation, operationKey, BeginFileInput.files(files), purpose), uploads,
                transfer.url());
    }
}
