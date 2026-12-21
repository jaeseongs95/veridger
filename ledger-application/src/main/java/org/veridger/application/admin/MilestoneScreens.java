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
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

/**
 * Screen application service for {@code /milestones} and {@code /milestones/{id}}.
 */
@Service
@Transactional
public class MilestoneScreens {

    /** The kinds of items displayed on a milestone workspace, in tab order. */
    public static final List<HistoryEntity> KINDS = List.of(
            HistoryEntity.SPEC, HistoryEntity.ISSUE, HistoryEntity.TASK, HistoryEntity.CRITERION);

    private static final int PAGE_SIZE = 25;
    private static final int UNMET_PREVIEW_LIMIT = 10;

    /** One unmet test case shown in the milestone workspace test summary card. */
    public record UnmetCaseView(String caseId, String kindCode, String title, @Nullable String testRef,
            String standing) {
    }

    /** Test summary for a milestone workspace, bounded to O(1) summary row plus up to 10 unmet preview rows. */
    public record MilestoneTestsView(boolean enabled, boolean gateEnabled, boolean hasCases,
            int members, int met, int failed, int notRun, int waived, int unmet,
            List<UnmetCaseView> unmetPreview, boolean hasMoreUnmet) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final ProjectAttributeService attributes;
    private final TestStandings testStandings;
    private final WorkRuleReadService workRules;

    public MilestoneScreens(ChoiceLists choices, MilestoneService milestones, ProjectAttributeService attributes,
            TestStandings testStandings, WorkRuleReadService workRules) {
        this.choices = Objects.requireNonNull(choices, "choices");
        this.milestones = Objects.requireNonNull(milestones, "milestones");
        this.attributes = Objects.requireNonNull(attributes, "attributes");
        this.testStandings = Objects.requireNonNull(testStandings, "testStandings");
        this.workRules = Objects.requireNonNull(workRules, "workRules");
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
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, MilestoneTab.ALL, "editForm", input)));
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

    public boolean changeWorkspaceStatus(String project, String milestoneId, HistoryEntity kind, String status,
            boolean force, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(workspaceModel(project, milestoneId, kind, null)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        return milestones.changeStatus(project, milestoneId, target, force, actor);
    }

    @Transactional(readOnly = true)
    public PageModel workspace(String project, String milestoneId, HistoryEntity kind, @Nullable String after) {
        return PageModel.of(workspaceModel(project, milestoneId, kind, after));
    }

    public void createItem(OwnerIdentity owner, String project, String milestoneId, HistoryEntity kind, ItemForm form,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, @Nullable Object> model = workspaceModel(project, milestoneId, kind, null);
            model.put("form", form);
            model.put("operationKey", FormOperationKey.forForm(form.operationKey()));
            model.put("creating", true);
            return PageModel.of(model);
        });
        FormOperationKey.required(form.operationKey());
        milestones.createItem(owner, project, milestoneId, kind, form);
    }

    public void changeItemLink(String project, String milestoneId, HistoryEntity kind, String itemId, boolean remove,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, @Nullable Object> model = workspaceModel(project, milestoneId, kind, null);
            model.put("itemId", itemId);
            return PageModel.of(model);
        });
        milestones.changeItemLink(project, milestoneId, kind, itemId, !remove);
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
        return model;
    }

    private Map<String, @Nullable Object> workspaceModel(String project, String milestoneId, HistoryEntity kind,
            @Nullable String after) {
        var result = milestones.items(project, milestoneId, kind, after, PAGE_SIZE);
        Readiness summary = findReadiness(milestones.readiness(project, true), milestoneId);
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectName", choices.projectName(project));
        model.put("workspace", result);
        model.put("readiness", summary);
        model.put("milestoneTests", milestoneTests(project, milestoneId));
        model.put("beforeReleaseRules", workRules.beforeReleaseChecklist(project));
        model.put("kind", kind.token());
        model.put("kinds", KINDS);
        model.put("after", after);
        model.put("operationKey", FormOperationKey.fresh());
        if (kind == HistoryEntity.ISSUE) {
            model.put("categories", choices.codes(CodeGroup.ISSUE_CATEGORY));
            model.put("severities", choices.codes(CodeGroup.ISSUE_SEVERITY));
        }
        return model;
    }

    private MilestoneTestsView milestoneTests(String project, String milestoneId) {
        ProjectAttributes attrs = attributes.of(project);
        if (!attrs.testsEnabled()) {
            return new MilestoneTestsView(false, false, false, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        TestStandings.MilestoneCoverage cov = testStandings.milestoneCoverage(project, milestoneId, UNMET_PREVIEW_LIMIT);
        if (!cov.hasCases()) {
            return new MilestoneTestsView(true, attrs.testGate(), false, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        List<UnmetCaseView> preview = cov.preview().stream()
                .map(c -> new UnmetCaseView(c.caseId(), c.kindCode(), c.title(), c.testRef(), c.standing().name()))
                .toList();
        return new MilestoneTestsView(true, attrs.testGate(), true, cov.members(), cov.met(), cov.failed(),
                cov.notRun(), cov.waived(), cov.unmet(), preview, cov.hasMore());
    }

    private static @Nullable Readiness findReadiness(List<Readiness> entries, String milestoneId) {
        for (Readiness entry : entries) {
            if (Objects.equals(entry.id(), milestoneId)) {
                return entry;
            }
        }
        return null;
    }
}
