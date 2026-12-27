// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * How much of the code the tests of one run executed: the lines and the branches that there are and those that ran, of the
 * sources of {@code commit}. The numbers are kept as they were counted, never as a percentage, so that they add up again.
 *
 * @param commit the full SHA-1 or SHA-256 name of the commit, in lowercase hexadecimal
 */
public record CodeCoverage(String commit, Part lines, Part branches) {

    /** The name of a commit as Git writes it in full. */
    public static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /** The most lines or branches that a coverage counts. */
    public static final long MAX_COUNT = 1_000_000_000_000L;

    /** How many there are and how many of them ran. */
    public record Part(long total, long covered) {

        public Part {
            if (total > MAX_COUNT || covered < 0 || covered > total) {
                throw new IllegalArgumentException("covered " + covered + " of " + total);
            }
        }

        /** Whether at least {@code percent} of 100 ran, by the counted numbers. Where there is nothing to run, nothing is missing. */
        boolean reaches(int percent) {
            return covered * 100 >= total * percent;
        }

        /** The percentage that ran with one decimal, rounded down so that 79.96 never reads as 80; null where there is nothing. */
        public @Nullable BigDecimal percent() {
            return total == 0 ? null
                    : BigDecimal.valueOf(covered * 100).divide(BigDecimal.valueOf(total), 1, RoundingMode.DOWN);
        }
    }

    public CodeCoverage {
        requireCommit(commit);
        if (lines.total() == 0) {
            throw new IllegalArgumentException("a coverage of no line");
        }
    }

    /** The name of a commit in full, or the failure of the field {@code commit}. */
    public static String requireCommit(@Nullable String commit) {
        if (commit == null || !COMMIT.matcher(commit).matches()) {
            throw ValidationException.invalid("commit", ValidationReason.MUST_MATCH, COMMIT.pattern());
        }
        return commit;
    }
}
