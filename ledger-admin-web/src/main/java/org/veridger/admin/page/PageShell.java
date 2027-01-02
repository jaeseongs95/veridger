// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.RequestContextUtils;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.reauth.StepUpRefusal;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.web.ViewModeService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import tools.jackson.databind.JsonNode;

/**
 * What every page is told beside its own properties: the kind of device, the language, the token its forms send along, what the
 * menu offers, and the names of the codes, the projects and the session authors that the page shows.
 */
@Component
@RequiredArgsConstructor
public class PageShell {

    /** The page of a failure: it must be shown also when the database does not answer, so it reads nothing. */
    static final String ERROR_PAGE = "error";
    /** These carry a value that works once (the consent id, the handoff): a browser must not keep it on its disk. */
    private static final Set<String> SINGLE_USE_PAGES = Set.of("oauth-consent", "oauth-ready");

    private final AdminMode mode;
    private final LedgerSourceProperties source;
    private final OAuthUiProperties oauth;
    private final ViewModeService viewModes;
    /** Only the console has them: the setup mode runs without a database. */
    private final ObjectProvider<ChoiceLists> choices;
    private final ObjectProvider<SessionAliasService> sessions;
    private final ObjectProvider<AttachmentPanels> attachments;
    private final BuildProperties build;

    /** The name of a code in both languages. */
    record CodeName(String group, String code, String nameKo, String nameEn) {
    }

    /** One generation of a session: the name it had, and from when on. */
    record SessionName(String author, long number, @Nullable String alias, long historyAfterId, @Nullable String openedAt) {
    }

    Map<String, @Nullable Object> of(String component, JsonNode page, HttpServletRequest request, Locale locale) {
        boolean console = mode == AdminMode.CONSOLE;
        boolean signedIn = signedIn();
        boolean owner = console && owner();
        ViewModeService.Resolution device = viewModes.resolve(request);
        Map<String, @Nullable Object> shell = new LinkedHashMap<>();
        shell.put("version", build.getVersion());
        shell.put("locale", locale.getLanguage());
        shell.put("device", device.mode().token());
        shell.put("deviceChosen", device.overridden());
        shell.put("console", console);
        shell.put("signedIn", signedIn);
        shell.put("owner", owner);
        // What the browser may keep and show again: only what the owner reads, not a failure, and not what is shown once
        shell.put("keep", owner && !ERROR_PAGE.equals(component) && !SINGLE_USE_PAGES.contains(component)
                && !flashed(request) && !announces(page));
        shell.put("oauthEnabled", console && oauth.enabled());
        shell.put("attachments", console && attachments.stream().anyMatch(AttachmentPanels::configured));
        shell.put("sourceUrl", source.url());
        shell.put("csrf", csrf(request));
        shell.put("reauthErrorKey", StepUpRefusal.messageKeyOf(request.getParameter(StepUpRefusal.PARAMETER)));
        shell.put("reauthSpent", ReauthSession.spentIn(request));
        // The catalogs are the owner's alone: a session that only may register a passkey is signed in but reads nothing, also
        // on the pages that it may open
        boolean reads = owner && !ERROR_PAGE.equals(component);
        shell.put("codes", reads ? codes() : List.of());
        shell.put("projects", reads ? choices.getObject().projectNamesById() : Map.of());
        shell.put("sessions", reads ? names(page) : List.of());
        return shell;
    }

    private static boolean signedIn() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.isAuthenticated() && !(who instanceof AnonymousAuthenticationToken);
    }

    private static boolean flashed(HttpServletRequest request) {
        Map<String, ?> flash = RequestContextUtils.getInputFlashMap(request);
        return flash != null && !flash.isEmpty();
    }

    /** A handler may put a message into the page itself, not only send it along a redirect. */
    private static boolean announces(JsonNode page) {
        return page.hasNonNull("flashKey") || page.hasNonNull("flashWarningKey");
    }

    private static boolean owner() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.isAuthenticated() && who.getAuthorities().stream()
                .anyMatch(granted -> Objects.equals(AdminTokenProvider.OWNER_AUTHORITY, granted.getAuthority()));
    }

    private static @Nullable String csrf(HttpServletRequest request) {
        return request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token ? token.getToken() : null;
    }

    private List<CodeName> codes() {
        List<CodeView> all = choices.getObject().allCodes();
        return all.stream().map(code -> new CodeName(code.group(), code.code(), code.nameKo(), code.nameEn())).toList();
    }

    /** The names of the sessions whose ids stand anywhere in {@code page}, read with one query. */
    private List<SessionName> names(JsonNode page) {
        Set<String> authors = new LinkedHashSet<>();
        collectAuthors(page, authors);
        if (authors.isEmpty()) {
            return List.of();
        }
        return sessions.getObject().sessionsFor(List.copyOf(authors)).stream().map(PageShell::name).toList();
    }

    private static SessionName name(LedgerSession session) {
        return new SessionName(session.author(), session.number(), session.alias(), session.historyAfterId(),
                session.openedAt() == null ? null : session.openedAt().toString());
    }

    private static void collectAuthors(JsonNode node, Set<String> authors) {
        if (node.isString()) {
            String text = node.asString();
            if (AuthorId.isSessionId(text)) {
                authors.add(text);
            }
            return;
        }
        node.forEach(child -> collectAuthors(child, authors));
    }
}
