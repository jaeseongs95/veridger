// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.ChangeSummary;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.application.read.DetailService.MilestoneRef;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The detail screens of the console: the page of one issue, specification, task or milestone criterion with the panel that moves
 * it to another state, the change of that state, and the attaching of an issue, specification or task to a milestone.
 * A refusal shows the page again with the reason and, for a change of the state, the form as it was sent.
 */
@Service
@Transactional
public class DetailScreens {

    /** What the owner sent to change a state; kept so that a refusal shows the page again with the choice and the reason. */
    public record StatusForm(HistoryEntity entity, String id, Long version, String to, String reason,
            String operationKey, String verificationWaivedReason) {

        public StatusForm(HistoryEntity entity, String id, Long version, String to, String reason,
                String operationKey) {
            this(entity, id, version, to, reason, operationKey, null);
        }
    }

    /** How many verification records of a record the card of its page shows: the latest and three before it. */
    private static final int VERIFICATIONS_SHOWN = 4;

    private final DetailService details;
    private final MilestoneService milestones;
    private final ItemStatusService transitions;
    private final PageSessions pageSessions;
    private final AttachmentPanels attachmentPanels;
    private final VerificationReadService verifications;

    public DetailScreens(DetailService details, MilestoneService milestones, ItemStatusService transitions,
            PageSessions pageSessions, AttachmentPanels attachmentPanels, VerificationReadService verifications) {
        this.details = details;
        this.milestones = milestones;
        this.transitions = transitions;
        this.pageSessions = pageSessions;
        this.attachmentPanels = attachmentPanels;
        this.verifications = verifications;
    }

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

    @Transactional(readOnly = true)
    public PageModel criterion(String id) {
        return withStatusPanel(criterionModel(id), HistoryEntity.CRITERION, id, null);
    }

