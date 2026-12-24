// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** Which items of a milestone a page of its items shows. */
@RequiredArgsConstructor
public enum MilestoneItemView implements Token {
    /** The items that still keep the milestone from being closed. */
    OPEN("open"),
    /** The items that count as done although nobody verified them: rejected, merged or cancelled. */
    UNVERIFIED("unverified"),
    /** Every item. */
    ALL("all");

    @Getter
    private final String token;
}
