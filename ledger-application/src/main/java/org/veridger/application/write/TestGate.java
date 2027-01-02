// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.IdOrder;
import org.veridger.domain.value.ProjectId;

/**
 * The test gate of a completion, beside {@link VerificationGate} and asked at the same places under the same row lock:
 * an issue that moves to {@code RESOLVED} and a task that moves to {@code COMPLETED}, in a project whose test gate is
 * on, needs a non-empty test scope with every case met by results published after the case's {@code linked_seq} and after
 * the last return of the work by a reviewer; otherwise the completion is refused with {@code TESTS_INCOMPLETE}. Work that
 * has no case (research, a document, an installation) is completed with {@code tests_waived_reason}, which its reviewer
 * judges. While a case is unmet only the owner at the admin console can complete the work, for a reason too.
 *
 * <p>A link that names one case counts that case: when the case cannot be in the scope, because it is not linked to the milestone or
 * not active or enabled there, the scope is not met ({@code outside}), so a case that the author named is never left out without a
 * word. The milestone that judges the work is the one its links read: when the work is no longer an item of that milestone, the
 * scope is not met either ({@code milestone_left}) until the author links it in the milestone it moved to. A named case that was
 * retired is not outside: it is shown as retired and keeps nothing from completing, and a scope that names only retired cases
 * counts as naming no case, so the author's {@code tests_waived_reason} counts for it. A case that was retired while the scope
 * did not hold it is recorded as dropped ({@link TestScopes}), so it stays in sight of the reviewer.
 *
 * <p>A case that a reviewer asked back when they returned the work ({@link CaseDemands}) holds the completion in every project,
 * whether its test gate is on or off: until the scope has the case again and it is met, the completion is refused with
 * {@code CASES_NOT_RETURNED}, and only the owner can go past it, for a reason.
 *
 * <p>The gate pins the eager {@code test_ms_summary} row of the milestone ({@link TestMilestonePin}, in the order of
 * {@code LockOrder}) before reading case states and scope membership so a concurrent publication or unlink cannot slip
 * past the gate.
 */
@Component
@RequiredArgsConstructor
public class TestGate {

