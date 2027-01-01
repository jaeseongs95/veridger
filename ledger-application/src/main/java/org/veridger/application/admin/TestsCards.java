// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;

/** The card of the tests on the page of an issue, a specification or a task: its test scope and how the cases in it stand. */
@Component
@RequiredArgsConstructor
public class TestsCards {

    /** The cases of each list that the page holds: the rows of one page of a list of the console (frontend src/ui/more.tsx). */
    static final int CASES_FIRST = 25;
    /** The cases of one further part of a list, which the page asks for when the person turns past what it has. */
    static final int CASES_PART = 100;

    /**
     * One link of a record shown on its card, with the item of a specification or a task that its case checks; {@code recheck}
     * tells that the item it names is no longer in the text, so the case is to be checked again and the link carried.
     */
    public record ScopeLinkView(int linkNo, String mode, String kind, String pattern, @Nullable String itemText,
            boolean recheck) {
    }

    /**
     * One item of the text of a specification or a task: its number, its text, the cases that links name for it, and where it
     * stands by them.
     */
    public record ItemView(int no, String text, List<String> caseIds, RecordChecks.ItemStanding standing) {
    }

    /** One case of the scope as a list of the tests card shows it. */
    public record ScopeCaseView(String caseId, String title, String standing) {
    }

    /** One recorded test gate completion waiver shown on the tests card. */
    public record TestCompletionWaiverView(long historyId, String toState, int members, int unmet,
            String reason, String waivedBy, Instant waivedAt) {
    }

    /** One case that a reviewer asked back with the return of {@code historyId}, and whether the scope has it again and it is met. */
    public record AskedCaseView(String caseId, String title, String askedBy, Instant askedAt, String reason, long historyId,
            boolean met) {
    }

