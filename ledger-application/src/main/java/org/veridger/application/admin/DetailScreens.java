// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.TestsCards.ScopeCaseView;
import org.veridger.application.admin.TestsCards.TestsCardView;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.ChangeSummary;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.application.read.DetailService.MilestoneRef;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The detail screens of the console: the page of one issue, specification or task with the panel that moves
 * it to another state, the change of that state, and the attaching of an issue, specification or task to a milestone.
 * A refusal shows the page again with the reason and, for a change of the state, the form as it was sent.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class DetailScreens {

    /** What the owner sent to change a state; kept so that a refusal shows the page again with the choice and the reason. */
    public record StatusForm(HistoryEntity entity, String id, @Nullable Long version, @Nullable String to,
            @Nullable String reason, @Nullable String operationKey, @Nullable String verificationWaivedReason,
            @Nullable String testsWaivedReason, @Nullable String rulesWaivedReason) {
    }

    /** A record that the page names by its id, with its title and state ({@code linkedRecords}). */
    public record LinkedRecord(String entity, String id, String title, String state) {
    }

    /** How many verification records of a record the card of its page shows: the latest and three before it. */
    private static final int VERIFICATIONS_SHOWN = 4;

    private final DetailService details;
    private final MilestoneService milestones;
    private final ItemStatusService transitions;
    private final AttachmentPanels attachmentPanels;
    private final VerificationReadService verifications;
    private final TestsCards testsCards;
    private final ConsoleRetractionService retractions;
    private final EntityLookupRepository lookup;
    private final ConsoleTestService tests;

    @Transactional(readOnly = true)
    public PageModel issue(String id) {
        return withStatusPanel(issueModel(id), HistoryEntity.ISSUE, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel spec(String id) {
        return withStatusPanel(specModel(id), HistoryEntity.SPEC, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel task(String id) {
        return withStatusPanel(taskModel(id), HistoryEntity.TASK, id, null);
    }

    /**
     * The cases of the scope of an issue or a task after the first {@code from} of its met or unmet ones, which its page asks
     * for when the person turns the pages of that list; none for a record that is not there.
     */
    @Transactional(readOnly = true)
    public List<ScopeCaseView> scopeCases(HistoryEntity entity, String id, boolean met, int from) {
        var found = entity == HistoryEntity.ISSUE ? lookup.issues(List.of(id)) : lookup.tasks(List.of(id));
        return found.stream().findFirst().map(EntityLookupRepository.Found::projectId)
                .map(project -> testsCards.cases(entity, id, project, met, from)).orElse(List.of());
    }

    /** Attaches the issue to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the issue page. */
    public void changeIssueMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> refusedMilestone(withStatusPanel(issueModel(id), HistoryEntity.ISSUE, id, null)));
        milestones.changeItemMilestone(HistoryEntity.ISSUE, id, name, !remove);
    }

    /** Attaches the spec to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the spec page. */
    public void changeSpecMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> refusedMilestone(withStatusPanel(specModel(id), HistoryEntity.SPEC, id, null)));
        milestones.changeItemMilestone(HistoryEntity.SPEC, id, name, !remove);
    }

    /** Attaches the task to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the task page. */
    public void changeTaskMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> refusedMilestone(withStatusPanel(taskModel(id), HistoryEntity.TASK, id, null)));
        milestones.changeItemMilestone(HistoryEntity.TASK, id, name, !remove);
    }

    /** The page whose milestone panel tells the refusal: no other form of the page was sent. */
    private static PageModel refusedMilestone(PageModel page) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put("milestoneFormFailed", true);
        return PageModel.of(model);
    }

    /** Moves the issue to another state as the owner; returns the required work rules that the completion went past. */
    public List<MissingRule> changeIssueStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::issueModel);
    }

    /** Moves the specification to another state as the owner. */
    public void changeSpecStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::specModel);
    }

    /** Moves the task to another state as the owner; returns the required work rules that the completion went past. */
    public List<MissingRule> changeTaskStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::taskModel);
    }

    /** What the owner sent to take back the request of a reviewer for a test case; kept so that a refusal shows the page again. */
    public record WithdrawForm(HistoryEntity entity, String id, long historyId, String caseId, @Nullable String reason,
            @Nullable String operationKey) {
    }

    /** The owner takes back the request of a reviewer for a test case; {@code failure} gets the page of the issue or task. */
    public void withdrawCase(OwnerIdentity owner, WithdrawForm form, FailurePage<PageModel> failure) {
        failure.show(() -> {
            PageModel page = withStatusPanel(form.entity() == HistoryEntity.ISSUE ? issueModel(form.id())
                    : taskModel(form.id()), form.entity(), form.id(), null);
            Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
            model.put("withdrawForm", form);
            // a request that somebody else took back meanwhile has no dialog any more that could show why this one was refused
            model.put("withdrawGone", !(model.get("testsCard") instanceof TestsCardView tc)
                    || tc.asked().stream().noneMatch(asked -> Objects.equals(asked.caseId(), form.caseId())));
            model.put("withdrawOperationKey", FormOperationKey.forForm(form.operationKey()));
            return PageModel.of(model);
        });
        retractions.withdrawCase(owner, FormOperationKey.required(form.operationKey()), form.historyId(), form.caseId(),
                form.reason());
    }

    /** What the owner sent to move the test scope of an issue or a task to another milestone. */
    public record MoveForm(HistoryEntity entity, String id, @Nullable String projectId, @Nullable String milestoneId,
            @Nullable String reason, @Nullable String operationKey) {
    }

    /** The owner moves the test scope of an issue or a task; {@code failure} gets the page of the record. */
    public void moveScope(OwnerIdentity owner, MoveForm form, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(form.entity() == HistoryEntity.ISSUE ? issueModel(form.id())
                : taskModel(form.id()), form.entity(), form.id(), null));
        tests.moveScope(owner, form.entity(), form.id(), form.projectId(), form.milestoneId(), form.reason(),
                FormOperationKey.required(form.operationKey()));
    }

    private List<MissingRule> change(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure,
            Function<String, PageModel> page) {
        failure.show(() -> withStatusPanel(page.apply(form.id()), form.entity(), form.id(), form));
        return transitions.changeWithRuleWarning(owner, FormOperationKey.required(form.operationKey()),
                form.entity().token(), form.id(), form.version(), form.to(), form.reason(),
                form.verificationWaivedReason(), form.testsWaivedReason(), form.rulesWaivedReason());
    }

    /**
     * The page with the panel that changes the state of the record: its choices, a fresh operation key for the form, and (after a
     * refusal) the form as it was sent.
     */
    private PageModel withStatusPanel(PageModel page, HistoryEntity entity, String id, @Nullable StatusForm refused) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        ItemStatusService.Choices choices = statusChoices(page, entity, id);
        String completion = entity == HistoryEntity.ISSUE
                ? IssueStatus.RESOLVED.name()
                : TaskState.COMPLETED.name();
        String passedVerification = null;
        if (page.attributes().get("verification") instanceof VerificationReadService.ForTarget state) {
            boolean blocks = state.enforced() && state.required() && !state.isPassed();
            choices = choices.withVerification(completion, blocks ? state.status() : null);
            VerificationReadService.Summary latest = state.latest();
            passedVerification = state.isPassed() && latest != null ? latest.id() : null;
        }
        // the gates below get the project and the state that the page loaded, so that the record is not read again
        String project = projectOf(page, entity);
        List<ConsoleTransitionService.Hold> holds = choices.targets().contains(completion)
                ? transitions.completionHolds(entity.token(), id, project, choices.state()) : List.of();
        if (page.attributes().get("testsCard") instanceof TestsCardView tc && tc.blocks()) {
            choices = choices.withTests(completion, true, tc.unmet(), tc.members(), tc.milestoneId());
        } else if (!holds.isEmpty()) {
            choices = choices.withTests(completion, true, 0, 0, null);
        }
        model.put("statusChoices", choices);
        model.put("completionHolds", holds);
        if (entity == HistoryEntity.ISSUE || entity == HistoryEntity.TASK) {
            RuleCheckStatus ruleStatus = transitions.rulesCheckStatus(entity.token(), id, project, passedVerification);
            if (ruleStatus.hasMissing()) {
                model.put("ruleCheckWarning", ruleStatus);
                model.put("ruleCheckCompletion", completion);
            }
        }
        model.put("withdrawOperationKey", FormOperationKey.fresh());
        model.put("moveOperationKey", FormOperationKey.fresh());
        putStatusForm(model, refused);
        return PageModel.of(model);
    }

    /** The operation key of the status form: a fresh one, or (after a refusal) the one that was sent, with the form. */
    static void putStatusForm(Map<String, @Nullable Object> model, @Nullable StatusForm refused) {
        model.put("statusOperationKey", refused == null ? FormOperationKey.fresh()
                : FormOperationKey.forForm(refused.operationKey()));
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
    }

    private ItemStatusService.Choices statusChoices(PageModel page, HistoryEntity entity, String id) {
        Object attr = page.attributes().get(entity.token());
        return switch (attr) {
            case DetailService.IssueDetail d -> transitions.choices(HistoryEntity.ISSUE.token(), d.id(), d.status(),
                    d.version(), !d.deliverables().isEmpty());
            case DetailService.SpecDetail d -> transitions.choices(HistoryEntity.SPEC.token(), d.id(), d.status(),
                    d.version(), false);
            case DetailService.TaskDetail d -> transitions.choices(HistoryEntity.TASK.token(), d.id(), d.state(),
                    d.version(), false);
            case null, default -> transitions.choices(entity.token(), id);
        };
    }

    /** The project of the record that the page shows. */
    private static String projectOf(PageModel page, HistoryEntity entity) {
        return switch (page.attributes().get(entity.token())) {
            case DetailService.IssueDetail d -> d.projectId();
            case DetailService.SpecDetail d -> d.projectId();
            case DetailService.TaskDetail d -> d.projectId();
            case null, default -> throw new IllegalStateException("the page shows no record");
        };
    }

    private PageModel issueModel(String id) {
        var issue = details.issue(id);
        TestsCardView testsCard = testsCards.of(HistoryEntity.ISSUE, issue.id(), issue.projectId());
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("issue", issue);
        model.put("changeTotal", details.changeCount(HistoryEntity.ISSUE, issue.id()));
        model.put("linkedRecords", linkedRecords(
                Stream.concat(Stream.concat(Stream.ofNullable(issue.mergedInto()),
                        issue.relations().stream().map(DetailService.RelationView::other)),
                        issue.cases().stream().map(DetailService.CaseView::issue)
                                .filter(other -> !Objects.equals(other, issue.id()))).toList(),
                issue.specs(), issue.tasks().stream().map(DetailService.TaskRef::task).toList()));
        model.put("verification", verifications.forTarget(HistoryEntity.ISSUE, issue.id(), issue.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, issue.projectId(), MilestoneRef.names(issue.milestones()));
        model.put("attachedFiles", attachedFiles(Stream.concat(
                issue.deliverables().stream().map(DeliverableView::attachmentId),
                issue.cases().stream().map(DetailService.CaseView::attachmentId))));
        return PageModel.of(model);
    }

    private PageModel specModel(String id) {
        var spec = details.spec(id);
        TestsCardView testsCard = testsCards.of(HistoryEntity.SPEC, spec.id(), spec.projectId());
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("spec", spec);
        model.put("changeTotal", details.changeCount(HistoryEntity.SPEC, spec.id()));
        model.put("linkedRecords", linkedRecords(spec.issues(),
                Stream.concat(Stream.ofNullable(spec.parentId()), spec.childSpecs().stream()).toList(), spec.tasks()));
        model.put("verification", verifications.forTarget(HistoryEntity.SPEC, spec.id(), spec.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, spec.projectId(), MilestoneRef.names(spec.milestones()));
        model.put("attachedFiles", attachedFiles(spec.deliverables().stream().map(DeliverableView::attachmentId)));
        return PageModel.of(model);
    }

    private PageModel taskModel(String id) {
        var task = details.task(id);
        TestsCardView testsCard = testsCards.of(HistoryEntity.TASK, task.id(), task.projectId());
        List<ChangeSummary> recentChanges = details.recentChanges(HistoryEntity.TASK, task.id());
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("task", task);
        model.put("linkedRecords", linkedRecords(task.issues(), task.specs(), List.of()));
        model.put("recentChanges", recentChanges);
        model.put("changeTotal", details.changeCount(HistoryEntity.TASK, task.id()));
        model.put("verification", verifications.forTarget(HistoryEntity.TASK, task.id(), task.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, task.projectId(), MilestoneRef.names(task.milestones()));
        model.put("attachedFiles", attachedFiles(task.deliverables().stream().map(DeliverableView::attachmentId)));
        return PageModel.of(model);
    }

    /** The linked records with their titles and states, read once for each kind. */
    private List<LinkedRecord> linkedRecords(Collection<String> issues, Collection<String> specs,
            Collection<String> tasks) {
        return lookup.targetSummaries(issues, specs, tasks).stream()
                .map(row -> new LinkedRecord(row.entity().token(), row.id(), row.title(), row.state())).toList();
    }

    private void putMilestones(Map<String, @Nullable Object> model, String projectId, List<String> linkedNames) {
        // newest first, as the lists of records show them: the first linked one is the one a button names
        List<MilestoneService.Milestone> all = milestones.list(projectId, true).reversed();
        model.put("linkedMilestones", all.stream().filter(m -> linkedNames.contains(m.name())).toList());
        model.put("availableMilestones",
                all.stream().filter(m -> m.status().acceptsWork() && !linkedNames.contains(m.name())).toList());
    }

    private Map<String, List<AttachmentFile>> attachedFiles(Stream<@Nullable String> attachmentIds) {
        List<String> ids = attachmentIds.filter(Objects::nonNull).distinct().toList();
        return attachmentPanels.downloadableFilesByAttachment(ids);
    }
}
