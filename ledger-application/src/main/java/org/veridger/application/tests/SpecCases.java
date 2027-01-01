// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseRepository.CaseMilestone;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.jspecify.annotations.Nullable;

/**
 * The test cases that check a specification and where each stands, for the pages and the tools that show a specification. Runs
 * inside the transaction of its caller.
 */
@Component
@RequiredArgsConstructor
public class SpecCases {

    /** Where a case stands in one milestone that counts it. */
    public record CaseStanding(String milestoneId, String milestone, String standing) {
    }

    /**
     * A link of a case that checks the specification. {@code itemNo} and {@code itemText} are the item of the acceptance criteria
     * that the case checks, as the text reads now, or null for a case that checks the specification as a whole; {@code recheck}
     * tells that the link names an item whose text is no longer in the criteria, so the case is to be checked again and the link
     * carried to the item it checks now ({@code itemText} is then the text as it read when the link was made). {@code standings}
     * has one entry for each milestone in which the case is active and enabled, so a retired case and a case of no milestone have
     * none; {@code withoutTest} tells that no test is linked to it.
     */
    public record SpecCase(int linkNo, String caseId, String kind, String title, String state, boolean withoutTest,
            @Nullable Integer itemNo, @Nullable String itemText, boolean recheck, List<CaseStanding> standings) {
    }

    private final TestScopeRepository links;
    private final TestCaseRepository cases;
    private final LinkedTestRepository tests;
    private final TestStandings standings;
    private final MilestoneRepository milestones;
    private final RecordItems recordItems;

    /**
     * The links of the cases that check each specification of {@code criteria} (its id and its acceptance criteria), all of
     * {@code project}, in the order of the links; a specification without a case has no entry. The cases of all of them are read
     * together, so the number of statements grows neither with the specifications nor with the milestones, except as
     * {@link TestStandings#ofScopes} says.
     */
    public Map<String, List<SpecCase>> of(String project, Map<String, @Nullable String> criteria) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOf(project, HistoryEntity.SPEC.name(),
                criteria.keySet());
        if (linked.isEmpty()) {
            return Map.of();
        }
        List<String> ids = linked.values().stream().flatMap(List::stream).map(TestScopeRepository.Link::pattern).distinct()
                .sorted().toList();
        Map<String, List<CaseStanding>> standingOf = standings(project, ids);
        Map<String, LinkedTestRepository.LinkedTest> testOf = tests.ofCases(project, ids);
        Map<String, TestCaseRepository.Case> found = cases.casesOfProject(project, ids);
        Map<String, List<SpecCase>> out = new HashMap<>();
        linked.forEach((owner, of) -> {
            List<RecordItems.Item> items = recordItems.of(criteria.get(owner.id()));
            out.put(owner.id(), of.stream().filter(link -> found.containsKey(link.pattern())).map(link -> {
                TestCaseRepository.Case c = found.get(link.pattern());
                RecordItems.Item item = link.itemKey() == null ? null : RecordItems.keyed(items, link.itemKey()).orElse(null);
                return new SpecCase(link.linkNo(), c.id(), c.kindCode(), c.title(), c.state().token(),
                        !testOf.containsKey(c.id()), item == null ? null : item.no(),
                        item == null ? link.itemText() : item.text(), link.itemKey() != null && item == null,
                        standingOf.getOrDefault(c.id(), List.of()));
            }).toList());
        });
        return out;
    }

    private Map<String, List<CaseStanding>> standings(String project, List<String> caseIds) {
        TreeSet<String> linked = new TreeSet<>();
        cases.milestonesByCases(project, caseIds).values()
                .forEach(of -> of.stream().map(CaseMilestone::milestoneId).forEach(linked::add));
        if (linked.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = milestones.names(linked);
        Map<String, List<String>> casesByMilestone = new HashMap<>();
        linked.forEach(milestone -> casesByMilestone.put(milestone, caseIds));
        Map<String, TestStandings.Scoped> scopes = standings.ofScopes(project, casesByMilestone);
        Map<String, List<CaseStanding>> out = new HashMap<>();
        for (String milestone : linked) {
            String name = names.getOrDefault(milestone, milestone);
            Objects.requireNonNull(scopes.get(milestone)).standings().forEach((caseId, standing) -> out
                    .computeIfAbsent(caseId, _ -> new ArrayList<>()).add(new CaseStanding(milestone, name, standing.name())));
        }
        return out;
    }
}
