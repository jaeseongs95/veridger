// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.IssueId;

/**
 * Identifier of a work rule proposal: {@code <SET_CODE>-P-NNNN} (at least 4 zero-padded digits). Issued only by the
 * server from {@code work_rule_set.next_proposal_no}.
 */
public record WorkRuleProposalId(String value) {

    private static final String SEPARATOR = "-P-";

    private static final int MAX_DIGITS = 18;

    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-P-([0-9]{4," + MAX_DIGITS + "})");

    public WorkRuleProposalId(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed("proposal_id");
        }
        this.value = value;
    }

    public static WorkRuleProposalId of(@Nullable String value) {
        return new WorkRuleProposalId(value);
    }

    public static WorkRuleProposalId of(WorkRuleSetCode setCode, long number) {
        return new WorkRuleProposalId(setCode.value() + SEPARATOR + IssueId.zeroPadded(number));
    }

    public static Optional<WorkRuleProposalId> parse(@Nullable String value) {
        return value != null && FORMAT.matcher(value).matches()
                ? Optional.of(new WorkRuleProposalId(value))
                : Optional.empty();
    }

    public static ValidationException malformed(String field) {
        return ValidationException.invalid(field, ValidationReason.WORK_RULE_PROPOSAL_ID_FORMAT);
    }

    public WorkRuleSetCode setCode() {
        return WorkRuleSetCode.of(value.substring(0, value.indexOf(SEPARATOR)));
    }

    public long number() {
        return Long.parseLong(value.substring(value.indexOf(SEPARATOR) + SEPARATOR.length()));
    }
}
