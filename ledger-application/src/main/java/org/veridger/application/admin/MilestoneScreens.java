// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

/**
 * Screen application service for the list of milestones ({@code /milestones}).
 */
@Service
@Transactional
@RequiredArgsConstructor
public class MilestoneScreens {

    private final ChoiceLists choices;
    private final MilestoneService milestones;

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

    /**
     * Renames the milestone that the owner read or changes its description. A refusal shows the form with what was typed and the
     * version it was opened with ({@code input}), so sending it again does not overwrite what somebody else saved meanwhile.
     */
    public void update(@Nullable String project, ReadMilestone read, @Nullable String name, @Nullable String description, Object input,
            @Nullable String currentTab, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, MilestoneTab.orActive(currentTab), "editForm", input)));
        milestones.update(project, read, name, description);
    }

    public MilestoneService.BulkStatusResult changeStatus(String project, ReadMilestone read, String status,
            @Nullable String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = MilestoneTab.orActive(currentTab);
        failure.show(() -> PageModel.of(pageModel(project, safeTab)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        boolean changed = milestones.changeStatus(project, read, target, actor);
        return new MilestoneService.BulkStatusResult(target, changed ? List.of(String.valueOf(read.milestoneId())) : List.of(),
                changed ? 0 : 1);
    }

    /** Changes the status of the selected milestones: the version of the first is the first of {@code versions}, and so on. */
    public MilestoneService.BulkStatusResult changeStatuses(String project, @Nullable List<String> milestoneIds,
            @Nullable List<String> versions, String status, String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = MilestoneTab.orActive(currentTab);
        failure.show(() -> PageModel.of(pageModel(project, safeTab)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        return milestones.changeStatuses(project, read(milestoneIds, versions), target, actor);
    }

    private static List<ReadMilestone> read(@Nullable List<String> milestoneIds, @Nullable List<String> versions) {
        List<String> ids = milestoneIds == null ? List.of() : milestoneIds;
        List<String> given = versions == null ? List.of() : versions;
        if (ids.size() != given.size()) {
            throw ValidationException.invalid("versions", ValidationReason.REQUIRED_TO_EDIT);
        }
        List<ReadMilestone> read = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            read.add(new ReadMilestone(ids.get(i), version(given.get(i))));
        }
        return read;
    }

    private static Long version(String text) {
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException _) {
            throw ValidationException.invalid("versions", ValidationReason.NOT_AN_INTEGER, text);
        }
    }

    private Map<String, @Nullable Object> pageModel(@Nullable String requested, String statusTab) {
        ProjectChoice choice = choices.project(requested);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("statusTab", statusTab);
        if (choice.selected() != null) {
            List<Readiness> inOrder = milestones.readiness(choice.selected(), true);
            // the list shows the newest first: the order of the project, the last one first
            List<Readiness> all = inOrder.reversed();
            long activeCount = all.stream().filter(m -> m.status() == MilestoneStatus.ACTIVE).count();
            long closedCount = all.stream().filter(m -> m.status() == MilestoneStatus.CLOSED).count();
            long archivedCount = all.stream().filter(m -> m.status() == MilestoneStatus.ARCHIVED).count();
            List<Readiness> filtered = MilestoneTab.ALL.equals(statusTab) ? all
                    : all.stream().filter(m -> Objects.equals(m.status().name(), statusTab)).toList();
            model.put("milestones", filtered);
            // whatever tab is shown
            model.put("leftBehind", LeftBehindWork.of(inOrder));
            model.put("activeCount", activeCount);
            model.put("closedCount", closedCount);
            model.put("archivedCount", archivedCount);
        }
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
