// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/** The revision of the work rules of a project: 0 and no digest before the first one, then the number with the digest of the rules. */
public record RulesRevision(@PositiveOrZero long no, @Nullable String sha256) implements SelfConsistent {

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when((no > 0) == (sha256 == null), "sha256", ValidationReason.SET_EXACTLY_FOR, "a revision above 0")
                .list();
    }
}
