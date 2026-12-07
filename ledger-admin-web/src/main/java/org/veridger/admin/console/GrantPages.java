// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.veridger.admin.console.GrantsController.GrantsFilter;
import org.veridger.application.admin.GrantScreens.Access;
import org.veridger.application.admin.PageModel;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.Scope;
import org.springframework.stereotype.Component;

/**
 * The model of the access page ({@code /grants}), made from what the access screen answers: the cards of the sessions with
 * their grants, the paging, the lists the filters offer and the counts of the whole list. The page that is shown again after a
 * refusal is the first page without a narrowing, with the form as it was typed. This class calls no service.
 */
@Component
public class GrantPages {

    private final GrantsUiProperties uiProperties;

    public GrantPages(GrantsUiProperties uiProperties) {
        this.uiProperties = uiProperties;
    }

    /** The page of the sessions that {@code filter} narrows. */
    PageModel page(GrantsFilter filter, Access access) {
        return new PageModel(model(filter, access), access.sessions());
    }

    /** The first page, with the form (under the name {@code formKey} of the template) as it was typed. */
    PageModel recovery(String formKey, Object form, Access access) {
        Map<String, Object> model = model(GrantsFilter.NONE, access);
        model.put(formKey, form);
        return new PageModel(model, access.sessions());
    }

    private Map<String, Object> model(GrantsFilter filter, Access access) {
        List<String> authors = access.page().sessions().stream().map(LedgerSession::author).toList();
        List<String> activeProjectIds = access.choice().projects().stream().map(ProjectView::id).toList();
        List<SessionAccessView.SessionCard> sessions = SessionAccessView.build(access.live(),
                activeProjectIds, authors);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("filter", filter);
        model.put("paging", Paging.of("/grants", filter.parameters(), filter.limit(), filter.cursor(), filter.back(),
                access.page().nextCursor()));
        model.put("sessionTotal", access.hostCounts().values().stream().mapToInt(Integer::intValue).sum());
        model.put("matchingCount", access.matchingCount());
        model.put("activeScopeCount", access.activeScopeCount());
        model.put("sessions", sessions);
        model.put("knownAuthors", SessionAccessView.knownAuthors(sessions));
        model.put("knownHosts", uiProperties.knownHosts());
        model.put("filterHosts", List.copyOf(access.hostCounts().keySet()));
        model.put("projectNames", access.projectNames());
        model.put("choice", access.choice());
        model.put("revokeProjects", access.allProjects());
        model.put("scopes", Scope.assignable());
        model.put("scopeGroups", List.of("issue", "spec", "task", "criterion", "deliverable", "milestone", "adr"));
        return model;
    }
}
