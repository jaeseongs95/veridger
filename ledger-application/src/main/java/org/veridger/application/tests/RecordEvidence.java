// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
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
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.VisibleText;

/**
 * The test results that back a deliverable or a verification record: for a code change named by its commit, the runs of the
 * project made on that commit with the results of the cases of its record; for a verification, the last result of each case of
 * each record it checked, published up to the time it was recorded. The same reading gives the last result of a case that the
 * views and pages of a record and of a case show.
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
    private final Clock clock;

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

    /**
     * The newest published result of each of the cases, by case id; a case without one is left out. It is the result of the case
     * in the project, whichever milestone its run was for. Skipped results are left aside.
     */
    public Map<String, LastResult> lastResultsOf(String project, Collection<String> caseIds) {
        if (caseIds.isEmpty()) {
            return Map.of();
        }
        Map<String, LastResult> out = new LinkedHashMap<>();
        runs.lastResultsUpTo(project, caseIds, clock.instant())
                .forEach((caseId, found) -> out.put(caseId, lastResult(caseId, found)));
        return out;
    }

    /** The newest published result of each case that the record names, by case number; a case without one is left out. */
    public List<LastResult> lastResultsOfRecord(String project, HistoryEntity entity, String id) {
        return lastResultsOf(project, casesOf(project, entity, id)).values().stream()
                .sorted(Comparator.comparing(LastResult::caseId, IdOrder.BY_NUMBER)).toList();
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
            List<LastResult> last = caseIds.stream().filter(found::containsKey)
                    .map(caseId -> lastResult(caseId, found.get(caseId))).toList();
            if (!last.isEmpty()) {
                out.put(owner, last);
            }
        });
        return out;
    }

    private static LastResult lastResult(String caseId, Map.Entry<TestRunRepository.Run, TestRunRepository.Result> found) {
        TestRunRepository.Run run = found.getKey();
        return new LastResult(caseId, found.getValue().outcome().name(), run.id(), run.runNo(), run.ciCommit(), run.publishedAt());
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
