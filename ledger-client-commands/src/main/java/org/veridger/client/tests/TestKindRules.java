// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.ManifestFormat;

/**
 * The kinds that a project gave its tests by the paths of their files before the sources stated them: rules
 * {@code <glob> = <KIND>}, of which the first that matches counts. In a glob, {@code **} as a whole folder stands for any number
 * of folders (none included), {@code *} for any characters inside one folder and {@code ?} for one character. A path that no
 * rule matches has no kind: nothing is guessed.
 */
final class TestKindRules {

    /** The file at the root of a project that holds one rule a line; an empty line and one that starts with {@code #} say nothing. */
    static final String FILE_NAME = "veridger-test-kinds.txt";

    private static final String ANY_FOLDERS = "**";

    private record Rule(List<String> glob, String kind) {
    }

    private final List<Rule> rules = new ArrayList<>();

    /**
     * Adds the rules in the lines of {@code text} after the ones known.
     *
     * @throws IllegalArgumentException naming the first line that is no rule
     */
    void addLines(String text) {
        text.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).forEach(this::add);
    }

    /**
     * Adds one rule after the ones known.
     *
     * @throws IllegalArgumentException when {@code rule} is none
     */
    void add(String rule) {
        int equals = rule.lastIndexOf('=');
        String glob = equals < 0 ? "" : rule.substring(0, equals).strip();
        if (glob.isEmpty()) {
            throw new IllegalArgumentException("\"" + rule + "\" is not <glob>=<KIND>");
        }
        String kind = ManifestFormat.checkKind(rule.substring(equals + 1).strip());
        rules.add(new Rule(List.of(glob.split("/", -1)), kind));
    }

    /** The kind of the first rule that matches {@code path}, which has {@code /} between its folders; null when none does. */
    @Nullable String kindOf(String path) {
        List<String> folders = Arrays.asList(path.split("/", -1));
        for (Rule rule : rules) {
            if (matches(rule.glob, folders, ANY_FOLDERS::equals, TestKindRules::matchesName)) {
                return rule.kind;
            }
        }
        return null;
    }

    private static boolean matchesName(String glob, String name) {
        return matches(glob.codePoints().boxed().toList(), name.codePoints().boxed().toList(), c -> c == '*',
                (expected, c) -> expected == '?' || expected.intValue() == c.intValue());
    }

    /**
     * Whether a pattern matches the whole of {@code input}, where an element that {@code takesAny} stands for any number of
     * elements and every other one for one. It goes over the input once for each element of the pattern.
     */
    private static <T> boolean matches(List<T> pattern, List<T> input, Predicate<T> takesAny, BiPredicate<T, T> takesOne) {
        // reached[i]: the pattern so far matches the first i elements
        boolean[] reached = new boolean[input.size() + 1];
        reached[0] = true;
        for (T element : pattern) {
            boolean[] next = new boolean[reached.length];
            if (takesAny.test(element)) {
                boolean any = false;
                for (int i = 0; i < reached.length; i++) {
                    any |= reached[i];
                    next[i] = any;
                }
            } else {
                for (int i = 1; i < reached.length; i++) {
                    next[i] = reached[i - 1] && takesOne.test(element, input.get(i - 1));
                }
            }
            reached = next;
        }
        return reached[input.size()];
    }
}
