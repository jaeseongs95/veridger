// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** What there is to do between the workers and the reviewers. */
@RequiredArgsConstructor
public enum ReviewWork implements Token {
    /** Work that was reported as finished and that nobody verified yet. */
    WAITING("waiting"),
    /** Work that a reviewer returned and that was not reported again yet. */
    RETURNED("returned");

    @Getter
    private final String token;
}
