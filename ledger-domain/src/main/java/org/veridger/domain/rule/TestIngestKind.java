// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/** Closed set of CI test ingest kinds accepted by the CI HTTP ingest endpoint. */
public enum TestIngestKind implements Token {
    RESULTS("results"),
    MANIFEST("manifest");

    private final String token;

    TestIngestKind(String token) {
        this.token = token;
    }

    @Override
    public String token() {
        return token;
    }

    /** Parses a case-insensitive ingest kind; {@code null} or blank defaults to {@link #RESULTS}. */
    public static TestIngestKind parseOrDefault(String field, @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return RESULTS;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return Tokens.parse(field, normalized, values());
    }
}
