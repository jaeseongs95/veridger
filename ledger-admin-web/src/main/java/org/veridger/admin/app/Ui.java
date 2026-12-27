// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.reauth.StepUpRefusal;
import org.veridger.admin.web.ViewMode;
import org.veridger.admin.web.ViewModeService;

/** What the page templates ask about the application (the navigation differs in setup mode). */
@Component("ui")
@RequiredArgsConstructor
public class Ui {

    private final AdminMode mode;
    private final LedgerSourceProperties source;
    private final OAuthUiProperties oauth;
    private final ViewModeService viewModes;

    /** Where the source code is offered (the link in the footer of every page, AGPL section 13). */
    public String sourceUrl() {
        return source.url();
    }

    public boolean console() {
        return mode == AdminMode.CONSOLE;
    }

    public boolean setup() {
        return mode == AdminMode.SETUP;
    }

    /**
     * Whether the menu has the OAuth console: in every console, whether the OAuth surface is on or not, so the owner can find
     * it and read how to switch it on (setup mode has no console at all).
     */
    public boolean oauth() {
        return console();
    }

    /** Whether the OAuth surface of the admin web is on ({@code ledger.admin.oauth.enabled}, console mode only). */
    public boolean oauthEnabled() {
        return console() && oauth.enabled();
    }

    /**
     * Whether the request comes from a signed-in browser. The error page asks it: a browser that is not signed in (one that
     * followed the public OAuth entry, for example) gets the page without the menu of the console and without sign-out.
     */
    public boolean signedIn() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.isAuthenticated() && !(who instanceof AnonymousAuthenticationToken);
    }

    /** Resolved shell mode token ({@code "desktop"} or {@code "mobile"}) for the current request. */
    public String viewMode() {
        return currentResolution().mode().token();
    }

    /** Whether the current request renders the dedicated mobile shell (via Client Hint, UA, or manual toggle). */
    public boolean mobileView() {
        return currentResolution().mode() == ViewMode.MOBILE;
    }

    /** Whether the current request renders the desktop shell. */
    public boolean desktopView() {
        return currentResolution().mode() == ViewMode.DESKTOP;
    }

    /** Whether the owner explicitly pinned desktop/mobile mode via preference cookie. */
    public boolean viewModeOverridden() {
        return currentResolution().overridden();
    }

    /** Safe relative path+query of the current request for returning after toggling desktop/mobile view. */
    public String currentReturnPath() {
        return viewModes.currentReturnPath(currentRequest());
    }

    /** Message bundle key for a known step-up re-authentication failure query indicator, or {@code null}. */
    public @Nullable String reauthErrorKey() {
        HttpServletRequest request = currentRequest();
        return request == null ? null : StepUpRefusal.messageKeyOf(request.getParameter(StepUpRefusal.PARAMETER));
    }

    /** Whether the current request spent the re-authentication of its session, so the next attempt needs a new one. */
    public boolean reauthSpent() {
        HttpServletRequest request = currentRequest();
        return request != null && ReauthSession.spentIn(request);
    }

    /**
     * Whether the page answers a form that was sent to one of {@code addresses} (the paths of the handlers). A refused form is
     * shown again by the request that sent it, so its refusal can stand in the form and not at the top of the page.
     */
    public boolean sentTo(String... addresses) {
        HttpServletRequest request = currentRequest();
        return request != null && HttpMethod.POST.matches(request.getMethod())
                && List.of(addresses).contains(String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)));
    }

    /**
     * The sentences for the inputs of one form of a page that holds several with inputs of the same names: those of the
     * refused request when it was {@code refused} for this form, else none.
     */
    public Map<String, String> errorsOf(boolean refused, @Nullable Map<String, String> fieldErrors) {
        return refused && fieldErrors != null ? fieldErrors : Map.of();
    }

    private ViewModeService.Resolution currentResolution() {
        HttpServletRequest request = currentRequest();
        if (request == null) {
            return new ViewModeService.Resolution(ViewMode.DESKTOP, false);
        }
        Object attr = request.getAttribute(ViewModeService.MODE_ATTR);
        if (attr instanceof ViewMode resolved) {
            boolean overridden = Boolean.TRUE.equals(request.getAttribute(ViewModeService.OVERRIDDEN_ATTR));
            return new ViewModeService.Resolution(resolved, overridden);
        }
        return viewModes.resolve(request);
    }

    private static @Nullable HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }
}
