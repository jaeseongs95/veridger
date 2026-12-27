// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthConsentScreens;
import org.veridger.application.oauth.OAuthConsentScreens.CompleteRequest;
import org.veridger.application.oauth.OAuthConsentScreens.ConsentPreset;
import org.veridger.application.oauth.OAuthConsentScreens.ConsentSubmission;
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
 *   <li>{@code POST /oauth/authorize/consent} with {@code decision=preset} — saves the permissions chosen for a project as a
 *       preset and answers the consent page again; it decides nothing.</li>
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
@RequiredArgsConstructor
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

    /** The inputs of the consent form that a refusal marks: the session author, the note and the permissions. */
    static final Map<String, String> CONSENT_INPUTS = Map.of("author", "author", "grant_note", "note",
            "scopes", "projectScopes", "projectScopes", "projectScopes");

    /** The input of the preset dialog that a refusal marks: the name, also when another preset has it. */
    static final Map<String, String> PRESET_INPUTS = Map.of("name", "presetName",
            AdminHttpExceptionAdvice.TAKEN_VALUE, "presetName");

    private final OAuthConsentScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final Pages pages;

    @GetMapping("/oauth/authorize")
    ModelAndView entry(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(name = "resource", required = false) String resource,
            @RequestParam(name = "scope", required = false) String scope) {
        return pages.page("oauth-entry", screens.entryPage(new AuthorizeQuery(clientId, redirectUri, responseType, state,
                codeChallenge, codeChallengeMethod, resource, scope, oauthProperties.mcpResourceUrl())));
    }

    @GetMapping("/oauth/authorize/consent")
    ModelAndView consentPage(@RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "response_type", required = false) String responseType,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "code_challenge", required = false) String codeChallenge,
            @RequestParam(name = "code_challenge_method", required = false) String codeChallengeMethod,
            @RequestParam(name = "resource", required = false) String resource,
            @RequestParam(name = "scope", required = false) String scope,
            OwnerIdentity actor) {
        return pages.page("oauth-consent", screens.consentPage(new AuthorizeQuery(clientId, redirectUri, responseType,
                state, codeChallenge, codeChallengeMethod, resource, scope, oauthProperties.mcpResourceUrl()), actor));
    }

    @PostMapping("/oauth/authorize/consent")
    ResponseEntity<Void> submitConsent(@ModelAttribute ConsentForm form, OwnerIdentity actor,
            HttpServletRequest request) {
        String location = screens.submitConsent(form.toSubmission(oauthProperties.mcpResourceUrl()), actor,
                pages.failureThatSaves(request, "oauth-consent", CONSENT_INPUTS));
        return ResponseEntity.status(HttpStatus.SEE_OTHER).header(HttpHeaders.LOCATION, location).build();
    }

    /** Saves the permissions chosen for a project as a preset and shows the consent page again; the request stays open. */
    @PostMapping(path = "/oauth/authorize/consent", params = "decision=preset")
    ModelAndView savePreset(@ModelAttribute ConsentForm form,
            @RequestParam(name = "presetName", required = false) String presetName,
            @RequestParam(name = "presetProject", required = false) String presetProject,
            OwnerIdentity actor, HttpServletRequest request) {
        ModelAndView page = pages.page("oauth-consent", screens.saveConsentPreset(
                form.toSubmission(oauthProperties.mcpResourceUrl()), new ConsentPreset(presetName, presetProject), actor,
                pages.failureThatSaves(request, "oauth-consent", PRESET_INPUTS)));
        page.addObject("flashKey", "flash.presetCreated");
        return page;
    }

    @GetMapping("/oauth/authorize/ready")
    ModelAndView ready(@RequestParam(name = "handoff", required = false) String handoff,
            @RequestParam(name = "denied", required = false) String denied,
            @RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "redirect_uri", required = false) String redirectUri,
            @RequestParam(name = "state", required = false) String state) {
        return pages.page("oauth-ready", screens.readyPage(new CompleteRequest(handoff, denied, clientId, redirectUri,
                state, oauthProperties.mcpResourceUrl())));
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
