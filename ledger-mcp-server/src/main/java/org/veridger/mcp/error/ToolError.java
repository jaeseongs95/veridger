// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The structured content of a failed tool call: the error token of the contract, the message in English and the
 * context. {@code details} is the context of the failure (for example the valid codes); {@code issues} lists what
 * is wrong with each argument when the call was refused as invalid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolError(@JsonProperty("code") String code, @JsonProperty("message") String message,
        @JsonProperty("details") @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, List<String>> details,
        @JsonProperty("issues") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Issue> issues) {

    public ToolError(String code, String message, @Nullable Map<String, List<String>> details,
            @Nullable List<Issue> issues) {
        this.code = code;
        this.message = message;
        this.details = details == null ? Map.of() : Map.copyOf(details);
        this.issues = issues == null ? List.of() : List.copyOf(issues);
    }

    /** One thing wrong with an argument: where, why (in English) and the allowed values when the set is closed. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Issue(@JsonProperty("path") String path, @JsonProperty("reason") String reason,
            @JsonProperty("allowed") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> allowed) {

        public Issue(String path, String reason, @Nullable List<String> allowed) {
            this.path = path;
            this.reason = reason;
            this.allowed = allowed == null ? List.of() : List.copyOf(allowed);
        }
    }
}