    /**
     * Test scope, standings tally, and completion waivers rendered in the detail page tests-card. {@code unmetCases} and
     * {@code metCases} are the first {@value #CASES_FIRST} of each list; the counts are those of the whole scope, and the rest
     * of a list is read by {@link #cases}. {@code linkStandings} tells how the cases that a link names stand in the scope.
     */
    public record TestsCardView(boolean enabled, boolean supported, boolean gateEnabled, boolean hasScope,
            String projectId, @Nullable String milestoneId, @Nullable String milestoneName, int members, int met,
            int unmet, boolean blocks, boolean owes, List<ScopeLinkView> links, List<String> outside, List<String> retired,
            boolean milestoneLeft,
            List<ScopeCaseView> unmetCases, List<ScopeCaseView> metCases, Map<String, String> linkStandings,
            List<TestCompletionWaiverView> completionWaivers, List<DroppedTestView> dropped, List<AskedCaseView> asked,
            List<ItemView> items, List<String> droppedItems, Map<String, String> caseTitles) {
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository testScopes;
    private final TestScopeDropRepository testScopeDrops;
    private final TestCaseRepository testCases;
    private final TestCompletionWaiverRepository testCompletionWaivers;
    private final TestGate testGate;
    private final MilestoneRepository milestoneRepo;
    private final TestsCardItems cardItems;

    /**
     * The cases of one list of the card of an issue or a task after the first {@code from}, at most {@value #CASES_PART}: the
     * met ones or the unmet ones, in the order of the card.
     */
    List<ScopeCaseView> cases(HistoryEntity entity, String id, String projectId, boolean met, int from) {
        if (!attributes.of(projectId).testsEnabled()) {
            return List.of();
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Link> links = testScopes.links(projectId, owner);
        if (links.isEmpty()) {
            return List.of();
        }
        List<Map.Entry<String, TestStanding>> part = testGate
                .standingsOf(owner, projectId, Objects.requireNonNull(links.getFirst().milestoneId())).entrySet().stream()
                .filter(e -> e.getValue().satisfied() == met).skip(Math.max(0, from)).limit(CASES_PART).toList();
        return views(part, titles(projectId, part.stream().map(Map.Entry::getKey).toList()));
    }

    /** The card of an issue, a specification or a task; null when the project keeps no tests. */
    @Nullable TestsCardView of(HistoryEntity entity, String id, String projectId) {
        ProjectAttributes attrs = attributes.of(projectId);
        if (!attrs.testsEnabled()) {
            return null;
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Link> links = testScopes.links(projectId, owner);
        TestsCardItems.OfRecord text = cardItems.of(entity, id, projectId, owner, links);
        List<ScopeLinkView> linkViews = links.stream().map(l -> new ScopeLinkView(l.linkNo(), l.mode().name(), l.kind().name(),
                l.pattern(), l.itemText(), l.itemKey() != null && !text.keys().contains(l.itemKey()))).toList();
        List<ItemView> items = text.items();
        List<String> droppedItems = text.dropped();
        // a specification has no test scope of its own, but its completion may have been waived for its items or its coverage
        List<TestCompletionWaiverView> completionWaivers = testCompletionWaivers
                .ofTarget(DeliverableTarget.of(entity), id).stream()
                .map(w -> new TestCompletionWaiverView(w.historyId(), w.toState(), w.members(),
                        w.unmet(), w.reason(), w.waivedBy(), w.waivedAt()))
                .toList();
        if (entity == HistoryEntity.SPEC) {
            return new TestsCardView(true, false, attrs.testGate(), false, projectId, null, null, 0, 0, 0,
                    false, false, linkViews, List.of(), List.of(), false, List.of(), List.of(), Map.of(), completionWaivers,
                    List.of(), List.of(), items, droppedItems,
                    caseTitles(titles(projectId, linkedCases(links).toList()), links, List.of()));
        }
        List<DroppedTestView> dropped = testScopeDrops.ofOwner(owner, projectId).stream().map(DroppedTestView::of).toList();
        TestGate.Shown gate = testGate.shown(entity, id, ProjectId.of(projectId), attrs.testGate(), links);
        List<AskedCaseView> asked = gate.askedBack().entrySet().stream()
                .map(e -> new AskedCaseView(e.getKey().caseId(), e.getKey().title(), e.getKey().demandedBy(),
                        e.getKey().demandedAt(), e.getKey().reason(), e.getKey().historyId(), e.getValue())).toList();
        boolean owes = asked.stream().anyMatch(a -> !a.met());
        if (links.isEmpty()) {
            return new TestsCardView(true, true, attrs.testGate(), false, projectId, null, null, 0, 0, 0,
                    attrs.testGate() || owes, owes, List.of(), List.of(), List.of(), false, List.of(), List.of(), Map.of(),
                    completionWaivers, dropped, asked, items, droppedItems, Map.of());
        }
        TestGate.Status status = gate.status();
        String milestoneId = Objects.requireNonNull(links.getFirst().milestoneId());
        String milestoneName = milestoneRepo.findById(projectId, milestoneId)
                .map(MilestoneRepository.Stored::name).orElse(milestoneId);
        Map<String, TestStanding> scoped = gate.standings();
        TestTally tally = TestTally.of(scoped.values());
        List<Map.Entry<String, TestStanding>> unmet = scoped.entrySet().stream().filter(e -> !e.getValue().satisfied())
                .limit(CASES_FIRST).toList();
        List<Map.Entry<String, TestStanding>> met = scoped.entrySet().stream().filter(e -> e.getValue().satisfied())
                .limit(CASES_FIRST).toList();
        Map<String, String> linkStandings = new LinkedHashMap<>();
        linkedCases(links).filter(scoped::containsKey).forEach(caseId -> linkStandings.put(caseId, scoped.get(caseId).name()));
        // one read of the titles of every case that the page names
        List<String> named = Stream.of(status.outside(), status.retired()).flatMap(List::stream).toList();
        Map<String, String> titles = titles(projectId, Stream.of(unmet.stream().map(Map.Entry::getKey),
                met.stream().map(Map.Entry::getKey), named.stream(), linkedCases(links)).flatMap(part -> part).toList());
        boolean blocks = owes || (attrs.testGate() && !status.met());
        return new TestsCardView(true, true, attrs.testGate(), true, projectId, milestoneId, milestoneName,
                tally.members(), tally.met(), tally.unmet(), blocks, owes, linkViews, status.outside(), status.retired(),
                status.milestoneLeft(),
                views(unmet, titles), views(met, titles), linkStandings, completionWaivers, dropped, asked,
                items, droppedItems, caseTitles(titles, links, named));
    }

    private static List<ScopeCaseView> views(List<Map.Entry<String, TestStanding>> cases, Map<String, String> titles) {
        return cases.stream()
                .map(e -> new ScopeCaseView(e.getKey(), titles.getOrDefault(e.getKey(), e.getKey()), e.getValue().name()))
                .toList();
    }

    /** The titles of the cases of the project among {@code ids}, by id. */
    private Map<String, String> titles(String projectId, List<String> ids) {
        return ids.isEmpty() ? Map.of() : testCases.titlesOfProject(projectId, new LinkedHashSet<>(ids));
    }

    /** The cases that the links name one by one. */
    private static Stream<String> linkedCases(List<TestScopeRepository.Link> links) {
        return links.stream().filter(link -> link.kind() == TestPatternKind.CASE).map(TestScopeRepository.Link::pattern);
    }

    /** The titles of the cases that the card names by their number only: those the links name and those of {@code named}. */
    private static Map<String, String> caseTitles(Map<String, String> titles, List<TestScopeRepository.Link> links,
            List<String> named) {
        Map<String, String> out = new LinkedHashMap<>();
        Stream.concat(named.stream(), linkedCases(links)).forEach(id -> {
            String title = titles.get(id);
            if (title != null) {
                out.put(id, title);
            }
        });
        return out;
    }
}
