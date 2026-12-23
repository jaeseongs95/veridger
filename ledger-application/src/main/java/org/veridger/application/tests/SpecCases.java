// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseRepository.CaseMilestone;
import org.veridger.database.repository.TestCaseSpecRepository;
import org.veridger.domain.rule.TestStanding;

/**
 * The test cases that check a specification and where each stands, for the pages and the tools that show a specification. Runs
 * inside the transaction of its caller.
 */
@Component
public class SpecCases {

    /** Where a case stands in one milestone that counts it. */
    public record CaseStanding(String milestoneId, String milestone, String standing) {
    }

    /**
     * A case that checks the specification. {@code standings} has one entry for each milestone in which the case is active and
     * enabled, so a retired case and a case of no milestone have none; {@code withoutTest} tells that no test is linked to it.
     */
    public record SpecCase(String caseId, String kind, String title, String state, boolean withoutTest,
            List<CaseStanding> standings) {
    }

    private final TestCaseSpecRepository specs;
    private final TestCaseRepository cases;
    private final LinkedTestRepository tests;
    private final TestStandings standings;
    private final MilestoneRepository milestones;

    public SpecCases(TestCaseSpecRepository specs, TestCaseRepository cases, LinkedTestRepository tests, TestStandings standings,
            MilestoneRepository milestones) {
        this.specs = specs;
        this.cases = cases;
        this.tests = tests;
        this.standings = standings;
        this.milestones = milestones;
    }

    /**
     * The cases that check each specification of {@code specIds}, all of {@code project}, in the order of their numbers; a
     * specification without a case has no entry. The cases of all of them are read together, so the number of statements follows
     * the milestones and not the specifications.
     */
    public Map<String, List<SpecCase>> of(String project, Collection<String> specIds) {
        Map<String, List<TestCaseSpecRepository.Link>> links = specs.casesOfSpecs(project, specIds);
        if (links.isEmpty()) {
            return Map.of();
        }
        List<String> ids = links.values().stream().flatMap(List::stream).map(TestCaseSpecRepository.Link::caseId).distinct()
                .sorted().toList();
        Map<String, List<CaseStanding>> standingOf = standings(project, ids);
        Map<String, LinkedTestRepository.LinkedTest> testOf = tests.ofCases(project, ids);
        Map<String, TestCaseRepository.Case> found = cases.casesOfProject(project, ids);
        Map<String, List<SpecCase>> out = new HashMap<>();
        links.forEach((specId, of) -> out.put(specId, of.stream().map(link -> found.get(link.caseId()))
                .map(c -> new SpecCase(c.id(), c.kindCode(), c.title(), c.state().token(), !testOf.containsKey(c.id()),
                        standingOf.getOrDefault(c.id(), List.of())))
                .toList()));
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
        Map<String, List<CaseStanding>> out = new HashMap<>();
        for (String milestone : linked) {
            Map<String, TestStanding> scope = standings.ofScope(project, milestone, caseIds, null);
            scope.forEach((caseId, standing) -> out.computeIfAbsent(caseId, _ -> new ArrayList<>())
                    .add(new CaseStanding(milestone, names.getOrDefault(milestone, milestone), standing.name())));
        }
        return out;
    }
}
