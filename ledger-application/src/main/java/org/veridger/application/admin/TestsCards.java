// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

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

    /** One item of the text of a specification or a task: its number, its text, and the cases that links name for it. */
    public record ItemView(int no, String text, List<String> caseIds) {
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

    /** Test scope, standings tally, and completion waivers rendered in the detail page tests-card. */
    public record TestsCardView(boolean enabled, boolean supported, boolean gateEnabled, boolean hasScope,
            String projectId, @Nullable String milestoneId, @Nullable String milestoneName, int members, int met,
            int unmet, boolean blocks, List<ScopeLinkView> links, List<String> outside, boolean milestoneLeft,
            List<UnmetScopeCaseView> unmetPreview, boolean hasMoreUnmet,
            List<TestCompletionWaiverView> completionWaivers, List<DroppedTestView> dropped, List<AskedCaseView> asked,
            List<ItemView> items, List<String> droppedItems) {

        /** Whether a case that a reviewer asked back is still missing. */
        public boolean owes() {
            return asked.stream().anyMatch(a -> !a.met());
        }
    }

    private final ProjectAttributeService attributes;
    private final TestScopeRepository testScopes;
    private final TestScopeDropRepository testScopeDrops;
    private final TestCaseRepository testCases;
    private final TestCompletionWaiverRepository testCompletionWaivers;
    private final TestGate testGate;
    private final MilestoneRepository milestoneRepo;
    private final TestItemRepository testItems;
    private final SpecRepository specs;
    private final TaskRepository tasks;

    /** The sessions that waived tests for a completion or took test cases out of the scope. */
    static Stream<String> authors(@Nullable TestsCardView card) {
        return card == null ? Stream.empty()
                : Stream.of(card.completionWaivers().stream().map(TestCompletionWaiverView::waivedBy),
                        card.dropped().stream().map(DroppedTestView::droppedBy),
                        card.asked().stream().map(AskedCaseView::askedBy)).flatMap(by -> by);
    }

    /** The card of an issue, a specification or a task; null when the project keeps no tests. */
    @Nullable TestsCardView of(HistoryEntity entity, String id, String projectId) {
        ProjectAttributes attrs = attributes.of(projectId);
        if (!attrs.testsEnabled()) {
            return null;
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Link> links = testScopes.links(projectId, owner);
        List<RecordItems.Item> parts = RecordItems.of(text(entity, id));
        Set<String> present = new HashSet<>();
        parts.forEach(i -> present.add(i.key()));
        List<ScopeLinkView> linkViews = links.stream().map(l -> new ScopeLinkView(l.linkNo(), l.mode().name(), l.kind().name(),
                l.pattern(), l.itemText(), l.itemKey() != null && !present.contains(l.itemKey()))).toList();
        List<ItemView> items = parts.stream().map(i -> new ItemView(i.no(), i.text(), links.stream()
                .filter(l -> Objects.equals(i.key(), l.itemKey()) && l.kind() == TestPatternKind.CASE).map(TestScopeRepository.Link::pattern)
                .toList())).toList();
        List<String> droppedItems = entity == HistoryEntity.ISSUE ? List.of()
                : testItems.dropsOf(owner).stream().map(TestItemRepository.Change::text).toList();
        if (entity == HistoryEntity.SPEC) {
            return new TestsCardView(true, false, attrs.testGate(), false, projectId, null, null, 0, 0, 0,
                    false, linkViews, List.of(), false, List.of(), false, List.of(), List.of(), List.of(), items, droppedItems);
        }
        List<TestCompletionWaiverView> completionWaivers = testCompletionWaivers
                .ofTarget(DeliverableTarget.of(entity), id).stream()
                .map(w -> new TestCompletionWaiverView(w.historyId(), w.toState(), w.members(),
                        w.unmet(), w.reason(), w.waivedBy(), w.waivedAt()))
                .toList();
        List<DroppedTestView> dropped = testScopeDrops.ofOwner(owner, projectId).stream().map(DroppedTestView::of).toList();
        List<AskedCaseView> asked = testGate.askedBack(owner, projectId).entrySet().stream()
                .map(e -> new AskedCaseView(e.getKey().caseId(), e.getKey().title(), e.getKey().demandedBy(),
                        e.getKey().demandedAt(), e.getKey().reason(), e.getKey().historyId(), e.getValue())).toList();
        boolean owes = asked.stream().anyMatch(a -> !a.met());
        if (links.isEmpty()) {
            return new TestsCardView(true, true, attrs.testGate(), false, projectId, null, null, 0, 0, 0,
                    attrs.testGate() || owes, List.of(), List.of(), false, List.of(), false, completionWaivers, dropped,
                    asked, items, droppedItems);
        }
        TestGate.Status status = testGate.status(entity, id, ProjectId.of(projectId));
        String milestoneId = Objects.requireNonNull(links.getFirst().milestoneId());
        String milestoneName = milestoneRepo.findById(projectId, milestoneId)
                .map(MilestoneRepository.Stored::name).orElse(milestoneId);
        Map<String, TestStanding> scoped = testGate.standingsOf(owner, projectId, milestoneId);
        TestTally tally = TestTally.of(scoped.values());
        List<Map.Entry<String, TestStanding>> unmetEntries = new ArrayList<>();
        boolean hasMore = false;
        for (Map.Entry<String, TestStanding> entry : scoped.entrySet()) {
            if (!entry.getValue().satisfied()) {
                if (unmetEntries.size() < TESTS_UNMET_PREVIEW) {
                    unmetEntries.add(entry);
                } else {
                    hasMore = true;
                    break;
                }
            }
        }
        Map<String, TestCaseRepository.Case> cases = unmetEntries.isEmpty() ? Map.of()
                : testCases.cases(unmetEntries.stream().map(Map.Entry::getKey).toList());
        List<UnmetScopeCaseView> preview = unmetEntries.stream().map(e -> {
            TestCaseRepository.Case found = cases.get(e.getKey());
            return new UnmetScopeCaseView(e.getKey(), found == null ? e.getKey() : found.title(), e.getValue().name());
        }).toList();
        boolean blocks = owes || (attrs.testGate() && !status.met());
        return new TestsCardView(true, true, attrs.testGate(), true, projectId, milestoneId, milestoneName,
                tally.members(), tally.met(), tally.unmet(), blocks, linkViews, status.outside(), status.milestoneLeft(),
                preview, hasMore, completionWaivers, dropped, asked, items, droppedItems);
    }

    /** The text whose items test cases check: the acceptance criteria of a specification, the success condition of a task. */
    private @Nullable String text(HistoryEntity entity, String id) {
        if (entity == HistoryEntity.SPEC) {
            return specs.findByIdIn(List.of(SpecId.of(id))).stream().findFirst().map(Spec::acceptanceCriteria).orElse(null);
        }
        if (entity == HistoryEntity.TASK) {
            return tasks.findByIdIn(List.of(TaskId.of(id))).stream().findFirst().map(Task::successCondition).orElse(null);
        }
        return null;
    }
}
