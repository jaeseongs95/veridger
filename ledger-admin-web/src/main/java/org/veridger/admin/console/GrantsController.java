// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.database.repository.SessionFilter;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The session-centric access control console ({@code /grants}): grants, per-project scope synchronization, and
 * revocations by session author ({@code <vendor>:<session_id>}).
 *
 * <p>Every state-changing endpoint requires an authenticated owner session (plus Spring Security CSRF protection) and
 * records the signed-in owner in {@code owner_audit}. No per-session public key or bearer token registration is
 * required before granting access.
 */
@Controller
public class GrantsController {

    /** Issues project grants using split host/sessionId UI fields or a combined {@code <host>:<session_id>} author. */
    public record AuthorGrantForm(String author, String host, String customHost, String sessionId, String project,
            List<String> scopes, String expiresAt, String note, String alias) {

        public String resolvedAuthor() {
            return SessionAuthorInput.resolve(host, customHost, sessionId, author);
        }

        public SessionAuthorInput.Split split(List<String> knownHosts) {
            if (sessionId != null && !sessionId.isBlank() && host != null && !host.isBlank()) {
                return new SessionAuthorInput.Split(host, customHost == null ? "" : customHost, sessionId);
            }
            if (author != null && !author.isBlank()) {
                return SessionAuthorInput.split(author, knownHosts);
            }
            if (sessionId != null && !sessionId.isBlank()) {
                return new SessionAuthorInput.Split(SessionAuthorInput.defaultHost(knownHosts),
                        customHost == null ? "" : customHost, sessionId);
            }
            return SessionAuthorInput.split(author, knownHosts);
        }
    }

    /** Revokes project grants using split host/sessionId UI fields or a combined {@code <host>:<session_id>} author. */
    public record RevokeForm(String author, String host, String customHost, String sessionId, String project,
            String scope) {

        public String resolvedAuthor() {
            return SessionAuthorInput.resolve(host, customHost, sessionId, author);
        }

        public SessionAuthorInput.Split split(List<String> knownHosts) {
            if (sessionId != null && !sessionId.isBlank() && host != null && !host.isBlank()) {
                return new SessionAuthorInput.Split(host, customHost == null ? "" : customHost, sessionId);
            }
            if (author != null && !author.isBlank()) {
                return SessionAuthorInput.split(author, knownHosts);
            }
            if (sessionId != null && !sessionId.isBlank()) {
                return new SessionAuthorInput.Split(SessionAuthorInput.defaultHost(knownHosts),
                        customHost == null ? "" : customHost, sessionId);
            }
            return SessionAuthorInput.split(author, knownHosts);
        }
    }

    /** Synchronizes the active scopes of one author on one project in a single transaction. */
    public record SyncForm(String author, String project, List<String> scopes, String expiresAt, String note) {
    }

    public record AliasForm(String author, String alias) {
    }

    /**
     * The narrowing and the page of the list, as request parameters: {@code q} (text of the session ID or of the alias),
     * {@code host}, {@code project} (text of the project name), {@code scope} (permission tokens, any of them), and
     * {@code limit}, {@code cursor} and {@code back} (the page, see {@link Paging}). Blank values are absent.
     */
    public record GrantsFilter(String q, String host, String project, List<String> scope, Integer limit, String cursor,
            String back) {

        /** The list without a narrowing, on its first page. */
        static final GrantsFilter NONE = new GrantsFilter(null, null, null, null, null, null, null);

        /** The permission tokens asked for, whether they came as repeated parameters or as one comma-separated value. */
        public List<String> scopeTokens() {
            return scope == null ? List.of() : scope.stream().flatMap(value -> Arrays.stream(value.split(",")))
                    .map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
        }

        /** The narrowing of the sessions; the project text is matched against the project names. */
        SessionFilter query(Map<String, String> projectNames) {
            List<String> projects = null;
            if (project != null) {
                String wanted = project.toLowerCase(Locale.ROOT);
                projects = projectNames.entrySet().stream()
                        .filter(entry -> entry.getValue().toLowerCase(Locale.ROOT).contains(wanted))
                        .map(Map.Entry::getKey).toList();
            }
            return new SessionFilter(q, host, projects, grantScopes(scopeTokens()));
        }

        /** The narrowing as the parameters of the links to the other pages. */
        Map<String, String> parameters() {
            Map<String, String> parameters = new LinkedHashMap<>();
            parameters.put("q", q);
            parameters.put("host", host);
            parameters.put("project", project);
            parameters.put("scope", String.join(",", scopeTokens()));
            return parameters;
        }

        /** The stored names of the scopes a grant holds for the tokens: a token is held by its own grant or by its bundle. */
        private static List<String> grantScopes(List<String> tokens) {
            Set<String> names = new LinkedHashSet<>();
            for (Scope candidate : Scope.assignable()) {
                if (tokens.contains(candidate.token())) {
                    names.add(candidate.name());
                    if (candidate.bundledScope() != null) {
                        names.add(candidate.bundledScope().name());
                    }
                }
            }
            return names.isEmpty() ? null : List.copyOf(names);
        }
    }

    private final GrantService grants;
    private final SessionAliasService aliases;
    private final SessionNames sessionNames;
    private final Choices choices;
    private final GrantsUiProperties uiProperties;