    /**
     * Where a completion stands: whether the gate holds it ({@code required}), the milestone its scope targets (null when it
     * has no scope), the counts of the scope, the cases that a reviewer asked back and that are not met in the scope, the cases
     * that a link names but that cannot be in the scope ({@code outside}), the named cases that were retired ({@code retired},
     * which are not outside), whether the work left the milestone that its links read ({@code milestoneLeft}), and whether every
     * link that includes cases names one retired case ({@code onlyRetired}).
     */
    public record Status(boolean required, @Nullable String milestoneId, TestTally tally, List<String> askedBack,
            List<String> outside, List<String> retired, boolean milestoneLeft, boolean onlyRetired) {

        static final Status NOT_REQUIRED =
                new Status(false, null, TestTally.EMPTY, List.of(), List.of(), List.of(), false, false);

        /** Whether the scope counts as met: every case of it is, no named case is outside it, and it is of the work's milestone. */
        public boolean met() {
            return tally.satisfied() && outside.isEmpty() && !milestoneLeft;
        }

        /** Whether a completion is refused without a waiver reason that counts. */
        public boolean blocks() {
            return !askedBack.isEmpty() || (required && !met());
        }

        /** Whether the scope names a case, so that a waiver reason of the author does not count. */
        public boolean namesCases() {
            return tally.members() > 0 || !outside.isEmpty() || (milestoneLeft && !onlyRetired);
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository scopes;
    private final TestCaseRepository cases;
    private final MilestoneRepository milestones;
    private final TestStandings standings;
    private final TestMilestonePin milestonePin;
    private final ReviewReversals reversals;
    private final TestCaseDemandRepository demands;
    private final TestScopeDropRepository drops;

    /** The status of the completion of an issue or task as it is now, read with its milestone pinned. */
    private Status pinnedStatus(HistoryEntity entity, String id, ProjectId project) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        boolean required = attributes.of(project.value()).testGate();
        List<String> askedBack = demands.ofOwner(owner).stream().map(TestCaseDemandRepository.Demand::caseId).toList();
        // a completion that the gate does not hold reads and pins nothing
        if (!required && askedBack.isEmpty()) {
            return Status.NOT_REQUIRED;
        }
        List<TestScopeRepository.Link> links = scopes.links(project.value(), owner);
        if (links.isEmpty()) {
            return new Status(required, null, TestTally.EMPTY, askedBack, List.of(), List.of(), false, false);
        }
        String milestone = Objects.requireNonNull(links.getFirst().milestoneId());
        milestonePin.pin(project.value(), milestone);
        Map<String, TestStanding> standing = standingsOf(owner, project.value(), milestone);
        boolean left = left(project.value(), entity, id, milestone);
        return judged(owner, project.value(), required, askedBack, links, milestone, standing, left);
    }

    /** The status of a scope that has links, decided on what its caller read of it. */
    private Status judged(TestScopeRepository.Owner owner, String project, boolean required, List<String> askedBack,
            List<TestScopeRepository.Link> links, String milestone, Map<String, TestStanding> standing, boolean left) {
        Unheld unheld = unheld(owner, project, milestone, links, standing.keySet());
        Set<String> retired = new HashSet<>(unheld.retired());
        boolean onlyRetired = onlyRetired(links, retired);
        // a case asked back is met only in the milestone of the work: the results of a milestone it left do not bring it back,
        // whether the test gate of the project is on or off
        return new Status(required, milestone, TestTally.of(standing.values()), unmetAsked(askedBack, left, standing),
                unheld.outside(), unheld.retired(), left, onlyRetired);
    }

    /**
     * What the page of an issue or a task shows of its gate: the status, how each case of the scope stands, and each case that a
     * reviewer asked back with whether it is met in the scope again.
     */
    public record Shown(Status status, Map<String, TestStanding> standings,
            Map<TestCaseDemandRepository.Demand, Boolean> askedBack) {
    }

    /**
     * What the page of an issue or a task shows: as the gate judges it, but without a pin, and with the lists of the scope also
     * where the gate holds nothing. The standings are read once for the status, the standings and the cases asked back (which
     * are met as {@link #askedBack} says). {@code links} are those of the record and {@code required} tells whether the test
     * gate of its project is on, as the caller read them in this transaction. A completion does not go through here: it reads
     * all of it after it pinned the milestone.
     */
    public Shown shown(HistoryEntity entity, String id, ProjectId project, boolean required,
            List<TestScopeRepository.Link> links) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestCaseDemandRepository.Demand> asked = demands.ofOwner(owner);
        List<String> askedIds = asked.stream().map(TestCaseDemandRepository.Demand::caseId).toList();
        if (links.isEmpty()) {
            return new Shown(new Status(required, null, TestTally.EMPTY, askedIds, List.of(), List.of(), false, false), Map.of(),
                    met(asked, unmetAsked(askedIds, false, Map.of())));
        }
        String milestone = Objects.requireNonNull(links.getFirst().milestoneId());
        Map<String, TestStanding> standing = standingsOf(owner, project.value(), milestone);
        boolean left = left(project.value(), entity, id, milestone);
        return new Shown(judged(owner, project.value(), required, askedIds, links, milestone, standing, left), standing,
                met(asked, unmetAsked(askedIds, left, standing)));
    }

    /**
     * Whether the links name cases to include and every one of them is a retired case, so that they name no case at all: a rule
     * by tag or kind still counts.
     */
    public static boolean onlyRetired(List<TestScopeRepository.Link> links, Set<String> retired) {
        List<TestScopeRepository.Link> included = links.stream().filter(l -> l.mode() == TestSelectorMode.INCLUDE).toList();
        return !included.isEmpty()
                && included.stream().allMatch(l -> l.kind() == TestPatternKind.CASE && retired.contains(l.pattern()));
    }

    /** The cases that links name to include and that the scope does not hold: those outside it and those that were retired. */
    private record Unheld(List<String> outside, List<String> retired) {
    }

    /**
     * The cases that a link names to include but that are not in the scope because they cannot be: not linked to the milestone, or
     * not active or enabled in it. A case that an EXCLUDE link takes out can be in the scope, so it is not among them, and neither
     * is one that the scope lost after it was in it in this milestone: that one is kept in sight as dropped, with who took it out
     * and why. A drop recorded in another milestone does not count here, and neither does one that an edit of the case itself
     * recorded: a case that was retired outside the scope and brought back is outside again. A named case that was retired is
     * not outside either, dropped or not: it is listed as retired.
     */
    private Unheld unheld(TestScopeRepository.Owner owner, String project, String milestone,
            List<TestScopeRepository.Link> links, Set<String> members) {
        List<String> absent = links.stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                .map(TestScopeRepository.Link::pattern).distinct().filter(id -> !members.contains(id)).toList();
        Set<String> could = cases.scopeCandidatesAmong(project, milestone, absent).stream()
                .map(TestCaseRepository.ScopeCandidate::id).collect(Collectors.toSet());
        List<String> missing = absent.stream().filter(id -> !could.contains(id)).toList();
        if (missing.isEmpty()) {
            return new Unheld(List.of(), List.of());
        }
        Set<String> retired = cases.states(project, missing).entrySet().stream()
                .filter(e -> e.getValue() == TestCaseState.RETIRED).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
        Map<Boolean, List<String>> byRetired = missing.stream().sorted(IdOrder.BY_NUMBER)
                .collect(Collectors.partitioningBy(retired::contains));
        Set<String> dropped = drops.lostByOthers(owner, milestone, byRetired.get(false));
        return new Unheld(byRetired.get(false).stream().filter(id -> !dropped.contains(id)).toList(), byRetired.get(true));
    }

