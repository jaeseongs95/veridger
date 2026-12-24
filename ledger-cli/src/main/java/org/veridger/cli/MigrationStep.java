// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The steps of {@code tests-migrate}, each one the first operand of the command. The steps that read and change the sources run
 * where the sources are, on a computer that has no ledger database.
 */
@RequiredArgsConstructor
public enum MigrationStep {
    EXPORT("export", true),
    PLAN("plan", false),
    RENUMBER("renumber", true),
    APPLY("apply", false);

    private final String word;
    /** Whether the step works on the ledger database. */
    @Getter
    private final boolean usesDatabase;

    /** The step that a word of the command line names. */
    public static Optional<MigrationStep> parse(String word) {
        for (MigrationStep step : values()) {
            if (Objects.equals(step.word, word)) {
                return Optional.of(step);
            }
        }
        return Optional.empty();
    }
}
