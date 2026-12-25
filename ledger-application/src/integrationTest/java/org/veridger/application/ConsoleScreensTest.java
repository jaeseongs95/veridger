// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.ChoiceLists.MilestoneFilter;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.Confirmations;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.GrantScreens;
import org.veridger.application.admin.GrantScreens.Access;
import org.veridger.application.admin.GrantScreens.Narrowing;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.ListScreens;
import org.veridger.application.admin.ListScreens.CriterionRequest;
import org.veridger.application.admin.ListScreens.HistoryRequest;
import org.veridger.application.admin.ListScreens.IssueRequest;
import org.veridger.application.admin.MilestoneWorkspaceScreens.WorkspaceRequest;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ListScreens.ListScreen;
import org.veridger.application.admin.ListScreens.SpecRequest;
import org.veridger.application.admin.ListScreens.TaskRequest;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.admin.ProjectScreens;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.admin.Shown;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.ListService;
import org.veridger.application.read.ListService.CriterionItem;
import org.veridger.application.read.ListService.IssueItem;
import org.veridger.application.read.ListService.MilestoneRollup;
import org.veridger.application.read.ListService.SpecItem;
import org.veridger.application.read.ListService.TaskItem;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * the screen services of the console (ARC-021): what a page is made of and the page that a refusal shows
 * again are the decision of one service method that the handler calls once.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ConsoleScreensTest {

    /** The console's side of {@link FailurePage}: it keeps what the service registered. */
    private static final class Registered<T> implements FailurePage<T> {

        private @Nullable Supplier<T> page;
        @Getter(AccessLevel.PACKAGE)
        private int shown;

        @Override
        public void show(Supplier<T> page) {
            this.page = page;
            shown++;
        }

        T read() {
            return Objects.requireNonNull(page, "no failure page registered").get();
        }
    }

    private static final DateRange NO_DATES = DateRange.NONE;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8161")
    @Test
    @DisplayName("the choice is the project asked for, else the first (a blank is none); the version filter lists the versions and says whether the selected one is among them; the codes are the active ones, all codes the retired too")
    void choices(Scenario s) {
        ChoiceLists choices = s.bean(ChoiceLists.class);
        s.bean(MilestoneService.class).add(s.projectId(), "1.0.0", "first");
        s.bean(CommonCodeService.class).set(new CodeCommand("ISSUE_CATEGORY", "RETIRED_X", "폐기", "Retired", null, null,
                45, "INACTIVE"), TestOwners.OWNER);

        ProjectChoice first = choices.project(null);

        assertThat(first.projects()).extracting(ProjectView::id).contains(s.projectId());
        assertThat(first.selected()).isEqualTo(first.projects().getFirst().id());
        assertThat(first.listed()).isTrue();
        assertThat(choices.project("   ").selected()).isEqualTo(first.selected());
        ProjectChoice unknown = choices.project("NO-SUCH-PROJECT");
        assertThat(unknown.selected()).isEqualTo("NO-SUCH-PROJECT");
        assertThat(unknown.listed()).isFalse();
        assertThat(choices.milestoneFilter(s.projectId(), null)).isEqualTo(new MilestoneFilter(List.of("1.0.0"), true));
        assertThat(choices.milestoneFilter(s.projectId(), "1.0.0").listed()).isTrue();
        assertThat(choices.milestoneFilter(s.projectId(), "9.9.9").listed()).isFalse();
        assertThat(choices.milestoneFilter(null, "9.9.9")).isEqualTo(new MilestoneFilter(List.of(), false));
        assertThat(choices.milestoneFilter("  ", null)).isEqualTo(new MilestoneFilter(List.of(), true));
        assertThat(choices.milestoneNames(s.projectId())).containsExactly("1.0.0");
        assertThat(choices.codes(CodeGroup.ISSUE_CATEGORY)).extracting(CodeView::code).doesNotContain("RETIRED_X");
        assertThat(choices.allCodes()).extracting(CodeView::code).contains("RETIRED_X");
        assertThat(choices.projectName(s.projectId())).isNotBlank();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8162")
    @Test
    @DisplayName("the codes page has every code and the closed sets of the form; saving registers the page of a refusal (with the form as typed) before it saves, saves a valid code and refuses an unknown group")
    void codes(Scenario s) {
        CodeScreens screens = s.bean(CodeScreens.class);
        Registered<PageModel> saved = new Registered<>();
        Registered<PageModel> refused = new Registered<>();
        String form = "the form as typed";

        PageModel page = screens.page();

        assertThat(page.attributes()).containsKeys("codes", "groups", "states", "directions").doesNotContainKey("codeForm");
        assertThat(page.sessions()).isNull();
        screens.set(new CodeCommand("ISSUE_CATEGORY", "SCREEN_X", "화면", "Screen", null, null, 46, null), null, new Confirmations(false, false),
                TestOwners.OWNER, form, saved);
        assertThat(saved.shown()).isEqualTo(1);
        assertThat(saved.read().attributes()).containsEntry("codeForm", form);
        assertThat(codesOf(saved.read())).contains("SCREEN_X");
        assertThatThrownBy(() -> screens.set(new CodeCommand("NOT_A_GROUP", "SCREEN_Y", "화면", "Screen", null, null, 47,
                null), null, new Confirmations(false, false), TestOwners.OWNER, form, refused))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().path()).isEqualTo("group"));
        assertThat(refused.shown()).isEqualTo(1);
        assertThat(refused.read().attributes()).containsEntry("codeForm", form);
        assertThat(codesOf(refused.read())).doesNotContain("SCREEN_Y");
    }

    private static List<String> codesOf(PageModel page) {
        return ((List<?>) Objects.requireNonNull(page.attributes().get("codes"))).stream()
                .map(code -> ((CodeView) code).code()).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8163")
    @Test
    @DisplayName("the projects page lists the projects; a refusal of an add, a rename or an edit registers the list with its form as typed, and the rename form has the title the project has")
    void projects(Scenario s) {
        ProjectScreens screens = s.bean(ProjectScreens.class);
        ProjectView project = s.bean(ChoiceLists.class).projects().stream()
                .filter(candidate -> Objects.equals(candidate.id(), s.projectId())).findFirst().orElseThrow();
        Registered<PageModel> add = new Registered<>();
        Registered<PageModel> rename = new Registered<>();
        Registered<PageModel> edit = new Registered<>();
        ProjectCommand addCommand = new ProjectCommand(null, "NEWP", "A new project");
        RenameCommand renameCommand = new RenameCommand(s.projectId(), "New name", null);
        EditCommand editCommand = new EditCommand(s.projectId(), "Name", "Title", null);

        PageModel page = screens.page();

        assertThat(page.attributes()).containsOnlyKeys("projects", "defaultShown", "activeProjectCount",
                "inactiveProjectCount", "verificationOff", "attributeFields", "attributeHeaders", "projectAttributes", "projectAttrJson",
                "projectUnackedCounts", "minWorkRuleHookVersion");
        // the scenario project does not require verification records; the page names it among those whose rule is off
        assertThat(page.attributes().get("verificationOff")).asInstanceOf(
                org.assertj.core.api.InstanceOfAssertFactories.collection(String.class)).contains(s.projectId());
        assertThat(page.sessions()).isNull();
        Expect.refused(() -> screens.add(addCommand, TestOwners.OWNER, add), "id", ValidationReason.REQUIRED);
        Expect.refused(() -> screens.rename(renameCommand, TestOwners.OWNER, rename), "version", ValidationReason.REQUIRED);
        Expect.refused(() -> screens.edit(editCommand, TestOwners.OWNER, edit), "version", ValidationReason.REQUIRED);
        Registered<PageModel> activeFailure = new Registered<>();
        Expect.refused(() -> screens.setActive(
                new org.veridger.application.admin.ProjectService.ActiveCommand(s.projectId(), false, null),
                TestOwners.OWNER, activeFailure), "version", ValidationReason.REQUIRED);
        assertThat(activeFailure.shown()).isEqualTo(1);
        assertThat(activeFailure.read().attributes()).containsKeys("projects", "activeProjectCount",
                "inactiveProjectCount");
        assertThat(add.read().attributes()).containsKeys("projects").containsEntry("projectForm", addCommand);
        assertThat(edit.read().attributes()).containsKeys("projects").containsEntry("editForm", editCommand);
        assertThat(rename.read().attributes().get("editForm")).isEqualTo(new EditCommand(s.projectId(), "New name",
                project.title(), null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8164")
    @Test
    @DisplayName("ChoiceLists excludes inactive projects from active selectors while preserving ordered list, direct URL fallback, and history display names")
    void choiceListsPrefersActiveProject(Scenario s) {
        ProjectService projectService = s.bean(ProjectService.class);
        ChoiceLists choices = s.bean(ChoiceLists.class);
        ListScreens listScreens = s.bean(ListScreens.class);
        String unique = Long.toString(System.nanoTime());
        String inactiveId = "aaa-inactive-" + unique;
        String activeId = "zzz-active-" + unique;
        String codeSuffix = unique.substring(Math.max(0, unique.length() - 6));
        var inactiveProj = projectService.add(
                new ProjectCommand(inactiveId, "AAAA" + codeSuffix, "Inactive"),
                TestOwners.OWNER);
        projectService.add(
                new ProjectCommand(activeId, "ZZZZ" + codeSuffix, "Active"),
                TestOwners.OWNER);
        projectService.setActive(new org.veridger.application.admin.ProjectService.ActiveCommand(
                inactiveId, false, inactiveProj.version()), TestOwners.OWNER);

        ChoiceLists.ProjectChoice selected = choices.project(null);
        List<String> activeIds = selected.projects().stream().map(ProjectView::id).toList();
        assertThat(activeIds).contains(activeId).doesNotContain(inactiveId);
        assertThat(selected.selected()).isNotEqualTo(inactiveId);
        assertThat(selected.hasInactiveProjects()).isTrue();
        assertThat(selected.selectedInactive()).isFalse();

        ChoiceLists.ProjectChoice directInactive = choices.project(inactiveId);
        assertThat(directInactive.selected()).isEqualTo(inactiveId);
        assertThat(directInactive.listed()).isFalse();
        assertThat(directInactive.selectedInactive()).isTrue();
        assertThat(directInactive.selectedLabel()).isEqualTo(inactiveProj.displayName());
        assertThat(directInactive.hasInactiveProjects()).isTrue();

        ChoiceLists.ProjectChoice unknownProject = choices.project("unknown-project-id");
        assertThat(unknownProject.listed()).isFalse();
        assertThat(unknownProject.selectedInactive()).isFalse();
        assertThat(unknownProject.selectedLabel()).isEqualTo("unknown-project-id");

        List<String> orderedIds = choices.orderedProjects().stream().map(ProjectView::id).toList();
        assertThat(orderedIds.indexOf(activeId)).isLessThan(orderedIds.indexOf(inactiveId));

        ChoiceLists.ProjectChoice onlyInactive = ChoiceLists.activeOf(
                List.of(new ProjectView(inactiveId, "AAAA", "Inactive", "Inactive", false, 1L)), null);
        assertThat(onlyInactive.projects()).isEmpty();
        assertThat(onlyInactive.selected()).isNull();
        assertThat(onlyInactive.hasInactiveProjects()).isTrue();
        assertThat(onlyInactive.selectedInactive()).isFalse();

        ChoiceLists.ProjectChoice legacyEmpty = new ChoiceLists.ProjectChoice(List.of(), null);
        assertThat(legacyEmpty.hasInactiveProjects()).isFalse();
        assertThat(legacyEmpty.selectedInactive()).isFalse();

        ListScreen<?> historyPage = listScreens.history(new HistoryRequest(inactiveId, null, null, null, null, null,
                10, null), DateRange.NONE);
        assertThat(historyPage.choice().projects()).extracting(ProjectView::id).contains(activeId)
                .doesNotContain(inactiveId);
        assertThat(historyPage.choice().selected()).isEqualTo(inactiveId);
        assertThat(historyPage.choice().listed()).isFalse();
        assertThat(historyPage.choice().selectedInactive()).isTrue();
        assertThat(historyPage.choice().selectedLabel()).isEqualTo(inactiveProj.displayName());
        assertThat(historyPage.data().get("projectNames")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsKey(inactiveId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8165")
    @Test
    @DisplayName("the milestones page is the choice and the milestones of the project; adding registers the page with the form first; the workspace has the kinds, the project name and a fresh operation key, the issue tab also the codes; a refused attach names the item")
    void milestones(Scenario s) {
        MilestoneScreens screens = s.bean(MilestoneScreens.class);
        Registered<PageModel> added = new Registered<>();
        Registered<PageModel> refusedAdd = new Registered<>();
        Registered<PageModel> refusedLink = new Registered<>();
        String form = "milestone form";
        SaveResult spec = s.newSpec("a spec of the milestone");

        screens.add(s.projectId(), "2.0.0", "second", form, added);
        PageModel page = screens.page(s.projectId());
        String milestoneId = s.bean(MilestoneService.class).list(s.projectId()).getFirst().id();

        assertThat(added.shown()).isEqualTo(1);
        assertThat(added.read().attributes()).containsEntry("addForm", form).containsKeys("choice", "milestones");
        assertThat(page.attributes()).containsKeys("choice", "milestones").doesNotContainKey("addForm");
        Expect.refused(() -> screens.add(s.projectId(), "", "no name", form, refusedAdd), "milestone_name",
                ValidationReason.REQUIRED);
        assertThat(refusedAdd.read().attributes()).containsEntry("addForm", form);
        String renamedId = s.bean(MilestoneService.class).list(s.projectId()).stream()
                .filter(m -> "2.0.0".equals(m.name())).findFirst().orElseThrow().id();
        screens.update(s.projectId(), s.readMilestone(renamedId), "2.0.1", "renamed", form, "ACTIVE", added);
        assertThat(added.read().attributes()).containsEntry("editForm", form);
        assertThat(Objects.requireNonNull(screens.page(s.projectId()).attributes().get("milestones")).toString())
                .contains("2.0.1");
        MilestoneWorkspaceScreens workspace = s.bean(MilestoneWorkspaceScreens.class);
        WorkspaceRequest specTab = new WorkspaceRequest(s.projectId(), milestoneId, "spec", null, null, null, null, null);
        PageModel specs = workspace.page(specTab);
        assertThat(specs.attributes()).containsEntry("kind", "spec").containsEntry("project", s.projectId())
                .containsKeys("projectName", "milestone", "tabs", "items", "operationKey")
                .doesNotContainKeys("categories", "severities");
        assertThat(workspace.page(new WorkspaceRequest(s.projectId(), milestoneId, null, null, null, null, null, null)).attributes())
                .containsEntry("kind", "issue").containsKeys("categories", "severities");
        assertThat(workspace.page(specTab).attributes().get("operationKey")).isNotEqualTo(specs.attributes().get("operationKey"));
        assertThatThrownBy(() -> workspace.changeItemLink(specTab, "NO-SUCH-1", false, refusedLink))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "spec", "NO-SUCH-1"));
        assertThat(refusedLink.read().attributes()).containsEntry("itemId", "NO-SUCH-1").containsKey("items");
        workspace.changeItemLink(specTab, spec.id(), false, added);
        assertThat(workspace.linkCandidates(s.projectId(), milestoneId, "spec", "spec of the")).singleElement()
                .satisfies(found -> assertThat(found.linked()).isTrue());
        assertThat(Objects.requireNonNull(workspace.page(specTab).attributes().get("items")).toString()).contains(spec.id());
        workspace.changeItemLink(specTab, spec.id(), true, added);
        assertThat(Objects.requireNonNull(workspace.page(specTab).attributes().get("items")).toString()).doesNotContain(spec.id());
        assertThat(workspace.linkCandidates(s.projectId(), milestoneId, "spec", spec.id())).singleElement()
                .satisfies(found -> assertThat(found.linked()).isFalse());
        assertThat(workspace.linkCandidates(s.projectId(), milestoneId, "spec", " ")).as("nothing is searched for").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8166")
    @Test
    @DisplayName("the list screens answer the rows of the project asked for with the lists of the filters, the milestones of the rows, the roll-ups and link counts of the criteria and the sessions of the history; without a project there are no rows")
    void lists(Scenario s) {
        ListScreens screens = s.bean(ListScreens.class);
        s.bean(MilestoneService.class).add(s.projectId(), "1.0.0", "first");
        SaveResult issue = s.newIssue("listed issue");
        SaveResult spec = s.newSpec("listed spec");
        SaveResult task = s.newTask("listed task");
        SaveResult criterion = s.newCriterion("c1", "M1", "C-1");

        ListScreen<IssueItem> issues = screens.issues(new IssueRequest(s.projectId(), null, null, null, null, null, null,
                null, 50, null), NO_DATES);
        ListScreen<SpecItem> specs = screens.specs(new SpecRequest(s.projectId(), null, null, null, null, null, 50, null),
                NO_DATES);
        ListScreen<TaskItem> tasks = screens.tasks(new TaskRequest(s.projectId(), null, null, null, null, 50, null),
                NO_DATES);
        var known = screens.criteria(new CriterionRequest(s.projectId(), null, "M1", 50, null, false), NO_DATES);
        var custom = screens.criteria(new CriterionRequest(s.projectId(), null, "NO-SUCH-MILESTONE", 50, null, false),
                NO_DATES);
        ListScreen<HistoryView> history = screens.history(new HistoryRequest(null, null, null, null, null, null, 50, null),
                NO_DATES);

        assertThat(issues.choice().selected()).isEqualTo(s.projectId());
        assertThat(Objects.requireNonNull(issues.page()).items()).extracting(IssueItem::id).contains(issue.id());
        assertThat(issues.data()).containsKeys("severities", "categories", "milestoneOptions", "milestoneListed")
                .containsEntry("milestoneOptions", List.of("1.0.0", "M1")).doesNotContainKey("itemMilestones");
        assertThat(issues.sessions()).isNotNull();
        assertThat(Objects.requireNonNull(specs.page()).items()).extracting(SpecItem::id).contains(spec.id());
        assertThat(specs.data()).containsKeys("milestoneOptions", "milestoneListed").doesNotContainKey("itemMilestones");
        assertThat(specs.sessions()).isNotNull();
        assertThat(Objects.requireNonNull(tasks.page()).items()).extracting(TaskItem::id).contains(task.id());
        assertThat(tasks.data()).containsKeys("milestoneOptions", "milestoneListed").doesNotContainKey("itemMilestones");
        assertThat(tasks.sessions()).isNotNull();
        assertThat(Objects.requireNonNull(known.page()).items()).extracting(CriterionItem::id).contains(criterion.id());
        assertThat(known.data()).containsKeys("rollups", "linkCounts", "milestoneOptions", "milestoneListed")
                .containsEntry("customMilestone", false);
        Map<?, ?> linkCounts = (Map<?, ?>) Objects.requireNonNull(known.data().get("linkCounts"));
        assertThat(new ArrayList<Object>(linkCounts.keySet())).containsExactly(criterion.id());
        assertThat(custom.data()).containsEntry("customMilestone", true);
        assertThat(Objects.requireNonNull(history.page()).items()).isNotEmpty();
        assertThat(history.choice().selected()).isEqualTo(history.choice().projects().getFirst().id());
        assertThat(history.data()).containsKeys("milestoneOptions", "milestoneListed", "itemMilestones");
        assertThat(history.sessions()).isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8167")
    @Test
    @DisplayName("AWM-03: the specification and task list screens read the milestones of their rows once (the list query), not again beside the rows, and each row still names its milestones")
    void awm03_rowMilestonesAreReadOnce(Scenario s) {
        ListScreens screens = s.bean(ListScreens.class);
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "1.0.0", null);
        String milestoneId = milestones.list(s.projectId(), true).getFirst().id();
        SaveResult spec = s.newSpec("spec in a milestone");
        SaveResult task = s.newTask("task in a milestone");
        milestones.changeItemLink(s.projectId(), milestoneId, HistoryEntity.SPEC, spec.id(), true);
        milestones.changeItemLink(s.projectId(), milestoneId, HistoryEntity.TASK, task.id(), true);

        s.ctx().spy().clear();
        ListScreen<SpecItem> specs = screens.specs(new SpecRequest(s.projectId(), null, null, null, null, null, 50, null),
                NO_DATES);
        long specReads = rowMilestoneReads(s);
        s.ctx().spy().clear();
        ListScreen<TaskItem> tasks = screens.tasks(new TaskRequest(s.projectId(), null, null, null, null, 50, null),
                NO_DATES);
        long taskReads = rowMilestoneReads(s);

        assertThat(specReads).as("reads of the milestones of the spec rows").isEqualTo(1L);
        assertThat(taskReads).as("reads of the milestones of the task rows").isEqualTo(1L);
        assertThat(Objects.requireNonNull(specs.page()).items()).filteredOn(item -> Objects.equals(item.id(), spec.id())).singleElement()
                .satisfies(item -> assertThat(item.milestones()).containsExactly("1.0.0"));
        assertThat(Objects.requireNonNull(tasks.page()).items()).filteredOn(item -> Objects.equals(item.id(), task.id())).singleElement()
                .satisfies(item -> assertThat(item.milestones()).containsExactly("1.0.0"));
    }

    private static long rowMilestoneReads(Scenario s) {
        return s.ctx().spy().statements().stream()
                .filter(sql -> sql.contains("SELECT mi.item_id, m.id, m.name FROM milestone m")).count();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8168")
    @Test
    @DisplayName("AWM-04: the criteria screen of an archived milestone named in the filter shows its roll-up beside its criteria and does not call it a custom milestone")
    void awm04_archivedMilestoneKeepsItsRollup(Scenario s) {
        ListScreens screens = s.bean(ListScreens.class);
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveResult criterion = s.newCriterion("old1", "OLD", "C-OLD");
        String oldId = milestones.list(s.projectId(), true).stream().filter(m -> "OLD".equals(m.name())).findFirst()
                .orElseThrow().id();
        milestones.changeStatus(s.projectId(), s.readMilestone(oldId), MilestoneStatus.ARCHIVED, true, TestOwners.OWNER);

        var archived = screens.criteria(new CriterionRequest(s.projectId(), null, "OLD", 50, null, false), NO_DATES);
        var unnamed = screens.criteria(new CriterionRequest(s.projectId(), null, null, 50, null, false), NO_DATES);

        assertThat(Objects.requireNonNull(archived.page()).items()).extracting(CriterionItem::id).containsExactly(criterion.id());
        assertThat((List<?>) archived.data().get("rollups")).singleElement()
                .isInstanceOfSatisfying(MilestoneRollup.class, rollup -> {
                    assertThat(rollup.milestone()).isEqualTo("OLD");
                    assertThat(rollup.total()).isEqualTo(1L);
                });
        assertThat(archived.data()).containsEntry("customMilestone", false);
        assertThat((List<?>) unnamed.data().get("rollups")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8169")
    @Test
    @DisplayName("without a selected project (no project in the ledger) each list screen answers no page and no milestone list, and does not read the rows")
    void noProject() {
        ChoiceLists none = mock(ChoiceLists.class);
        when(none.project(any())).thenReturn(new ProjectChoice(List.of(), null));
        ListService lists = mock(ListService.class);
        HistoryService history = mock(HistoryService.class);
        PageSessions sessions = mock(PageSessions.class);
        ListScreens screens = new ListScreens(none, lists, history, sessions);

        ListScreen<IssueItem> issues = screens.issues(new IssueRequest(null, null, null, null, null, null, null, null, 50,
                null), NO_DATES);

        assertThat(issues.page()).isNull();
        assertThat(issues.data()).containsOnlyKeys("severities", "categories");
        assertThat(screens.specs(new SpecRequest(null, null, null, null, null, null, 50, null), NO_DATES).page()).isNull();
        assertThat(screens.tasks(new TaskRequest(null, null, null, null, null, 50, null), NO_DATES).data()).isEmpty();
        assertThat(screens.criteria(new CriterionRequest(null, null, null, 50, null, false), NO_DATES).page())
                .isNull();
        verifyNoInteractions(lists, history, sessions);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8170")
    @Test
    @DisplayName("a detail page has the record, its milestones, the choices of its state and a fresh operation key; a move registers the page first (with the form and the key as sent), moves the record, and a refusal leaves it")
    void details(Scenario s) {
        DetailScreens screens = s.bean(DetailScreens.class);
        SaveResult issue = s.newIssue("detailed issue");
        SaveResult spec = s.newSpec("detailed spec");
        SaveResult task = s.newTask("detailed task");
        SaveResult criterion = s.newCriterion("c2", "M2", "C-2");
        s.bean(MilestoneService.class).add(s.projectId(), "3.0.0", "third");
        Registered<PageModel> linked = new Registered<>();
        Registered<PageModel> moved = new Registered<>();
        Registered<PageModel> refused = new Registered<>();

        PageModel page = screens.issue(issue.id());

        assertThat(page.attributes()).containsKeys("issue", "linkedMilestones", "availableMilestones", "statusChoices",
                "statusOperationKey").doesNotContainKeys("statusForm", "statusFormFailed");
        assertThat(page.sessions()).isNotNull();
        assertThat(screens.spec(spec.id()).attributes()).containsKeys("spec", "linkedMilestones",
                "availableMilestones", "statusChoices");
        assertThat(screens.task(task.id()).attributes()).containsKeys("task", "linkedMilestones",
                "availableMilestones", "statusChoices");
        assertThat(screens.criterion(criterion.id()).attributes()).containsKeys("criterion", "statusChoices");
        assertThat(screens.issue(issue.id()).attributes().get("statusOperationKey"))
                .isNotEqualTo(page.attributes().get("statusOperationKey"));
        screens.changeIssueMilestone(issue.id(), "3.0.0", false, linked);
        assertThat(linked.shown()).isEqualTo(1);
        assertThat(linked.read().attributes()).containsKeys("issue", "linkedMilestones", "statusChoices");
        assertThat(Objects.requireNonNull(screens.issue(issue.id()).attributes().get("linkedMilestones")).toString())
                .contains("3.0.0");
        screens.changeIssueMilestone(issue.id(), "3.0.0", true, linked);
        assertThat(Objects.requireNonNull(screens.issue(issue.id()).attributes().get("availableMilestones")).toString())
                .contains("3.0.0");
        screens.changeSpecMilestone(spec.id(), "3.0.0", false, linked);
        assertThat(Objects.requireNonNull(screens.spec(spec.id()).attributes().get("linkedMilestones")).toString())
                .contains("3.0.0");
        screens.changeTaskMilestone(task.id(), "3.0.0", false, linked);
        assertThat(Objects.requireNonNull(screens.task(task.id()).attributes().get("linkedMilestones")).toString())
                .contains("3.0.0");
        ItemStatusService.Choices choices = s.bean(ItemStatusService.class).choices("task", task.id());
        StatusForm stale = new StatusForm(HistoryEntity.TASK, task.id(), choices.version() + 100,
                choices.targets().getFirst(),
                Scenario.REASON, "operation-key-1");
        Expect.fails(() -> screens.changeTaskStatus(TestOwners.OWNER, stale, refused), ConflictCode.VERSION_CONFLICT);
        assertThat(refused.read().attributes()).containsEntry("statusForm", stale).containsEntry("statusFormFailed", true)
                .containsEntry("statusOperationKey", "operation-key-1");
        assertThat(s.bean(DetailService.class).task(task.id()).state()).isEqualTo(choices.state());
        StatusForm fresh = new StatusForm(HistoryEntity.TASK, task.id(), choices.version(),
                choices.targets().getFirst(),
                Scenario.REASON, Scenario.uuid());
        screens.changeTaskStatus(TestOwners.OWNER, fresh, moved);
        assertThat(moved.shown()).isEqualTo(1);
        assertThat(s.bean(DetailService.class).task(task.id()).state()).isEqualTo(choices.targets().getFirst());
        assertThat(moved.read().attributes()).containsEntry("statusForm", fresh);
        assertThat((String) moved.read().attributes().get("statusOperationKey")).isNotBlank();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8171")
    @Test
    @DisplayName("the access page lists the sessions with their live grants and the counts of the list, narrowed by the text, the host and the scopes; each change registers the page the owner was on (the same narrowing) with the session of the form named; sync, revoke and delete change the access, and a deletion needs the name of the session typed again")
    void grants(Scenario s) {
        GrantScreens screens = s.bean(GrantScreens.class);
        // a host that no other test uses: the sessions of the shared database do not decide the page that is asked for
        String host = "scr07";
        String author = host + ":one";
        Narrowing mine = narrowing(null, host, null);
        Registered<Access> granted = new Registered<>();
        Registered<Access> renamed = new Registered<>();
        Registered<Access> refused = new Registered<>();
        Registered<Access> synced = new Registered<>();
        Registered<Access> revoked = new Registered<>();
        Registered<Access> deleted = new Registered<>();
        Registered<Access> unconfirmed = new Registered<>();

        screens.grant(new GrantCommand(author, s.projectId(), List.of("issue_create"), null, "first"), "Console seven",
                Shown.of((Object) null), mine, TestOwners.OWNER, granted);
        Access page = screens.page(mine);

        assertThat(granted.shown()).isEqualTo(1);
        assertThat(granted.read().sessions()).extracting(LedgerSession::author).contains(author);
        assertThat(granted.read().page()).extracting(row -> row.session().author()).as("the page the owner was on")
                .containsExactly(author);
        assertThat(page.page()).extracting(row -> row.session().author()).containsExactly(author);
        assertThat(page.live()).isNotEmpty();
        assertThat(page.hostCounts()).containsEntry(host, 1);
        assertThat(page.matchingCount()).isEqualTo(1);
        assertThat(page.grantedCount()).isPositive();
        assertThat(page.projectNames()).containsKey(s.projectId());
        assertThat(page.choice().selected()).isNotNull();
        assertThat(page.sessions()).extracting(LedgerSession::author).contains(author);
        Access selected = screens.page(new Narrowing(null, host, null, null, null, null, 10, null, author));
        assertThat(selected.selected()).get().extracting(row -> row.session().author()).isEqualTo(author);
        assertThat(screens.page(new Narrowing(null, host + "x", null, null, null, null, 10, null, author)).selected())
                .as("a selected session the narrowing does not let through").isEmpty();
        // the project is an ID; a text that is no ID is matched against the project names, as earlier links asked
        assertThat(screens.page(narrowing(null, host, s.projectId())).matchingCount()).isEqualTo(1);
        assertThat(screens.page(narrowing(null, host, "no project has this name")).matchingCount()).isZero();
        // the scopes of the narrowing are the assignable tokens the page offers (Scope.assignable); a session granted the
        // bundle "issue" holds issue_create, and no task scope
        assertThat(screens.page(new Narrowing(host, null, null, List.of("issue_create"), null, null, 10, null, null))
                .matchingCount()).isEqualTo(1);
        assertThat(screens.page(narrowing("no-such-text", null, null)).matchingCount()).isZero();
        assertThat(screens.page(narrowing(null, host + "x", null)).matchingCount()).isZero();
        assertThat(screens.page(new Narrowing(null, host, null, List.of("task_create"), null, null, 10, null, null))
                .matchingCount()).isZero();
        assertThat(screens.page(new Narrowing(null, host, null, List.of(), null, null, 10, null, null)).matchingCount())
                .isEqualTo(1);
        assertThat(screens.page(new Narrowing(null, host, null, null, org.veridger.application.admin.SessionListStatus.NONE, null, 10, null, null))
                .matchingCount()).isZero();
        screens.rename(author, "Console seven again", Shown.of("Console seven"), mine, TestOwners.OWNER, renamed);
        assertThat(renamed.read().sessions()).extracting(LedgerSession::alias).contains("Console seven again");
        Expect.refused(() -> screens.rename(author, "  ", Shown.of("Console seven again"), mine, TestOwners.OWNER, refused), "session_alias",
                ValidationReason.REQUIRED);
        assertThat(refused.read().sessions()).extracting(LedgerSession::author).contains(author);
        SyncResult result = screens.sync(new SyncCommand(author, s.projectId(), List.of("issue_create", "task_create"), null, null,
                s.shownGrants(author)), mine, TestOwners.OWNER, synced);
        assertThat(result.added()).isPositive();
        assertThat(result.revoked()).isZero();
        assertThat(synced.read().sessions()).extracting(LedgerSession::author).contains(author);
        assertThat(screens.page(mine).live()).hasSizeGreaterThan(1);
        screens.revoke(new RevokeCommand(author, s.projectId(), "task_create"), mine, TestOwners.OWNER, revoked);
        assertThat(revoked.read().sessions()).extracting(LedgerSession::author).contains(author);
        assertThat(screens.page(mine).live()).hasSize(1);
        long number = screens.page(mine).page().getFirst().session().number();
        assertThatThrownBy(() -> screens.deleteSession(author, number, "Console seven", mine, TestOwners.OWNER,
                unconfirmed)).satisfies(refusal("confirmName", ValidationReason.MUST_MATCH, "Console seven again"));
        assertThat(screens.page(mine).matchingCount()).as("a name that is not the name of the session deletes nothing")
                .isEqualTo(1);
        screens.deleteSession(author, number, " Console seven again ", mine, TestOwners.OWNER, deleted);
        assertThat(deleted.read().page()).extracting(row -> row.session().author()).doesNotContain(author);
        assertThat(screens.page(mine).matchingCount()).isZero();
    }

    private static Narrowing narrowing(@Nullable String q, @Nullable String host, @Nullable String project) {
        return new Narrowing(q, host, project, null, null, null, 10, null, null);
    }
}
