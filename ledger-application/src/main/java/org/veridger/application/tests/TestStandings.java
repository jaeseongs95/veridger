// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.VisibleText;

/**
 * Where each active enabled test case linked to a milestone stands: met, unmet or not run, from the states that count
 * after each link's {@code linked_seq} ({@link TestRunRepository#countedStates}). Disabled or retired cases are left
 * out of standings. Runs inside the caller's transaction.
 */
@Component
@RequiredArgsConstructor
public class TestStandings {

    /** The most candidate rows one query of {@link #milestoneCases} reads after its first page. */
    private static final int MAX_CANDIDATE_PAGE = 1000;
    /** A scope with more cases reads the cases of the whole milestone in one statement, not its own in several. */
    private static final int WHOLE_MILESTONE_ABOVE = 500;

    private final TestCaseRepository cases;
    private final TestRunRepository runs;
    private final ProjectAttrRepository projectAttrs;
    private final MilestoneRepository milestones;

    /** The standing of each active enabled case linked to a milestone, by case id. */
    public Map<String, TestStanding> of(String project, String milestoneId) {
        return of(project, milestoneId, null);
    }

    /**
     * As {@link #of(String, String)}, counting only results published after {@code since} (null counts all): a case
     * whose latest result is that old or older stands as not run, so a pass from before a reviewer returned the work
     * does not count.
     */
    public Map<String, TestStanding> of(String project, String milestoneId, @Nullable Instant since) {
        List<TestCaseRepository.ScopeCandidate> enabled = cases.scopeCandidatesOfMilestone(project, milestoneId);
        if (enabled.isEmpty()) {
            return Map.of();
        }
        boolean includeCi = includeCi(project);
        Map<String, TestRunRepository.CaseState> states = runs.countedStates(project, milestoneId, includeCi);
        return standings(project, milestoneId, enabled.stream().map(TestCaseRepository.ScopeCandidate::id).toList(), states,
                since, includeCi);
    }

    /** The standing of each of {@code enabled} by its counted state, leaving out the states of {@code since} or older. */
    private Map<String, TestStanding> standings(String project, String milestoneId, List<String> enabled,
            Map<String, TestRunRepository.CaseState> states, @Nullable Instant since, boolean includeCi) {
        if (since != null) {
            states.values().removeIf(s -> !s.resultAt().isAfter(since));
        }
        List<String> flakyPasses = states.values().stream().filter(TestRunRepository.CaseState::flaky)
                .map(TestRunRepository.CaseState::caseId).toList();
        Map<String, Integer> window = flakyPasses.isEmpty() ? Map.of()
                : runs.flakyInWindow(project, milestoneId, flakyPasses, TestStanding.UNSTABLE_WINDOW, includeCi);
        Map<String, TestStanding> out = new LinkedHashMap<>(enabled.size());
        for (String caseId : enabled) {
            TestRunRepository.CaseState state = states.get(caseId);
            out.put(caseId, state == null ? TestStanding.of(null, false, 0)
                    : TestStanding.of(state.outcome(), state.flaky(), window.getOrDefault(caseId, 0)));
        }
        return out;
    }

    /**
     * The standings of only {@code caseIds} currently active and enabled in a milestone, counting only results
     * published after {@code since} when non-null. Reads only the rows for {@code caseIds} so large catalogs never load
     * every case into memory.
     */
    public Map<String, TestStanding> ofScope(String project, String milestoneId, @Nullable Collection<String> caseIds,
            @Nullable Instant since) {
        if (caseIds == null || caseIds.isEmpty()) {
            return Map.of();
        }
        boolean whole = caseIds.size() > WHOLE_MILESTONE_ABOVE;
        List<String> enabled;
        if (whole) {
            Set<String> candidates = cases.scopeCandidatesOfMilestone(project, milestoneId).stream()
                    .map(TestCaseRepository.ScopeCandidate::id).collect(Collectors.toSet());
            enabled = caseIds.stream().filter(candidates::contains).toList();
        } else {
            Map<String, TestCaseRepository.MilestoneLink> links = cases.milestoneLinksAmong(project, milestoneId, caseIds);
            if (links.isEmpty()) {
                return Map.of();
            }
            enabled = enabled(caseIds, links, cases.states(project, links.keySet()));
        }
        if (enabled.isEmpty()) {
            return Map.of();
        }
        boolean includeCi = includeCi(project);
        Map<String, TestRunRepository.CaseState> states;
        if (whole) {
            states = runs.countedStates(project, milestoneId, includeCi);
            states.keySet().retainAll(new HashSet<>(enabled));
        } else {
            states = runs.countedStatesAmong(project, milestoneId, enabled, includeCi);
        }
        return standings(project, milestoneId, enabled, states, since, includeCi);
    }

