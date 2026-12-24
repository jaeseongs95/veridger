// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

/**
 * Screen application service for the list of milestones ({@code /milestones}).
 */
@Service
@Transactional
public class MilestoneScreens {

    private final ChoiceLists choices;
    private final MilestoneService milestones;

    public MilestoneScreens(ChoiceLists choices, MilestoneService milestones) {
        this.choices = choices;
        this.milestones = milestones;
    }

    @Transactional(readOnly = true)
    public PageModel page(String requested) {
        return page(requested, MilestoneStatus.ACTIVE.name());
    }

    @Transactional(readOnly = true)
    public PageModel page(@Nullable String requested, @Nullable String statusTab) {
        return PageModel.of(pageModel(requested, MilestoneTab.parse(statusTab)));
    }

    public void add(@Nullable String project, @Nullable String name, @Nullable String description, Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, MilestoneStatus.ACTIVE.name(), "addForm", input)));
        milestones.add(project, name, description);
    }

    /** Renames the milestone of {@code milestoneId} or changes its description (the form names it by its id). */
    public void update(@Nullable String project, @Nullable String milestoneId, @Nullable String name, @Nullable String description, Object input,
            @Nullable String currentTab, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, MilestoneTab.orActive(currentTab), "editForm", input)));
        milestones.update(project, milestoneId, name, description);
    }

    public MilestoneService.BulkStatusResult changeStatus(String project, String milestoneId, String status,
            boolean force, @Nullable String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = MilestoneTab.orActive(currentTab);
        failure.show(() -> PageModel.of(pageModel(project, safeTab)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        boolean changed = milestones.changeStatus(project, milestoneId, target, force, actor);
        return new MilestoneService.BulkStatusResult(target, changed ? List.of(milestoneId) : List.of(),
                changed ? 0 : 1);
    }

    public MilestoneService.BulkStatusResult changeStatuses(String project, List<String> milestoneIds, String status,
            boolean force, String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = MilestoneTab.orActive(currentTab);
        failure.show(() -> PageModel.of(pageModel(project, safeTab)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        return milestones.changeStatuses(project, milestoneIds, target, force, actor);
    }

    private Map<String, @Nullable Object> pageModel(@Nullable String requested, String statusTab) {
        ProjectChoice choice = choices.project(requested);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("statusTab", statusTab);
        if (choice.selected() != null) {
            // the list shows the newest first: the order of the project, the last one first
            List<Readiness> all = milestones.readiness(choice.selected(), true).reversed();
            long activeCount = all.stream().filter(m -> m.status() == MilestoneStatus.ACTIVE).count();
            long closedCount = all.stream().filter(m -> m.status() == MilestoneStatus.CLOSED).count();
            long archivedCount = all.stream().filter(m -> m.status() == MilestoneStatus.ARCHIVED).count();
            List<Readiness> filtered = MilestoneTab.ALL.equals(statusTab) ? all
                    : all.stream().filter(m -> Objects.equals(m.status().name(), statusTab)).toList();
            model.put("milestones", filtered);
            model.put("activeCount", activeCount);
            model.put("closedCount", closedCount);
            model.put("archivedCount", archivedCount);
        }
        model.put("maxBulkStatus", MilestoneService.MAX_BULK_STATUS);
        return model;
    }

    private Map<String, @Nullable Object> pageModel(@Nullable String requested, String statusTab, String formKey,
            Object form) {
        Map<String, @Nullable Object> model = pageModel(requested, statusTab);
        model.put(formKey, form);
        model.put("dialogRefused", true);
        return model;
    }
}
