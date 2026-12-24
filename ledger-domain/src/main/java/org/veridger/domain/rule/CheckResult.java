// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** Outcome of an external check, review, test, or inspection attached to a deliverable. */
@RequiredArgsConstructor
public enum CheckResult implements Token {
    PASSED("passed"),
    FAILED("failed"),
    CANCELLED("cancelled");

    @Getter
    private final String token;
}
