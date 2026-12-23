// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.domain.rule.TestIngestFormat;

/** A file of test results to send over HTTP on the wire: its size in bytes, its SHA-256 and its format. */
public record TestUploadInput(@JsonProperty("size") @Nullable Long size, @JsonProperty("sha256") @Nullable String sha256,
        @JsonProperty("format") @Choice(from = TestIngestFormat.class, only = {"JUNIT_XML", "TEST_NDJSON"})
        @Nullable String format) {

    public static TestResultsCommand.@Nullable UploadInput input(@Nullable TestUploadInput upload) {
        return upload == null ? null : new TestResultsCommand.UploadInput(upload.size(), upload.sha256(), upload.format());
    }
}
