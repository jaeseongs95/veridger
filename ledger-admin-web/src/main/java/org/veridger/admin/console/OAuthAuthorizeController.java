// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthScreens.CompleteRequest;
import org.veridger.application.oauth.OAuthScreens.ConsentSubmission;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Browser endpoints for the OAuth 2.1 authorization code + PKCE consent ceremony:
 * <ul>
 *   <li>{@code GET /oauth/authorize} — single public entry page that validates client/redirect/PKCE parameters up front
 *       and offers a same-origin transition so {@code SameSite=Strict} owner cookies attach on the next request.</li>
 *   <li>{@code GET /oauth/authorize/consent} — {@code OWNER_AUTHORITY}-protected consent screen (blocks unauthenticated
 *       callers via {@code /login} and rejects {@code code:enroll} sessions with {@code 403}).</li>
 *   <li>{@code POST /oauth/authorize/consent} — {@code OWNER_AUTHORITY} + CSRF-protected consent submission returning
 *       {@code 303 See Other} to an internal same-origin completion path (satisfying {@code form-action 'self'}).</li>
 *   <li>{@code GET /oauth/authorize/ready} — same-origin completion bridge for browser form submissions.</li>
 *   <li>{@code GET /oauth/complete} — {@code OWNER_AUTHORITY}-protected single-use handoff redemption issuing the
 *       authorization code in memory without ever persisting plaintext codes.</li>
 * </ul>
 *
 * <p>The controller exists only when {@code ledger.admin.oauth.enabled} is {@code true}; otherwise these routes answer
 * {@code 404} and the security chain opens none of them.
 */
@Controller
@ConditionalOnBooleanProperty(prefix = OAuthUiProperties.PREFIX, name = OAuthUiProperties.ENABLED_PROPERTY)
public class OAuthAuthorizeController {

    /** Form payload bound on {@code POST /oauth/authorize/consent}. */
    public record ConsentForm(@Nullable String clientId, @Nullable String redirectUri, @Nullable String responseType, @Nullable String state,
            @Nullable String codeChallenge, @Nullable String codeChallengeMethod, @Nullable String resource, @Nullable String scope, @Nullable String author,
            @Nullable List<String> projectScopes, @Nullable String note, @Nullable String decision, @Nullable String handoffMode, @Nullable String consentId) {

        ConsentSubmission toSubmission(String expectedResourceUri) {
            return new ConsentSubmission(
                    new AuthorizeQuery(clientId, redirectUri, responseType, state, codeChallenge, codeChallengeMethod,
                            resource, scope, expectedResourceUri),
                    author,
                    projectScopes,
                    note,
                    decision,
                    handoffMode,
                    consentId);
        }
    }

    /** The input of the consent form that a refusal marks: the session author. */
    private static final Map<String, String> CONSENT_INPUTS = Map.of("author", "author");

    private final OAuthScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final Pages pages;

    public OAuthAuthorizeController(OAuthScreens screens, OAuthUiProperties oauthProperties, Pages pages) {
        this.screens = screens;
        this.oauthProperties = oauthProperties;
        this.pages = pages;
    }

    @GetMapping("/oauth/authorize")
    String entry(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(name = "resource", required = false) String resource,
            @RequestParam(name = "scope", required = false) String scope,
            Model model) {
        pages.fill(model, screens.entryPage(new AuthorizeQuery(clientId, redirectUri, responseType, state,
                codeChallenge, codeChallengeMethod, resource, scope, oauthProperties.mcpResourceUrl())));
        return "oauth-entry";
    }

    @GetMapping("/oauth/authorize/consent")
    String consentPage(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(name = "resource", required = false) String resource,
            @RequestParam(name = "scope", required = false) String scope,
            OwnerIdentity actor,
            Model model) {
        pages.fill(model, screens.consentPage(new AuthorizeQuery(clientId, redirectUri, responseType, state,
                codeChallenge, codeChallengeMethod, resource, scope, oauthProperties.mcpResourceUrl()), actor));
        return "oauth-consent";
    }

    @PostMapping("/oauth/authorize/consent")
    ResponseEntity<Void> submitConsent(@ModelAttribute ConsentForm form, OwnerIdentity actor,
            HttpServletRequest request) {
        String location = screens.submitConsent(form.toSubmission(oauthProperties.mcpResourceUrl()), actor,
                pages.failure(request, "oauth-consent", CONSENT_INPUTS));
        return ResponseEntity.status(HttpStatus.SEE_OTHER).header(HttpHeaders.LOCATION, location).build();
    }

    @GetMapping("/oauth/authorize/ready")
    String ready(@RequestParam(name = "handoff", required = false) String handoff,
            @RequestParam(name = "denied", required = false) String denied,
            @RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "state", required = false) String state,
            Model model) {
        pages.fill(model, screens.readyPage(new CompleteRequest(handoff, denied, clientId, redirectUri, state,
                oauthProperties.mcpResourceUrl())));
        return "oauth-ready";
    }

    @GetMapping("/oauth/complete")
    ResponseEntity<Void> complete(@RequestParam(name = "handoff", required = false) String handoff,
            @RequestParam(name = "denied", required = false) String denied,
            @RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "state", required = false) String state,
            OwnerIdentity actor) {
        CompletedRedirect redirect = screens.complete(new CompleteRequest(handoff, denied, clientId, redirectUri, state,
                oauthProperties.mcpResourceUrl()), actor);
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, redirect.locationUri()).build();
    }
}