    /** The cases that count in a milestone: how each stands, and the counted states the standings come from. */
    public record Scoped(Map<String, TestStanding> standings, Map<String, TestRunRepository.CaseState> states) {

        /**
         * Those of {@code caseIds} that count here, as they stand when only a result published after {@code since} counts. The
         * window of a case does not depend on that time, so a result that still counts stands as it does without it.
         */
        public Map<String, TestStanding> since(Collection<String> caseIds, Instant since) {
            Map<String, TestStanding> out = new LinkedHashMap<>();
            for (String caseId : caseIds) {
                TestStanding standing = standings.get(caseId);
                if (standing != null) {
                    TestRunRepository.CaseState state = states.get(caseId);
                    out.put(caseId, state != null && state.resultAt().isAfter(since) ? standing : TestStanding.NOT_RUN);
                }
            }
            return out;
        }
    }

    /**
     * As {@link #ofScope} without a since, for several milestones at once, by milestone. The number of statements does not grow
     * with the number of milestones, except for those that have a pass on retry, whose window is read for each.
     */
    public Map<String, Scoped> ofScopes(String project, Map<String, ? extends Collection<String>> casesByMilestone) {
        return scopes(project, casesByMilestone, null);
    }

    /** As {@link #ofScopes(String, Map)}, for a page that hands down what it has read already. */
    Map<String, Scoped> ofScopes(String project, Map<String, ? extends Collection<String>> casesByMilestone, PageReads reads) {
        return scopes(project, casesByMilestone, reads);
    }

