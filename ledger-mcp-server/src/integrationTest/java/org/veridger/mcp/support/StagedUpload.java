// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import tools.jackson.databind.JsonNode;

/** An attachment that {@code artifact_begin} staged: its id and its files, read from the raw data of the wire. */
public record StagedUpload(String attachmentId, List<File> files) {

    /** One staged file: its upload id and the signed ticket of its transfer. */
    public record File(String uploadId, String ticket) {
    }

    /** Stages the files under an operation key of their own. */
    public static StagedUpload begin(McpSession session, String author, byte[]... files) {
        return begin(session, author, UUID.randomUUID().toString(), files);
    }

    /** Stages the files under the operation key. */
    public static StagedUpload begin(McpSession session, String author, String operationKey, byte[]... files) {
        List<BeginFile> declared = new ArrayList<>();
        for (byte[] file : files) {
            declared.add(BeginFile.of("file-" + declared.size() + ".bin", "application/octet-stream", file));
        }
        var result = session.call("artifact_begin", Begin.ofBundle(operationKey, declared, author));
        assertThat(result.isError()).isFalse();
        JsonNode data = session.mapper().valueToTree(result.structuredContent()).path("data");
        List<File> staged = data.path("files").valueStream()
                .map(file -> new File(file.path("uploadId").asString(), file.path("uploadTicket").asString())).toList();
        return new StagedUpload(data.path("attachmentId").asString(), staged);
    }

    /** The first file, which is the only one of most tests. */
    public File first() {
        return files.getFirst();
    }
}
