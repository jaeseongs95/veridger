// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.CodesQuery;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;

/**
 * The lists the pages and the filter forms of the console offer whole: the projects, the codes of every group, the active codes
 * of a group, the versions of a project. The services page them (at most {@link #ALL} rows a page), so each list follows the
 * cursors to the last page: a list that stopped at the first page would drop the rest without a word. The screen services of
 * the console build their pages from these lists.
 */
@Component
@RequiredArgsConstructor
public class ChoiceLists {

    /** The most rows one page of a list asks for. */
    public static final int ALL = 1000;

    private final CatalogService catalog;
    private final MilestoneService milestones;

    /** The projects, and the one the page works on: the one asked for, else the first (absent when there is none). */
    public record ProjectChoice(List<ProjectView> projects, @Nullable String selected,
            @Nullable ProjectView selectedProject, boolean hasInactiveProjects) {

        /** Backward-compatible view over an already-filtered project list. */
        public static ProjectChoice of(List<ProjectView> projects, @Nullable String selected) {
            return new ProjectChoice(projects, selected, findById(projects, selected), false);
        }

        public boolean listed() {
            return projects.stream().anyMatch(project -> Objects.equals(project.id(), selected));
        }

        public boolean selectedInactive() {
            return selectedProject != null && !selectedProject.active();
        }

        public @Nullable String selectedLabel() {
            return selectedProject != null ? selectedProject.displayName() : selected;
        }
    }

    /**
     * The milestones a list page offers as a filter and whether the milestone asked for is among them.
     *
     * @param options the names of the milestones of the project
     * @param listed whether the selected milestone is none or one of the options
     */
    public record MilestoneFilter(List<String> options, boolean listed) {
    }

    /**
     * The project a page works on and the milestone asked for, each absent when there is none, and whether the project has that
     * milestone (true when none is asked for).
     */
    record ProjectMilestone(@Nullable String project, @Nullable String milestone, boolean listed) {
    }

    /**
     * Puts into the model of a page the choice of the project, the milestone asked for and the milestones of the chosen project,
     * for a page that works on one milestone of a project.
     */
    ProjectMilestone projectAndMilestone(Map<String, @Nullable Object> model, @Nullable String requestedProject,
            @Nullable String requestedMilestone) {
        ProjectChoice choice = project(requestedProject);
        model.put("choice", choice);
        String project = choice.selected();
        String milestone = VisibleText.text("milestone", requestedMilestone, false, true);
        model.put("milestone", milestone);
        List<String> names = project == null ? List.of() : milestoneNamesNewestFirst(project);
        model.put("milestones", names);
        // a milestone the project does not have (a stale link, or one of the project chosen before) is said, not an error
        boolean listed = project == null || milestone == null || names.contains(milestone);
        model.put("milestoneListed", listed);
        return new ProjectMilestone(project, milestone, listed);
    }

    /** Active projects only, with the requested project (even if inactive for direct links) or the first active selected. */
    public ProjectChoice project(@Nullable String requested) {
        return activeOf(projects(), requested);
    }

    /** Every project: active default first, other active projects next, then inactive, preserving catalog order. */
    public List<ProjectView> orderedProjects() {
        return orderDefaultFirst(projects());
    }

    /** Orders {@code projects} with the active default first, other active projects next, then inactive. */
    public static List<ProjectView> orderDefaultFirst(List<ProjectView> projects) {
        List<ProjectView> ordered = new ArrayList<>(projects.size());
        projects.stream().filter(project -> project.active() && project.defaultProject()).forEach(ordered::add);
        projects.stream().filter(project -> project.active() && !project.defaultProject()).forEach(ordered::add);
        projects.stream().filter(project -> !project.active()).forEach(ordered::add);
        return List.copyOf(ordered);
    }

    /** Returns the active default project id, or {@code null} when no default project is configured. */
    public @Nullable String defaultProjectId() {
        for (ProjectView project : projects()) {
            if (project.active() && project.defaultProject()) {
                return project.id();
            }
        }
        return null;
    }