    /**
     * How each active, enabled case of the scope of an issue or task stands, by case id. A result that was published before a
     * reviewer last returned the work does not count. A completion is decided on these standings, and the pages and
     * {@code ledger_tests} show the same ones.
     */
    public Map<String, TestStanding> standingsOf(TestScopeRepository.Owner owner, String project, String milestoneId) {
        Set<String> members = scopes.members(owner);
        if (members.isEmpty()) {
            return Map.of();
        }
        Optional<Instant> returned = returnedAt(HistoryEntity.valueOf(owner.entity()), owner.id());
        return standings.ofScope(project, milestoneId, members, returned.isPresent() ? returned.orElseThrow() : null);
    }

    /** The cases that a reviewer asked back from the issue or task, each with whether it is met in its scope again. */
    public Map<TestCaseDemandRepository.Demand, Boolean> askedBack(TestScopeRepository.Owner owner, String project) {
        List<TestCaseDemandRepository.Demand> asked = demands.ofOwner(owner);
        if (asked.isEmpty()) {
            return Map.of();
        }
        List<TestScopeRepository.Link> links = scopes.links(project, owner);
        String milestone = links.isEmpty() ? null : Objects.requireNonNull(links.getFirst().milestoneId());
        boolean left = milestone != null && left(project, HistoryEntity.valueOf(owner.entity()), owner.id(), milestone);
        Map<String, TestStanding> standing = milestone == null || left ? Map.of() : standingsOf(owner, project, milestone);
        return met(asked, unmetAsked(asked.stream().map(TestCaseDemandRepository.Demand::caseId).toList(), left, standing));
    }

    /** Each case asked back with whether it is none of the {@code missing} ones. */
    private static Map<TestCaseDemandRepository.Demand, Boolean> met(List<TestCaseDemandRepository.Demand> asked,
            List<String> missing) {
        Map<TestCaseDemandRepository.Demand, Boolean> out = new LinkedHashMap<>();
        asked.forEach(d -> out.put(d, !missing.contains(d.caseId())));
        return out;
    }

    /**
     * The items of a specification or a task that a test brings back, with what that was decided on: the milestone of the
     * links of a task (else null) and how the cases of its scope stand there.
     */
    public record ItemsBack(Set<String> met, @Nullable String milestoneId, Map<String, TestStanding> standing) {
    }

