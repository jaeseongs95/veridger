// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.MilestoneService.Readiness;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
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
    public record UnmetCaseView(String caseId, String key, String displayName, String standing) {
    }

    /** Test summary for a milestone workspace, bounded to O(1) summary row plus up to 10 unmet preview rows. */
    public record MilestoneTestsView(boolean enabled, boolean gateEnabled, boolean hasPlan, String headRevId,
            int members, int met, int failed, int notRun, int waived, int unmet, int heldCount,
            List<UnmetCaseView> unmetPreview, boolean hasMoreUnmet) {
    }

    private final ChoiceLists choices;
    private final MilestoneService milestones;
    private final ProjectAttributeService attributes;
    private final TestPlanRepository testPlans;
    private final TestRunRepository testRuns;
    private final TestStandings testStandings;
    private final WorkRuleReadService workRules;

    public MilestoneScreens(ChoiceLists choices, MilestoneService milestones, ProjectAttributeService attributes,
            TestPlanRepository testPlans, TestRunRepository testRuns, TestStandings testStandings) {
        this(choices, milestones, attributes, testPlans, testRuns, testStandings, null);
    }

    @Autowired
    public MilestoneScreens(ChoiceLists choices, MilestoneService milestones, ProjectAttributeService attributes,
            TestPlanRepository testPlans, TestRunRepository testRuns, TestStandings testStandings,
            WorkRuleReadService workRules) {
        this.choices = choices;
        this.milestones = milestones;
        this.attributes = attributes;
        this.testPlans = testPlans;
        this.testRuns = testRuns;
        this.testStandings = testStandings;
        this.workRules = workRules;
    }

    @Transactional(readOnly = true)
    public PageModel page(String requested) {
        return page(requested, MilestoneStatus.ACTIVE.name());
    }

    @Transactional(readOnly = true)
    public PageModel page(String requested, String statusTab) {
        return PageModel.of(pageModel(requested, parseStatusTab(statusTab)));
    }

    public void add(String project, String name, String description, Object input, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, MilestoneStatus.ACTIVE.name(), "addForm", input)));
        milestones.add(project, name, description);
    }

    /** Renames the milestone of {@code milestoneId} or changes its description (the form names it by its id). */
    public void update(String project, String milestoneId, String name, String description, Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, "ALL", "editForm", input)));
        milestones.update(project, milestoneId, name, description);
    }

    public MilestoneService.BulkStatusResult changeStatus(String project, String milestoneId, String status,
            boolean force, String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = normalizeTabForRecovery(currentTab);
        failure.show(() -> PageModel.of(pageModel(project, safeTab)));
        MilestoneStatus target = Tokens.parseName("status", status, MilestoneStatus.values());
        boolean changed = milestones.changeStatus(project, milestoneId, target, force, actor);
        return new MilestoneService.BulkStatusResult(target, changed ? List.of(milestoneId) : List.of(),
                changed ? 0 : 1);
    }

    public MilestoneService.BulkStatusResult changeStatuses(String project, List<String> milestoneIds, String status,
            boolean force, String currentTab, OwnerIdentity actor, FailurePage<PageModel> failure) {
        String safeTab = normalizeTabForRecovery(currentTab);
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
    public PageModel workspace(String project, String milestoneId, HistoryEntity kind, String after) {
        return PageModel.of(workspaceModel(project, milestoneId, kind, after));
    }

    public void createItem(OwnerIdentity owner, String project, String milestoneId, HistoryEntity kind, ItemForm form,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, Object> model = workspaceModel(project, milestoneId, kind, null);
            model.put("form", form);
            model.put("creating", true);
            return PageModel.of(model);
        });
        milestones.createItem(owner, project, milestoneId, kind, form);
    }

    public void changeItemLink(String project, String milestoneId, HistoryEntity kind, String itemId, boolean remove,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, Object> model = workspaceModel(project, milestoneId, kind, null);
            model.put("itemId", itemId);
            return PageModel.of(model);
        });
        milestones.changeItemLink(project, milestoneId, kind, itemId, !remove);
    }

    private Map<String, Object> pageModel(String requested, String statusTab) {
        ProjectChoice choice = choices.project(requested);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        model.put("statusTab", statusTab);
        if (choice.selected() != null) {
            // the list shows the newest first: the order of the project, the last one first
            List<Readiness> all = milestones.readiness(choice.selected(), true).reversed();
            long activeCount = all.stream().filter(m -> m.status() == MilestoneStatus.ACTIVE).count();
            long closedCount = all.stream().filter(m -> m.status() == MilestoneStatus.CLOSED).count();
            long archivedCount = all.stream().filter(m -> m.status() == MilestoneStatus.ARCHIVED).count();
            List<Readiness> filtered = "ALL".equals(statusTab) ? all
                    : all.stream().filter(m -> Objects.equals(m.status().name(), statusTab)).toList();
            model.put("milestones", filtered);
            model.put("activeCount", activeCount);
            model.put("closedCount", closedCount);
            model.put("archivedCount", archivedCount);
        }
        model.put("maxBulkStatus", MilestoneService.MAX_BULK_STATUS);
        return model;
    }

    private Map<String, Object> pageModel(String requested, String statusTab, String formKey, Object form) {
        Map<String, Object> model = pageModel(requested, statusTab);
        model.put(formKey, form);
        return model;
    }

    private Map<String, Object> workspaceModel(String project, String milestoneId, HistoryEntity kind, String after) {
        var result = milestones.items(project, milestoneId, kind, after, PAGE_SIZE);
        Readiness summary = findReadiness(milestones.readiness(project, true), milestoneId);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectName", choices.projectName(project));
        model.put("workspace", result);
        model.put("readiness", summary);
        model.put("milestoneTests", milestoneTests(project, milestoneId));
        model.put("beforeReleaseRules", workRules == null ? List.of() : workRules.beforeReleaseChecklist(project));
        model.put("kind", kind.token());
        model.put("kinds", KINDS);
        model.put("after", after);
        model.put("operationKey", UUID.randomUUID().toString());
        if (kind == HistoryEntity.ISSUE) {
            model.put("categories", choices.codes(CodeGroup.ISSUE_CATEGORY));
            model.put("severities", choices.codes(CodeGroup.ISSUE_SEVERITY));
        }
        return model;
    }

    private static String normalizeTabForRecovery(String raw) {
        if (raw == null || raw.isBlank()) {
            return MilestoneStatus.ACTIVE.name();
        }
        String upper = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("ALL".equals(upper)) {
            return "ALL";
        }
        for (MilestoneStatus value : MilestoneStatus.values()) {
            if (Objects.equals(value.name(), upper)) {
                return value.name();
            }
        }
        return MilestoneStatus.ACTIVE.name();
    }

    private static String parseStatusTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return MilestoneStatus.ACTIVE.name();
        }
        String upper = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("ALL".equals(upper)) {
            return "ALL";
        }
        return Tokens.parseName("status", upper, MilestoneStatus.values()).name();
    }

    private MilestoneTestsView milestoneTests(String project, String milestoneId) {
        ProjectAttributes attrs = attributes.of(project);
        if (attrs == null || !attrs.testsEnabled()) {
            return new MilestoneTestsView(false, false, false, null, 0, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        Optional<TestPlanRepository.Head> head = testPlans.head(project, milestoneId);
        int heldCount = testPlans.pendingHeldCount(project, milestoneId);
        String headRevId = head.isPresent() ? head.orElseThrow().headRevId() : null;
        if (headRevId == null) {
            return new MilestoneTestsView(true, attrs.testGate(), false, null, 0, 0, 0, 0, 0, 0, heldCount, List.of(),
                    false);
        }
        Optional<TestRunRepository.Summary> summary = testRuns.summary(project, milestoneId);
        int members = summary.map(TestRunRepository.Summary::members).orElse(0);
        int met = summary.map(TestRunRepository.Summary::pass).orElse(0);
        int failed = summary.map(TestRunRepository.Summary::fail).orElse(0);
        int notRun = summary.map(TestRunRepository.Summary::notRun).orElse(0);
        int waived = summary.map(TestRunRepository.Summary::waived).orElse(0);
        int unmet = Math.max(0, members - met - waived);
        List<TestStandings.UnmetCase> found = testStandings.unmetPreview(project, milestoneId, UNMET_PREVIEW_LIMIT + 1);
        boolean more = found.size() > UNMET_PREVIEW_LIMIT;
        List<UnmetCaseView> preview = (more ? found.subList(0, UNMET_PREVIEW_LIMIT) : found).stream()
                .map(c -> new UnmetCaseView(c.caseId(), c.key(), c.displayName(), c.standing().name())).toList();
        return new MilestoneTestsView(true, attrs.testGate(), true, headRevId, members, met, failed, notRun, waived,
                unmet, heldCount, preview, more);
    }

    private static Readiness findReadiness(List<Readiness> entries, String milestoneId) {
        for (Readiness entry : entries) {
            if (Objects.equals(entry.id(), milestoneId)) {
                return entry;
            }
        }
        return null;
    }
}
