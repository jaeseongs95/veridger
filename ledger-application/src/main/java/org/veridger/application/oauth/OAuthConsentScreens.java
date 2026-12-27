// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.GrantPresetService;
import org.veridger.application.admin.GrantPresetService.CreateCommand;
import org.veridger.application.admin.PageModel;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthConsentService.PendingConsentView;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthConsentService.ValidatedAuthorizeRequest;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;

/** The pages on which the owner approves or denies an authorization request, and the way back to the client. */
@Service
@Transactional
@RequiredArgsConstructor
public class OAuthConsentScreens {

    /** Form payload submitted from {@code POST /oauth/authorize/consent}. */
    public record ConsentSubmission(AuthorizeQuery query, @Nullable String author,
            @Nullable List<@Nullable String> projectScopes, @Nullable String note, @Nullable String decision,
            @Nullable String handoffMode, @Nullable String consentId) {

        public ConsentSubmission(AuthorizeQuery query, @Nullable String author,
                @Nullable List<@Nullable String> projectScopes, @Nullable String note, @Nullable String decision,
                @Nullable String handoffMode) {
            this(query, author, projectScopes, note, decision, handoffMode, null);
        }
    }

    /** The name of a new preset, and the project of the consent form whose chosen permissions it takes. */
    public record ConsentPreset(@Nullable String name, @Nullable String project) {
    }

    /** Preserved consent form state rendered on {@code oauth-consent.html}. */
    public record ConsentFormState(@Nullable String clientId, @Nullable String redirectUri,
            @Nullable String responseType, @Nullable String state, @Nullable String codeChallenge,
            @Nullable String codeChallengeMethod, @Nullable String resource, @Nullable String scope, String author,
            Set<String> selectedProjectScopes, String note, String consentId) {

        public ConsentFormState(@Nullable String clientId, @Nullable String redirectUri, @Nullable String responseType,
                @Nullable String state, @Nullable String codeChallenge, @Nullable String codeChallengeMethod,
                @Nullable String resource, @Nullable String scope, String author, Set<String> selectedProjectScopes,
                String note) {
            this(clientId, redirectUri, responseType, state, codeChallenge, codeChallengeMethod, resource, scope,
                    author, selectedProjectScopes, note, "");
        }

        public boolean hasProjectScope(String projectId, String scopeToken) {
            return selectedProjectScopes.contains(projectId + ":" + scopeToken);
        }

        /**
         * How many permissions of one project the form holds: the consent page shows the number on the closed group of
         * the project and opens the groups that hold any, so a choice that a refused submission kept is never hidden.
         */
        public long chosenIn(String projectId) {
            String prefix = projectId + ":";
            return selectedProjectScopes.stream().filter(scope -> scope.startsWith(prefix)).count();
        }
    }

    /** Request parameters received on {@code GET /oauth/authorize/ready} and {@code GET /oauth/complete}. */
    public record CompleteRequest(@Nullable String handoff, @Nullable String denied, @Nullable String clientId,
            @Nullable String redirectUri, @Nullable String state, @Nullable String expectedResourceUri) {
    }

    private final OAuthConsentService consentService;
    private final ChoiceLists choices;
    private final GrantPresetService grantPresetService;

    /**
     * Validates an incoming OAuth 2.1 authorization request on the public {@code GET /oauth/authorize} entry route and
     * builds the same-origin navigation target to {@code /oauth/authorize/consent}.
     */
    @Transactional(readOnly = true)
    public PageModel entryPage(AuthorizeQuery query) {
        ValidatedAuthorizeRequest checked = consentService.validateAuthorizeRequest(query);
        Map<String, Object> model = new LinkedHashMap<>();
        putRequestFacts(model, checked);
        model.put("consentHref", buildConsentHref(query));
        return PageModel.of(model);
    }

    /**
     * Renders the owner-authenticated consent page ({@code GET /oauth/authorize/consent}) with active projects,
     * assignable scopes, a fresh suggested {@code oauth:<id>} session identifier, and a bound {@code consentId}.
     */
    public PageModel consentPage(AuthorizeQuery query, OwnerIdentity actor) {
        PendingConsentView pending = consentService.createPendingConsent(query, actor);
        return PageModel.of(consentModel(pending.request(), initialConsentForm(query, pending.consentId())));
    }

    private ConsentFormState initialConsentForm(AuthorizeQuery query, String consentId) {
        return new ConsentFormState(
                query.clientId(),
                query.redirectUri(),
                query.responseType(),
                query.state(),
                query.codeChallenge(),
                query.codeChallengeMethod(),
                query.resource(),
                query.scope(),
                consentService.suggestDefaultAuthor().value(),
                Set.of(),
                "",
                consentId);
    }

