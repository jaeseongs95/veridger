// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseRepository.Case;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.TestCaseId;

/** Rows of test cases for tests that stand in for the database. */
public final class TestCases {

    private static final String AUTHOR = "codex:author-a";
    private static final Instant AT = Instant.parse("2026-12-01T12:00:00Z");

    private TestCases() {
    }

    /** The case {@code id} of {@code project} at version 0, of the kind and with the number that its id names. */
    public static Case of(String id, String project, TestCaseState state, String... tags) {
        long number = Long.parseLong(id.substring(id.lastIndexOf('-') + 1));
        return new Case(id, project, Objects.requireNonNull(TestCaseId.of(id).kindCode()), number, number, "Title " + id,
                "Purpose " + id, null, null, null, null, null, null, TestCasePriority.P2, null, null, "case:" + id, null, null,
                tags.length == 0 ? null : String.join(",", tags), null, state, 0L, AUTHOR, AT, AUTHOR, AT);
    }

    /** The active case {@code id} of {@code project}. */
    public static Case active(String id, String project, String... tags) {
        return of(id, project, TestCaseState.ACTIVE, tags);
    }

    /** What the rules of a test scope see of the cases. */
    public static List<TestCaseRepository.ScopeCandidate> candidates(Case... rows) {
        return Stream.of(rows)
                .map(row -> new TestCaseRepository.ScopeCandidate(row.id(), row.kindCode(), row.tags())).toList();
    }

    /** The rows by their ids, as the repository answers them. */
    public static Map<String, Case> byId(Case... rows) {
        Map<String, Case> out = new LinkedHashMap<>();
        List.of(rows).forEach(row -> out.put(row.id(), row));
        return out;
    }

    /** The links of the cases to a milestone, each enabled and made at the start of the milestone. */
    public static Map<String, TestCaseRepository.MilestoneLink> links(String project, String milestone,
            Collection<String> caseIds) {
        Map<String, TestCaseRepository.MilestoneLink> out = new LinkedHashMap<>();
        caseIds.forEach(id -> out.put(id,
                new TestCaseRepository.MilestoneLink(project, id, milestone, false, 0L, AUTHOR, AT)));
        return out;
    }
}
