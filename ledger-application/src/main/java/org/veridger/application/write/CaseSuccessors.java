// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;

/**
 * Makes the cases of a renumbering under their new numbers: each old case is retired and gives its content, tags and test name to
 * a new one, which keeps the old number as its earlier number. What names a case elsewhere is moved by {@link TestCaseMigration}.
 */
@Component
@RequiredArgsConstructor
class CaseSuccessors {

    private final IdAllocator ids;
    private final TestCaseRepository cases;
    private final TestTagRepository tags;

    /** A case that gets a new number, as it was and as it is from now on. */
    record Renumbered(TestCaseRepository.Case before, TestCaseRepository.Case after) {
    }

    /** Retires the cases of {@code wanted} and writes their successors of the wanted kinds, in the order of the cases. */
    List<Renumbered> replace(Project project, Map<TestCaseRepository.Case, String> wanted, Instant now) {
        String projectId = project.id().value();
        List<String> oldIds = TestCaseRepository.ids(wanted.keySet());
        List<Renumbered> renumbered = numbered(project, wanted, now);
        // the old case gives its test name away before the new one takes it: a name belongs to one case of a project
        List<TestCaseRepository.Case> changed = cases.updateCases(renumbered.stream()
                .map(r -> retired(r.before(), now)).toList());
        if (!changed.isEmpty()) {
            TestCaseRepository.Case first = changed.getFirst();
            throw Rows.versionConflict("test_case", first.id(), first.version() - 1, first.version());
        }
        cases.insertCases(renumbered.stream().map(Renumbered::after).toList());
        Map<String, List<TestTagRepository.Tag>> tagsOf = tags.tagsOfCases(projectId, oldIds);
        tags.attach(renumbered.stream().flatMap(r -> tagsOf.getOrDefault(r.before().id(), List.of()).stream()
                .map(tag -> new TestTagRepository.CaseTag(projectId, r.after().id(), tag.code()))).toList());
        cases.insertAliases(projectId, renumbered.stream()
                .map(r -> new TestCaseRepository.Alias(r.before().id(), r.after().id())).toList(),
                AuthorId.OWNER.value(), now);
        return renumbered;
    }

    /** The cases with their new numbers, which are taken at once for all cases of a kind and follow the order of the cases. */
    private List<Renumbered> numbered(Project project, Map<TestCaseRepository.Case, String> wanted, Instant now) {
        Map<String, Integer> casesOfKind = new LinkedHashMap<>();
        wanted.values().forEach(kind -> casesOfKind.merge(kind, 1, Integer::sum));
        Map<String, Long> nextOfKind = new HashMap<>();
        casesOfKind.forEach((kind, count) ->
                nextOfKind.put(kind, ids.nextTestCaseKindNos(project.id().value(), kind, count)));
        long caseNo = ids.nextTestCaseNos(project.code(), wanted.size());
        List<Renumbered> out = new ArrayList<>(wanted.size());
        for (Map.Entry<TestCaseRepository.Case, String> e : wanted.entrySet()) {
            long kindSeq = nextOfKind.merge(e.getValue(), 1L, Long::sum) - 1;
            out.add(new Renumbered(e.getKey(), successor(project, e.getKey(), e.getValue(), kindSeq, caseNo, now)));
            caseNo++;
        }
        return out;
    }

    /** The case under its new number: the same content and test name, made by the owner now. */
    private TestCaseRepository.Case successor(Project project, TestCaseRepository.Case old, String kind, long kindSeq,
            long caseNo, Instant now) {
        String id = TestCaseId.of(project.code(), kind, kindSeq).value();
        String owner = AuthorId.OWNER.value();
        return new TestCaseRepository.Case(id, old.projectId(), kind, kindSeq, caseNo, old.title(), old.summary(), old.purpose(),
                old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), old.testRef(), old.testRefHash(),
                old.testRef() == null ? TestCaseText.manualRefKey(id) : old.testRefKey(), old.framework(),
                old.sourcePath(), null, TestCaseState.ACTIVE, 0L, owner, now, owner, now);
    }

    /** The old case retired and without its test name. */
    private static TestCaseRepository.Case retired(TestCaseRepository.Case old, Instant now) {
        return new TestCaseRepository.Case(old.id(), old.projectId(), old.kindCode(), old.kindSeq(), old.caseNo(),
                old.title(), old.summary(), old.purpose(), old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), null, null, TestCaseText.manualRefKey(old.id()),
                null, null, old.priorId(), TestCaseState.RETIRED, old.version() + 1L, old.createdBy(),
                old.createdAt(), AuthorId.OWNER.value(), now);
    }
}
