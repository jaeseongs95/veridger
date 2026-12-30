// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ChoiceLists.MilestoneFilter;
import org.veridger.application.admin.ListScreens.ListScreen;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DeliverableService;
import org.veridger.application.read.DeliverableService.DeliverableDetail;
import org.veridger.application.read.DeliverableService.DeliverableItem;
import org.veridger.application.read.DeliverableService.DeliverablesQuery;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.FilterValues;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;

/**
 * The deliverable screens of the console: the list of the deliverables of every project (or of one, and of a milestone of it) with
 * the choices of its filters, and the page of one deliverable with its target and its attachment. The list reads no attachment
 * file (whether a row has files is whether it names an attachment); the page of one deliverable reads the files of its attachment
 * as the detail of an attachment does, outside a database transaction (each read of the ledger is a short read of its own
 * service). Nothing here writes.
 */
@Component
@RequiredArgsConstructor
public class DeliverableScreens {

    /** How many deliverables of one bundle of files the page of its files names. */
    private static final int MAX_OWNERS = 5;

    /** The narrowing and the page of the deliverable list; blank values are absent, an absent project means every project. */
    public record DeliverableRequest(@Nullable String project, @Nullable String milestone, @Nullable List<String> target,
            @Nullable List<String> kind, @Nullable List<String> check, @Nullable String attachment, @Nullable String targetId,
            int limit, @Nullable String cursor) {
    }

    private final ChoiceLists choices;
    private final DeliverableService deliverables;
    private final AttachmentPanels attachmentPanels;

    /**
     * The deliverable list: the page of rows and, beside it, the projects (active ones to choose from, every name to label a row),
     * the milestones of the selected project, the kinds of target, the deliverable kinds (retired ones too, so old rows can be
     * found) and the check values.
     */
    public ListScreen<DeliverableItem> deliverables(DeliverableRequest request, DateRange dates) {
        return screen(request, deliverables.search(query(request), choices(request), dates, null), null);
    }

    /**
     * As {@link #deliverables}, only those whose summary contains {@code text}, which the page keeps in its search box; a
     * blank text does not narrow.
     */
    public ListScreen<DeliverableItem> search(DeliverableRequest request, DateRange dates, @Nullable String text) {
        return text == null || VisibleText.isBlank("q", text) ? deliverables(request, dates)
                : screen(request, deliverables.search(query(request), choices(request), dates, text), text);
    }

    /**
     * The page of the files of an attachment, with the first deliverables that name it, so the reader can tell what is open
     * and go back to it.
     */
    public PageModel attachmentDetails(String attachmentId, boolean preview) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("attachment", attachmentPanels.panel(attachmentId, preview));
        model.put("preview", preview);
        model.put("owners", deliverables.ofAttachment(attachmentId, MAX_OWNERS));
        return PageModel.of(model);
    }

    private static DeliverablesQuery query(DeliverableRequest request) {
        return new DeliverablesQuery(request.project(), request.milestone(), null, null, null, request.attachment(),
                request.targetId(), request.limit(), request.cursor());
    }

    private static DeliverableService.Choices choices(DeliverableRequest request) {
        return new DeliverableService.Choices(FilterValues.given(request.target()), FilterValues.given(request.kind()),
                FilterValues.given(request.check()));
    }

    private ListScreen<DeliverableItem> screen(DeliverableRequest request, Page<DeliverableItem> page,
            @Nullable String text) {
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        data.put("q", text);
        MilestoneFilter milestones = choices.milestoneFilter(request.project(), request.milestone());
        data.put("milestoneOptions", milestones.options());
        data.put("milestoneListed", milestones.listed());
        data.put("targets", Arrays.stream(DeliverableTarget.values()).map(Token::token).toList());
        data.put("kinds", choices.allCodes().stream()
                .filter(code -> Objects.equals(CodeGroup.DELIVERABLE_KIND.name(), code.group())).toList());
        data.put("checks", DeliverableService.checkValues());
        data.put("attachmentChoices", List.of(DeliverableService.WITH_ATTACHMENT, DeliverableService.WITHOUT_ATTACHMENT));
        List<ProjectView> projects = choices.projects();
        Map<String, String> projectNames = new LinkedHashMap<>();
        projects.forEach(project -> projectNames.put(project.id(), project.displayName()));
        data.put("projectNames", projectNames);
        return new ListScreen<>(ChoiceLists.activeOf(projects, request.project()), data, page);
    }

    /**
     * The page of one deliverable: the deliverable (also as the one card of the deliverable list fragment), the files of its
     * attachment for the card, the name of the project of its target, and the panel of its attachment with the previews.
     *
     * @throws org.veridger.domain.error.ValidationException when the id is not a number
     * @throws org.veridger.domain.error.LookupException NOT_FOUND when no deliverable has the id
     */
    public PageModel deliverable(@Nullable String id) {
        DeliverableDetail detail = deliverables.deliverable(id);
        String attachmentId = detail.deliverable().attachmentId();
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("deliverableDetail", detail);
        model.put("deliverables", List.of(detail.deliverable()));
        model.put("projectName", detail.projectId() == null ? null : choices.projectName(detail.projectId()));
        model.put("attachedFiles", attachmentPanels.downloadableFilesByAttachment(
                attachmentId == null ? List.of() : List.of(attachmentId)));
        if (attachmentId != null) {
            AttachmentPanels.Panel panel = attachmentPanels.panel(attachmentId, true);
            model.put("attachment", panel);
            model.put("preview", true);
        }
        return PageModel.of(model);
    }
}