    /**
     * Builds a {@link ProjectChoice} of active projects from {@code projects} ordered with the active default project
     * first, keeping {@code requested} when non-blank, otherwise selecting the active default project if configured,
     * else the first active project.
     */
    public static ProjectChoice activeOf(List<ProjectView> projects, @Nullable String requested) {
        List<ProjectView> orderedActive = new ArrayList<>();
        projects.stream().filter(project -> project.active() && project.defaultProject()).forEach(orderedActive::add);
        projects.stream().filter(project -> project.active() && !project.defaultProject()).forEach(orderedActive::add);
        List<ProjectView> active = List.copyOf(orderedActive);
        boolean hasInactive = active.size() < projects.size();
        String fallback = active.isEmpty() ? null : active.getFirst().id();
        String selected = VisibleText.token(requested).isEmpty() ? fallback : requested;
        ProjectView selectedProject = selected == null ? null : findById(projects, selected);
        return new ProjectChoice(active, selected, selectedProject, hasInactive);
    }

    private static @Nullable ProjectView findById(List<ProjectView> projects, @Nullable String id) {
        if (id == null) {
            return null;
        }
        for (ProjectView project : projects) {
            if (Objects.equals(project.id(), id)) {
                return project;
            }
        }
        return null;
    }

    /** Every project. */
    public List<ProjectView> projects() {
        return all(cursor -> catalog.projects(ProjectsQuery.of(ALL, cursor)));
    }

    /** The milestones of the project as a filter; {@code selected} is the milestone asked for, if any. */
    public MilestoneFilter milestoneFilter(@Nullable String project, @Nullable String selected) {
        List<String> names = project == null || VisibleText.token(project).isEmpty() ? List.of() : milestoneNames(project);
        return new MilestoneFilter(names, VisibleText.token(selected).isEmpty() || names.contains(selected));
    }

    public List<String> milestoneNames(String project) {
        // a selector lists the names alphabetically, whatever the order of the project
        return milestones.list(project, true).stream().map(MilestoneService.Milestone::name).sorted().toList();
    }

    /** The names of the milestones of the project, the newest first. */
    List<String> milestoneNamesNewestFirst(String project) {
        return milestones.list(project, true).reversed().stream().map(MilestoneService.Milestone::name).toList();
    }

    /** The display name for a detail page linked to a single project. */
    public String projectName(String id) {
        return catalog.projectName(ProjectId.of(id));
    }

    /** Every project display name indexed by project id. */
    public Map<String, String> projectNamesById() {
        return catalog.projectNames();
    }

    public boolean projectExists(String id) {
        return catalog.projectExists(id);
    }

    /** Display names indexed by project id from an already-loaded project list. */
    public static Map<String, String> projectNamesById(List<ProjectView> projects) {
        Map<String, String> names = new LinkedHashMap<>();
        for (ProjectView project : projects) {
            names.put(project.id(), project.displayName());
        }
        return Map.copyOf(names);
    }

    /** Milestone names indexed by milestone id across the named projects (including closed/archived milestones). */
    public Map<String, String> milestoneNamesById(Collection<String> projectIds) {
        return milestones.namesByIdForProjects(projectIds, true);
    }

    /** The active codes of a group. */
    public List<CodeView> codes(CodeGroup group) {
        return all(cursor -> catalog.codes(new CodesQuery(group.name(), false, ALL, cursor)));
    }

    /** The active codes of every group, for a page that offers those of several. */
    public List<CodeView> activeCodes() {
        return all(cursor -> catalog.codes(new CodesQuery(null, false, ALL, cursor)));
    }

    /** The codes of one group among {@code codes}. */
    static List<CodeView> ofGroup(List<CodeView> codes, CodeGroup group) {
        return codes.stream().filter(code -> Objects.equals(group.name(), code.group())).toList();
    }

    /** Every code of every group, the retired ones too. */
    public List<CodeView> allCodes() {
        return all(cursor -> catalog.codes(new CodesQuery(null, true, ALL, cursor)));
    }

    /** The items of every page of a list, from the first to the page that has no next cursor. */
    private static <T> List<T> all(Function<@Nullable String, Page<T>> pages) {
        List<T> items = new ArrayList<>();
        String cursor = null;
        do {
            Page<T> page = pages.apply(cursor);
            items.addAll(page.items());
            cursor = page.truncated() ? page.nextCursor() : null;
        } while (cursor != null);
        return items;
    }
}
