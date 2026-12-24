// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import java.util.Locale;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** What the ledger holds work in, each reported as done by the one who did it and approved by somebody else. */
@RequiredArgsConstructor
@Getter(AccessLevel.PACKAGE)
enum Unit {
    ISSUE("RESOLVED", "OPEN", Map.of("title", "The total ignores the discount", "category", "ARC", "severity", "P2",
            "symptom", "The total is the price without the discount", "root_cause", "")),
    SPEC("COMPLETED", "ACTIVE", Map.of("title", "Totals follow the discount", "summary", "A total subtracts the discount")),
    TASK("COMPLETED", "ACTIVE", Map.of("title", "Subtract the discount", "purpose", "The total is what is paid",
            "success_condition", "A discounted cart shows the lower total"));

    /** The state in which the work is reported as done and waits for its review. */
    private final String reported;
    /** The state that a review sends the work back to. */
    private final String working;
    /** The fields that a new record needs. */
    private final Map<String, Object> fields;

    /** The name that the tools know it by. */
    String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The tool that creates and edits it. */
    String saveTool() {
        return "ledger_" + token() + "_save";
    }
}
