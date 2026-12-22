// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * The cases of a manifest by {@code test_ref}, in the order they were first seen. The discovery and the listener register
 * their tests here, so both write the same case for the same tests: the first test of a {@code test_ref} gives its fields,
 * and the case is disabled as soon as one of its tests is, in whatever order they come.
 */
final class CaseCatalog {

    private final int maxCases;
    private final Map<String, ManifestFormat.CaseEntry> casesByRef = new LinkedHashMap<>();

    CaseCatalog(int maxCases) {
        this.maxCases = maxCases;
    }

    /**
     * Registers the case of {@code identifier} in {@code plan} and returns its {@code test_ref}.
     *
     * @throws IllegalStateException when the case is new and the catalog holds the most cases already
     */
    String register(JUnitKeyBuilder builder, TestIdentifier identifier, TestPlan plan, String framework) {
        String testRef = builder.keyOf(identifier, plan);
        boolean disabled = builder.isDisabledInSource(identifier, plan);
        ManifestFormat.CaseEntry existing = casesByRef.get(testRef);
        if (existing != null) {
            casesByRef.put(testRef, existing.orDisabled(disabled));
            return testRef;
        }
        if (casesByRef.size() >= maxCases) {
            throw new IllegalStateException("test case count exceeds limit " + maxCases);
        }
        casesByRef.put(testRef, builder.buildCaseEntry(identifier, plan, framework, disabled));
        return testRef;
    }

    List<ManifestFormat.CaseEntry> cases() {
        return List.copyOf(casesByRef.values());
    }
}
