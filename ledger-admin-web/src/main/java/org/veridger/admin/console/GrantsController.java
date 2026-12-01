// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.GrantScreens;
import org.veridger.application.admin.GrantScreens.Access;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.admin.GrantService.SyncResult;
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

        /** The narrowing and the page of the list, as the screen asks for them. */
        GrantScreens.Narrowing narrowing() {
            return new GrantScreens.Narrowing(q, host, project, scopeTokens(), Paging.limitOf(limit), cursor);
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
    }

    public record DeleteSessionForm(String author, long sessionNo) {
    }

    private final GrantScreens grants;
    private final GrantPages grantPages;
    private final Pages pages;

    public GrantsController(GrantScreens grants, GrantPages grantPages, Pages pages) {
        this.grants = grants;
        this.grantPages = grantPages;
        this.pages = pages;
    }

    @GetMapping("/grants")
    String page(@ModelAttribute("filter") GrantsFilter filter, Model model) {
        pages.fill(model, grantPages.page(filter, grants.page(filter.narrowing())));
        return "grants";
    }

    @PostMapping("/grants/author")
    String grantAuthor(@ModelAttribute AuthorGrantForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        grants.grant(new GrantCommand(form.resolvedAuthor(), form.project(), form.scopes(), form.expiresAt(),
                form.note()), form.alias(), actor, recovery(request, "authorGrantForm", form));
        flash.addFlashAttribute("flashKey", "flash.grantIssued");
        return "redirect:/grants";
    }

    @PostMapping("/grants/alias")
    String rename(@ModelAttribute AliasForm form, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        grants.rename(form.author(), form.alias(), actor, recovery(request, "aliasForm", form));
        flash.addFlashAttribute("flashKey", "flash.sessionAliasSaved");
        return "redirect:/grants";
    }

    @PostMapping("/grants/sync")
    String sync(@ModelAttribute SyncForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        SyncResult result = grants.sync(
                new SyncCommand(form.author(), form.project(), form.scopes(), form.expiresAt(), form.note()), actor,
                recovery(request, "syncForm", form));
        flash.addFlashAttribute("flashKey", FlashKeys.grantSync(result));
        return "redirect:/grants";
    }

    @PostMapping("/grants/revoke")
    String revoke(@ModelAttribute RevokeForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        grants.revoke(new RevokeCommand(form.resolvedAuthor(), form.project(), form.scope()), actor,
                recovery(request, "revokeGrantForm", form));
        flash.addFlashAttribute("flashKey", "flash.grantRevoked");
        return "redirect:/grants";
    }

    @PostMapping("/grants/session/delete")
    String deleteSession(@ModelAttribute DeleteSessionForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        grants.deleteSession(form.author(), form.sessionNo(), actor, recovery(request, "deleteSessionForm", form));
        flash.addFlashAttribute("flashKey", "flash.sessionDeleted");
        return "redirect:/grants";
    }

    /** The page a refusal shows again: the first page, with the form as it was typed under its name in the template. */
    private FailurePage<Access> recovery(HttpServletRequest request, String formKey, Object form) {
        return pages.failureFrom(request, "grants", access -> grantPages.recovery(formKey, form, access));
    }
}
