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

    private static final int TESTS_UNMET_PREVIEW = 5;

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

    /** One unmet case shown in the preview list of the tests card. */
    public record UnmetScopeCaseView(String caseId, String title, String standing) {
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
     * Test scope, standings tally, and completion waivers rendered in the detail page tests-card. The unmet cases are
     * {@code unmetPreview} followed by {@code unmetRest}, so that they and {@code metCases} list what the counts count.
     */
    public record TestsCardView(boolean enabled, boolean supported, boolean gateEnabled, boolean hasScope,
            String projectId, @Nullable String milestoneId, @Nullable String milestoneName, int members, int met,
            int unmet, boolean blocks, boolean owes, List<ScopeLinkView> links, List<String> outside, List<String> retired,
            boolean milestoneLeft,
            List<UnmetScopeCaseView> unmetPreview, List<UnmetScopeCaseView> unmetRest, List<String> metCases,
            List<TestCompletionWaiverView> completionWaivers, List<DroppedTestView> dropped, List<AskedCaseView> asked,
            List<ItemView> items, List<String> droppedItems, Map<String, String> caseTitles) {

        /** Whether there are more unmet cases than the preview shows. */
        public boolean hasMoreUnmet() {
            return !unmetRest.isEmpty();
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository testScopes;
    private final TestScopeDropRepository testScopeDrops;
    private final TestCaseRepository testCases;
    private final TestCompletionWaiverRepository testCompletionWaivers;
    private final TestGate testGate;
    private final MilestoneRepository milestoneRepo;
    private final TestsCardItems cardItems;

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
                    false, false, linkViews, List.of(), List.of(), false, List.of(), List.of(), List.of(), completionWaivers, List.of(),
                    List.of(), items, droppedItems,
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
                    attrs.testGate() || owes, owes, List.of(), List.of(), List.of(), false, List.of(), List.of(), List.of(),
                    completionWaivers, dropped, asked, items, droppedItems, Map.of());
        }
        TestGate.Status status = gate.status();
        String milestoneId = Objects.requireNonNull(links.getFirst().milestoneId());
        String milestoneName = milestoneRepo.findById(projectId, milestoneId)
                .map(MilestoneRepository.Stored::name).orElse(milestoneId);
        Map<String, TestStanding> scoped = gate.standings();
        TestTally tally = TestTally.of(scoped.values());
        List<Map.Entry<String, TestStanding>> unmet = scoped.entrySet().stream().filter(e -> !e.getValue().satisfied()).toList();
        List<String> met = scoped.entrySet().stream().filter(e -> e.getValue().satisfied()).map(Map.Entry::getKey).toList();
        // one read of the titles of every case that the card names
        List<String> named = Stream.of(met, status.outside(), status.retired()).flatMap(List::stream).toList();
        Map<String, String> titles = titles(projectId, Stream.concat(unmet.stream().map(Map.Entry::getKey),
                Stream.concat(named.stream(), linkedCases(links))).toList());
        List<UnmetScopeCaseView> unmetViews = unmet.stream()
                .map(e -> new UnmetScopeCaseView(e.getKey(), titles.getOrDefault(e.getKey(), e.getKey()), e.getValue().name()))
                .toList();
        int shown = Math.min(unmetViews.size(), TESTS_UNMET_PREVIEW);
        boolean blocks = owes || (attrs.testGate() && !status.met());
        return new TestsCardView(true, true, attrs.testGate(), true, projectId, milestoneId, milestoneName,
                tally.members(), tally.met(), tally.unmet(), blocks, owes, linkViews, status.outside(), status.retired(),
                status.milestoneLeft(),
                unmetViews.subList(0, shown), unmetViews.subList(shown, unmetViews.size()), met, completionWaivers, dropped, asked,
                items, droppedItems, caseTitles(titles, links, named));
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
