// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands;

/** One declared file entry in an {@code artifact_begin} request. */
public record BeginFileInput(
        @JsonProperty("fileName") @JsonPropertyDescription("param.artifact_file_name") String fileName,
        @JsonProperty("mediaType") @JsonPropertyDescription("param.artifact_media_type") String mediaType,
        @JsonProperty("size") @JsonPropertyDescription("param.artifact_size") long size,
        @JsonProperty("sha256") @JsonPropertyDescription("param.artifact_sha256") String sha256) {

    /** The files of an {@code artifact_begin} call as the application takes them; a missing list or entry stays missing. */
    public static UploadCommands.Begin command(String operationKey, @Nullable List<@Nullable BeginFileInput> files,
            @Nullable String purpose) {
        List<UploadCommands.@Nullable BeginFile> commandFiles = files == null ? null : files.stream()
                .map(f -> f == null ? null
                        : new UploadCommands.BeginFile(f.fileName(), f.mediaType(), f.size(), f.sha256()))
                .toList();
        return new UploadCommands.Begin(operationKey, commandFiles, purpose);
    }
}
