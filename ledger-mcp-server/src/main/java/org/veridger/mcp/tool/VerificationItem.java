// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.domain.rule.CheckOutcome;

/**
 * One check item of a verification record on the wire: what was checked, how, what was expected, what was found, and the
 * outcome ({@code PASS}, {@code FAIL} or {@code NA}).
 */
public record VerificationItem(@JsonProperty("what") String what, @JsonProperty("how") String how,
        @JsonProperty("expected") String expected, @JsonProperty("actual") String actual,
        @JsonProperty("outcome") @Choice(from = CheckOutcome.class) String outcome,
        @JsonProperty("rule_id") String ruleId) {

    /** The items as the application takes them; a missing entry stays missing (the operation refuses it with its place). */
    public static List<RecordVerificationCommand.ItemInput> inputs(List<VerificationItem> items) {
        return items == null ? null : items.stream()
                .map(i -> i == null ? null : new RecordVerificationCommand.ItemInput(i.what(), i.how(), i.expected(),
                        i.actual(), i.outcome(), i.ruleId()))
                .toList();
    }
}
