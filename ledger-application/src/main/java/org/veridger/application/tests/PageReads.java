// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestCaseState;

/**
 * What one page of a project has read already, handed to each part of the page so that it is read once. It is made for one
 * request in one transaction and kept no longer; a write never uses it.
 */
public record PageReads(ProjectAttributes attributes, Map<String, TestCaseState> caseStates) {

    public static PageReads of(ProjectAttributes attributes) {
        return new PageReads(attributes, new HashMap<>());
    }

    boolean includeCi() {
        return attributes.testCiGate();
    }

    /** Takes the states of cases that the page has read whole; those of another project are left out. */
    void know(String project, Collection<TestCaseRepository.Case> read) {
        read.stream().filter(c -> Objects.equals(project, c.projectId())).forEach(c -> caseStates.put(c.id(), c.state()));
    }

    /** As {@link TestCaseRepository#states}, reading only the cases that the page does not know yet. */
    Map<String, TestCaseState> states(TestCaseRepository cases, String project, Collection<String> ids) {
        List<String> missing = ids.stream().filter(id -> !caseStates.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            caseStates.putAll(cases.states(project, missing));
        }
        Map<String, TestCaseState> out = new LinkedHashMap<>();
        ids.forEach(id -> {
            TestCaseState state = caseStates.get(id);
            if (state != null) {
                out.put(id, state);
            }
        });
        return out;
    }
}
