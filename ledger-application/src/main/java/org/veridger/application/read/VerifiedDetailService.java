// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.ProjectId;

/**
 * The detail of an issue, specification or task with its verification state, and for an issue or a task the test cases that it
 * lost before they were met, read in one transaction: the reads of
 * {@code ledger_issue}, {@code ledger_spec} and {@code ledger_task}, so the tool calls one service method.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class VerifiedDetailService {

    /** The newest verification records a detail lists. */
    public static final int RECENT = 5;

    /** A test case that left the scope of an issue or a task before it was met, and who took it out, when and why. */
    public record DroppedCase(String caseId, String title, String by, Instant at, String reason) {
    }

    /**
     * A test case that a reviewer asked back when they returned the work, and the return that asked for it. {@code met} tells
     * whether the scope of the work has it again and it is met there: until then the work cannot be completed.
     */
    public record AskedCase(String caseId, String title, String by, Instant at, String reason, long historyId, boolean met) {
    }

    /**
     * An item of the text of a specification or a task: one that a save took out ({@code met} is false), or one that a reviewer
     * asked back ({@code met} tells whether the text has it again with a test case linked to it). {@code key} is what
     * {@code items_to_return} of a return names.
     */
    public record ItemChange(String key, String text, String by, Instant at, String reason, long historyId, boolean met) {
    }

    public record Issue(DetailService.IssueDetail detail, VerificationReadService.ForTarget verification,
            List<DroppedCase> droppedCases, List<AskedCase> askedCases, Map<Long, List<RecordEvidence.EvidenceRun>> evidenceRuns) {
    }

    public record Spec(DetailService.SpecDetail detail, VerificationReadService.ForTarget verification,
            List<ItemChange> droppedItems, List<ItemChange> askedItems,
            Map<Long, List<RecordEvidence.EvidenceRun>> evidenceRuns) {
    }

    public record Task(DetailService.TaskDetail detail, VerificationReadService.ForTarget verification,
            List<DroppedCase> droppedCases, List<AskedCase> askedCases, List<ItemChange> droppedItems,
            List<ItemChange> askedItems, Map<Long, List<RecordEvidence.EvidenceRun>> evidenceRuns) {
    }

    /** The kind of a deliverable that names a commit. */
    private static final String CODE_CHANGE = "code_change";

    private final DetailService details;
    private final VerificationReadService verifications;
    private final TestScopeDropRepository drops;
    private final TestGate testGate;
    private final TestItemRepository items;
    private final TestScopeRepository links;
    private final RecordEvidence evidence;
    private final RecordItems recordItems;

    public Issue issue(String rawId) {
        return issue(rawId, null);
    }

    public Issue issue(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.IssueDetail detail = details.issue(rawId, allowedProjects);
        return new Issue(detail, verifications.forTarget(HistoryEntity.ISSUE, detail.id(), detail.projectId(), RECENT),
                droppedCases(HistoryEntity.ISSUE, detail.id(), detail.projectId()),
                askedCases(HistoryEntity.ISSUE, detail.id(), detail.projectId()),
                evidenceRuns(HistoryEntity.ISSUE, detail.id(), detail.projectId(), detail.deliverables()));
    }

    public Spec spec(String rawId) {
        return spec(rawId, null);
    }

    public Spec spec(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.SpecDetail detail = details.spec(rawId, allowedProjects);
        return new Spec(detail, verifications.forTarget(HistoryEntity.SPEC, detail.id(), detail.projectId(), RECENT),
                droppedItems(HistoryEntity.SPEC, detail.id()),
                askedItems(HistoryEntity.SPEC, detail.id(), detail.projectId(), detail.acceptanceCriteria()),
                evidenceRuns(HistoryEntity.SPEC, detail.id(), detail.projectId(), detail.deliverables()));
    }

    public Task task(String rawId) {
        return task(rawId, null);
    }

    public Task task(String rawId, @Nullable Set<ProjectId> allowedProjects) {
        DetailService.TaskDetail detail = details.task(rawId, allowedProjects);
        return new Task(detail, verifications.forTarget(HistoryEntity.TASK, detail.id(), detail.projectId(), RECENT),
                droppedCases(HistoryEntity.TASK, detail.id(), detail.projectId()),
                askedCases(HistoryEntity.TASK, detail.id(), detail.projectId()),
                droppedItems(HistoryEntity.TASK, detail.id()),
                askedItems(HistoryEntity.TASK, detail.id(), detail.projectId(), detail.successCondition()),
                evidenceRuns(HistoryEntity.TASK, detail.id(), detail.projectId(), detail.deliverables()));
    }

    /** The runs on the commit of each code change of the record, by deliverable; a deliverable without one is left out. */
    private Map<Long, List<RecordEvidence.EvidenceRun>> evidenceRuns(HistoryEntity entity, String id, String project,
            List<DetailService.DeliverableView> deliverables) {
        Map<Long, List<RecordEvidence.EvidenceRun>> out = new HashMap<>();
        for (DetailService.DeliverableView d : deliverables) {
            if (CODE_CHANGE.equals(d.kind())) {
                List<RecordEvidence.EvidenceRun> found = evidence.runsOfCommit(project, entity, id, d.deliverableRef());
                if (!found.isEmpty()) {
                    out.put(d.id(), found);
                }
            }
        }
        return out;
    }

    private List<ItemChange> droppedItems(HistoryEntity entity, String id) {
        return items.dropsOf(new TestScopeRepository.Owner(entity.name(), id)).stream()
                .map(d -> new ItemChange(d.key(), d.text(), d.by(), d.at(), d.reason(), d.historyId(), false)).toList();
    }

    /** The items asked back, each met when the text has it and a link names it with a case (for a task, one met in its scope). */
    private List<ItemChange> askedItems(HistoryEntity entity, String id, String project, @Nullable String text) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestItemRepository.Change> asked = items.demandsOf(owner);
        if (asked.isEmpty()) {
            return List.of();
        }
        Set<String> present = new HashSet<>();
        recordItems.of(text).forEach(item -> present.add(item.key()));
        List<TestScopeRepository.Link> linked = links.links(project, owner);
        Map<String, TestStanding> standing = entity != HistoryEntity.TASK || linked.isEmpty() ? Map.of()
                : testGate.standingsOf(owner, project, Objects.requireNonNull(linked.getFirst().milestoneId()));
        return asked.stream().map(d -> new ItemChange(d.key(), d.text(), d.by(), d.at(), d.reason(), d.historyId(),
                present.contains(d.key()) && linked.stream()
                        .filter(l -> l.kind() == TestPatternKind.CASE && l.mode() == TestSelectorMode.INCLUDE)
                        .filter(l -> Objects.equals(d.key(), l.itemKey()))
                        .anyMatch(l -> entity != HistoryEntity.TASK
                                || standing.getOrDefault(l.pattern(), TestStanding.NOT_RUN).satisfied()))).toList();
    }

    private List<AskedCase> askedCases(HistoryEntity entity, String id, String project) {
        return testGate.askedBack(new TestScopeRepository.Owner(entity.name(), id), project).entrySet().stream()
                .map(e -> new AskedCase(e.getKey().caseId(), e.getKey().title(), e.getKey().demandedBy(),
                        e.getKey().demandedAt(), e.getKey().reason(), e.getKey().historyId(), e.getValue())).toList();
    }

    private List<DroppedCase> droppedCases(HistoryEntity entity, String id, String project) {
        return drops.ofOwner(new TestScopeRepository.Owner(entity.name(), id), project).stream()
                .map(d -> new DroppedCase(d.caseId(), d.title(), d.droppedBy(), d.droppedAt(), d.reason())).toList();
    }
}
