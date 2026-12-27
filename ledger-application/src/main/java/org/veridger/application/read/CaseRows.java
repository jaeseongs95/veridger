// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.CaseRow;
import org.veridger.application.read.TestReadService.GapRow;
import org.veridger.application.read.TestReadService.TestRow;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.TestCaseRepository;
import java.util.ArrayList;
import java.util.HashMap;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.TestStanding;

/** The rows of test cases: with everything that a case is linked to, or with where it stands. */
@Component
@RequiredArgsConstructor
class CaseRows {

    private final TestCaseRepository caseRepo;
    private final LinkedTestRepository linkedTests;
    private final TestScopeRepository links;
    private final TestTagRepository tags;

    /** The rows of the cases of a page, with what is known of each: its kind and title and its test. */
    Function<Map.Entry<String, TestStanding>, GapRow> gapRows(String project,
            List<Map.Entry<String, TestStanding>> rows) {
        List<String> ids = rows.stream().map(Map.Entry::getKey).toList();
        Map<String, TestCaseRepository.Case> cases = caseRepo.cases(ids);
        Map<String, LinkedTestRepository.LinkedTest> tests = linkedTests.ofCases(project, ids);
        return e -> {
            TestCaseRepository.Case c = cases.get(e.getKey());
            return new GapRow(e.getKey(), c == null ? null : c.kindCode(), c == null ? null : c.title(),
                    !tests.containsKey(e.getKey()), e.getValue().name());
        };
    }

    /** What the cases of a page are linked to, by case. */
    record CaseLinks(Map<String, List<TestCaseRepository.CaseMilestone>> milestones,
            Map<String, List<TestReadService.CheckRef>> checks, Map<String, LinkedTestRepository.LinkedTest> tests,
            Map<String, List<TestTagRepository.Tag>> tags) {
    }

    CaseLinks links(String project, List<TestCaseRepository.Case> cases) {
        List<String> ids = TestCaseRepository.ids(cases);
        Map<String, List<TestReadService.CheckRef>> checks = new HashMap<>();
        // a record is named once although its links may name the case for several of its items
        links.linksOfCases(project, ids).stream().filter(l -> l.mode() == TestSelectorMode.INCLUDE)
                .forEach(l -> {
                    TestReadService.CheckRef ref = new TestReadService.CheckRef(
                            HistoryEntity.valueOf(l.ownerEntity()).token(), l.ownerId());
                    List<TestReadService.CheckRef> of = checks.computeIfAbsent(l.pattern(), _ -> new ArrayList<>());
                    if (!of.contains(ref)) {
                        of.add(ref);
                    }
                });
        return new CaseLinks(caseRepo.milestonesByCases(project, ids), checks, linkedTests.ofCases(project, ids),
                tags.tagsOfCases(project, ids));
    }

    static CaseRow caseRow(TestCaseRepository.Case c, CaseLinks links) {
        List<String> tags = links.tags().getOrDefault(c.id(), List.of()).stream().map(TestTagRepository.Tag::code).sorted()
                .toList();
        List<String> msIds = links.milestones().getOrDefault(c.id(), List.of()).stream()
                .map(TestCaseRepository.CaseMilestone::milestoneId).toList();
        LinkedTestRepository.LinkedTest test = links.tests().get(c.id());
        return new CaseRow(c.id(), c.kindCode(), c.title(), c.summary(), c.purpose(), c.preconditions(), c.inputs(), c.steps(),
                c.expectedResult(), c.postconditions(), c.environment(),
                c.priority() == null ? null : c.priority().token(), tags, c.priorId(), c.state().token(), c.version(),
                test == null ? null : new TestRow(test.testName(), test.suite(), test.framework(), test.sourcePath(),
                        test.disabled()),
                msIds, links.checks().getOrDefault(c.id(), List.of()), c.createdBy(), c.createdAt(),
                c.updatedBy(), c.updatedAt());
    }
}
