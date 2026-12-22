// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.jspecify.annotations.Nullable;

/**
 * How much a result weighs when several results become one, from the least to the most: any error decides, then any failure,
 * then a pass that needed a retry, then a pass; results that were all skipped are skipped. The weight does not depend on the
 * order of the results, so neither does what they become.
 */
enum ResultGrade {
    SKIPPED,
    PASSED,
    PASSED_ON_RETRY,
    FAILED,
    BROKEN;

    static ResultGrade of(TestOutcome outcome, boolean flaky) {
        return switch (outcome) {
            case SKIP -> SKIPPED;
            case PASS -> flaky ? PASSED_ON_RETRY : PASSED;
            case FAIL -> FAILED;
            case ERROR -> BROKEN;
        };
    }

    /**
     * The message of the graver of two results. Of two results of one grade it is the message that sorts first, so the order of
     * the two does not matter; a result without a message gives way to one that has it.
     */
    static @Nullable String message(ResultGrade first, @Nullable String firstMessage, ResultGrade second,
            @Nullable String secondMessage) {
        int order = first.compareTo(second);
        if (order != 0) {
            return order > 0 ? firstMessage : secondMessage;
        }
        if (firstMessage == null || secondMessage == null) {
            return firstMessage == null ? secondMessage : firstMessage;
        }
        return firstMessage.compareTo(secondMessage) <= 0 ? firstMessage : secondMessage;
    }
}
