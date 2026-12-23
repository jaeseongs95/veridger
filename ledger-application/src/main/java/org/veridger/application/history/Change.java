// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.jspecify.annotations.Nullable;

/** One changed field of a history row: the value before and after, written as the JSON array {@code [before, after]}. */
@JsonFormat(shape = JsonFormat.Shape.ARRAY)
@JsonPropertyOrder({"before", "after"})
public record Change(@Nullable String before, @Nullable String after) {
}
