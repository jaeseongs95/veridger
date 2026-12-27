// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * How far the records of a project are checked by their test cases: one standing per record, by kind, never merged across kinds.
 * The issues, specifications and tasks of a milestone are read with the results of that milestone (for an issue or a task, only
 * those after a reviewer last returned it, as its completion gate reads them); the decision records, work rules, purposes and
 * observed cases of issues belong to no milestone and read each case in the latest active milestone that counts it.
 *
 * <p>Left out, and counted apart: issues that are not one or were merged, cancelled specifications and tasks, and cases that are
 * retired, disabled or not of the milestone. Every count comes from the rows it lists, so the two always agree.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecordChecks {

    /** The kinds that a milestone holds. */
    public static final List<HistoryEntity> MILESTONE_KINDS = List.of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK);

    /** The kinds that belong to the project and to no milestone. */
    public static final List<HistoryEntity> PROJECT_KINDS = List.of(HistoryEntity.ADR, HistoryEntity.RULE, HistoryEntity.PURPOSE,
            HistoryEntity.ISSUE_CASE);

    private static final Set<String> LEFT_OUT = Set.of("NOT_AN_ISSUE", "MERGED", "CANCELLED");
    private static final Set<String> DONE = Set.of("RESOLVED", "COMPLETED", "VERIFIED");

    private final MilestoneRepository milestones;
    private final TestScopeRepository links;
    private final TestStandings standings;
    private final TestGate testGate;
    private final TestItemRepository items;
    private final TestCompletionWaiverRepository waivers;
    private final SpecRepository specs;
    private final TaskRepository tasks;
    private final AdrRepository adrs;
    private final PurposeRepository purposes;

    /** Where a record stands. The order is the order of the decision: the first that holds is the standing. */
    public enum Standing {
        /** Completed without test cases, for a reason. */
        WAIVED,
        /** No link of it names a test case, and its test scope holds none. */
        NO_CASE,
        /** A case failed, errored or is unstable. */
        FAILED,
        /** A case was not run, or skipped, or none of the cases that it names counts. */
        NOT_RUN,
        /** All cases passed, but an item has no case, a link names an item that changed, or the text lost an item. */
        PARTIAL,
        /** All cases passed and every item of the text has one. */
        CONFIRMED,
        /** All cases passed; the record has no items to check one by one. */
        CONFIRMED_UNSPLIT
    }

    /**
     * One record: its kind, id, title and state, how it stands, how many cases count and how many linked ones do not (retired,
     * disabled or not of the milestone), and for a specification or a task its items without a case, its links to items that
     * changed, and the items it lost. {@code regression} tells for an issue whether a case is linked to it directly; the waiver
     * reason is that of a waived completion.
     */
    public record Row(HistoryEntity kind, String id, String title, String state, Standing standing, int cases, int casesLeftOut,
            int itemsWithoutCase, int recheck, int droppedItems, @Nullable Boolean regression, @Nullable String waiverReason) {
    }

    /** The rows of the records of one kind, with how many of each standing, and how many records were left out. */
    public record OfKind(HistoryEntity kind, List<Row> rows, Map<Standing, Integer> counts, int leftOut) {
    }

    /** The coverage of a milestone, or of the records of a project outside milestones ({@code milestoneId} null). */
    public record Coverage(String projectId, @Nullable String milestoneId, List<OfKind> kinds) {
    }

    /** The issues, specifications and tasks of a milestone. */
    public Coverage milestone(String project, String milestoneId) {
        List<OfKind> kinds = new ArrayList<>();
        for (HistoryEntity kind : MILESTONE_KINDS) {
            List<MilestoneRepository.Item> all = milestones.itemPage(project, milestoneId, kind, MilestoneItemView.ALL, null, 0,
                    Integer.MAX_VALUE).items();
            List<MilestoneRepository.Item> counted = all.stream().filter(i -> !LEFT_OUT.contains(i.state())).toList();
            kinds.add(ofKind(kind, rowsOfMilestone(project, milestoneId, kind, counted), all.size() - counted.size()));
        }
        return new Coverage(project, milestoneId, kinds);
    }

    /** The decision records, work rules, purposes and observed cases of issues that test cases are linked to. */
    public Coverage project(String project) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOfProject(project,
                PROJECT_KINDS.stream().map(HistoryEntity::name).toList());
        Set<String> caseIds = new LinkedHashSet<>();
        linked.values().forEach(list -> caseIds.addAll(caseIdsOf(list)));
        Map<String, TestStanding> standing = latestActiveStandings(project, caseIds);
        Map<String, String> titles = titles(linked.keySet());
        List<OfKind> kinds = new ArrayList<>();
        for (HistoryEntity kind : PROJECT_KINDS) {
            List<Row> rows = new ArrayList<>();
            int leftOut = 0;
            for (Map.Entry<TestScopeRepository.Owner, List<TestScopeRepository.Link>> e : linked.entrySet()) {
                if (!Objects.equals(e.getKey().entity(), kind.name())) {
                    continue;
                }
                if (kind == HistoryEntity.PURPOSE && titles.get(e.getKey().id()) == null) {
                    leftOut++;
                    continue;
                }
                Set<String> ids = caseIdsOf(e.getValue());
                Map<String, TestStanding> of = new HashMap<>();
                ids.forEach(id -> {
                    TestStanding s = standing.get(id);
                    if (s != null) {
                        of.put(id, s);
                    }
                });
                rows.add(new Row(kind, e.getKey().id(), Objects.requireNonNullElse(titles.get(e.getKey().id()), ""), "",
                        decide(null, ids.size(), of, false, 0, 0, 0), of.size(), ids.size() - of.size(), 0, 0, 0, null, null));
            }
            kinds.add(ofKind(kind, rows, leftOut));
        }
        return new Coverage(project, null, kinds);
    }

    /** How one record that is not completed yet stands in a milestone. */
    public Row standing(String project, String milestoneId, HistoryEntity kind, String id) {
        return rowsOfMilestone(project, milestoneId, kind, List.of(new MilestoneRepository.Item(id, "", "OPEN", null)))
                .getFirst();
    }

    /**
     * The cases that count for a record in a milestone, each with how it stands there, as its row is decided on: for an issue or a
     * task returned by a reviewer, a case without a later result has not run.
     */
    public Map<String, TestStanding> caseStandings(String project, String milestoneId, HistoryEntity kind, String id) {
        return readings(project, milestoneId, kind, List.of(id)).standings().getOrDefault(id, Map.of());
    }

    /** The standings that let a record be completed and a milestone be closed under the coverage gate. */
    public static boolean passes(Standing standing) {
        return standing == Standing.CONFIRMED || standing == Standing.CONFIRMED_UNSPLIT || standing == Standing.WAIVED;
    }

    /** The links of records of one kind, the cases that count for each, and how each of those stands in the milestone. */
    private record Readings(Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked,
            Map<String, Set<String>> casesOf, Map<String, Map<String, TestStanding>> standings) {
    }

    private Readings readings(String project, String milestoneId, HistoryEntity kind, List<String> ids) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOf(project, kind.name(), ids);
        Map<TestScopeRepository.Owner, Set<String>> members = kind == HistoryEntity.SPEC ? Map.of()
                : links.membersOf(kind.name(), ids);
        Map<String, Set<String>> casesOf = new HashMap<>();
        Set<String> all = new LinkedHashSet<>();
        for (String id : ids) {
            TestScopeRepository.Owner owner = new TestScopeRepository.Owner(kind.name(), id);
            Set<String> caseIds = new LinkedHashSet<>(caseIdsOf(linked.getOrDefault(owner, List.of())));
            caseIds.addAll(members.getOrDefault(owner, Set.of()));
            casesOf.put(id, caseIds);
            all.addAll(caseIds);
        }
        // one reading of the milestone for all the cases; a record that a reviewer returned counts only later results
        Map<String, TestStanding> base = standings.ofScope(project, milestoneId, all, null);
        Map<String, TestRunRepository.CaseState> latest = standings.latestStates(project, milestoneId, base.keySet());
        Map<String, Map<String, TestStanding>> out = new HashMap<>();
        for (String id : ids) {
            Set<String> caseIds = casesOf.get(id);
            Instant since = kind == HistoryEntity.SPEC || caseIds.isEmpty() ? null : testGate.returnedAt(kind, id).orElse(null);
            Map<String, TestStanding> of = new HashMap<>();
            for (String caseId : caseIds) {
                TestStanding s = base.get(caseId);
                if (s != null) {
                    TestRunRepository.CaseState state = latest.get(caseId);
                    of.put(caseId, since != null && (state == null || !state.resultAt().isAfter(since))
                            ? TestStanding.NOT_RUN : s);
                }
            }
            out.put(id, of);
        }
        return new Readings(linked, casesOf, out);
    }

    private List<Row> rowsOfMilestone(String project, String milestoneId, HistoryEntity kind, List<MilestoneRepository.Item> list) {
        List<String> ids = list.stream().map(MilestoneRepository.Item::id).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Readings read = readings(project, milestoneId, kind, ids);
        Map<String, String> texts = texts(kind, ids);
        Map<String, Integer> drops = kind == HistoryEntity.ISSUE ? Map.of() : items.dropCounts(kind.name(), ids);
        Map<String, TestCompletionWaiverRepository.Waiver> waived = waivers.latestOf(DeliverableTarget.of(kind), ids);
        List<Row> rows = new ArrayList<>(list.size());
        for (MilestoneRepository.Item item : list) {
            TestScopeRepository.Owner owner = new TestScopeRepository.Owner(kind.name(), item.id());
            List<TestScopeRepository.Link> own = read.linked().getOrDefault(owner, List.of());
            Set<String> caseIds = read.casesOf().get(item.id());
            Map<String, TestStanding> of = read.standings().get(item.id());
            List<RecordItems.Item> parts = kind == HistoryEntity.ISSUE ? List.of() : RecordItems.of(texts.get(item.id()));
            Set<String> present = new HashSet<>();
            parts.forEach(p -> present.add(p.key()));
            Set<String> named = new HashSet<>();
            int recheck = 0;
            for (TestScopeRepository.Link l : own) {
                if (l.itemKey() == null) {
                    continue;
                }
                if (present.contains(l.itemKey())) {
                    named.add(l.itemKey());
                } else {
                    recheck++;
                }
            }
            int withoutCase = (int) parts.stream().filter(p -> !named.contains(p.key())).count();
            int dropped = drops.getOrDefault(item.id(), 0);
            TestCompletionWaiverRepository.Waiver waiver = DONE.contains(item.state()) ? waived.get(item.id()) : null;
            Standing standing = decide(waiver, caseIds.size(), of, !parts.isEmpty(), withoutCase, recheck, dropped);
            rows.add(new Row(kind, item.id(), item.title(), item.state(), standing, of.size(), caseIds.size() - of.size(),
                    withoutCase, recheck, dropped, kind == HistoryEntity.ISSUE ? !caseIdsOf(own).isEmpty() : null,
                    waiver == null ? null : waiver.reason()));
        }
        return rows;
    }

    /** The standing of a record that names {@code named} cases, of which those of {@code of} count. */
    private static Standing decide(TestCompletionWaiverRepository.@Nullable Waiver waiver, int named,
            Map<String, TestStanding> of, boolean itemized, int withoutCase, int recheck, int dropped) {
        if (waiver != null) {
            return Standing.WAIVED;
        }
        if (named == 0) {
            return Standing.NO_CASE;
        }
        if (of.isEmpty()) {
            return Standing.NOT_RUN;
        }
        Collection<TestStanding> all = of.values();
        if (all.stream().anyMatch(s -> s == TestStanding.FAIL || s == TestStanding.ERROR || s == TestStanding.UNSTABLE)) {
            return Standing.FAILED;
        }
        if (all.stream().anyMatch(s -> s != TestStanding.MET)) {
            return Standing.NOT_RUN;
        }
        if (withoutCase > 0 || recheck > 0 || dropped > 0) {
            return Standing.PARTIAL;
        }
        return itemized ? Standing.CONFIRMED : Standing.CONFIRMED_UNSPLIT;
    }

    private static OfKind ofKind(HistoryEntity kind, List<Row> rows, int leftOut) {
        Map<Standing, Integer> counts = new EnumMap<>(Standing.class);
        for (Standing s : Standing.values()) {
            counts.put(s, 0);
        }
        rows.forEach(r -> counts.merge(r.standing(), 1, Integer::sum));
        return new OfKind(kind, List.copyOf(rows), counts, leftOut);
    }

    /** The cases that links name one by one. */
    private static Set<String> caseIdsOf(List<TestScopeRepository.Link> list) {
        Set<String> out = new LinkedHashSet<>();
        list.stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                .forEach(l -> out.add(l.pattern()));
        return out;
    }

    /** The standing of each case in the latest active milestone (in the order of the project) that counts it. */
    private Map<String, TestStanding> latestActiveStandings(String project, Set<String> caseIds) {
        Map<String, TestStanding> out = new HashMap<>();
        if (caseIds.isEmpty()) {
            return out;
        }
        List<MilestoneRepository.Readiness> active = milestones.readiness(project, false).stream()
                .filter(m -> m.status() == MilestoneStatus.ACTIVE).toList();
        for (MilestoneRepository.Readiness m : active) {
            // a later milestone in the order of the project overwrites an earlier one
            out.putAll(standings.ofScope(project, m.id(), caseIds, null));
        }
        return out;
    }

    private Map<String, String> texts(HistoryEntity kind, List<String> ids) {
        Map<String, String> out = new HashMap<>();
        if (kind == HistoryEntity.SPEC) {
            for (Spec s : specs.findByIdIn(ids.stream().map(SpecId::of).toList())) {
                if (s.acceptanceCriteria() != null) {
                    out.put(s.id().value(), s.acceptanceCriteria());
                }
            }
        } else if (kind == HistoryEntity.TASK) {
            for (Task t : tasks.findByIdIn(ids.stream().map(TaskId::of).toList())) {
                if (t.successCondition() != null) {
                    out.put(t.id().value(), t.successCondition());
                }
            }
        }
        return out;
    }

    /** The titles of the records outside milestones; a retired purpose has none, so it is left out. */
    private Map<String, String> titles(Collection<TestScopeRepository.Owner> owners) {
        Map<String, String> out = new HashMap<>();
        List<AdrId> adrIds = owners.stream().filter(o -> Objects.equals(o.entity(), HistoryEntity.ADR.name()))
                .map(o -> AdrId.of(o.id())).toList();
        for (Adr a : adrs.findAll(adrIds)) {
            out.put(a.id().value(), a.title());
        }
        owners.stream().filter(o -> Objects.equals(o.entity(), HistoryEntity.PURPOSE.name()))
                .forEach(o -> purposes.find(o.id()).filter(p -> p.state() != PurposeState.RETIRED)
                        .ifPresent(p -> out.put(p.id(), p.text())));
        return out;
    }
}
