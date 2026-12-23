// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.validation;

import java.util.ArrayList;
import java.util.List;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** Collects the rules that a {@link SelfConsistent} record breaks. */
public final class Inconsistencies {

    private final List<ValidationIssue> issues = new ArrayList<>();

    /** Adds the issue when the rule is {@code broken}. */
    public Inconsistencies when(boolean broken, String path, ValidationReason reason, String... reasonArgs) {
        if (broken) {
            issues.add(new ValidationIssue(path, reason, List.of(reasonArgs), List.of()));
        }
        return this;
    }

    public List<ValidationIssue> list() {
        return List.copyOf(issues);
    }
}
