// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.rule.CompletionStates;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;

/**
 * How far the records of a project are checked by their test cases: one standing per record, by kind, never merged across kinds.
 * The issues, specifications and tasks of a milestone are read with the results of that milestone, only those after a reviewer
 * last returned the record; the decision records, work rules, purposes and observed cases of issues belong to no milestone, are
 * all listed whether or not a case is linked to them, and read each case in the latest active milestone that counts it.
 *
 * <p>A retired case holds nothing: a record whose links name only retired cases has no case ({@code NO_CASE}), as at the test
 * gate.
 *
 * <p>Left out, and counted apart: issues that are not one or were merged and their observed cases, cancelled specifications and
 * tasks, decision records that are rejected, superseded or deprecated, retired purposes, work rules that are no longer in effect
 * although a case is linked to them, cases that are retired, disabled or not of the milestone, and the results from before a
 * reviewer last returned a record. Every count is the size of the list it comes from, so the two always agree.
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

    static final Set<String> LEFT_OUT = Set.of("NOT_AN_ISSUE", "MERGED", "CANCELLED");

    private final MilestoneRepository milestones;
    private final TestScopeRepository links;
    private final TestStandings standings;
    private final TestGate testGate;
    private final TestItemRepository items;
    private final TestCompletionWaiverRepository waivers;
    private final RecordTexts recordTexts;
    private final RecordsOutsideMilestones outsideMilestones;
    private final TestCaseRepository testCases;
    private final RecordItems recordItems;

    /** Where a record stands. The order is the order of the decision: the first that holds is the standing. */
    public enum Standing {
        /** Completed without test cases, for a reason. */
        WAIVED,
        /** It has no link to a test case or to a rule that selects cases, and its test scope holds none. */
        NO_CASE,
        /** A case failed, errored or is unstable. */
        FAILED,
        /** A case was not run, or skipped, or it has a link but no case that counts. */
        NOT_RUN,
        /** All cases passed, but an item has no case, a link names an item that changed, or the text lost an item. */
        PARTIAL,
        /** All cases passed and every item of the text has one. */
        CONFIRMED,
        /** All cases passed; the record has no items to check one by one. */
        CONFIRMED_UNSPLIT
    }

    /** Where an item of a specification or a task stands by the cases linked to it. */
    public enum ItemStanding {
        /** Each of its cases that counts passed. */
        MET,
        /** A case of it failed, errored or is unstable. */
        FAILED,
        /** A case of it was not run or skipped, or none of its cases counts. */
        NOT_RUN,
        /** No link names a case for it. */
        NO_CASE
    }

    /**
     * What stands behind the counts of a record: the cases that count and those that do not (retired, disabled or not of the
     * milestone), those whose latest result came before the record was returned and is ignored, and for a specification or a task
     * the items without a case, the linked items that changed, and the items it lost.
     */
    public record Behind(List<String> cases, List<String> casesLeftOut, List<String> returnedResults,
            List<String> itemsWithoutCase, List<String> recheck, List<String> droppedItems) {
    }

    /**
     * One record: its kind, id, title and state, how it stands and what stands behind its counts. {@code regression} tells for an
     * issue whether a case is linked to it directly; the waiver reason is that of a waived completion.
     */
    public record Row(HistoryEntity kind, String id, String title, String state, Standing standing, Behind behind,
            @Nullable Boolean regression, @Nullable String waiverReason) {

        /** How many cases count. */
        public int cases() {
            return behind.cases().size();
        }

        /** How many linked cases are retired, disabled or not of the milestone. */
        public int casesLeftOut() {
            return behind.casesLeftOut().size();
        }

        /** How many cases have a latest result that came before the record was returned. */
        public int returnedResults() {
            return behind.returnedResults().size();
        }

        /** How many items have no case. */
        public int itemsWithoutCase() {
            return behind.itemsWithoutCase().size();
        }

        /** How many links name an item that changed. */
        public int recheck() {
            return behind.recheck().size();
        }

        /** How many items the text lost. */
        public int droppedItems() {
            return behind.droppedItems().size();
        }
    }

    /** A record that is not counted, as it is listed. */
    public record Left(String id, String title, String state) {
    }

    /** The rows of the records of one kind, with how many of each standing, and the records that were left out. */
    public record OfKind(HistoryEntity kind, List<Row> rows, Map<Standing, Integer> counts, List<Left> left) {

        /** How many records were left out. */
        public int leftOut() {
            return left.size();
        }

        /** How many latest results of cases were ignored because they came before their record was returned. */
        public int returnedResults() {
            return rows.stream().mapToInt(Row::returnedResults).sum();
        }
    }

    /** The coverage of a milestone, or of the records of a project outside milestones ({@code milestoneId} null). */
    public record Coverage(String projectId, @Nullable String milestoneId, List<OfKind> kinds) {
    }

    /** The issues, specifications and tasks of a milestone. */
    public Coverage milestone(String project, String milestoneId) {
        return milestones(project, List.of(milestoneId)).get(milestoneId);
    }

    /**
     * How many records of each kind of a milestone stand how, as {@link #milestone} counts them, for a page that shows the
     * counts alone and hands down what it has read already. The text of a record is split into items only where its items can
     * change how it stands.
     */
    public Map<HistoryEntity, Map<Standing, Integer>> milestoneCounts(String project, String milestoneId, PageReads reads) {
        Map<HistoryEntity, Map<Standing, Integer>> out = new LinkedHashMap<>();
        coverage(project, List.of(milestoneId), new Asked(reads, true)).get(milestoneId).kinds()
                .forEach(of -> out.put(of.kind(), of.counts()));
        return out;
    }

    /**
     * How records are asked for: what the page has read already (null: nothing), and whether only how each record stands is
     * used, not what is behind it.
     */
    private record Asked(@Nullable PageReads reads, boolean standingsOnly) {

        static final Asked ALL = new Asked(null, false);
    }

    /**
     * The coverage of several milestones of a project, by milestone. Each thing about their records is read once for all of
     * them, so the number of statements does not grow with the number of milestones.
     */
    public Map<String, Coverage> milestones(String project, Collection<String> milestoneIds) {
        return coverage(project, milestoneIds, Asked.ALL);
    }

    private Map<String, Coverage> coverage(String project, Collection<String> milestoneIds, Asked asked) {
        Map<String, List<OfKind>> kinds = new LinkedHashMap<>();
        milestoneIds.forEach(id -> kinds.put(id, new ArrayList<>()));
        Map<HistoryEntity, Map<String, List<MilestoneRepository.Item>>> all = new LinkedHashMap<>();
        Map<HistoryEntity, Map<String, List<MilestoneRepository.Item>>> counted = new LinkedHashMap<>();
        for (HistoryEntity kind : MILESTONE_KINDS) {
            Map<String, List<MilestoneRepository.Item>> found = milestones.itemsOf(project, kinds.keySet(), kind);
            Map<String, List<MilestoneRepository.Item>> kept = new LinkedHashMap<>();
            kinds.keySet().forEach(id -> kept.put(id, found.getOrDefault(id, List.of()).stream()
                    .filter(i -> !LEFT_OUT.contains(i.state())).toList()));
            all.put(kind, found);
            counted.put(kind, kept);
        }
        Map<HistoryEntity, Map<String, List<Row>>> rows = rowsOfMilestones(project, counted, asked);
        MILESTONE_KINDS.forEach(kind -> kinds.forEach((id, found) -> found.add(ofKind(kind, rows.get(kind).get(id),
                all.get(kind).getOrDefault(id, List.of()).stream().filter(i -> LEFT_OUT.contains(i.state()))
                        .map(i -> new Left(i.id(), i.title(), i.state())).toList()))));
        Map<String, Coverage> out = new LinkedHashMap<>();
        kinds.forEach((id, found) -> out.put(id, new Coverage(project, id, found)));
        return out;
    }

    /** The decision records, work rules, purposes and observed cases of issues of a project, with a link or without. */
    public Coverage project(String project) {
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOfProject(project,
                PROJECT_KINDS.stream().map(HistoryEntity::name).toList());
        Set<String> caseIds = new LinkedHashSet<>();
        linked.values().forEach(list -> caseIds.addAll(caseIdsOf(list)));
        Map<String, TestStanding> standing = latestActiveStandings(project, caseIds);
        Set<String> retired = retiredAmong(project, caseIds, null);
        List<OfKind> kinds = new ArrayList<>();
        for (HistoryEntity kind : PROJECT_KINDS) {
            RecordsOutsideMilestones.OfKind found = outsideMilestones.of(project, kind, linked.keySet());
            List<Row> rows = new ArrayList<>(found.records().size());
            for (RecordsOutsideMilestones.Subject subject : found.records()) {
                List<TestScopeRepository.Link> own = linked.getOrDefault(
                        new TestScopeRepository.Owner(kind.name(), subject.id()), List.of());
                Set<String> ids = caseIdsOf(own);
                Map<String, TestStanding> of = new HashMap<>();
                List<String> counted = new ArrayList<>();
                List<String> uncounted = new ArrayList<>();
                ids.forEach(id -> {
                    TestStanding at = standing.get(id);
                    if (at == null) {
                        uncounted.add(id);
                    } else {
                        of.put(id, at);
                        counted.add(id);
                    }
                });
                rows.add(new Row(kind, subject.id(), subject.title(), subject.state(),
                        decide(null, !own.isEmpty() && !TestGate.onlyRetired(own, retired), of, false, 0, 0, 0),
                        new Behind(counted, uncounted, List.of(), List.of(), List.of(), List.of()), null, null));
            }
            kinds.add(ofKind(kind, rows, found.left()));
        }
        return new Coverage(project, null, kinds);
    }

    /** How one record that is not completed yet stands in a milestone. */
    public Row standing(String project, String milestoneId, HistoryEntity kind, String id) {
        return rowsOfMilestones(project, Map.of(kind,
                Map.of(milestoneId, List.of(new MilestoneRepository.Item(id, "", "OPEN", null)))), Asked.ALL).get(kind)
                .get(milestoneId)
                .getFirst();
    }

    /**
     * The cases that count for a record in a milestone, each with how it stands there, as its row is decided on: for a record
     * returned by a reviewer, a case without a later result has not run.
     */
    public Map<String, TestStanding> caseStandings(String project, String milestoneId, HistoryEntity kind, String id) {
        return readings(project, Map.of(kind, Map.of(milestoneId, List.of(id))), null).get(kind).get(milestoneId).standings()
                .getOrDefault(id, Map.of());
    }

    /**
     * Where each item of a record stands, in the order of {@code casesPerItem}: the cases that links name for it, read in each
     * milestone that holds the record as its coverage reads them, the worst milestone deciding; without a milestone no case counts.
     */
    public List<ItemStanding> itemStandings(String project, HistoryEntity kind, String id,
            List<? extends Collection<String>> casesPerItem) {
        if (casesPerItem.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> holders = new LinkedHashMap<>();
        milestones.milestonesForItem(project, kind, id).forEach(m -> holders.put(m.id(), List.of(id)));
        Map<String, Readings> read = readings(project, Map.of(kind, holders), null).get(kind);
        List<Map<String, TestStanding>> judged = holders.keySet().stream()
                .map(milestoneId -> read.get(milestoneId).standings().getOrDefault(id, Map.of())).toList();
        return casesPerItem.stream().map(cases -> itemStanding(cases, judged)).toList();
    }

    private static ItemStanding itemStanding(Collection<String> cases, List<Map<String, TestStanding>> judged) {
        if (cases.isEmpty()) {
            return ItemStanding.NO_CASE;
        }
        boolean notRun = judged.isEmpty();
        for (Map<String, TestStanding> of : judged) {
            List<TestStanding> counted = cases.stream().map(of::get).filter(Objects::nonNull).toList();
            if (counted.stream().anyMatch(RecordChecks::failing)) {
                return ItemStanding.FAILED;
            }
            notRun = notRun || counted.isEmpty() || counted.stream().anyMatch(s -> s != TestStanding.MET);
        }
        return notRun ? ItemStanding.NOT_RUN : ItemStanding.MET;
    }

    private static boolean failing(TestStanding standing) {
        return standing == TestStanding.FAIL || standing == TestStanding.ERROR || standing == TestStanding.UNSTABLE;
    }

    /** The standings that let a record be completed and a milestone be closed under the coverage gate. */
    public static boolean passes(Standing standing) {
        return standing == Standing.CONFIRMED || standing == Standing.CONFIRMED_UNSPLIT || standing == Standing.WAIVED;
    }

    /** The words of a refusal for a standing that does not pass. */
    public static String reason(Standing standing) {
        return switch (standing) {
            case NO_CASE -> ErrorPhrase.STANDING_NO_CASE.text();
            case FAILED -> ErrorPhrase.STANDING_FAILED.text();
            case NOT_RUN -> ErrorPhrase.STANDING_NOT_RUN.text();
            case PARTIAL -> ErrorPhrase.STANDING_PARTIAL.text();
            case WAIVED, CONFIRMED, CONFIRMED_UNSPLIT -> throw new IllegalArgumentException("passes: " + standing);
        };
    }

    /** The links of records of one kind, the cases that count for each, and how each of those stands in the milestone. */
    private record Readings(Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked,
            Map<String, Set<String>> casesOf, Map<String, Map<String, TestStanding>> standings,
            Map<String, Set<String>> ignored) {
    }

    /**
     * What is read about the records of one kind before their cases are judged: for each milestone the records asked for, the
     * cases of each and those of them that count.
     */
    private record Gathered(HistoryEntity kind, Map<String, List<String>> ids,
            Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked,
            Map<String, Map<String, Set<String>>> casesOf, Map<String, Map<String, Set<String>>> countable,
            Set<String> withCases) {

        /** The cases that count for any of the records in a milestone. */
        Stream<String> counted(String milestoneId) {
            return countable.get(milestoneId).values().stream().flatMap(Set::stream);
        }
    }

    /**
     * What is read about the records that {@code ids} names of each kind for each milestone, by kind and milestone. How the
     * cases of all kinds stand is read at once; a case stands in a milestone the same whichever record asks for it.
     */
    private Map<HistoryEntity, Map<String, Readings>> readings(String project,
            Map<HistoryEntity, Map<String, List<String>>> ids, @Nullable PageReads reads) {
        List<Gathered> gathered = ids.entrySet().stream().map(e -> gather(project, e.getKey(), e.getValue())).toList();
        Map<String, Set<String>> counted = new LinkedHashMap<>();
        gathered.forEach(of -> of.ids().keySet().forEach(milestoneId -> of.counted(milestoneId)
                .forEach(counted.computeIfAbsent(milestoneId, _ -> new LinkedHashSet<>())::add)));
        Map<String, TestStandings.Scoped> scoped = reads == null ? standings.ofScopes(project, counted)
                : standings.ofScopes(project, counted, reads);
        Map<HistoryEntity, Map<String, Readings>> out = new EnumMap<>(HistoryEntity.class);
        gathered.forEach(of -> out.put(of.kind(), judge(of, scoped)));
        return out;
    }

    private Gathered gather(String project, HistoryEntity kind, Map<String, List<String>> ids) {
        List<String> all = ids.values().stream().flatMap(List::stream).distinct().toList();
        Map<TestScopeRepository.Owner, List<TestScopeRepository.Link>> linked = links.linksOf(project, kind.name(), all);
        Map<TestScopeRepository.Owner, Set<String>> members = kind == HistoryEntity.SPEC ? Map.of()
                : links.membersOf(kind.name(), all);
        Map<String, Map<String, Set<String>>> casesOf = new HashMap<>();
        Map<String, Map<String, Set<String>>> countable = new HashMap<>();
        Set<String> withCases = new LinkedHashSet<>();
        ids.forEach((milestoneId, listed) -> {
            Map<String, Set<String>> cases = new HashMap<>();
            Map<String, Set<String>> counting = new HashMap<>();
            for (String id : listed) {
                TestScopeRepository.Owner owner = new TestScopeRepository.Owner(kind.name(), id);
                List<TestScopeRepository.Link> own = linked.getOrDefault(owner, List.of());
                Set<String> caseIds = new LinkedHashSet<>(caseIdsOf(own));
                Set<String> counts;
                if (kind == HistoryEntity.SPEC) {
                    // a case that a link takes out does not count, also when another link names it
                    caseIds.removeAll(excludedOf(own));
                    counts = caseIds;
                } else {
                    // the test scope decides, as at the test gate: its members, and only in the milestone that its links read
                    counts = scopeOf(own, milestoneId) ? members.getOrDefault(owner, Set.of()) : Set.of();
                    caseIds.addAll(counts);
                }
                cases.put(id, caseIds);
                counting.put(id, counts);
                if (!counts.isEmpty()) {
                    withCases.add(id);
                }
            }
            casesOf.put(milestoneId, cases);
            countable.put(milestoneId, counting);
        });
        return new Gathered(kind, ids, linked, casesOf, countable, withCases);
    }

    /** How the cases of each record stand; a record that a reviewer returned counts only later results. */
    private Map<String, Readings> judge(Gathered read, Map<String, TestStandings.Scoped> scoped) {
        Map<String, Instant> returned = read.withCases().isEmpty() ? Map.of()
                : testGate.returnedAt(read.kind(), read.withCases());
        Map<String, Readings> out = new HashMap<>();
        read.ids().forEach((milestoneId, listed) -> {
            TestStandings.Scoped of = scoped.get(milestoneId);
            Map<String, Map<String, TestStanding>> judged = new HashMap<>();
            Map<String, Set<String>> ignored = new HashMap<>();
            for (String id : listed) {
                Instant since = returned.get(id);
                Map<String, TestStanding> own = new HashMap<>();
                for (String caseId : read.countable().get(milestoneId).get(id)) {
                    TestStanding s = of == null ? null : of.standings().get(caseId);
                    if (s != null) {
                        TestRunRepository.CaseState state = of.states().get(caseId);
                        boolean before = since != null && (state == null || !state.resultAt().isAfter(since));
                        if (before && state != null) {
                            ignored.computeIfAbsent(id, _ -> new LinkedHashSet<>()).add(caseId);
                        }
                        own.put(caseId, before ? TestStanding.NOT_RUN : s);
                    }
                }
                judged.put(id, own);
            }
            out.put(milestoneId, new Readings(read.linked(), read.casesOf().get(milestoneId), judged, ignored));
        });
        return out;
    }

    /** The rows of the records that {@code listed} holds of each kind for each milestone, by kind and milestone. */
    private Map<HistoryEntity, Map<String, List<Row>>> rowsOfMilestones(String project,
            Map<HistoryEntity, Map<String, List<MilestoneRepository.Item>>> listed, Asked asked) {
        Map<HistoryEntity, Map<String, List<Row>>> out = new EnumMap<>(HistoryEntity.class);
        Map<HistoryEntity, Map<String, List<String>>> ids = new EnumMap<>(HistoryEntity.class);
        listed.forEach((kind, byMilestone) -> {
            Map<String, List<String>> of = new LinkedHashMap<>();
            byMilestone.forEach((milestoneId, list) -> of.put(milestoneId,
                    list.stream().map(MilestoneRepository.Item::id).toList()));
            if (of.values().stream().allMatch(List::isEmpty)) {
                // nothing is read for a kind without a record
                out.put(kind, of.keySet().stream().collect(Collectors.toMap(id -> id, _ -> List.of())));
            } else {
                ids.put(kind, of);
            }
        });
        if (ids.isEmpty()) {
            return out;
        }
        Map<HistoryEntity, Map<String, Readings>> read = readings(project, ids, asked.reads());
        Set<String> retired = retiredAmong(project, read.values().stream().flatMap(byMilestone -> byMilestone.values().stream())
                .flatMap(r -> r.linked().values().stream()).flatMap(l -> caseIdsOf(l).stream()).collect(Collectors.toSet()),
                asked.reads());
        ids.forEach((kind, byMilestone) -> {
            List<String> all = byMilestone.values().stream().flatMap(List::stream).distinct().toList();
            Map<String, String> texts = recordTexts.of(kind, all);
            Map<String, List<String>> drops = kind == HistoryEntity.ISSUE ? Map.of() : items.dropTexts(kind.name(), all);
            Map<String, Map<String, TestCompletionWaiverRepository.Waiver>> waived = waivers
                    .latestOf(DeliverableTarget.of(kind), all, byMilestone.keySet());
            Map<String, List<Row>> rows = new HashMap<>();
            listed.get(kind).forEach((milestoneId, list) -> rows.put(milestoneId, rows(kind, list,
                    read.get(kind).get(milestoneId), texts, drops, waived.getOrDefault(milestoneId, Map.of()), retired,
                    asked.standingsOnly())));
            out.put(kind, rows);
        });
        return out;
    }

    private List<Row> rows(HistoryEntity kind, List<MilestoneRepository.Item> list, Readings read,
            Map<String, String> texts, Map<String, List<String>> drops,
            Map<String, TestCompletionWaiverRepository.Waiver> waived, Set<String> retired, boolean standingsOnly) {
        List<Row> rows = new ArrayList<>(list.size());
        for (MilestoneRepository.Item item : list) {
            TestScopeRepository.Owner owner = new TestScopeRepository.Owner(kind.name(), item.id());
            List<TestScopeRepository.Link> own = read.linked().getOrDefault(owner, List.of());
            Set<String> caseIds = read.casesOf().get(item.id());
            Map<String, TestStanding> of = read.standings().get(item.id());
            TestCompletionWaiverRepository.Waiver waiver = CompletionStates.REPORTED.contains(item.state()) ? waived.get(item.id()) : null;
            boolean linked = (!own.isEmpty() || !caseIds.isEmpty()) && !(of.isEmpty() && TestGate.onlyRetired(own, retired));
            // the items decide only between the standings of a record that is linked, not waived, and whose cases all passed
            boolean split = kind != HistoryEntity.ISSUE && (!standingsOnly || waiver == null && linked && !of.isEmpty()
                    && of.values().stream().allMatch(s -> s == TestStanding.MET));
            List<RecordItems.Item> parts = split ? recordItems.of(texts.get(item.id())) : List.of();
            Set<String> present = new HashSet<>();
            parts.forEach(p -> present.add(p.key()));
            Set<String> named = new HashSet<>();
            List<String> recheck = new ArrayList<>();
            for (TestScopeRepository.Link l : own) {
                if (l.itemKey() == null) {
                    continue;
                }
                if (present.contains(l.itemKey())) {
                    // an item has a case only through a link that names one that counts: not one that is retired, disabled,
                    // outside the milestone or taken out
                    if (l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE && of.containsKey(l.pattern())) {
                        named.add(l.itemKey());
                    }
                } else {
                    recheck.add(Objects.requireNonNullElse(l.itemText(), l.pattern()));
                }
            }
            List<String> uncovered = parts.stream().filter(part -> !named.contains(part.key())).map(RecordItems.Item::text).toList();
            List<String> dropped = drops.getOrDefault(item.id(), List.of());
            Standing standing = decide(waiver, linked, of, !parts.isEmpty(), uncovered.size(), recheck.size(), dropped.size());
            List<String> counted = caseIds.stream().filter(of::containsKey).toList();
            Behind behind = new Behind(counted, caseIds.stream().filter(caseId -> !of.containsKey(caseId)).toList(),
                    List.copyOf(read.ignored().getOrDefault(item.id(), Set.of())), uncovered, recheck, dropped);
            rows.add(new Row(kind, item.id(), item.title(), item.state(), standing, behind,
                    kind == HistoryEntity.ISSUE ? !caseIdsOf(own).isEmpty() : null, waiver == null ? null : waiver.reason()));
        }
        return rows;
    }

    /**
     * The standing of a record: {@code linked} tells that it has a link or a case in its test scope, {@code of} holds the cases
     * that count for it.
     */
    private static Standing decide(TestCompletionWaiverRepository.@Nullable Waiver waiver, boolean linked,
            Map<String, TestStanding> of, boolean itemized, int withoutCase, int recheck, int dropped) {
        if (waiver != null) {
            return Standing.WAIVED;
        }
        if (!linked) {
            return Standing.NO_CASE;
        }
        if (of.isEmpty()) {
            return Standing.NOT_RUN;
        }
        Collection<TestStanding> all = of.values();
        if (all.stream().anyMatch(RecordChecks::failing)) {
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

    private static OfKind ofKind(HistoryEntity kind, List<Row> rows, List<Left> left) {
        Map<Standing, Integer> counts = new EnumMap<>(Standing.class);
        for (Standing s : Standing.values()) {
            counts.put(s, 0);
        }
        rows.forEach(r -> counts.merge(r.standing(), 1, Integer::sum));
        return new OfKind(kind, List.copyOf(rows), counts, List.copyOf(left));
    }

    /** The cases that links take out one by one. */
    private static Set<String> excludedOf(List<TestScopeRepository.Link> list) {
        Set<String> out = new HashSet<>();
        list.stream().filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.EXCLUDE)
                .forEach(l -> out.add(l.pattern()));
        return out;
    }

    /** Whether the links of a test scope read {@code milestoneId}: they all read one milestone, that of the first. */
    private static boolean scopeOf(List<TestScopeRepository.Link> list, String milestoneId) {
        return !list.isEmpty() && Objects.equals(milestoneId, list.getFirst().milestoneId());
    }

    private Set<String> retiredAmong(String project, Collection<String> caseIds, @Nullable PageReads reads) {
        if (caseIds.isEmpty()) {
            return Set.of();
        }
        Map<String, TestCaseState> states = reads == null ? testCases.states(project, caseIds)
                : reads.states(testCases, project, caseIds);
        return states.entrySet().stream().filter(e -> e.getValue() == TestCaseState.RETIRED)
                .map(Map.Entry::getKey).collect(Collectors.toSet());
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
        List<String> active = milestones.list(List.of(project), false).stream().map(MilestoneRepository.Entry::id).toList();
        Map<String, Set<String>> asked = new HashMap<>();
        active.forEach(id -> asked.put(id, caseIds));
        Map<String, TestStandings.Scoped> scoped = standings.ofScopes(project, asked);
        // a later milestone in the order of the project overwrites an earlier one
        active.forEach(id -> {
            TestStandings.Scoped of = scoped.get(id);
            if (of != null) {
                out.putAll(of.standings());
            }
        });
        return out;
    }
}
