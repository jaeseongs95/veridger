// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.Objects;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OidcClaimMatch;

/**
 * One generic claim condition on an OIDC trust policy: matches an arbitrary JWT claim name against an expected string
 * (exact or glob). When {@code protectedFlag} is 1 (allowed only for {@link OidcClaimMatch#EXACT}), the owner marks
 * this rule as a protected-branch or protected-environment condition satisfying the prerequisite for {@code test_sync}.
 */
public record OidcClaimRule(String claim, OidcClaimMatch match, String expected, int protectedFlag) {

    public OidcClaimRule {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(match, "match");
        Objects.requireNonNull(expected, "expected");
        if (protectedFlag != 0 && protectedFlag != 1) {
            throw ValidationException.invalid("protected_condition", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
    }

    public boolean isProtected() {
        return protectedFlag == 1 && match == OidcClaimMatch.EXACT;
    }
}
