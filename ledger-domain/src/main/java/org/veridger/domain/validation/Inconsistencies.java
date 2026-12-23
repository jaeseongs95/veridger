// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.validation;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.VisibleText;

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

    /** Adds the issue when {@code text} holds a character that a field of its lines may not hold; a missing text holds none. */
    public Inconsistencies whenDisallowed(@Nullable String text, boolean multiLine, String path) {
        int bad = text == null ? -1 : VisibleText.firstDisallowed(text, multiLine);
        return bad < 0 ? this : when(true, path, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
    }

    public List<ValidationIssue> list() {
        return List.copyOf(issues);
    }
}
