// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.value.VisibleText;

/**
 * The test results that back a deliverable or a verification record: for a code change named by its commit, the runs of the
 * project made on that commit with the results of the cases of its record; for a verification, the last result of each case of
 * each record it checked, published up to the time it was recorded.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecordEvidence {

    /** A commit as a deliverable names it: seven to forty hexadecimal digits. */
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");

    /** The most runs of one commit that a deliverable shows. */
    private static final int MAX_RUNS = 5;

    private final TestScopeRepository links;
    private final TestRunRepository runs;

    /** The result of one case in a run. */
    public record CaseOutcome(String caseId, String outcome) {
    }

    /** A run made on the commit of a deliverable, with the results of the cases of its record. */
    public record EvidenceRun(String runId, long runNo, String milestoneId, @Nullable String commit, @Nullable Instant publishedAt,
            List<CaseOutcome> results) {
    }

    /** The last result of a case up to a time, with the run that gave it. */
    public record LastResult(String caseId, String outcome, String runId, long runNo, @Nullable String commit,
            @Nullable Instant publishedAt) {
    }

    /** The runs of the project on the commit that {@code deliverableRef} names; none when it names no commit. */
    public List<EvidenceRun> runsOfCommit(String project, HistoryEntity entity, String id, @Nullable String deliverableRef) {
        String ref = VisibleText.stripEdges(deliverableRef).toLowerCase(Locale.ROOT);
        if (!COMMIT.matcher(ref).matches()) {
            return List.of();
        }
        Set<String> caseIds = casesOf(project, entity, id);
        List<EvidenceRun> out = new ArrayList<>();
        for (TestRunRepository.Run run : runs.publishedRunsOfCommit(project, ref, MAX_RUNS)) {
            Map<String, TestCaseResult> found = caseIds.isEmpty() ? Map.of() : runs.resultsAmong(run.id(), caseIds);
            out.add(new EvidenceRun(run.id(), run.runNo(), run.milestoneId(), run.ciCommit(), run.publishedAt(),
                    found.entrySet().stream().map(e -> new CaseOutcome(e.getKey(), e.getValue().outcome().name())).toList()));
        }
        return out;
    }

    /** The last result of each case of the record published up to {@code at}. */
    public List<LastResult> lastResultsUpTo(String project, HistoryEntity entity, String id, Instant at) {
        return lastResultsUpTo(project, Map.of(entity, List.of(id)), at)
                .getOrDefault(new TestScopeRepository.Owner(entity.name(), id), List.of());
    }

    /**
     * The last result of each case of each of the records published up to {@code at}, by record; a record without results is left
     * out. The cases are read in one statement for each kind of record and the results in one, whatever the number of records.
     */
    public Map<TestScopeRepository.Owner, List<LastResult>> lastResultsUpTo(String project,
            Map<HistoryEntity, ? extends Collection<String>> records, Instant at) {
        Map<TestScopeRepository.Owner, Set<String>> named = new LinkedHashMap<>();
        records.forEach((entity, ids) -> {
            if (!ids.isEmpty()) {
                named.putAll(links.namedCasesOf(project, entity.name(), ids));
            }
        });
        Set<String> all = new LinkedHashSet<>();
        named.values().forEach(all::addAll);
        if (all.isEmpty()) {
            return Map.of();
        }
        Map<String, Map.Entry<TestRunRepository.Run, TestRunRepository.Result>> found = runs.lastResultsUpTo(project, all, at);
        Map<TestScopeRepository.Owner, List<LastResult>> out = new LinkedHashMap<>();
        named.forEach((owner, caseIds) -> {
            List<LastResult> last = caseIds.stream().filter(found::containsKey).map(caseId -> {
                TestRunRepository.Run run = found.get(caseId).getKey();
                return new LastResult(caseId, found.get(caseId).getValue().outcome().name(), run.id(), run.runNo(),
                        run.ciCommit(), run.publishedAt());
            }).toList();
            if (!last.isEmpty()) {
                out.put(owner, last);
            }
        });
        return out;
    }

    /** The cases that the links of the record name, and those of its test scope. */
    private Set<String> casesOf(String project, HistoryEntity entity, String id) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        Set<String> out = new LinkedHashSet<>();
        links.links(project, owner).stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                .forEach(l -> out.add(l.pattern()));
        out.addAll(links.members(owner));
        return out;
    }
}
