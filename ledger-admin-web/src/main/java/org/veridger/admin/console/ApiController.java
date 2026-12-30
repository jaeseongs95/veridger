// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.ott.OneTimeTokenAuthentication;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthentication;
import org.veridger.admin.session.RestoredOwnerAuthentication;
import org.veridger.application.read.ConsoleSearchService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The JSON that the pages of the console and a client read: who is signed in, the overview and the search. A client reads with the admin
 * token as {@code Authorization: Bearer}; the browser pages use the session. The endpoints that administer the ledger are in the
 * package {@code org.veridger.admin.api}.
 */
@RestController
@RequiredArgsConstructor
public class ApiController {

    /** How the owner signed in. */
    public enum SignIn {
        TOKEN, OIDC, PASSKEY, CODE
    }

    public record SessionView(boolean authenticated, String name, SignIn signIn) {

        /** Who is signed in and how: the token is the way of a client that sent no session. */
        static SessionView of(Authentication authentication) {
            SignIn signIn = switch (authentication) {
                case RestoredOwnerAuthentication restored -> restored.signIn();
                case OAuth2AuthenticationToken _ -> SignIn.OIDC;
                case WebAuthnAuthentication _ -> SignIn.PASSKEY;
                case OneTimeTokenAuthentication _ -> SignIn.CODE;
                default -> SignIn.TOKEN;
            };
            return new SessionView(authentication.isAuthenticated(), authentication.getName(), signIn);
        }
    }

    private final OverviewService overview;
    private final ConsoleSearchService searches;

    @GetMapping("/api/session")
    SessionView session(Authentication authentication) {
        return SessionView.of(authentication);
    }

    @GetMapping("/api/overview")
    OverviewService.Overview overview(@RequestParam(name = "project", required = false) String project) {
        return overview.overview(project);
    }

    @GetMapping("/api/overview/attention")
    OverviewService.AttentionDrilldown overviewAttention(
            @RequestParam(name = "project", required = false) String project,
            @RequestParam(name = "kind", required = false) String kind) {
        return overview.attentionDrilldown(project, kind);
    }

    @GetMapping("/api/search")
    ConsoleSearchService.Result search(@RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "project", required = false) String project) {
        return searches.search(q, project);
    }
}
