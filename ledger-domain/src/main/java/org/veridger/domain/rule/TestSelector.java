// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * A selector of a test scope and its match: exact {@code test_ref} or case ID ({@code KEY}), {@code test_ref} prefix
 * ({@code PREFIX}), glob of {@code *} and {@code ?} ({@code GLOB}), tag ({@code TAG}), source path prefix ({@code PATH}),
 * or {@code TEST_CASE_KIND} code ({@code KIND}). Matching uses no regex and is case-sensitive. Every mode but {@code GLOB} is
 * linear in the length of the input; a {@code GLOB} match back-tracks to its last {@code *}, so it takes at most about n·m steps
 * for a text of n and a pattern of m characters (m is at most {@link #MAX_PATTERN}).
 */
public record TestSelector(TestSelectorMode mode, TestPatternKind kind, String pattern) {

    /** The most characters of a pattern. */
    public static final int MAX_PATTERN = 1000;

    public TestSelector {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(pattern, "pattern");
    }

    /** The facts of a case that a selector reads ({@code key} is {@code test_ref}, nullable for manual cases). */
    public record Candidate(@Nullable String key, @Nullable String path, @Nullable Collection<String> tags,
            @Nullable String kind) {
        public Candidate(@Nullable String key, @Nullable String path, @Nullable Collection<String> tags) {
            this(key, path, tags, null);
        }
    }

    /** Whether the selector matches {@code candidate} (its mode aside). */
    public boolean matches(Candidate candidate) {
        return switch (kind) {
            case KEY -> candidate.key() != null && Objects.equals(pattern, candidate.key());
            case PREFIX -> candidate.key() != null && candidate.key().startsWith(pattern);
            case GLOB -> candidate.key() != null && glob(pattern, candidate.key());
            case TAG -> candidate.tags() != null && candidate.tags().contains(pattern);
            case PATH -> candidate.path() != null && candidate.path().startsWith(pattern);
            case KIND -> candidate.kind() != null && Objects.equals(pattern, candidate.kind());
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

    /** A glob match with {@code *} and {@code ?} by the greedy two-pointer method with one back-track point. */
    static boolean glob(String pattern, String text) {
        int p = 0;
        int t = 0;
        int star = -1;
        int mark = 0;
        while (t < text.length()) {
            if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == text.charAt(t))) {
                p++;
                t++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                mark = t;
            } else if (star >= 0) {
                p = star + 1;
                t = ++mark;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }

    @Override
    public String toString() {
        return mode.name().toLowerCase(Locale.ROOT) + " " + kind.name().toLowerCase(Locale.ROOT) + " " + pattern;
    }
}
