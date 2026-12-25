// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.admin.console.SessionAccessView.SessionCard;
import org.veridger.application.admin.GrantScreens.Access;
import org.veridger.application.admin.ListedSession;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.application.admin.Shown;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;

/**
 * The model of the access page ({@code /grants}), made from what the access screen answers: the summary of the whole list, the
 * rows of the page with the selected one marked, the detail of the selected session, the paging and the choices of the
 * filters. The page that is shown again after a refusal is the page the form was sent from, with the form as it was typed. This
 * class calls no service.
 */
@Component
@RequiredArgsConstructor
public class GrantPages {

    /** The id of the heading of the list, where the keyboard focus goes after a session is deleted. */
    static final String LIST_HEADING = "sessions-directory-title";

    /** The id of the heading of the detail panel, where the keyboard focus goes after a revocation. */
    static final String DETAIL_HEADING = "session-detail-title";

    /** The id of the button that renames the selected session, where the keyboard focus goes after a rename. */
    static final String ALIAS_BUTTON = "session-alias-edit";

    /** The id of the button that opens the permission presets manager modal. */
    static final String PRESETS_BUTTON = "grants-manage-presets";

    /** The id of the button that edits the permissions of a project of the selected session. */
    static String editButton(@Nullable String project) {
        return "edit-scopes-" + project;
    }

    /**
     * One row of the list.
     *
     * @param author         the session author
     * @param alias          its alias, or null
     * @param lastUsedAt     the latest use of a grant of the session, or null
     * @param earliestExpiry the earliest end of a live grant, or null
     * @param card           the live grants of the session
     * @param selected       whether it is the selected session
     * @param href           the address of the list with this session selected
     */
    public record SessionRow(String author, @Nullable String alias, @Nullable Instant lastUsedAt,
            @Nullable Instant earliestExpiry, SessionCard card,
            boolean selected, String href) {

        public String label() {
            return alias == null ? author : alias;
        }
    }

    /**
     * The selected session.
     *
     * @param session        its latest generation
     * @param lastUsedAt     the latest use of one of its grants, or null
     * @param earliestExpiry the earliest end of one of its live grants, or null
     * @param card           its live grants by project
     */
    public record SessionDetail(LedgerSession session, @Nullable Instant lastUsedAt, @Nullable Instant earliestExpiry,
            SessionCard card) {

        public String label() {
            String alias = session.alias();
            return alias == null ? session.author() : alias;
        }

        /** The {@link Shown} of its alias, for the forms that change it. */
        public String shownAlias() {
            return Shown.of(session.alias());
        }
    }

    private final GrantsUiProperties uiProperties;

    /** The page of the sessions that {@code filter} narrows. */
    PageModel page(GrantsFilter filter, Access access) {
        return new PageModel(model(filter, access), access.sessions());
    }

    /** The page the form was sent from, with the form (under the name {@code formKey} of the template) as it was typed. */
    PageModel recovery(GrantsFilter shown, String formKey, Object form, Access access) {
        Map<String, @Nullable Object> model = model(shown, access);
        model.put(formKey, form);
        return new PageModel(model, access.sessions());
    }

    private Map<String, @Nullable Object> model(GrantsFilter filter, Access access) {
        List<String> authors = new ArrayList<>(access.page().stream().map(row -> row.session().author()).toList());
        Optional<ListedSession> selected = access.selected();
        selected.map(row -> row.session().author()).filter(author -> !authors.contains(author)).ifPresent(authors::add);
        List<String> activeProjectIds = access.choice().projects().stream().map(ProjectView::id).toList();
        Map<String, SessionCard> cards = new LinkedHashMap<>();
        SessionAccessView.build(access.live(), activeProjectIds, authors).forEach(card -> cards.put(card.author(), card));
        List<SessionRow> rows = access.page().stream().map(row -> new SessionRow(row.session().author(),
                row.session().alias(), row.lastUsedAt(), row.earliestExpiry(), cards.get(row.session().author()),
                selected.filter(chosen -> Objects.equals(chosen.session().author(), row.session().author())).isPresent(),
                filter.selecting(row.session().author()).href())).toList();
        int sessionTotal = access.hostCounts().values().stream().mapToInt(Integer::intValue).sum();

        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("filter", filter);
        model.put("paging", Paging.of(GrantsFilter.PATH, filter.parameters(), filter.limit(), filter.cursor(),
                filter.back(), access.nextCursor()));
        model.put("returnTo", filter.href());
        model.put("listHref", filter.selecting(null).href());
        model.put("resetHref", GrantsFilter.NONE.href());
        model.put("sessionTotal", sessionTotal);
        model.put("grantedCount", access.grantedCount());
        model.put("noneCount", sessionTotal - access.grantedCount());
        model.put("grantedHref", filter.allWithStatus(SessionListStatus.GRANTED).href());
        model.put("noneHref", filter.allWithStatus(SessionListStatus.NONE).href());
        model.put("matchingCount", access.matchingCount());
        model.put("rows", rows);
        model.put("selectionRequested", filter.selected() != null);
        // the page shows the detail only when a session is selected and the narrowing lets it through
        model.put("sessionDetail", null);
        selected.ifPresent(chosen -> model.put("sessionDetail", new SessionDetail(chosen.session(), chosen.lastUsedAt(),
                chosen.earliestExpiry(), cards.get(chosen.session().author()))));
        model.put("knownHosts", uiProperties.knownHosts());
        model.put("filterHosts", List.copyOf(access.hostCounts().keySet()));
        model.put("projectNames", access.projectNames());
        model.put("choice", access.choice());
        model.put("filterProjects", access.allProjects());
        model.put("scopes", Scope.assignable());
        model.put("scopeGroups", SessionAccessView.GROUPS);
        model.put("providedPresets", List.of(ProvidedPreset.values()));
        model.put("presets", access.presets());
        model.put("presetLimit", GrantPreset.MAX_PRESETS);
        model.put("statuses", List.of(SessionListStatus.values()));
        model.put("sorts", List.of(SessionListSort.values()));
        model.put("sizes", Paging.SIZES);
        model.put("noAliasShown", Shown.of((@Nullable Object) null));
        return model;
    }
}
