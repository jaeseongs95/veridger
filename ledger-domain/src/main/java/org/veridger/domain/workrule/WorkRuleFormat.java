// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/** Closed set of output formats supported by {@code ledger_rules}. */
public enum WorkRuleFormat implements Token {
    JSON("json"),
    MARKDOWN("markdown");

    private final String token;

    WorkRuleFormat(String token) {
        this.token = token;
    }

    @Override
    public String token() {
        return token;
    }

    /** Parses a case-insensitive format token; {@code null} or blank defaults to {@link #JSON}. */
    public static WorkRuleFormat parseOrDefault(String field, @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return JSON;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return Tokens.parse(field, normalized, values());
    }
}
