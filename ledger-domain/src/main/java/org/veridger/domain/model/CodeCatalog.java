// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;

/** The entries of one code list; decides whether a code may be written to a column. */
public record CodeCatalog(CodeGroup group, List<CommonCode> entries) {

    public CodeCatalog {
        entries = List.copyOf(entries);
    }

    /** The active codes, ordered by sort order then code. */
    public List<CodeValue> validCodes() {
        return entries.stream().filter(CommonCode::active)
                .sorted(Comparator.comparingInt(CommonCode::sortOrder).thenComparing(c -> c.code().value()))
                .map(CommonCode::code).toList();
    }

    /**
     * The direction of an entry, whatever its state (a retired kind still has relations, and an unlink must find them);
     * none when the catalog has no such code.
     */
    public Optional<CodeDirection> directionOf(CodeValue code) {
        return entries.stream().filter(e -> Objects.equals(e.code(), code)).map(CommonCode::direction).findFirst();
    }

    /**
     * Checks the code of a required column about to be written.
     *
     * @param column    the column, for the message, for example {@code issue.severity}
     * @param candidate the code the write wants to store
     * @param current   the code the row holds now, or {@code null} for an insert
     * @throws ValidationException CODE_REQUIRED for none, CODE_INVALID for an unknown or retired code. A retired
     *         code is tolerated only when the row already holds it and the group is not always-active.
     */
    public void check(String column, @Nullable CodeValue candidate, @Nullable CodeValue current) {
        List<String> valid = validCodes().stream().map(CodeValue::value).toList();
        String validText = String.join(", ", valid);
        if (candidate == null) {
            throw new ValidationException(ValidationCode.CODE_REQUIRED, List.of(column, validText, group.name()),
                    List.of(new ValidationIssue(column, ValidationReason.REQUIRED, List.of(), valid)),
                    Map.of("valid", valid), null);
        }
        Optional<CommonCode> entry = entries.stream().filter(e -> Objects.equals(e.code(), candidate)).findFirst();
        boolean known = entry.isPresent();
        boolean retired = entry.filter(e -> !e.active()).isPresent();
        boolean unchanged = Objects.equals(candidate, current);
        if (!known || (retired && (group.alwaysActive() || current == null || !unchanged))) {
            boolean holdsRetiredValue = group.alwaysActive() && known;
            throw new ValidationException(ValidationCode.CODE_INVALID,
                    List.of(column, candidate.value(), group.name(), validText),
                    List.of(new ValidationIssue(column, ValidationReason.NOT_ACTIVE_CODE, List.of(), valid)),
                    Map.of("valid", valid, "holdsRetiredValue", List.of(Boolean.toString(holdsRetiredValue))), null);
        }
    }
}
