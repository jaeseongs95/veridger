// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.rule.TestStanding;

/**
 * The cases that a milestone left unmet and that a later milestone which takes no work any more (closed or archived) met: a
 * release that passed them has gone out since, so they do not keep the earlier milestone from being closed. Later is by the sort
 * order of the project, and a case is met there as that milestone judges it. The completion of an issue or a task and the
 * coverage of a record do not use this. It reads in the transaction of its caller; the number of statements does not grow with the
 * number of milestones.
 */
@Component
@RequiredArgsConstructor
public class LaterPasses {

    private final MilestoneRepository milestones;
    private final TestRunRepository runs;
    private final TestStandings standings;

    /** The rows with the cases that were met later taken out of their unmet tests. Nothing is read for rows without unmet tests. */
    public List<MilestoneRepository.Readiness> counted(String project, List<MilestoneRepository.Readiness> rows) {
        Set<String> unmet = rows.stream().filter(row -> row.testsUnmet() > 0).map(MilestoneRepository.Readiness::id)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (unmet.isEmpty()) {
            return rows;
        }
        Map<String, Set<String>> later = of(project, unmet);
        return rows.stream().map(row -> {
            int met = later.getOrDefault(row.id(), Set.of()).size();
            return met == 0 ? row : row.withTestsUnmet(Math.max(0, row.testsUnmet() - met));
        }).toList();
    }

    /** The unmet cases of a milestone that a later one met. */
    public Set<String> metLater(String project, String milestoneId) {
        return of(project, Set.of(milestoneId)).getOrDefault(milestoneId, Set.of());
    }

    /** As {@link #metLater} for several milestones, by milestone; one without such a case is left out. */
    private Map<String, Set<String>> of(String project, Set<String> milestoneIds) {
        List<MilestoneRepository.Entry> all = milestones.list(List.of(project), true);
        Map<String, MilestoneRepository.Entry> byId = all.stream()
                .collect(Collectors.toMap(MilestoneRepository.Entry::id, Function.identity()));
        // the cases are read only of a milestone that a later one can answer for
        Map<String, List<String>> laterOf = new LinkedHashMap<>();
        for (String id : milestoneIds) {
            MilestoneRepository.Entry own = Objects.requireNonNull(byId.get(id), id);
            List<String> later = all.stream()
                    .filter(m -> m.sortOrder() > own.sortOrder() && !m.status().acceptsWork())
                    .map(MilestoneRepository.Entry::id).toList();
            if (!later.isEmpty()) {
                laterOf.put(id, later);
            }
        }
        if (laterOf.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> candidates = runs.unmetCandidates(project, laterOf.keySet(), standings.includeCi(project));
        if (candidates.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> asked = new HashMap<>();
        candidates.forEach((id, cases) -> {
            asked.computeIfAbsent(id, _ -> new LinkedHashSet<>()).addAll(cases);
            laterOf.getOrDefault(id, List.of())
                    .forEach(later -> asked.computeIfAbsent(later, _ -> new LinkedHashSet<>()).addAll(cases));
        });
        Map<String, TestStandings.Scoped> scoped = standings.ofScopes(project, asked);
        Map<String, Set<String>> out = new HashMap<>();
        candidates.forEach((id, cases) -> {
            List<Map<String, TestStanding>> later = new ArrayList<>();
            laterOf.getOrDefault(id, List.of()).forEach(m -> later.add(standingsIn(scoped, m)));
            Map<String, TestStanding> own = standingsIn(scoped, id);
            Set<String> met = cases.stream()
                    // a candidate that passed on a retry may be met here after all, and then it is not among the unmet ones
                    .filter(c -> own.containsKey(c) && !own.get(c).satisfied())
                    .filter(c -> later.stream().anyMatch(m -> m.getOrDefault(c, TestStanding.NOT_RUN).satisfied()))
                    .collect(Collectors.toUnmodifiableSet());
            if (!met.isEmpty()) {
                out.put(id, met);
            }
        });
        return out;
    }

    private static Map<String, TestStanding> standingsIn(Map<String, TestStandings.Scoped> scoped, String milestoneId) {
        TestStandings.Scoped of = scoped.get(milestoneId);
        return of == null ? Map.of() : of.standings();
    }
}
