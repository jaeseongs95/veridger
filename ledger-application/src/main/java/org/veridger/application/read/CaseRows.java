// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.read.TestReadService.CaseRow;
import org.veridger.application.read.TestReadService.GapRow;
import org.veridger.application.read.TestReadService.TestRow;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** The rows of test cases: with everything that a case is linked to, or with where it stands. */
@Component
@RequiredArgsConstructor
public class CaseRows {

    private final TestCaseRepository caseRepo;
    private final LinkedTestRepository linkedTests;
    private final TestScopeRepository links;
    private final TestTagRepository tags;
    private final LinkRepository relations;
    private final EntityLookupRepository lookup;
    private final RecordEvidence evidence;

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

    /** The titles of the issues, specifications and tasks among {@code refs}, by their ids. */
    public Map<String, String> titlesOf(Collection<TestReadService.CheckRef> refs) {
        Map<String, List<String>> ids = refs.stream().collect(Collectors.groupingBy(TestReadService.CheckRef::entity,
                Collectors.mapping(TestReadService.CheckRef::id, Collectors.toList())));
        Map<String, String> titles = new HashMap<>();
        lookup.targetSummaries(ids.get(HistoryEntity.ISSUE.token()), ids.get(HistoryEntity.SPEC.token()),
                ids.get(HistoryEntity.TASK.token())).forEach(row -> titles.put(row.id(), row.title()));
        return titles;
    }

    /** What the cases of a page are linked to, by case. */
    record CaseLinks(Map<String, List<TestCaseRepository.CaseMilestone>> milestones,
            Map<String, List<TestReadService.CheckRef>> checks, Map<String, LinkedTestRepository.LinkedTest> tests,
            Map<String, List<TestTagRepository.Tag>> tags) {
    }

    CaseLinks links(String project, List<TestCaseRepository.Case> cases) {
        List<String> ids = TestCaseRepository.ids(cases);
        Map<String, List<TestReadService.CheckRef>> checks = new HashMap<>();
        links.linksOfCases(project, ids).stream().filter(l -> l.mode() == TestSelectorMode.INCLUDE)
                .forEach(l -> name(checks, l.pattern(), l.ownerEntity(), l.ownerId()));
        // an issue or a task also checks by the cases that a rule of its links picks into its test scope
        links.ownersOfCases(project, ids)
                .forEach((caseId, owners) -> owners.forEach(o -> name(checks, caseId, o.entity(), o.id())));
        return new CaseLinks(caseRepo.milestonesByCases(project, ids), checks, linkedTests.ofCases(project, ids),
                tags.tagsOfCases(project, ids));
    }

    /** A record is named once although its links may name the case for several of its items. */
    private static void name(Map<String, List<TestReadService.CheckRef>> checks, String caseId, String ownerEntity,
            String ownerId) {
        TestReadService.CheckRef ref = new TestReadService.CheckRef(HistoryEntity.valueOf(ownerEntity).token(), ownerId);
        List<TestReadService.CheckRef> of = checks.computeIfAbsent(caseId, _ -> new ArrayList<>());
        if (!of.contains(ref)) {
            of.add(ref);
        }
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
                c.updatedBy(), c.updatedAt(), List.of(), null);
    }

    /**
     * One case with all that it checks: the records that name it, and those of the projects in {@code readable} that are linked
     * to them, with its newest published result. {@code ledger_tests view=case} and the page of a case read this.
     */
    public CaseRow checked(TestCaseRepository.Case found, Set<String> readable) {
        RecordEvidence.LastResult last = evidence.lastResultsOf(found.projectId(), List.of(found.id())).get(found.id());
        return withIndirect(caseRow(found, links(found.projectId(), List.of(found))), readable, last);
    }

    /**
     * The row with the records that the case checks one step away: those linked to a record that names it, by the links between
     * issues, specifications and tasks. A record that names the case itself is not repeated, and only records of the projects in
     * {@code readable} are named: a link may lead into a project that the reader may not read.
     */
    private CaseRow withIndirect(CaseRow row, Set<String> readable, RecordEvidence.@Nullable LastResult last) {
        List<TestReadService.CheckRef> out = new ArrayList<>();
        for (TestReadService.CheckRef direct : row.checks()) {
            List<TestReadService.CheckRef> near = new ArrayList<>();
            if (Objects.equals(HistoryEntity.ISSUE.token(), direct.entity())) {
                IssueId issue = IssueId.of(direct.id());
                relations.specsOfIssue(issue).forEach(id -> near.add(new TestReadService.CheckRef(HistoryEntity.SPEC.token(), id)));
                relations.tasksOf(issue).forEach(l -> near.add(new TestReadService.CheckRef(HistoryEntity.TASK.token(),
                        l.taskId().value())));
            } else if (Objects.equals(HistoryEntity.SPEC.token(), direct.entity())) {
                SpecId spec = SpecId.of(direct.id());
                relations.issuesOfSpec(spec).forEach(id -> near.add(new TestReadService.CheckRef(HistoryEntity.ISSUE.token(), id)));
                relations.tasksOfSpec(spec).forEach(id -> near.add(new TestReadService.CheckRef(HistoryEntity.TASK.token(), id)));
            } else if (Objects.equals(HistoryEntity.TASK.token(), direct.entity())) {
                TaskId task = TaskId.of(direct.id());
                relations.issuesOfTask(task).forEach(id -> near.add(new TestReadService.CheckRef(HistoryEntity.ISSUE.token(), id)));
                relations.specsOfTask(task).forEach(id -> near.add(new TestReadService.CheckRef(HistoryEntity.SPEC.token(), id)));
            }
            near.stream().filter(r -> !row.checks().contains(r) && !out.contains(r)).forEach(out::add);
        }
        Set<String> shown = new HashSet<>();
        lookup.findAny(out.stream().map(TestReadService.CheckRef::id).toList()).stream()
                .filter(found -> readable.contains(found.row().projectId()))
                .forEach(found -> shown.add(found.row().id()));
        out.removeIf(r -> !shown.contains(r.id()));
        return new CaseRow(row.id(), row.kind(), row.title(), row.summary(), row.purpose(), row.preconditions(), row.inputs(),
                row.steps(), row.expectedResult(), row.postconditions(), row.environment(), row.priority(), row.tags(),
                row.priorId(), row.state(), row.version(), row.test(), row.milestoneIds(), row.checks(), row.createdBy(),
                row.createdAt(), row.updatedBy(), row.updatedAt(), List.copyOf(out), last);
    }
}
