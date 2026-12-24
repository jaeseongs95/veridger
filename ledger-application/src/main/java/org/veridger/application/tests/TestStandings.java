// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.rule.TestWaiverState;

/**
 * Where each active enabled test case linked to a milestone stands: met, unmet or not run, from the states that count
 * after each link's {@code linked_seq} ({@link TestRunRepository#countedStates}). Disabled or retired cases are left
 * out of standings, and an approved waiver counts as waived unless the case is already met. Runs inside the caller's
 * transaction.
 */
@Component
public class TestStandings {

    /** The most candidate rows one query of {@link #unmetPreview} reads after its first page. */
    private static final int MAX_PREVIEW_PAGE = 1000;

    private final TestCaseRepository cases;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final ProjectAttrRepository projectAttrs;
    private final MilestoneRepository milestones;

    public TestStandings(TestCaseRepository cases, TestRunRepository runs, TestWaiverRepository waivers,
            ProjectAttrRepository projectAttrs, MilestoneRepository milestones) {
        this.cases = cases;
        this.runs = runs;
        this.waivers = waivers;
        this.projectAttrs = projectAttrs;
        this.milestones = milestones;
    }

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
        Set<String> waived = new HashSet<>();
        waivers.ofMilestone(project, milestoneId, List.of(TestWaiverState.APPROVED))
                .forEach(w -> waived.add(w.caseId()));
        return standings(project, milestoneId, enabled.stream().map(TestCaseRepository.ScopeCandidate::id).toList(), states,
                waived, since, includeCi);
    }

    /** The standing of each of {@code enabled} by its counted state, leaving out the states of {@code since} or older. */
    private Map<String, TestStanding> standings(String project, String milestoneId, List<String> enabled,
            Map<String, TestRunRepository.CaseState> states, Set<String> waived, @Nullable Instant since,
            boolean includeCi) {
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
            boolean isWaived = waived.contains(caseId);
            out.put(caseId, state == null ? TestStanding.of(null, false, 0, isWaived)
                    : TestStanding.of(state.outcome(), state.flaky(), window.getOrDefault(caseId, 0), isWaived));
        }
        return out;
    }

    /** One unmet case linked to a milestone: its id, kind code, title, and current standing. */
    public record UnmetCase(String caseId, String kindCode, String title, TestStanding standing) {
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
        Map<String, TestCaseRepository.MilestoneLink> links = cases.milestoneLinksAmong(project, milestoneId, caseIds);
        if (links.isEmpty()) {
            return Map.of();
        }
        Map<String, TestCaseRepository.Case> loaded = cases.cases(links.keySet());
        List<String> enabled = new ArrayList<>(links.size());
        for (String caseId : caseIds) {
            TestCaseRepository.MilestoneLink link = links.get(caseId);
            TestCaseRepository.Case c = loaded.get(caseId);
            if (link != null && !link.disabled() && c != null && c.state() == TestCaseState.ACTIVE) {
                enabled.add(caseId);
            }
        }
        if (enabled.isEmpty()) {
            return Map.of();
        }
        boolean includeCi = includeCi(project);
        Map<String, TestRunRepository.CaseState> states = runs.countedStatesAmong(project, milestoneId, enabled,
                includeCi);
        Set<String> waived = waivers.approvedCasesAmong(project, milestoneId, enabled);
        return standings(project, milestoneId, enabled, states, waived, since, includeCi);
    }

    /**
     * Milestone coverage summary read from the O(1) {@code test_ms_summary} row plus up to {@code previewLimit} unmet
     * preview rows via keyset pagination. Shared by {@code TestScreens} and {@code MilestoneScreens}.
     */
    public record MilestoneCoverage(boolean hasCases, int members, int met, int failed, int notRun, int waived,
            int unmet, List<UnmetCase> preview, boolean hasMore) {
    }

    /** Computes the O(1) milestone coverage summary and bounded unmet preview shared across admin console screens. */
    public MilestoneCoverage milestoneCoverage(String project, String milestoneId, int previewLimit) {
        Optional<TestRunRepository.Summary> summary = runs.summary(project, milestoneId);
        int members = summary.map(TestRunRepository.Summary::members).orElse(0);
        if (members == 0) {
            return new MilestoneCoverage(false, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        int met = summary.map(TestRunRepository.Summary::pass).orElse(0);
        int failed = summary.map(TestRunRepository.Summary::fail).orElse(0);
        int notRun = summary.map(TestRunRepository.Summary::notRun).orElse(0);
        int waived = summary.map(TestRunRepository.Summary::waived).orElse(0);
        int unmet = Math.max(0, members - met - waived);
        List<UnmetCase> found = unmetPreview(project, milestoneId, previewLimit + 1);
        boolean more = found.size() > previewLimit;
        List<UnmetCase> preview = more ? List.copyOf(found.subList(0, previewLimit)) : found;
        return new MilestoneCoverage(true, members, met, failed, notRun, waived, unmet, preview, more);
    }

    /**
     * Up to {@code limit} unmet cases linked to a milestone, ordered by case id, using keyset queries for both
     * {@code test_ci_gate=Y} and {@code test_ci_gate=N} so large catalogs never load all rows into memory.
     * A candidate that passed only on a retry may still stand as met, so a page can give fewer unmet cases than it holds:
     * each further page is twice as large, up to {@value #MAX_PREVIEW_PAGE} rows, so many such cases cost few queries.
     */
    public List<UnmetCase> unmetPreview(String project, String milestoneId, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        boolean includeCi = includeCi(project);
        List<UnmetCase> out = new ArrayList<>(limit);
        String after = "";
        int batch = Math.max(limit, 25);
        while (out.size() < limit) {
            List<TestCaseRepository.UnmetCandidate> candidates = cases.unmetCandidatesPage(project, milestoneId, after,
                    batch, includeCi);
            if (candidates.isEmpty()) {
                break;
            }
            List<String> flakyIds = candidates.stream()
                    .filter(c -> c.outcome() == TestOutcome.PASS && c.flaky())
                    .map(TestCaseRepository.UnmetCandidate::caseId).toList();
            Map<String, Integer> window = flakyIds.isEmpty() ? Map.of()
                    : runs.flakyInWindow(project, milestoneId, flakyIds, TestStanding.UNSTABLE_WINDOW, includeCi);
            for (TestCaseRepository.UnmetCandidate c : candidates) {
                TestStanding standing = TestStanding.of(c.outcome(), c.flaky(), window.getOrDefault(c.caseId(), 0),
                        false);
                if (!standing.satisfied()) {
                    out.add(new UnmetCase(c.caseId(), c.kindCode(), c.title(), standing));
                    if (out.size() == limit) {
                        break;
                    }
                }
            }
            if (candidates.size() < batch) {
                break;
            }
            after = candidates.getLast().caseId();
            batch = Math.clamp(batch * 2L, batch, Math.max(batch, MAX_PREVIEW_PAGE));
        }
        return List.copyOf(out);
    }

    private boolean includeCi(String projectId) {
        return new ProjectAttributes(projectId, projectAttrs.definitions(),
                projectAttrs.values(projectId)).testCiGate();
    }

    /** Counts the standings of a milestone again and updates its eager {@code test_ms_summary} row. */
    public TestTally refreshSummary(String project, String milestoneId) {
        TestRunRepository.Summary current = runs.ensureSummary(project, milestoneId);
        TestTally tally = TestTally.of(of(project, milestoneId, null).values());
        runs.putSummary(moved(new TestRunRepository.Summary(project, milestoneId, 0, 0, 0, 0, 0, current.publishSeq(),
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
                s.notRun() - withoutResult(out) + withoutResult(in), s.waived() - out.waived() + in.waived(), s.publishSeq(),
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
        for (MilestoneRepository.Entry m : milestones.list(List.of(project), true)) {
            refreshSummary(project, m.id());
        }
    }
}
