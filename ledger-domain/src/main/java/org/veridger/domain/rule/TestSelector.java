// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A selector of a test scope and its match: the number of a case ({@code CASE}), a tag ({@code TAG}) or a {@code TEST_CASE_KIND}
 * code ({@code KIND}). Each matches the whole text and is case-sensitive.
 */
public record TestSelector(TestSelectorMode mode, TestPatternKind kind, String pattern) {

    /** The most characters of a pattern. */
    public static final int MAX_PATTERN = 1000;

    public TestSelector {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(pattern, "pattern");
    }

    /** The facts of a case that a selector reads: its number, its tags and its kind. */
    public record Candidate(String caseId, Set<String> tags, String kind) {
    }

    /** Whether the selector matches {@code candidate} (its mode aside). */
    public boolean matches(Candidate candidate) {
        return switch (kind) {
            case CASE -> Objects.equals(pattern, candidate.caseId());
            case TAG -> candidate.tags().contains(pattern);
            case KIND -> Objects.equals(pattern, candidate.kind());
        };
    }

    /**
     * The cases of {@code plan} that a scope of {@code selectors} holds: those that an INCLUDE selector matches and no EXCLUDE
     * selector matches. A scope without an INCLUDE selector is empty.
     */
    public static <C> List<C> select(List<TestSelector> selectors, Collection<C> plan,
            Function<C, Candidate> facts) {
        List<TestSelector> includes = selectors.stream().filter(s -> s.mode() == TestSelectorMode.INCLUDE).toList();
        List<TestSelector> excludes = selectors.stream().filter(s -> s.mode() == TestSelectorMode.EXCLUDE).toList();
        Predicate<Candidate> in = c -> includes.stream().anyMatch(s -> s.matches(c));
        Predicate<Candidate> out = c -> excludes.stream().anyMatch(s -> s.matches(c));
        return plan.stream().filter(c -> {
            Candidate candidate = facts.apply(c);
            return in.test(candidate) && !out.test(candidate);
        }).toList();
    }

    @Override
    public String toString() {
        return mode.name().toLowerCase(Locale.ROOT) + " " + kind.name().toLowerCase(Locale.ROOT) + " " + pattern;
    }
}