    /** Attaches the issue to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the issue page. */
    public void changeIssueMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(issueModel(id), HistoryEntity.ISSUE, id, null));
        milestones.changeItemMilestone(HistoryEntity.ISSUE, id, name, !remove);
    }

    /** Attaches the spec to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the spec page. */
    public void changeSpecMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(specModel(id), HistoryEntity.SPEC, id, null));
        milestones.changeItemMilestone(HistoryEntity.SPEC, id, name, !remove);
    }

    /** Attaches the task to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the task page. */
    public void changeTaskMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(taskModel(id), HistoryEntity.TASK, id, null));
        milestones.changeItemMilestone(HistoryEntity.TASK, id, name, !remove);
    }

    /** Moves the issue to another state as the owner; returns any unchecked CHECK-mode rules for non-blocking warning. */
    public List<MissingRule> changeIssueStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::issueModel);
    }

    /** Moves the specification to another state as the owner. */
    public void changeSpecStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::specModel);
    }

    /** Moves the task to another state as the owner; returns any unchecked CHECK-mode rules for non-blocking warning. */
    public List<MissingRule> changeTaskStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::taskModel);
    }

    /** Moves the release gate (milestone criterion) to another state as the owner. */
    public void changeCriterionStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::criterionModel);
    }

    private List<MissingRule> change(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure,
            Function<String, PageModel> page) {
        failure.show(() -> withStatusPanel(page.apply(form.id()), form.entity(), form.id(), form));
        String key = form.operationKey() == null ? UUID.randomUUID().toString() : form.operationKey();
        return transitions.changeWithRuleWarning(owner, key, form.entity().token(), form.id(), form.version(),
                form.to(), form.reason(), form.verificationWaivedReason());
    }

    /**
     * The page with the panel that changes the state of the record: its choices, a fresh operation key for the form, and (after a
     * refusal) the form as it was sent.
     */
    private PageModel withStatusPanel(PageModel page, HistoryEntity entity, String id, StatusForm refused) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        ItemStatusService.Choices choices = statusChoices(page, entity, id);
        if (page.attributes().get("verification") instanceof VerificationReadService.ForTarget state) {
            boolean blocks = state.enforced() && state.required() && !state.isPassed();
            String completion = entity == HistoryEntity.ISSUE
                    ? IssueStatus.RESOLVED.name()
                    : TaskState.COMPLETED.name();
            choices = choices.withVerification(completion, blocks ? state.status() : null);
        }
        model.put("statusChoices", choices);
        if (entity == HistoryEntity.ISSUE || entity == HistoryEntity.TASK) {
            RuleCheckStatus ruleStatus = transitions.rulesCheckStatus(entity.token(), id);
            if (ruleStatus != null && ruleStatus.hasMissing()) {
                model.put("ruleCheckWarning", ruleStatus);
                model.put("ruleCheckCompletion",
                        entity == HistoryEntity.ISSUE ? IssueStatus.RESOLVED.name() : TaskState.COMPLETED.name());
            }
        }
        model.put("statusOperationKey", refused != null && refused.operationKey() != null ? refused.operationKey()
                : UUID.randomUUID().toString());
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
        return new PageModel(model, page.sessions());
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
            case DetailService.CriterionDetail d -> transitions.choices(HistoryEntity.CRITERION.token(), d.id(),
                    d.state(), d.version(), false);
            case null, default -> transitions.choices(entity.token(), id);
        };
    }

    private PageModel issueModel(String id) {
        var issue = details.issue(id);
        var sessions = pageSessions.of(Stream.of(Stream.of(issue.ownerActorId(), issue.createdBy()),
                issue.deliverables().stream().map(DeliverableView::by),
                issue.cases().stream().map(DetailService.CaseView::by),
                issue.recentChanges().stream().map(ChangeSummary::author)).flatMap(authors -> authors));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("issue", issue);
        model.put("verification", verifications.forTarget(HistoryEntity.ISSUE, issue.id(), issue.projectId(),
                VERIFICATIONS_SHOWN));
        putMilestones(model, issue.projectId(), MilestoneRef.names(issue.milestones()));
        model.put("attachedFiles", attachedFiles(Stream.concat(
                issue.deliverables().stream().map(DeliverableView::attachmentId),
                issue.cases().stream().map(DetailService.CaseView::attachmentId))));
        return new PageModel(model, sessions);
    }

    private PageModel specModel(String id) {
        var spec = details.spec(id);
        var sessions = pageSessions.of(Stream.of(Stream.of(spec.ownerActorId(), spec.createdBy(), spec.completedBy()),
                spec.deliverables().stream().map(DeliverableView::by),
                spec.recentChanges().stream().map(ChangeSummary::author)).flatMap(authors -> authors));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("spec", spec);
        model.put("verification", verifications.forTarget(HistoryEntity.SPEC, spec.id(), spec.projectId(),
                VERIFICATIONS_SHOWN));
        putMilestones(model, spec.projectId(), MilestoneRef.names(spec.milestones()));
        model.put("attachedFiles", attachedFiles(spec.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
    }

    private PageModel taskModel(String id) {
        var task = details.task(id);
        var sessions = pageSessions.of(Stream.concat(Stream.of(task.ownerActorId(), task.createdBy(), task.completedBy()),
                task.deliverables().stream().map(DeliverableView::by)));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("task", task);
        model.put("verification", verifications.forTarget(HistoryEntity.TASK, task.id(), task.projectId(),
                VERIFICATIONS_SHOWN));
        putMilestones(model, task.projectId(), MilestoneRef.names(task.milestones()));
        model.put("attachedFiles", attachedFiles(task.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
    }

    private void putMilestones(Map<String, Object> model, String projectId, List<String> linkedNames) {
        // the linked and the selectable milestones are listed by name, whatever the order of the project
        List<MilestoneService.Milestone> all = milestones.list(projectId, true).stream()
                .sorted(Comparator.comparing(MilestoneService.Milestone::name)).toList();
        model.put("linkedMilestones", all.stream().filter(m -> linkedNames.contains(m.name())).toList());
        model.put("availableMilestones",
                all.stream().filter(m -> m.status().acceptsWork() && !linkedNames.contains(m.name())).toList());
    }

    private Map<String, List<AttachmentFile>> attachedFiles(Stream<String> attachmentIds) {
        List<String> ids = attachmentIds.filter(Objects::nonNull).distinct().toList();
        return attachmentPanels.downloadableFilesByAttachment(ids);
    }

    private PageModel criterionModel(String id) {
        var criterion = details.criterion(id);
        var sessions = pageSessions.of(Stream.concat(Stream.of(criterion.createdBy()),
                criterion.recentChanges().stream().map(ChangeSummary::author)));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("criterion", criterion);
        return new PageModel(model, sessions);
    }
}
