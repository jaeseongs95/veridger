// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.Optional;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectCode;

/**
 * Code of a work rule set: shares the exact format and namespace with {@link ProjectCode} (upper-case letters, digits,
 * and underscores, no hyphens).
 */
public record WorkRuleSetCode(String value) {

    public WorkRuleSetCode {
        if (value == null || !ProjectCode.FORMAT.matcher(value).matches()) {
            throw ValidationException.invalid("set_code", ValidationReason.MUST_MATCH, ProjectCode.FORMAT.pattern());
        }
    }

    public static WorkRuleSetCode of(String value) {
        return new WorkRuleSetCode(value);
    }

    public static WorkRuleSetCode of(ProjectCode code) {
        return new WorkRuleSetCode(code.value());
    }

    public static Optional<WorkRuleSetCode> parse(String value) {
        return value != null && ProjectCode.FORMAT.matcher(value).matches()
                ? Optional.of(new WorkRuleSetCode(value))
                : Optional.empty();
    }
}
