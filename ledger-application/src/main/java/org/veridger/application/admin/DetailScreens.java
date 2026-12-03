// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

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
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The detail screens of the console: the page of one issue, specification, task or milestone criterion with the panel that moves
 * it to another state (S-0008), the change of that state, and the attaching of an issue to a version. A refusal shows the page
 * again with the reason and, for a change of the state, the form as it was sent.
 */
@Service
@Transactional
public class DetailScreens {

    /** The kind of record of a detail page, as the panel and the service of the states name it. */
    private static final String ISSUE = "issue";
    private static final String SPEC = "spec";
    private static final String TASK = "task";
    private static final String CRITERION = "criterion";

    /** What the owner sent to change a state; kept so that a refusal shows the page again with the choice and the reason. */
    public record StatusForm(String entity, String id, Long version, String to, String reason, String operationKey) {
    }

    private final DetailService details;
    private final ProjectVersionService versions;
    private final ItemStatusService transitions;
    private final PageSessions pageSessions;
    private final AttachmentPanels attachmentPanels;

    public DetailScreens(DetailService details, ProjectVersionService versions, ItemStatusService transitions,
            PageSessions pageSessions, AttachmentPanels attachmentPanels) {
        this.details = details;
        this.versions = versions;
        this.transitions = transitions;
        this.pageSessions = pageSessions;
        this.attachmentPanels = attachmentPanels;
    }

    @Transactional(readOnly = true)
    public PageModel issue(String id) {
        return withStatusPanel(issueModel(id), ISSUE, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel spec(String id) {
        return withStatusPanel(specModel(id), SPEC, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel task(String id) {
        return withStatusPanel(taskModel(id), TASK, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel criterion(String id) {
        return withStatusPanel(criterionModel(id), CRITERION, id, null);
    }

    /** Attaches the issue to the version of the name, or detaches it ({@code remove}); {@code failure} gets the issue page. */
    public void changeIssueVersion(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> issueModel(id));
        versions.changeIssueLink(id, name, !remove);
    }

    /** Moves the issue to another state as the owner. */
    public void changeIssueStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::issueModel);
    }

    /** Moves the specification to another state as the owner. */
    public void changeSpecStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::specModel);
    }

    /** Moves the task to another state as the owner. */
    public void changeTaskStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::taskModel);
    }

    /** Moves the release gate (milestone criterion) to another state as the owner. */
    public void changeCriterionStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::criterionModel);
    }

    private void change(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure,
            Function<String, PageModel> page) {
        failure.show(() -> withStatusPanel(page.apply(form.id()), form.entity(), form.id(), form));
        String key = form.operationKey() == null ? UUID.randomUUID().toString() : form.operationKey();
        transitions.change(owner, key, form.entity(), form.id(), form.version(), form.to(), form.reason());
    }

    /**
     * The page with the panel that changes the state of the record: its choices, a fresh operation key for the form, and (after a
     * refusal) the form as it was sent.
     */
    private PageModel withStatusPanel(PageModel page, String entity, String id, StatusForm refused) {
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        model.put("statusChoices", statusChoices(page, entity, id));
        model.put("statusOperationKey", refused != null && refused.operationKey() != null ? refused.operationKey()
                : UUID.randomUUID().toString());
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
        return new PageModel(model, page.sessions());
    }

    private ItemStatusService.Choices statusChoices(PageModel page, String entity, String id) {
        Object attr = page.attributes().get(entity);
        return switch (attr) {
            case DetailService.IssueDetail d -> transitions.choices(ISSUE, d.id(), d.status(), d.version(),
                    !d.deliverables().isEmpty());
            case DetailService.SpecDetail d -> transitions.choices(SPEC, d.id(), d.status(), d.version(), false);
            case DetailService.TaskDetail d -> transitions.choices(TASK, d.id(), d.state(), d.version(), false);
            case DetailService.CriterionDetail d -> transitions.choices(CRITERION, d.id(), d.state(), d.version(), false);
            case null, default -> transitions.choices(entity, id);
        };
    }

    private PageModel issueModel(String id) {
        var issue = details.issue(id);
        var sessions = pageSessions.of(Stream.of(Stream.of(issue.ownerActorId(), issue.createdBy()),
                issue.deliverables().stream().map(DeliverableView::by),
                issue.cases().stream().map(DetailService.CaseView::by),
                issue.recentChanges().stream().map(ChangeSummary::author)).flatMap(authors -> authors));
        List<ProjectVersionService.Version> projectVersions = versions.list(issue.projectId());
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("issue", issue);
        model.put("linkedVersions",
                projectVersions.stream().filter(v -> issue.projectVersions().contains(v.name())).toList());
        model.put("availableVersions",
                projectVersions.stream().filter(v -> !issue.projectVersions().contains(v.name())).toList());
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
        model.put("relatedVersions", spec.relatedVersions());
        model.put("attachedFiles", attachedFiles(spec.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
    }

    private PageModel taskModel(String id) {
        var task = details.task(id);
        var sessions = pageSessions.of(Stream.concat(Stream.of(task.ownerActorId(), task.createdBy(), task.completedBy()),
                task.deliverables().stream().map(DeliverableView::by)));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("task", task);
        model.put("relatedVersions", task.relatedVersions());
        model.put("attachedFiles", attachedFiles(task.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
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
        model.put("relatedVersions", criterion.relatedVersions());
        return new PageModel(model, sessions);
    }
}
