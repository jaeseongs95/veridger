// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;

/**
 * Whether the purposes of a project are checked in a milestone. Only end-to-end test cases (kind {@value #END_TO_END}) linked to
 * a purpose count: a purpose is about what users of the installed product can do, which a unit or an integration test does not
 * show, so those are listed for reference and change nothing. A case with the tag {@value #BYPASS} checks that a way around the
 * purpose is closed; the others check the flow that must work.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PurposeChecks {

    /** The kind of the test cases that count for a purpose. */
    public static final String END_TO_END = "E2E";

    /** The tag of a case that tries a way around the purpose. */
    public static final String BYPASS = "BYPASS";

    private final PurposeRepository purposes;
    private final TestScopeRepository links;
    private final TestCaseRepository cases;
    private final TestTagRepository tags;
    private final TestStandings standings;
    private final TestRunRepository runs;

    /** Where a purpose stands in a milestone, in the order the screens list them: the ones not checked first. */
    public enum Standing {
        /** No end-to-end case is linked to it, or none of them is linked to the milestone. */
        NO_TEST,
        /** An end-to-end case failed, errored or is unstable. */
        FAILED,
        /** An end-to-end case was not run, or skipped. */
        NOT_RUN,
        /** Every end-to-end case of the milestone passed. */
        CHECKED
    }

    /**
     * A case linked to a purpose: whether it tries a way around it, how it stands in the milestone (null when the case is not of
     * the milestone), and the commit and time of the run that gave its latest result. {@code otherCommit} tells that this commit
     * is not the one of the latest run of the milestone; when either commit is not known, nothing is compared and it is false.
     */
    public record Check(String caseId, String title, String kind, boolean bypass, @Nullable TestStanding standing,
            @Nullable String commit, @Nullable Instant at, boolean otherCommit) {
    }

    /** A purpose and where it stands in a milestone, with its end-to-end cases and the other cases kept for reference. */
    public record PurposeCheck(PurposeRepository.Purpose purpose, Standing standing, List<Check> endToEnd,
            List<Check> reference) {
    }

    /** The purposes of a project, proposed, confirmed and retired, in the order of their numbers. */
    public List<PurposeRepository.Purpose> ofProject(String project) {
        return purposes.ofProject(project);
    }

    /** The confirmed purposes of a project as they stand in a milestone, the ones not checked first. */
    public List<PurposeCheck> ofMilestone(String project, String milestoneId) {
        return ofMilestone(project, milestoneId, purposes.ofProject(project));
    }

    /** As {@link #ofMilestone(String, String)}, for a caller that has read the purposes of the project. */
    public List<PurposeCheck> ofMilestone(String project, String milestoneId, List<PurposeRepository.Purpose> ofProject) {
        List<PurposeRepository.Purpose> confirmed = ofProject.stream()
                .filter(p -> p.state() == PurposeState.CONFIRMED).toList();
        return sorted(project, milestoneId, confirmed, null);
    }

    /** As {@link #ofMilestone(String, String)}, for a page that hands down what it has read already. */
    public List<PurposeCheck> ofMilestone(String project, String milestoneId, PageReads reads) {
        List<PurposeRepository.Purpose> confirmed = purposes.ofProject(project).stream()
                .filter(p -> p.state() == PurposeState.CONFIRMED).toList();
        return sorted(project, milestoneId, confirmed, reads);
    }

    private List<PurposeCheck> sorted(String project, String milestoneId, List<PurposeRepository.Purpose> confirmed,
            @Nullable PageReads reads) {
        return confirmed.isEmpty() ? List.of() : checks(project, milestoneId, confirmed, reads).stream()
                .sorted(Comparator.comparing(PurposeCheck::standing)).toList();
    }

    /** One purpose of a project as it stands in a milestone. */
    public PurposeCheck of(String project, String milestoneId, PurposeRepository.Purpose purpose) {
        return checks(project, milestoneId, List.of(purpose), null).getFirst();
    }

    private List<PurposeCheck> checks(String project, String milestoneId, List<PurposeRepository.Purpose> list,
            @Nullable PageReads reads) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOf(project, HistoryEntity.PURPOSE.name(),
                list.stream().map(PurposeRepository.Purpose::id).toList());
        List<String> caseIds = linked.values().stream().flatMap(List::stream)
                .filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                .map(TestScopeRepository.Link::pattern).distinct().toList();
        Map<String, TestCaseRepository.Case> loaded = cases.cases(caseIds);
        Map<String, List<String>> asked = Map.of(milestoneId, caseIds);
        if (reads != null) {
            // the cases are read whole above, so their states are not read again
            reads.know(project, loaded.values());
        }
        TestStandings.Scoped scoped = (reads == null ? standings.ofScopes(project, asked)
                : standings.ofScopes(project, asked, reads)).get(milestoneId);
        Map<String, TestStanding> standing = scoped == null ? Map.of() : scoped.standings();
        Map<String, TestRunRepository.CaseState> latest = scoped == null ? Map.of() : scoped.states();
        Map<String, TestRunRepository.Run> runOf = runs.runsAmong(latest.values().stream()
                .map(TestRunRepository.CaseState::lastRunId).toList());
        String newest = runs.runPage(project, milestoneId, List.of(TestRunState.PUBLISHED), List.of(), Long.MAX_VALUE, 1).stream().findFirst()
                .map(TestRunRepository.Run::ciCommit).orElse(null);
        Map<String, List<TestTagRepository.Tag>> tagsOf = tags.tagsOfCases(project, loaded.keySet());
        return list.stream().map(p -> {
            List<Check> all = linked.getOrDefault(new TestScopeRepository.Owner(HistoryEntity.PURPOSE.name(), p.id()), List.of())
                    .stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                    .map(TestScopeRepository.Link::pattern).distinct().filter(loaded::containsKey)
                    .map(id -> check(loaded.get(id), standing.get(id), latest.get(id), runOf, newest,
                            tagsOf.getOrDefault(id, List.of())))
                    .toList();
            List<Check> e2e = all.stream().filter(c -> END_TO_END.equals(c.kind())).toList();
            return new PurposeCheck(p, standingOf(e2e), e2e, all.stream().filter(c -> !END_TO_END.equals(c.kind())).toList());
        }).toList();
    }

    private static Check check(TestCaseRepository.Case c, @Nullable TestStanding standing,
            TestRunRepository.@Nullable CaseState state, Map<String, TestRunRepository.Run> runOf, @Nullable String newest,
            List<TestTagRepository.Tag> caseTags) {
        TestRunRepository.Run run = state == null ? null : runOf.get(state.lastRunId());
        String commit = run == null ? null : run.ciCommit();
        return new Check(c.id(), c.title(), c.kindCode(), caseTags.stream().anyMatch(t -> BYPASS.equals(t.code())), standing,
                commit, state == null ? null : state.resultAt(), commit != null && newest != null && !Objects.equals(commit, newest));
    }

    private static Standing standingOf(List<Check> e2e) {
        List<TestStanding> of = e2e.stream().map(Check::standing).filter(Objects::nonNull).toList();
        if (of.isEmpty()) {
            return Standing.NO_TEST;
        }
        if (of.stream().anyMatch(s -> s == TestStanding.FAIL || s == TestStanding.ERROR || s == TestStanding.UNSTABLE)) {
            return Standing.FAILED;
        }
        return of.stream().allMatch(s -> s == TestStanding.MET) ? Standing.CHECKED : Standing.NOT_RUN;
    }
}
