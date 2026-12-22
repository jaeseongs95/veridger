// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** Lifecycle state of a cataloged test case ({@code test_case.state}). */
public enum TestCaseState implements Token {
    ACTIVE,
    RETIRED;

    @Override
    public String token() {
        return name();
    }

    /** Parses a case-insensitive state wire token, throwing {@code VALIDATION_FAILED} on unknown values. */
    public static TestCaseState parse(String field, @Nullable String raw) {
        String normalized = raw == null ? null : VisibleText.token(raw).toUpperCase(Locale.ROOT);
        return Tokens.parse(field, normalized, values());
    }
}
