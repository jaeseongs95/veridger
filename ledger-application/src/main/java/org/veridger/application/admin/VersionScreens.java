// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.veridger.application.admin.ChoiceLists.ProjectChoice;
import org.veridger.application.admin.ProjectVersionService.ItemForm;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The version screens of the console: the versions of a project (adding and changing one) and the workspace of one version
 * (the items of one kind that it holds, creating an item in it, and attaching or detaching one). A refusal shows the screen
 * again with the form as it was typed.
 */
@Service
@Transactional
public class VersionScreens {

    /** The kinds of item a version holds, in the order of the tabs of the workspace. */
    public static final List<HistoryEntity> KINDS = List.of(
        HistoryEntity.SPEC, HistoryEntity.ISSUE, HistoryEntity.TASK, HistoryEntity.CRITERION);

    private static final int PAGE_SIZE = 25;

    private final ChoiceLists choices;
    private final ProjectVersionService versions;

    public VersionScreens(ChoiceLists choices, ProjectVersionService versions) {
        this.choices = choices;
        this.versions = versions;
    }

    /** The versions of the project asked for, or of the first project when none is asked for. */
    @Transactional(readOnly = true)
    public PageModel page(String requested) {
        return PageModel.of(pageModel(requested));
    }

    /** Adds a version; {@code failure} gets the page with the add form as it was typed. */
    public void add(String project, String name, String description, Object input, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, "addForm", input)));
        versions.add(project, name, description);
    }

    /** Changes the name and the description of a version; {@code failure} gets the page with the edit form. */
    public void update(String project, String originalName, String name, String description, Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(pageModel(project, "editForm", input)));
        versions.update(project, originalName, name, description);
    }

    /** The workspace of a version: the page of the items of {@code kind} after the item {@code after}. */
    @Transactional(readOnly = true)
    public PageModel workspace(String project, String versionId, HistoryEntity kind, String after) {
        return PageModel.of(workspaceModel(project, versionId, kind, after));
    }

    /** Creates an item of {@code kind} in the version as the owner; {@code failure} gets the workspace with the form. */
    public void createItem(OwnerIdentity owner, String project, String versionId, HistoryEntity kind, ItemForm form,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, Object> model = workspaceModel(project, versionId, kind, null);
            model.put("form", form);
            model.put("creating", true);
            return PageModel.of(model);
        });
        versions.createItem(owner, project, versionId, kind, form);
    }

    /** Attaches the item to the version, or detaches it ({@code remove}); {@code failure} gets the workspace naming the item. */
    public void changeItemLink(String project, String versionId, HistoryEntity kind, String itemId, boolean remove,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, Object> model = workspaceModel(project, versionId, kind, null);
            model.put("itemId", itemId);
            return PageModel.of(model);
        });
        versions.changeItemLink(project, versionId, kind, itemId, !remove);
    }

    private Map<String, Object> pageModel(String requested) {
        ProjectChoice choice = choices.project(requested);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("choice", choice);
        if (choice.selected() != null) {
            model.put("versions", versions.list(choice.selected()));
        }
        return model;
    }

    private Map<String, Object> pageModel(String requested, String formKey, Object form) {
        Map<String, Object> model = pageModel(requested);
        model.put(formKey, form);
        return model;
    }

    private Map<String, Object> workspaceModel(String project, String versionId, HistoryEntity kind, String after) {
        var result = versions.items(project, versionId, kind, after, PAGE_SIZE);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("project", project);
        model.put("projectName", choices.projectName(project));
        model.put("workspace", result);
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
}
