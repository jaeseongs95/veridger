// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;

/**
 * Where the code coverage of a milestone stands against the minimums of its project: none is set ({@code NO_MINIMUM}), a run
 * reported enough ({@code MET}) or too little ({@code NOT_MET}), or no run reported any ({@code NOT_REPORTED}), which never counts
 * as met.
 */
public enum CoverageStanding implements Token {
    NO_MINIMUM,
    MET,
    NOT_MET,
    NOT_REPORTED;

    /**
     * @param latest      the coverage that the latest run of the milestone reported, or null
     * @param lineMinimum the least percentage of lines, or null when the project sets none; {@code branchMinimum} likewise
     */
    public static CoverageStanding of(@Nullable CodeCoverage latest, @Nullable Integer lineMinimum,
            @Nullable Integer branchMinimum) {
        if (lineMinimum == null && branchMinimum == null) {
            return NO_MINIMUM;
        }
        if (latest == null) {
            return NOT_REPORTED;
        }
        boolean met = (lineMinimum == null || latest.lines().reaches(lineMinimum))
                && (branchMinimum == null || latest.branches().reaches(branchMinimum));
        return met ? MET : NOT_MET;
    }

    @Override
    public String token() {
        return name();
    }
}
