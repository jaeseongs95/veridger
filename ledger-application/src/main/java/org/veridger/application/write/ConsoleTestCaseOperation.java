// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestLinkAction;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.VisibleText;

/**
 * Owner console mutations for project-owned test cases and their multi-milestone links: single creation/editing,
 * individual milestone linking/unlinking, bulk linking of all active project cases to a milestone, and carrying over
 * active cases from one milestone to another.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ConsoleTestCaseOperation {

    /** History reason recorded for console test case actions. */
    public static final String REASON_CREATE = "Test case created by the owner at the admin console";
    public static final String REASON_EDIT = "Test case updated by the owner at the admin console";
    public static final String REASON_LINK = "Test case milestone link updated by the owner at the admin console";
    public static final String REASON_SPEC_LINK = "Test case specification link updated by the owner at the admin console";
    public static final String REASON_MOVE = "Test scope moved by the owner at the admin console";
    public static final String REASON_BULK_LINK = "Bulk test case milestone link performed by the owner at the admin console";

    /** Input for creating a test case from {@code /tests/new}. */
    public record CreateCaseCommand(@Nullable String projectId, @Nullable String kind, @Nullable String title,
            @Nullable String summary, @Nullable String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable List<@Nullable String> tags, @Nullable List<@Nullable String> milestoneIds,
            String operationKey) {
    }

    /** Input for editing a test case from {@code /tests/{id}}. */
    public record EditCaseCommand(@Nullable String projectId, String id, @Nullable Long expectedVersion,
            @Nullable String title, @Nullable String summary, @Nullable String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable List<@Nullable String> tags, @Nullable String state, @Nullable String reason,
            String operationKey) {
    }

    /** Outcome of a bulk link or carry-over action. */
    public record BulkLinkResult(String projectId, String milestoneId, int linkedCount, int skippedCount) {
    }

    private final Rows rows;
    private final TestCaseSaveOperation saveOp;
    private final LinkOperation linkOp;
    private final TestLinkOperation testLinks;
    private final TestMilestones testMilestones;
    private final TestCaseRepository caseRepo;
    private final CaseMilestones caseMilestones;
    private final HistoryWriter history;
    private final Clock clock;

    /** Creates a test case via the owner console, linked to 0..N milestones and specifications. */
    public TestCaseSaveResult create(OwnerIdentity owner, CreateCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        List<String> tags = given(cmd.tags());
        List<String> msIds = given(cmd.milestoneIds());
        return saveOp.runAsConsole(new TestCaseSaveCommand(cmd.operationKey(), cmd.projectId(), null, null,
                cmd.kind(), cmd.title(), cmd.summary(), cmd.purpose(), cmd.preconditions(), cmd.inputs(), cmd.steps(),
                cmd.expectedResult(), cmd.postconditions(), cmd.environment(), cmd.priority(),
                tags.isEmpty() ? null : tags, null,
                msIds.isEmpty() ? null : msIds, null, REASON_CREATE));
    }

    /** The ids or codes that a form sends, each once; an option left empty sends a blank one. */
    private static List<String> given(@Nullable List<@Nullable String> ids) {
        return ids == null ? List.of()
                : ids.stream().map(VisibleText::token).filter(s -> !s.isEmpty()).distinct().toList();
    }

    /**
     * Updates a test case via the owner console edit modal with optimistic locking. The modal sends every field, and the web
     * binder turns an emptied field into {@code null}: an optional field that arrives {@code null}, the tags among them, is
     * cleared, the way the save clears a field given as empty.
     */
    public TestCaseSaveResult edit(OwnerIdentity owner, EditCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        String reason = Objects.requireNonNullElse(VisibleText.text("reason", cmd.reason(), true, true), REASON_EDIT);
        List<String> tags = given(cmd.tags());
        return saveOp.runAsConsole(new TestCaseSaveCommand(cmd.operationKey(), cmd.projectId(), cmd.id(),
                cmd.expectedVersion(), null, cmd.title(), Objects.requireNonNullElse(cmd.summary(), ""), cmd.purpose(),
                Objects.requireNonNullElse(cmd.preconditions(), ""), Objects.requireNonNullElse(cmd.inputs(), ""),
                Objects.requireNonNullElse(cmd.steps(), ""), Objects.requireNonNullElse(cmd.expectedResult(), ""),
                Objects.requireNonNullElse(cmd.postconditions(), ""), Objects.requireNonNullElse(cmd.environment(), ""),
                Objects.requireNonNullElse(cmd.priority(), ""), tags, cmd.state(), null, null, reason));
    }

    /** Links or unlinks a single case and milestone from the owner console via {@link LinkOperation#runAsConsole}. */
    public void changeMilestoneLink(OwnerIdentity owner, @Nullable String rawCaseId, @Nullable String rawMilestoneId,
            boolean remove, String operationKey) {
        Objects.requireNonNull(owner);
        linkOp.runAsConsole(owner, new LinkCommand(operationKey, "test_case_milestone",
                VisibleText.token(rawCaseId), VisibleText.token(rawMilestoneId), REASON_LINK, remove));
    }

    /**
     * Moves the whole test scope of an issue or a task to another milestone from the owner console, with the same operation as
     * {@code ledger_batch op=test_link action=move}.
     */
    public void moveScope(OwnerIdentity owner, HistoryEntity entity, String id, @Nullable String projectId,
            @Nullable String milestoneId, @Nullable String reason, String operationKey) {
        Objects.requireNonNull(owner);
        testLinks.runAsConsole(owner, new TestLinkCommand(operationKey, ProjectId.of(projectId).value(), entity.token(),
                VisibleText.token(id), TestLinkAction.MOVE.token(), VisibleText.token(milestoneId), null, null, null, null,
                null, null, Objects.requireNonNullElse(VisibleText.text("reason", reason, true, true), REASON_MOVE)));
    }

    /**
     * Links a case to a specification that it checks from the owner console, or takes the link of that number away, with the same
     * operation as {@code ledger_batch op=test_link}.
     */
    public void changeSpecLink(OwnerIdentity owner, @Nullable String rawCaseId, @Nullable String rawSpecId,
            @Nullable Integer linkNo, boolean remove, String operationKey) {
        Objects.requireNonNull(owner);
        String caseId = VisibleText.token(rawCaseId);
        String project = caseRepo.findCase(caseId).map(TestCaseRepository.Case::projectId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        testLinks.runAsConsole(owner, new TestLinkCommand(operationKey, project, HistoryEntity.SPEC.token(),
                VisibleText.token(rawSpecId), (remove ? TestLinkAction.REMOVE : TestLinkAction.ADD).token(), null, null, null,
                remove ? null : TestPatternKind.CASE.name(), remove ? null : caseId, null, remove ? linkNo : null,
                REASON_SPEC_LINK));
    }

    /** Links every ACTIVE case of {@code projectId} not yet linked to {@code milestoneId}. */
    public BulkLinkResult bulkLinkActiveCases(OwnerIdentity owner, String rawProjectId, String rawMilestoneId,
            String rawOperationKey) {
        Objects.requireNonNull(owner);
        OperationKey operationKey = OperationKey.parse(rawOperationKey);
        ProjectId project = ProjectId.of(rawProjectId);
        String milestoneId = MilestoneIds.required("milestoneId", rawMilestoneId);
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestMilestones.Milestone target = testMilestones.activeMilestone(project.value(), milestoneId, null);
        return bulkLinkCases(owner, project, target, caseRepo.activeCasesOfProject(project.value()), null,
                operationKey);
    }

    /** Carries over every ACTIVE enabled case linked to {@code fromMilestoneId} onto {@code toMilestoneId}. */
    public BulkLinkResult carryOverCases(OwnerIdentity owner, String rawProjectId, String rawFromMilestoneId,
            String rawToMilestoneId, String rawOperationKey) {
        Objects.requireNonNull(owner);
        OperationKey operationKey = OperationKey.parse(rawOperationKey);
        ProjectId project = ProjectId.of(rawProjectId);
        String fromId = MilestoneIds.required("fromMilestoneId", rawFromMilestoneId);
        String toId = MilestoneIds.required("toMilestoneId", rawToMilestoneId);
        if (Objects.equals(fromId, toId)) {
            throw ValidationException.invalid("fromMilestoneId", ValidationReason.MUST_DIFFER_FROM, "toMilestoneId");
        }
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestMilestones.Milestone from = testMilestones.milestone(project.value(), fromId, null);
        TestMilestones.Milestone to = testMilestones.activeMilestone(project.value(), toId, null);
        return bulkLinkCases(owner, project, to, caseRepo.enabledCasesOfMilestone(project.value(), from.id()),
                from.name(), operationKey);
    }

    private BulkLinkResult bulkLinkCases(OwnerIdentity owner, ProjectId project, TestMilestones.Milestone target,
            List<TestCaseRepository.Case> sourceCases, @Nullable String fromMilestoneName, OperationKey operationKey) {
        TestRunRepository.Summary held = caseMilestones.hold(project.value(), target.id());
        Map<String, TestCaseRepository.MilestoneLink> existing = caseRepo.milestoneLinks(project.value(), target.id());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String actor = AuthorId.OWNER.value();
        List<TestCaseRepository.MilestoneLink> toAdd = new ArrayList<>();
        int skipped = 0;
        for (TestCaseRepository.Case c : sourceCases) {
            if (existing.containsKey(c.id())) {
                skipped++;
            } else {
                toAdd.add(new TestCaseRepository.MilestoneLink(project.value(), c.id(), target.id(), false,
                        held.publishSeq(), actor, now));
            }
        }
        if (!toAdd.isEmpty()) {
            caseMilestones.linkAll(held, toAdd);
            WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN),
                    Reason.of(REASON_BULK_LINK), operationKey);
            Evidence evidence = Evidence.of(ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null);
            ChangeSet changes = ChangeSet.empty()
                    .with("milestone", null, target.name())
                    .withIfChanged("from_milestone", null, fromMilestoneName);
            history.appendAll(toAdd.stream().map(link -> new HistoryWriter.BatchItem(ctx, HistoryWriter.Entry
                    .of(HistoryEntity.TEST_CASE, link.caseId(), HistoryOp.LINK, changes).withEvidence(evidence)
                    .withOwner(target.id()).withProject(project.value()).ofMilestone(target.id()))).toList());
        }
        return new BulkLinkResult(project.value(), target.id(), toAdd.size(), skipped);
    }
}
