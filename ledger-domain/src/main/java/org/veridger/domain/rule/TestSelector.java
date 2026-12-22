// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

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
        return matches(Map.of(kind, Set.of(pattern)), candidate);
    }

    /**
     * The cases of {@code plan} that a scope of {@code selectors} holds: those that an INCLUDE selector matches and no EXCLUDE
     * selector matches. A scope without an INCLUDE selector is empty. The patterns are looked up and not compared one by one, so a
     * scope that names each of its cases costs as much as one that names their tag.
     */
    public static <C> List<C> select(List<TestSelector> selectors, Collection<C> plan,
            Function<C, Candidate> facts) {
        Map<TestPatternKind, Set<String>> includes = patterns(selectors, TestSelectorMode.INCLUDE);
        Map<TestPatternKind, Set<String>> excludes = patterns(selectors, TestSelectorMode.EXCLUDE);
        return plan.stream().filter(c -> {
            Candidate candidate = facts.apply(c);
            return matches(includes, candidate) && !matches(excludes, candidate);
        }).toList();
    }

    private static Map<TestPatternKind, Set<String>> patterns(List<TestSelector> selectors, TestSelectorMode mode) {
        Map<TestPatternKind, Set<String>> out = new EnumMap<>(TestPatternKind.class);
        for (TestSelector selector : selectors) {
            if (selector.mode() == mode) {
                out.computeIfAbsent(selector.kind(), _ -> new HashSet<>()).add(selector.pattern());
            }
        }
        return out;
    }

    private static boolean matches(Map<TestPatternKind, Set<String>> patterns, Candidate candidate) {
        return patterns.entrySet().stream().anyMatch(of -> switch (of.getKey()) {
            case CASE -> of.getValue().contains(candidate.caseId());
            case TAG -> candidate.tags().stream().anyMatch(of.getValue()::contains);
            case KIND -> of.getValue().contains(candidate.kind());
        });
    }

    @Override
    public String toString() {
        return mode.name().toLowerCase(Locale.ROOT) + " " + kind.name().toLowerCase(Locale.ROOT) + " " + pattern;
    }
}