    /**
     * Which of the items {@code present} in the text of the record a test case is linked to: an active one, and for a task one
     * that is met in its scope. A retired case checks nothing, and the results of a milestone that the task left meet nothing,
     * as at the test gate. The gate of the items asked back and the pages that show them both decide here. The number of
     * statements does not grow with the number of items.
     */
    public ItemsBack itemsBack(HistoryEntity entity, String id, String project, Set<String> present) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Link> links = scopes.links(project, owner);
        String milestone = resultsMilestone(entity, links);
        Map<String, TestStanding> standing = milestone == null || left(project, entity, id, milestone) ? Map.of()
                : standingsOf(owner, project, milestone);
        List<TestScopeRepository.Link> named = links.stream().filter(l -> l.kind() == TestPatternKind.CASE
                && l.mode() == TestSelectorMode.INCLUDE && l.itemKey() != null && present.contains(l.itemKey())).toList();
        Map<String, TestCaseState> states = cases.states(project, named.stream().map(TestScopeRepository.Link::pattern).toList());
        Set<String> met = named.stream()
                .filter(l -> states.get(l.pattern()) == TestCaseState.ACTIVE && (entity != HistoryEntity.TASK
                        || standing.getOrDefault(l.pattern(), TestStanding.NOT_RUN).satisfied()))
                .map(l -> Objects.requireNonNull(l.itemKey())).collect(Collectors.toUnmodifiableSet());
        return new ItemsBack(met, milestone, standing);
    }

    /** The milestone whose results {@link #itemsBack} reads: that of the links of a task, else none. */
    Optional<String> itemsMilestone(HistoryEntity entity, String id, String project) {
        return Optional.ofNullable(resultsMilestone(entity,
                scopes.links(project, new TestScopeRepository.Owner(entity.name(), id))));
    }

    private static @Nullable String resultsMilestone(HistoryEntity entity, List<TestScopeRepository.Link> links) {
        return entity != HistoryEntity.TASK || links.isEmpty() ? null
                : Objects.requireNonNull(links.getFirst().milestoneId());
    }

    /**
     * Holds the cases linked to these items of a specification, whose state alone {@link #itemsBack} reads: a case that no
     * milestone holds has no summary to wait for, so an edit of it waits on its own row.
     */
    void pinItemCases(String id, String project, Set<String> items) {
        cases.pinRows(scopes.links(project, new TestScopeRepository.Owner(HistoryEntity.SPEC.name(), id)).stream()
                .filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE && l.itemKey() != null
                        && items.contains(l.itemKey()))
                .map(TestScopeRepository.Link::pattern).collect(Collectors.toCollection(TreeSet::new)));
    }

    /** Whether the work left the milestone that the links of its scope read: its results say nothing about it anymore. */
    boolean left(String project, HistoryEntity entity, String id, String milestone) {
        return milestones.milestonesForItem(project, entity, id).stream().noneMatch(m -> Objects.equals(m.id(), milestone));
    }

    /**
     * Those of the cases asked back that the scope does not hold or that are not met in it: all of them when the work left the
     * milestone of its links.
     */
    private static List<String> unmetAsked(List<String> caseIds, boolean left, Map<String, TestStanding> standing) {
        if (left) {
            return caseIds;
        }
        return caseIds.stream().filter(id -> {
            TestStanding of = standing.get(id);
            return of == null || !of.satisfied();
        }).toList();
    }

    /** When a reviewer last returned the work, unless the return was undone: results published until then do not count. */
    public Optional<Instant> returnedAt(HistoryEntity entity, String id) {
        return reversals.lastReturn(entity, id).map(HistoryEntry::at);
    }

    /** As {@link #returnedAt} for several records of a kind, by id; a record that was not returned is left out. */
    public Map<String, Instant> returnedAt(HistoryEntity entity, Collection<String> ids) {
        Map<String, Instant> out = new HashMap<>();
        reversals.lastReturns(entity, ids).forEach((id, row) -> out.put(id, row.at()));
        return out;
    }

    /**
     * Decides a completion of {@code entity} {@code id} (the caller holds its row): passes when the move is not a
     * completion the gate covers or the gate does not hold the issue or task; otherwise returns the status to record
     * with the waiver of the call, or refuses the completion when there is no waiver reason, or when a case is unmet and
     * the reason is not the owner's.
     */
    @Nullable Status waiverOf(WriteContext ctx, HistoryEntity entity, String id, ProjectId project, LifecycleState to,
            @Nullable String waiverReason) {
        if (VerificationGate.isExempt(entity, to)) {
            return null;
        }
        Status status = pinnedStatus(entity, id, project);
        if (!status.blocks()) {
            return null;
        }
        TestTally t = status.tally();
        if (!status.askedBack().isEmpty() && (waiverReason == null || !ctx.session().console())) {
            throw new TransitionException(TransitionCode.CASES_NOT_RETURNED, List.of(entity.token(), id,
                    String.join(", ", status.askedBack())), Map.of("target", List.of(entity.token(), id),
                    "cases", status.askedBack()));
        }
        // a waiver reason of the author counts only for work that names no case; one that does is the owner's to let go
        if (waiverReason == null || (status.namesCases() && !ctx.session().console())) {
            String milestoneId = status.milestoneId();
            Map<String, List<String>> details = new LinkedHashMap<>();
            details.put("target", List.of(entity.token(), id));
            if (milestoneId != null) {
                details.put("milestone_id", List.of(milestoneId));
            }
            details.put("members", List.of(String.valueOf(t.members())));
            details.put("not_run", List.of(String.valueOf(t.notRun())));
            details.put("fail", List.of(String.valueOf(t.failed())));
            details.put("error", List.of(String.valueOf(t.errored())));
            details.put("skip", List.of(String.valueOf(t.skipped())));
            details.put("unstable", List.of(String.valueOf(t.unstable())));
            details.put("outside", status.outside());
            details.put("retired", status.retired());
            details.put("milestone_left", List.of(String.valueOf(status.milestoneLeft())));
            String summary = (t.members() == 0 ? "members=0" : t.unmetSummary())
                    + (status.outside().isEmpty() ? "" : ", outside=" + status.outside().size())
                    + (status.retired().isEmpty() ? "" : ", retired=" + status.retired().size())
                    + (status.milestoneLeft() ? ", milestone_left" : "");
            throw new TransitionException(TransitionCode.TESTS_INCOMPLETE, List.of(entity.token(), id, summary,
                    milestoneId == null ? "-" : milestoneId), details);
        }
        return status;
    }
}
