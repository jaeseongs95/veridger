// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The cases that many scopes are picked from, looked up by number, tag and kind. It picks what {@link TestSelector#select}
 * picks, but a scope costs the cases that its selectors match and not all the cases.
 */
public final class TestSelectorIndex {

    private final Map<TestPatternKind, Map<String, Set<String>>> index = new EnumMap<>(TestPatternKind.class);

    public TestSelectorIndex(Collection<TestSelector.Candidate> cases) {
        for (TestPatternKind kind : TestPatternKind.values()) {
            index.put(kind, new HashMap<>());
        }
        for (TestSelector.Candidate c : cases) {
            put(TestPatternKind.CASE, c.caseId(), c.caseId());
            put(TestPatternKind.KIND, c.kind(), c.caseId());
            c.tags().forEach(tag -> put(TestPatternKind.TAG, tag, c.caseId()));
        }
    }

    private void put(TestPatternKind kind, String pattern, String caseId) {
        index.get(kind).computeIfAbsent(pattern, _ -> new HashSet<>()).add(caseId);
    }

    /** The ids of the cases that an INCLUDE selector matches and no EXCLUDE selector matches. */
    public Set<String> select(List<TestSelector> selectors) {
        Set<String> out = new LinkedHashSet<>();
        for (TestSelector selector : selectors) {
            if (selector.mode() == TestSelectorMode.INCLUDE) {
                out.addAll(matched(selector));
            }
        }
        for (TestSelector selector : selectors) {
            if (selector.mode() == TestSelectorMode.EXCLUDE) {
                // one by one: removeAll of a set walks the larger side
                matched(selector).forEach(out::remove);
            }
        }
        return out;
    }

    private Set<String> matched(TestSelector selector) {
        return index.get(selector.kind()).getOrDefault(selector.pattern(), Set.of());
    }
}
