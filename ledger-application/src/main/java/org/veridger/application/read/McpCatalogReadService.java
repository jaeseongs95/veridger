// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.application.workrule.WorkRuleReadService;

/**
 * {@link ReadGate}-enforcing MCP facade for catalog, list, test-case, and work-rule reads. Each MCP tool adapter
 * invokes a single method here in one read-only transaction.
 */
@Service
@Transactional(readOnly = true)
public class McpCatalogReadService {

    private final ReadGate readGate;
    private final CatalogService catalog;
    private final ListService lists;
    private final TestReadService tests;
    private final WorkRuleReadService rules;

    public McpCatalogReadService(ReadGate readGate, CatalogService catalog, ListService lists,
            TestReadService tests, WorkRuleReadService rules) {
        this.readGate = readGate;
        this.catalog = catalog;
        this.lists = lists;
        this.tests = tests;
        this.rules = rules;
    }

    public CatalogService.ProjectCatalog projectCatalog(String actor, CatalogService.ProjectsQuery query,
            @Nullable Boolean includeMilestones, @Nullable Boolean includeInactive,
            @Nullable Boolean includeAttributeDefs) {
        ReadGate.ReadSession session = readGate.openProjectsRead(actor, query.project());
        return catalog.projectCatalog(query, includeMilestones, includeInactive, includeAttributeDefs,
                session.allowedProjects());
    }

    public Page<CatalogService.CodeView> codes(String actor, CatalogService.CodesQuery query) {
        readGate.openAnyRead(actor);
        return catalog.codes(query);
    }

    public Page<ListService.IssueItem> issues(String actor, ListService.IssuesQuery query) {
        ReadGate.ReadSession session = readGate.openProjectRead(actor, query.project());
        return lists.issues(query, readGate.allowedProjectsOf(session.author()));
    }

    public Page<ListService.SpecItem> specs(String actor, ListService.SpecsQuery query) {
        readGate.openProjectRead(actor, query.project());
        return lists.specs(query);
    }

    public Page<ListService.TaskItem> tasks(String actor, ListService.TasksQuery query) {
        readGate.openProjectRead(actor, query.project());
        return lists.tasks(query);
    }

    public Page<ListService.CriterionItem> criteria(String actor, ListService.CriteriaQuery query) {
        readGate.openProjectRead(actor, query.project());
        return lists.criteria(query);
    }

    public TestReadService.View tests(String actor, TestReadService.Query query) {
        readGate.openProjectRead(actor, query.project());
        return tests.read(query);
    }

    public WorkRuleModels.RulesSnapshot rules(String actor, String project, @Nullable String phase,
            @Nullable String role, @Nullable Boolean includeText, @Nullable Long sinceRev, @Nullable String format,
            @Nullable String lang) {
        readGate.openProjectRead(actor, project);
        return rules.readRules(project, phase, role, includeText, sinceRev, format, lang, null);
    }

    public String renderRulesMarkdown(@Nullable String actor, String project, @Nullable String lang) {
        readGate.openProjectRead(actor, project);
        return rules.renderMarkdown(project, lang);
    }
}
