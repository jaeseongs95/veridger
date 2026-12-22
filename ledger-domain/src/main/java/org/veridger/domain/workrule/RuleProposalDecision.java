// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** Closed set of decisions a publisher or owner can record on a pending work rule proposal. */
public enum RuleProposalDecision implements Token {
    ACCEPT,
    REJECT;

    @Override
    public String token() {
        return name();
    }

    /** Parses a case-insensitive decision token, rejecting null, blank, or unknown values. */
    public static RuleProposalDecision parse(String field, @Nullable String raw) {
        String normalized = raw == null ? null : VisibleText.token(raw).toUpperCase(Locale.ROOT);
        return Tokens.parse(field, normalized, values());
    }
}
