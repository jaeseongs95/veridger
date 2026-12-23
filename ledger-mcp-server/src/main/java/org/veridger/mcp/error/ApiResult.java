// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;

/**
 * Standard {@code ApiResult.v1} envelope returned by every MCP tool call.
 *
 * @param schemaVersion contract schema version ({@code "1.0.0"})
 * @param ok            {@code true} when the call succeeded and {@code data} holds the payload ({@code error} omitted);
 *                      {@code false} when {@code error} holds the structured refusal ({@code data} omitted)
 * @param data          tool output record on success, omitted on failure
 * @param error         structured {@link ToolError} on failure, omitted on success
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResult<T>(
        @JsonProperty("schemaVersion") String schemaVersion,
        @JsonProperty("ok") boolean ok,
        @JsonProperty("data") @Nullable T data,
        @JsonProperty("error") @Nullable ToolError error) {

    public static final String SCHEMA_VERSION = "1.0.0";

    public static <T> ApiResult<T> ok(T data) {
        return new ApiResult<>(SCHEMA_VERSION, true, data, null);
    }

    public static <T> ApiResult<T> failed(ToolError error) {
        return new ApiResult<>(SCHEMA_VERSION, false, null, error);
    }
}