    public GrantsController(GrantService grants, SessionAliasService aliases, SessionNames sessionNames, Choices choices,
            GrantsUiProperties uiProperties) {
        this.grants = grants;
        this.aliases = aliases;
        this.sessionNames = sessionNames;
        this.choices = choices;
        this.uiProperties = uiProperties;
    }

    @GetMapping("/grants")
    String page(@ModelAttribute("filter") GrantsFilter filter, Model model) {
        populateCommon(model.asMap(), filter, Stream.empty());
        return "grants";
    }

    @PostMapping("/grants/author")
    String grantAuthor(@ModelAttribute AuthorGrantForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        AdminHttpExceptionAdvice.recoverHtml(request, "grants", () -> recoveryModel("authorGrantForm", form, form.resolvedAuthor()));
        aliases.grant(new GrantCommand(form.resolvedAuthor(), form.project(), form.scopes(), form.expiresAt(), form.note()),
                form.alias(), actor);
        flash.addFlashAttribute("flashKey", "flash.grantIssued");
        return "redirect:/grants";
    }

    @PostMapping("/grants/alias")
    String rename(@ModelAttribute AliasForm form, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        AdminHttpExceptionAdvice.recoverHtml(request, "grants", () -> recoveryModel("aliasForm", form, form.author()));
        aliases.rename(form.author(), form.alias(), actor);
        flash.addFlashAttribute("flashKey", "flash.sessionAliasSaved");
        return "redirect:/grants";
    }

    @PostMapping("/grants/sync")
    String sync(@ModelAttribute SyncForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        AdminHttpExceptionAdvice.recoverHtml(request, "grants", () -> recoveryModel("syncForm", form, form.author()));
        SyncResult result = grants.syncProjectScopes(
                new SyncCommand(form.author(), form.project(), form.scopes(), form.expiresAt(), form.note()), actor);
        if (result.added() == 0 && result.revoked() == 0) {
            flash.addFlashAttribute("flashKey", "flash.grantUnchanged");
        } else {
            flash.addFlashAttribute("flashKey", "flash.grantSynced");
        }
        return "redirect:/grants";
    }

    @PostMapping("/grants/revoke")
    String revoke(@ModelAttribute RevokeForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        AdminHttpExceptionAdvice.recoverHtml(request, "grants", () -> recoveryModel("revokeGrantForm", form, form.resolvedAuthor()));
        grants.revoke(new RevokeCommand(form.resolvedAuthor(), form.project(), form.scope()), actor);
        flash.addFlashAttribute("flashKey", "flash.grantRevoked");
        return "redirect:/grants";
    }

    public record DeleteSessionForm(String author, long sessionNo) {
    }

    @PostMapping("/grants/session/delete")
    String deleteSession(@ModelAttribute DeleteSessionForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        AdminHttpExceptionAdvice.recoverHtml(request, "grants", () -> recoveryModel("deleteSessionForm", form, form.author()));
        grants.deleteSession(form.author(), form.sessionNo(), actor);
        flash.addFlashAttribute("flashKey", "flash.sessionDeleted");
        return "redirect:/grants";
    }

    private Map<String, Object> recoveryModel(String formKey, Object formValue, String formAuthor) {
        Map<String, Object> model = new LinkedHashMap<>();
        populateCommon(model, GrantsFilter.NONE, Stream.ofNullable(formAuthor));
        model.put(formKey, formValue);
        return model;
    }

    /**
     * Puts one page of the sessions and what the page shows beside it into the model. The sessions and their grants of the page
     * are read by key; the counts of the whole list come from aggregates, so the cost does not grow with the number of sessions
     * but with the page. {@code formAuthors} are the sessions a form that is shown again names, for their display names.
     */
    private void populateCommon(Map<String, Object> target, GrantsFilter filter, Stream<String> formAuthors) {
        Choices.ProjectChoice choice = choices.project(null);
        Map<String, String> projectNames = Choices.projectNames(choice.projects());
        SessionFilter query = filter.query(projectNames);
        GrantService.SessionPage page = grants.sessionPage(query, filter.cursor(), Paging.limitOf(filter.limit()));
        List<String> authors = page.sessions().stream().map(LedgerSession::author).toList();
        sessionNames.loadFor(Stream.concat(authors.stream(), formAuthors));
        List<SessionAccessView.SessionCard> sessions = SessionAccessView.build(grants.liveOf(authors),
                List.copyOf(projectNames.keySet()), authors);
        Map<String, Integer> hosts = grants.sessionCountsByHost();

        target.put("filter", filter);
        target.put("paging", Paging.of("/grants", filter.parameters(), filter.limit(), filter.cursor(), filter.back(),
                page.nextCursor()));
        target.put("sessionTotal", hosts.values().stream().mapToInt(Integer::intValue).sum());
        target.put("matchingCount", grants.countSessions(query));
        target.put("activeScopeCount", grants.activeScopeCount());
        target.put("sessions", sessions);
        target.put("knownAuthors", SessionAccessView.knownAuthors(sessions));
        target.put("knownHosts", uiProperties.knownHosts());
        target.put("filterHosts", List.copyOf(hosts.keySet()));
        target.put("projectNames", projectNames);
        target.put("choice", choice);
        target.put("scopes", Scope.assignable());
        target.put("scopeGroups", List.of("issue", "spec", "task", "criterion", "deliverable", "version"));
    }
}