    private Map<String, Scoped> scopes(String project, Map<String, ? extends Collection<String>> casesByMilestone,
            @Nullable PageReads reads) {
        Set<String> all = new LinkedHashSet<>();
        casesByMilestone.values().forEach(all::addAll);
        if (all.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, TestCaseRepository.MilestoneLink>> links = new HashMap<>();
        cases.milestoneLinksAmong(project, casesByMilestone.keySet(), all)
                .forEach(l -> links.computeIfAbsent(l.milestoneId(), _ -> new HashMap<>()).put(l.caseId(), l));
        Map<String, TestCaseState> loaded = reads == null ? cases.states(project, all) : reads.states(cases, project, all);
        boolean includeCi = reads == null ? includeCi(project) : reads.includeCi();
        Map<String, Map<String, TestRunRepository.CaseState>> states = runs.countedStatesAmong(project,
                casesByMilestone.keySet(), all, includeCi);
        Map<String, Scoped> out = new HashMap<>();
        casesByMilestone.forEach((milestoneId, caseIds) -> {
            List<String> enabled = enabled(caseIds, links.getOrDefault(milestoneId, Map.of()), loaded);
            Map<String, TestRunRepository.CaseState> of = new HashMap<>(states.getOrDefault(milestoneId, Map.of()));
            of.keySet().retainAll(new HashSet<>(enabled));
            out.put(milestoneId, new Scoped(standings(project, milestoneId, enabled, of, null, includeCi), of));
        });
        return out;
    }

    /** Those of {@code caseIds} that are active and linked to the milestone of {@code links} without being disabled there. */
    private static List<String> enabled(Collection<String> caseIds, Map<String, TestCaseRepository.MilestoneLink> links,
            Map<String, TestCaseState> loaded) {
        List<String> enabled = new ArrayList<>();
        for (String caseId : caseIds) {
            TestCaseRepository.MilestoneLink link = links.get(caseId);
            if (link != null && !link.disabled() && loaded.get(caseId) == TestCaseState.ACTIVE) {
                enabled.add(caseId);
            }
        }
        return enabled;
    }

    /**
     * The count of the standings of {@link #of(String, String)}. The database counts the cases by their result; only the passes on
     * retry are read one by one, as the window of their newest results decides how they stand.
     */
    public TestTally tally(String project, String milestoneId) {
        boolean includeCi = includeCi(project);
        return tally(project, milestoneId, runs.stateCounts(project, milestoneId, includeCi), includeCi);
    }

    /** As {@link #tally(String, String)}, of only the cases that the issues and tasks of the milestone ask for, each once. */
    TestTally scopedTally(String project, String milestoneId, boolean includeCi) {
        return tally(project, milestoneId, runs.scopedStateCounts(project, milestoneId, includeCi), includeCi);
    }

    private TestTally tally(String project, String milestoneId, List<TestRunRepository.StateCount> counts, boolean includeCi) {
        List<String> flakyPasses = counts.stream().map(TestRunRepository.StateCount::flakyPassId).filter(Objects::nonNull).toList();
        Map<String, Integer> window = flakyPasses.isEmpty() ? Map.of()
                : runs.flakyInWindow(project, milestoneId, flakyPasses, TestStanding.UNSTABLE_WINDOW, includeCi);
        List<TestStanding> found = new ArrayList<>();
        for (TestRunRepository.StateCount count : counts) {
            String flakyPass = count.flakyPassId();
            int flakyInWindow = flakyPass == null ? 0 : window.getOrDefault(flakyPass, 0);
            found.addAll(Collections.nCopies(count.cases(), TestStanding.of(count.outcome(), count.flaky(), flakyInWindow)));
        }
        return TestTally.of(found);
    }

    /** How many active, enabled cases a milestone has, and how they stand. */
    public record MilestoneCounts(int members, int met, int failed, int notRun) {

        public int unmet() {
            return Math.max(0, members - met);
        }
    }

    /** The counts of the summary row of a milestone; all zero for a milestone without one. */
    public MilestoneCounts milestoneCounts(String project, String milestoneId) {
        return runs.summary(project, milestoneId)
                .map(s -> new MilestoneCounts(s.members(), s.pass(), s.fail(), s.notRun()))
                .orElseGet(() -> new MilestoneCounts(0, 0, 0, 0));
    }

    /** One case of a milestone as a page of its cases shows it, with the run its standing comes from (null: none counts). */
    public record MilestoneCase(String caseId, String kindCode, String title, TestStanding standing,
            @Nullable String lastRunId) {
    }

    /** The cases of one page, and the case id after which the next page starts (null: no more). */
    public record MilestoneCasePage(List<MilestoneCase> cases, @Nullable String next) {
    }

    /**
     * The active, enabled cases of a milestone that {@code view} shows and whose id or title contains {@code contains} (null: every
     * one), ordered by case id after {@code after}, at most {@code limit}, each with its standing.
     */
    public MilestoneCasePage milestoneCases(String project, String milestoneId, MilestoneCaseView view,
            @Nullable String contains, String after, int limit) {
        return milestoneCases(project, milestoneId, view, contains, after, limit, includeCi(project));
    }

    /**
     * As {@link #milestoneCases(String, String, MilestoneCaseView, String, String, int)}, for a caller that has read whether CI
     * runs count.
     */
    public MilestoneCasePage milestoneCases(String project, String milestoneId, MilestoneCaseView view,
            @Nullable String contains, String after, int limit, boolean includeCi) {
        List<MilestoneCase> found = shownCases(project, milestoneId, view, after, limit + 1, includeCi,
                (from, batch) -> cases.milestoneCasePage(project, milestoneId, view, contains, from, batch, includeCi));
        List<MilestoneCase> page = found.size() > limit ? found.subList(0, limit) : found;
        Map<String, TestRunRepository.CaseState> states = runs.countedStatesAmong(project, milestoneId,
                page.stream().map(MilestoneCase::caseId).toList(), includeCi);
        return new MilestoneCasePage(page.stream().map(c -> {
            TestRunRepository.CaseState state = states.get(c.caseId());
            return new MilestoneCase(c.caseId(), c.kindCode(), c.title(), c.standing(), state == null ? null : state.lastRunId());
        }).toList(), found.size() > limit ? page.getLast().caseId() : null);
    }

    /**
     * The first {@code limit} unmet cases of a milestone after the case {@code after} (empty: from the first), in the order of
     * their numbers ({@code IdOrder.BY_NUMBER}), without their runs. The kinds are put in that order here and each is read on its
     * own, as the order in which the database puts their codes follows its collation.
     */
    public List<MilestoneCase> unmetByNumber(String project, String milestoneId, String after, int limit) {
        boolean includeCi = includeCi(project);
        TestCaseId last = after.isEmpty() ? null : TestCaseId.of(after);
        // the hyphen that follows a kind in a number sorts before every character of a kind
        List<String> kinds = cases.kindsOfProject(project).stream().sorted(Comparator.comparing(kind -> kind + "-")).toList();
        List<MilestoneCase> out = new ArrayList<>();
        for (String kind : kinds) {
            if (out.size() >= limit) {
                break;
            }
            int passed = last == null ? 1 : (kind + "-").compareTo(last.kindCode() + "-");
            if (passed >= 0) {
                String from = passed == 0 ? after : "";
                out.addAll(shownCases(project, milestoneId, MilestoneCaseView.UNMET, from, limit - out.size(), includeCi,
                        (start, batch) -> cases.milestoneCasePageOfKind(project, milestoneId, MilestoneCaseView.UNMET, kind,
                                start.isEmpty() ? 0 : TestCaseId.of(start).number(), batch, includeCi)));
            }
        }
        return out;
    }

    /** The brief description of each of {@code caseIds} that has one, by case id: what a list shows of a case. */
    public Map<String, String> summaries(String project, Collection<String> caseIds) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!caseIds.isEmpty()) {
            cases.casesOfProject(project, caseIds).forEach((id, one) -> {
                String summary = one.summary();
                if (VisibleText.hasVisibleGlyph(summary)) {
                    out.put(id, summary);
                }
            });
        }
        return out;
    }

    /** How many active cases linking every active case to a milestone would add. */
    public long linkableCount(String project, String milestoneId) {
        return cases.countActiveUnlinked(project, milestoneId);
    }

    /** How many cases bringing in those of each other milestone would add, by that milestone. */
    public Map<String, Long> carryOverCounts(String project, String milestoneId) {
        return cases.countsToCarryOver(project, milestoneId);
    }

    /**
     * The first {@code limit} shown cases of those that {@code candidatesAfter} gives after a case, still without their runs. A candidate that passed only on a retry may stand otherwise
     * than {@code view} shows, so a page can give fewer cases than it holds: each further page is twice as large, up to
     * {@value #MAX_CANDIDATE_PAGE} rows, so many such cases cost few queries.
     *
     * <p>The standing is not judged in the statement that reads the candidates. It takes the window of the latest results of a
     * case, which goes on into the results of its earlier numbers (a chain of aliases that may lead back to itself) and which
     * {@link TestRunRepository#flakyInWindow} reads in one of three ways, chosen by how many results a case turns out to have.
     * One statement cannot choose so: it would read the whole history of every candidate to give one page.
     */
    private List<MilestoneCase> shownCases(String project, String milestoneId, MilestoneCaseView view, String start, int limit,
            boolean includeCi, BiFunction<String, Integer, List<TestCaseRepository.CaseCandidate>> candidatesAfter) {
        List<MilestoneCase> out = new ArrayList<>();
        String after = start;
        int batch = limit;
        while (out.size() < limit) {
            List<TestCaseRepository.CaseCandidate> candidates = candidatesAfter.apply(after, batch);
            List<String> flakyIds = candidates.stream()
                    .filter(c -> c.outcome() == TestOutcome.PASS && c.flaky())
                    .map(TestCaseRepository.CaseCandidate::caseId).toList();
            Map<String, Integer> window = flakyIds.isEmpty() ? Map.of()
                    : runs.flakyInWindow(project, milestoneId, flakyIds, TestStanding.UNSTABLE_WINDOW, includeCi);
            candidates.stream()
                    .map(c -> new MilestoneCase(c.caseId(), c.kindCode(), c.title(),
                            TestStanding.of(c.outcome(), c.flaky(), window.getOrDefault(c.caseId(), 0)), null))
                    .filter(c -> view.shows(c.standing())).limit((long) limit - out.size()).forEach(out::add);
            if (candidates.size() < batch) {
                break;
            }
            after = candidates.getLast().caseId();
            batch = (int) Math.min(batch * 2L, MAX_CANDIDATE_PAGE);
        }
        return out;
    }

    private boolean includeCi(String projectId) {
        return new ProjectAttributes(projectId, projectAttrs.definitions(),
                projectAttrs.values(projectId)).testCiGate();
    }

    /** Counts the standings of a milestone again and updates its eager {@code test_ms_summary} row. */
    public TestTally refreshSummary(String project, String milestoneId) {
        TestRunRepository.Summary current = runs.ensureSummary(project, milestoneId);
        TestTally tally = tally(project, milestoneId);
        runs.putSummary(moved(new TestRunRepository.Summary(project, milestoneId, 0, 0, 0, 0, current.publishSeq(),
                current.version()), TestTally.EMPTY, tally));
        return tally;
    }

    /**
     * Brings the summary row of a milestone up to date after one case changed: the row moves by what the case counted
     * {@code before} ({@link #ofScope} of the case ahead of the change) and counts now, so no other case is read. The caller holds
     * the row since before the change. Two rows are counted whole: one that was made empty for a milestone that had none
     * (version 0), and the row of a milestone that takes no work, which a case may have left uncounted.
     */
    public void recountCase(String project, String milestoneId, String caseId, Map<String, TestStanding> before) {
        TestRunRepository.Summary current = runs.ensureSummary(project, milestoneId);
        if (current.version() == 0
                || !milestones.findById(project, milestoneId).orElseThrow().status().acceptsWork()) {
            refreshSummary(project, milestoneId);
            return;
        }
        Map<String, TestStanding> after = ofScope(project, milestoneId, List.of(caseId), null);
        if (!Objects.equals(before, after)) {
            runs.putSummary(moved(current, TestTally.of(before.values()), TestTally.of(after.values())));
        }
    }

    /** The summary without the cases of {@code out} and with those of {@code in}. */
    private static TestRunRepository.Summary moved(TestRunRepository.Summary s, TestTally out, TestTally in) {
        return new TestRunRepository.Summary(s.projectId(), s.milestoneId(), s.members() - out.members() + in.members(),
                s.pass() - out.met() + in.met(), s.fail() - failing(out) + failing(in),
                s.notRun() - withoutResult(out) + withoutResult(in), s.publishSeq(),
                s.version());
    }

    private static int failing(TestTally tally) {
        return tally.failed() + tally.errored() + tally.unstable();
    }

    private static int withoutResult(TestTally tally) {
        return tally.notRun() + tally.skipped();
    }

    /** Refreshes stored milestone summaries for every milestone of {@code project} (e.g. when test_ci_gate changes). */
    public void refreshAllForProject(String project) {
        // the summary rows are locked by the ids of their milestones (LockOrder), not in the order that the owner gave them
        milestones.list(List.of(project), true).stream().map(MilestoneRepository.Entry::id).sorted()
                .forEach(milestoneId -> refreshSummary(project, milestoneId));
    }
}
