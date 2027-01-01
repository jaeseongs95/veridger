// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.domain.value.ProjectId;

/**
 * {@link ReadGate}-enforcing MCP facade for catalog, list, test-case, and work-rule reads. Each MCP tool adapter
 * invokes a single method here in one read-only transaction.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class McpCatalogReadService {

    private final ReadGate readGate;
    private final CatalogService catalog;
    private final ListService lists;
    private final TestReadService tests;
    private final WorkRuleReadService rules;

    public CatalogService.ProjectCatalog projectCatalog(@Nullable String actor, CatalogService.ProjectsQuery query,
            @Nullable Boolean includeMilestones, @Nullable Boolean includeInactive,
            @Nullable Boolean includeAttributeDefs) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return catalog.projectCatalog(query, includeMilestones, includeInactive, includeAttributeDefs,
                session.allowedProjects());
    }

    public CatalogService.CodesWithStates codes(@Nullable String actor, CatalogService.CodesQuery query) {
        readGate.openAnyRead(actor);
        return catalog.codesWithStates(query);
    }

    public Page<ListService.IssueItem> issues(@Nullable String actor, ListService.IssuesQuery query) {
        ReadGate.ReadSession session = readGate.openProjectRead(actor, query.project());
        return lists.issues(query, readGate.allowedProjectsOf(session.author()));
    }

    public Page<ListService.SpecItem> specs(@Nullable String actor, ListService.SpecsQuery query) {
        readGate.openProjectRead(actor, query.project());
        return lists.specs(query);
    }

    public Page<ListService.TaskItem> tasks(@Nullable String actor, ListService.TasksQuery query) {
        readGate.openProjectRead(actor, query.project());
        return lists.tasks(query);
    }

    public TestReadService.View tests(@Nullable String actor, TestReadService.Query query) {
        ReadGate.ReadSession session = readGate.openProjectRead(actor, query.project());
        Set<String> readable = readGate.allowedProjectsOf(session.author()).stream().map(ProjectId::value)
                .collect(Collectors.toUnmodifiableSet());
        return tests.read(query, readable);
    }

    public WorkRuleModels.RulesSnapshot rules(@Nullable String actor, String project, @Nullable String phase,
            @Nullable String role, @Nullable Boolean includeText, @Nullable Long sinceRev, @Nullable String format,
            @Nullable String lang) {
        readGate.openProjectRead(actor, project);
        return rules.readRules(project, phase, role, includeText, sinceRev, format, lang);
    }

    public String renderRulesMarkdown(@Nullable String actor, String project, @Nullable String lang) {
        readGate.openProjectRead(actor, project);
        return rules.renderMarkdown(project, lang);
    }
}
