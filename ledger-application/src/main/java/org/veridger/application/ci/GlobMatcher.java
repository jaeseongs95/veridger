// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Linear-time non-backtracking wildcard matcher ({@code *} matches zero or more characters, {@code ?} matches one
 * character). Runs in O(N*M) worst-case without regular expression compilation, eliminating catastrophic backtracking.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class GlobMatcher {

    /** Returns {@code true} when {@code text} matches {@code pattern} under {@code *} / {@code ?} glob semantics. */
    public static boolean matches(@Nullable String pattern, @Nullable String text) {
        if (pattern == null || text == null) {
            return false;
        }
        int pi = 0;
        int ti = 0;
        int starIdx = -1;
        int matchIdx = 0;
        int pLen = pattern.length();
        int tLen = text.length();
        while (ti < tLen) {
            if (pi < pLen && (pattern.charAt(pi) == '?' || pattern.charAt(pi) == text.charAt(ti))) {
                pi++;
                ti++;
            } else if (pi < pLen && pattern.charAt(pi) == '*') {
                starIdx = pi;
                matchIdx = ti;
                pi++;
            } else if (starIdx != -1) {
                pi = starIdx + 1;
                matchIdx++;
                ti = matchIdx;
            } else {
                return false;
            }
        }
        while (pi < pLen && pattern.charAt(pi) == '*') {
            pi++;
        }
        return pi == pLen;
    }

    /** Returns {@code true} when {@code pattern} contains only wildcard characters ({@code *}, {@code ?}) and whitespace. */
    public static boolean isWildcardOnly(@Nullable String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return true;
        }
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c != '*' && c != '?' && !Character.isWhitespace(c)) {
                return false;
            }
        }
        return true;
    }
}
