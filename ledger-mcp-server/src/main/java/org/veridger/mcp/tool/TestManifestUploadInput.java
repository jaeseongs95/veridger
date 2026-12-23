// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.domain.rule.TestIngestFormat;

/** A test manifest file, format version 3, to send over HTTP on the wire: its size in bytes and its SHA-256. */
public record TestManifestUploadInput(@JsonProperty("size") @Nullable Long size,
        @JsonProperty("sha256") @Nullable String sha256) {

    public static TestResultsCommand.@Nullable UploadInput input(@Nullable TestManifestUploadInput upload) {
        return upload == null ? null : new TestResultsCommand.UploadInput(upload.size(), upload.sha256(),
                TestIngestFormat.MANIFEST_NDJSON.name());
    }
}
