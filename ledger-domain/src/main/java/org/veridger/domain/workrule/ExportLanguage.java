// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/** Closed set of the languages that the work rules are exported in ({@link WorkRuleMarkdown}). */
@RequiredArgsConstructor
public enum ExportLanguage implements Token {
    EN("en"),
    KO("ko");

    @Getter
    private final String token;

    /** Parses the token of a language, whose invisible edges are trimmed; {@code null} or blank defaults to {@link #EN}. */
    public static ExportLanguage parseOrDefault(String field, @Nullable String raw) {
        String text = VisibleText.text(field, raw, false, true);
        return text == null ? EN : Tokens.parse(field, text, values());
    }
}