    /**
     * Processes {@code POST /oauth/authorize/consent} (owner approval or denial) enforcing {@code consentId} binding
     * and returns the internal {@code 303} redirect target.
     */
    public String submitConsent(@Nullable ConsentSubmission submission, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        if (submission == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        ValidatedAuthorizeRequest checked = consentService.validateAuthorizeRequest(submission.query());
        failure.show(() -> PageModel.of(consentModel(checked, keptConsentForm(submission, actor))));

        boolean pageMode = "page".equals(submission.handoffMode());
        if ("deny".equals(submission.decision())) {
            consentService.denyWithConsent(submission.query(), submission.consentId(), actor);
            String queryPart = buildDenyQuery(checked.client().clientId(), checked.redirectUri(), checked.state());
            return (pageMode ? "/oauth/authorize/ready?" : "/oauth/complete?") + queryPart;
        }
        if (!"approve".equals(submission.decision())) {
            throw ValidationException.invalid("decision", ValidationReason.UNKNOWN_VALUE, List.of("approve", "deny"),
                    String.valueOf(submission.decision()));
        }

        requireSessionAuthorFormat(submission.author());
        List<ProjectGrantSelection> selections = parseProjectScopeSelections(submission.projectScopes());
        ApprovalHandoff handoff = consentService.approveWithConsent(
                new ApproveCommand(submission.query(), submission.author(), selections, submission.note()),
                submission.consentId(),
                actor);
        String queryPart = "handoff=" + encode(handoff.rawHandoff());
        return (pageMode ? "/oauth/authorize/ready?" : "/oauth/complete?") + queryPart;
    }

    /**
     * Saves the permissions chosen for one project of the consent form as a preset of the owner, and shows the consent page
     * again with everything that was typed and chosen. It neither approves nor denies the request.
     */
    public PageModel saveConsentPreset(ConsentSubmission submission, ConsentPreset preset, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        ValidatedAuthorizeRequest checked = consentService.validateAuthorizeRequest(submission.query());
        failure.show(() -> {
            Map<String, Object> model = consentModel(checked, keptConsentForm(submission, actor));
            model.put("consentPreset", preset);
            return PageModel.of(model);
        });
        List<String> scopes = parseProjectScopeSelections(submission.projectScopes()).stream()
                .filter(selection -> Objects.equals(selection.project(), preset.project()))
                .flatMap(selection -> Stream.ofNullable(selection.scopes()).flatMap(List::stream))
                .flatMap(Stream::ofNullable)
                .toList();
        grantPresetService.create(new CreateCommand(preset.name(), null, scopes, null), actor);
        return PageModel.of(consentModel(checked, keptConsentForm(submission, actor)));
    }

    /** The consent form as it was sent, bound to a consent that can still be approved. */
    private ConsentFormState keptConsentForm(ConsentSubmission submission, OwnerIdentity actor) {
        AuthorizeQuery query = submission.query();
        return new ConsentFormState(
                query.clientId(),
                query.redirectUri(),
                query.responseType(),
                query.state(),
                query.codeChallenge(),
                query.codeChallengeMethod(),
                query.resource(),
                query.scope(),
                submission.author() == null ? "" : submission.author(),
                normalizeSelectedTokens(submission.projectScopes()),
                submission.note() == null ? "" : submission.note(),
                consentService.ensureLiveConsentId(query, submission.consentId(), actor));
    }

    /**
     * Renders the same-origin completion bridge page ({@code GET /oauth/authorize/ready}) that navigates via a top-level
     * {@code GET} link to {@code /oauth/complete} without consuming the single-use handoff prematurely.
     */
    @Transactional(readOnly = true)
    public PageModel readyPage(@Nullable CompleteRequest request) {
        if (request == null) {
            throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
        }
        String completeHref;
        if ("true".equals(request.denied())) {
            consentService.deny(new AuthorizeQuery(request.clientId(), request.redirectUri(), "code", request.state(),
                    null, "S256", null, null, request.expectedResourceUri()));
            completeHref = "/oauth/complete?" + buildDenyQuery(request.clientId(), request.redirectUri(),
                    request.state());
        } else {
            String handoff = VisibleText.token(request.handoff());
            if (handoff.isEmpty()) {
                throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
            }
            completeHref = "/oauth/complete?handoff=" + encode(handoff);
        }
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("completeHref", completeHref);
        return PageModel.of(model);
    }

    /**
     * Executes {@code GET /oauth/complete}: redeems a single-use {@code handoff} token into an authorization code (or
     * completes a verified {@code access_denied} response) and returns the exact client redirect URI.
     */
    public CompletedRedirect complete(@Nullable CompleteRequest request, OwnerIdentity actor) {
        if (request != null && "true".equals(request.denied())) {
            return consentService.deny(new AuthorizeQuery(request.clientId(), request.redirectUri(), "code",
                    request.state(), null, "S256", null, null, request.expectedResourceUri()));
        }
        return consentService.completeHandoff(request == null ? null : request.handoff(), actor);
    }

    private Map<String, Object> consentModel(ValidatedAuthorizeRequest checked, ConsentFormState form) {
        List<ProjectView> activeProjects = choices.project(null).projects();
        Map<String, Object> model = new LinkedHashMap<>();
        putRequestFacts(model, checked);
        model.put("projects", activeProjects);
        model.put("scopes", Scope.assignable());
        model.put("providedPresets", List.of(ProvidedPreset.values()));
        model.put("presets", grantPresetService.list());
        model.put("presetLimit", GrantPreset.MAX_PRESETS);
        model.put("consentForm", form);
        return model;
    }

    /**
     * What the entry and the consent page show of a validated request: the client, the exact callback URI and the host the
     * browser returns the authorization to (shown on its own, so the owner judges the destination rather than the name a
     * dynamically registered client gave itself), the resource, and the granted scopes as one string and one by one.
     */
    private static void putRequestFacts(Map<String, Object> model, ValidatedAuthorizeRequest checked) {
        model.put("client", checked.client());
        model.put("redirectUri", checked.redirectUri());
        model.put("redirectHost", hostOf(checked.redirectUri()));
        model.put("resourceUri", checked.resourceUri());
        model.put("grantedScopes", checked.grantedScopes());
        model.put("requestedScopes", List.of(checked.grantedScopes().split(" ")));
    }

    /** The host and, when the URI names one, the port of a redirect URI that the consent service has validated. */
    static String hostOf(String redirectUri) {
        URI uri = URI.create(redirectUri);
        return uri.getPort() < 0 ? uri.getHost() : uri.getHost() + ":" + uri.getPort();
    }

    /**
     * A typed author that is no session author at all is refused as a failure of the {@code author} input, so the page
     * marks the field (the prefix {@code oauth:} itself is the consent service's rule, reported on the same input). A blank
     * author is left to the service, which suggests one.
     */
    private static void requireSessionAuthorFormat(@Nullable String author) {
        String id = VisibleText.token(author);
        if (!id.isEmpty() && !AuthorId.isSessionId(id)) {
            throw ValidationException.invalid("author", ValidationReason.MUST_MATCH, "oauth:<session-id>");
        }
    }

    private static Set<String> normalizeSelectedTokens(@Nullable List<@Nullable String> projectScopes) {
        if (projectScopes == null || projectScopes.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String item : projectScopes) {
            String scope = VisibleText.token(item);
            if (!scope.isEmpty()) {
                normalized.add(scope);
            }
        }
        return Set.copyOf(normalized);
    }

    private static List<ProjectGrantSelection> parseProjectScopeSelections(
            @Nullable List<@Nullable String> projectScopes) {
        if (projectScopes == null || projectScopes.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (String entry : projectScopes) {
            String trimmed = VisibleText.token(entry);
            if (trimmed.isEmpty()) {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0 || colon == trimmed.length() - 1) {
                throw ValidationException.invalid("projectScopes", ValidationReason.MUST_MATCH, "<project>:<scope>");
            }
            String project = VisibleText.token(trimmed.substring(0, colon));
            String scope = VisibleText.token(trimmed.substring(colon + 1));
            grouped.computeIfAbsent(project, ignored -> new ArrayList<>()).add(scope);
        }
        List<ProjectGrantSelection> selections = new ArrayList<>(grouped.size());
        grouped.forEach((project, scopes) -> selections.add(new ProjectGrantSelection(project, List.copyOf(scopes))));
        return List.copyOf(selections);
    }

    private static String buildConsentHref(AuthorizeQuery query) {
        StringBuilder sb = new StringBuilder("/oauth/authorize/consent");
        char sep = '?';
        sep = appendQueryParam(sb, sep, "client_id", query.clientId());
        sep = appendQueryParam(sb, sep, "redirect_uri", query.redirectUri());
        sep = appendQueryParam(sb, sep, "response_type", query.responseType());
        sep = appendQueryParam(sb, sep, "state", query.state());
        sep = appendQueryParam(sb, sep, "code_challenge", query.codeChallenge());
        sep = appendQueryParam(sb, sep, "code_challenge_method", query.codeChallengeMethod());
        sep = appendQueryParam(sb, sep, "resource", query.resource());
        appendQueryParam(sb, sep, "scope", query.scope());
        return sb.toString();
    }

    private static String buildDenyQuery(@Nullable String clientId, @Nullable String redirectUri,
            @Nullable String state) {
        StringBuilder sb = new StringBuilder();
        char sep = 0;
        sep = appendRawParam(sb, sep, "denied", "true");
        sep = appendRawParam(sb, sep, "client_id", clientId);
        sep = appendRawParam(sb, sep, "redirect_uri", redirectUri);
        appendRawParam(sb, sep, "state", state);
        return sb.toString();
    }

    private static char appendQueryParam(StringBuilder sb, char sep, String name, @Nullable String value) {
        if (value == null || VisibleText.token(value).isEmpty()) {
            return sep;
        }
        sb.append(sep).append(name).append('=').append(encode(value));
        return '&';
    }

    private static char appendRawParam(StringBuilder sb, char sep, String name, @Nullable String value) {
        if (value == null || VisibleText.token(value).isEmpty()) {
            return sep;
        }
        if (sep != 0) {
            sb.append(sep);
        }
        sb.append(name).append('=').append(encode(value));
        return '&';
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
