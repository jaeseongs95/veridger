// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.CodesQuery;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Component;

/**
 * The lists the pages and the filter forms of the console offer whole: the projects, the codes of every group, the active codes
 * of a group, the versions of a project. The services page them (at most {@link #ALL} rows a page), so each list follows the
 * cursors to the last page: a list that stopped at the first page would drop the rest without a word. The screen services of
 * the console build their pages from these lists; the templates read the display name of a project from this bean (the bean is
 * named {@code choices}).
 */
@Component("choices")
public class ChoiceLists {

    /** The most rows one page of a list asks for. */
    public static final int ALL = 1000;

    private final CatalogService catalog;
    private final MilestoneService milestones;

    public ChoiceLists(CatalogService catalog, MilestoneService milestones) {
        this.catalog = catalog;
        this.milestones = milestones;
    }

    /** The projects, and the one the page works on: the one asked for, else the first (absent when there is none). */
    public record ProjectChoice(List<ProjectView> projects, String selected, ProjectView selectedProject,
            boolean hasInactiveProjects) {

        /** Backward-compatible view over an already-filtered project list. */
        public ProjectChoice(List<ProjectView> projects, String selected) {
            this(projects, selected, findById(projects, selected), false);
        }

        public boolean listed() {
            return projects.stream().anyMatch(project -> Objects.equals(project.id(), selected));
        }

        public boolean selectedInactive() {
            return selectedProject != null && !selectedProject.active();
        }

        public String selectedLabel() {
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

    /** Active projects only, with the requested project (even if inactive for direct links) or the first active selected. */
    public ProjectChoice project(String requested) {
        return activeOf(projects(), requested);
    }

    /** Every project, active first then inactive, preserving catalog order within each group. */
    public List<ProjectView> orderedProjects() {
        List<ProjectView> all = projects();
        List<ProjectView> ordered = new ArrayList<>(all.size());
        all.stream().filter(ProjectView::active).forEach(ordered::add);
        all.stream().filter(project -> !project.active()).forEach(ordered::add);
        return List.copyOf(ordered);
    }

    /** Builds a {@link ProjectChoice} of active projects from {@code projects}, keeping {@code requested} when non-blank. */
    public static ProjectChoice activeOf(List<ProjectView> projects, String requested) {
        List<ProjectView> active = projects.stream().filter(ProjectView::active).toList();
        boolean hasInactive = active.size() < projects.size();
        String selected = requested != null && !requested.isBlank() ? requested
                : active.isEmpty() ? null : active.getFirst().id();
        ProjectView selectedProject = selected == null ? null : findById(projects, selected);
        return new ProjectChoice(active, selected, selectedProject, hasInactive);
    }

    private static ProjectView findById(List<ProjectView> projects, String id) {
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
        return all(cursor -> catalog.projects(new ProjectsQuery(ALL, cursor)));
    }

    /** The milestones of the project as a filter; {@code selected} is the milestone asked for, if any. */
    public MilestoneFilter milestoneFilter(String project, String selected) {
        List<String> names = project != null && !project.isBlank() ? milestoneNames(project) : List.<String>of();
        return new MilestoneFilter(names, selected == null || selected.isBlank() || names.contains(selected));
    }

    public List<String> milestoneNames(String project) {
        return milestones.list(project, true).stream().map(MilestoneService.Milestone::name).toList();
    }

    /** The milestone names of each of the items (by id) of one kind in a project. */
    public Map<String, List<String>> itemMilestones(String project, HistoryEntity kind, List<String> ids) {
        return milestones.namesForItems(project, kind, ids);
    }

    /** The display name for a detail page linked to a single project. */
    public String projectName(String id) {
        return catalog.projectName(ProjectId.of(id));
    }

    /** The active codes of a group. */
    public List<CodeView> codes(CodeGroup group) {
        return all(cursor -> catalog.codes(new CodesQuery(group.name(), false, ALL, cursor)));
    }

    /** Every code of every group, the retired ones too. */
    public List<CodeView> allCodes() {
        return all(cursor -> catalog.codes(new CodesQuery(null, true, ALL, cursor)));
    }

    /** The items of every page of a list, from the first to the page that has no next cursor. */
    private static <T> List<T> all(Function<String, Page<T>> pages) {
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
