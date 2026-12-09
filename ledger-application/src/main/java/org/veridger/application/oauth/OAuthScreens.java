// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthConsentService.ValidatedAuthorizeRequest;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Application screen service for the OAuth 2.1 browser authorization flow ({@code /oauth/authorize},
 * {@code /oauth/authorize/consent}, {@code /oauth/authorize/ready}, {@code /oauth/complete}) and the owner management
 * console ({@code /oauth}).
 *
 * <p>Every controller handler in {@code ledger-admin-web} delegates to exactly one method on this service without
 * branching ({@code ARC-021}).
 */
@Service
@Transactional
public class OAuthScreens {

    /** Form payload submitted from {@code POST /oauth/authorize/consent}. */
    public record ConsentSubmission(AuthorizeQuery query, String author, List<String> projectScopes, String note,
            String decision, String handoffMode) {
    }

    /** Preserved consent form state rendered on {@code oauth-consent.html}. */
    public record ConsentFormState(String clientId, String redirectUri, String responseType, String state,
            String codeChallenge, String codeChallengeMethod, String resource, String scope, String author,
            Set<String> selectedProjectScopes, String note) {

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
    public record CompleteRequest(String handoff, String denied, String clientId, String redirectUri, String state,
            String expectedResourceUri) {
    }

    /** Form payload for manual client registration on {@code /oauth}. */
    public record ManualClientInput(String clientName, String redirectUrisText, String authMethod) {
    }

    /** Form payload for editing a live manual client on {@code /oauth}. */
    public record EditManualClientInput(String clientId, String clientName, String redirectUrisText) {
    }

    /** Form payload for updating the OAuth access and refresh token lifetimes on {@code /oauth}. */
    public record TokenPolicyInput(String accessTokenTtl, String refreshTokenTtl) {
    }

    /**
     * What the console lists show: each list all its rows or only the live ones, the cursor of its page, and the rows a page
     * holds.
     *
     * @param allClients        every client, not only those not revoked
     * @param clientCursor      the cursor of the page of the clients ({@link CreatedCursor}), null for the first
     * @param allConnections    every token family, not only those that can still be used
     * @param connectionCursor  the cursor of the page of the token families, null for the first
     * @param limit             rows a page of each list holds
     */
    public record ConsoleQuery(boolean allClients, String clientCursor, boolean allConnections, String connectionCursor,
            int limit) {

        /** Rows a page holds when no size is asked for. */
        public static final int DEFAULT_LIMIT = 50;

        /** The live rows of both lists, on their first pages. */
        public static final ConsoleQuery NONE = new ConsoleQuery(false, null, false, null, DEFAULT_LIMIT);
    }

    /** One-time result shown to the owner immediately after manual client registration. */
    public record CreatedManualClient(String clientId, String clientName, String authMethod, String clientSecret) {
    }

    private final OAuthConsentService consentService;
    private final OAuthAdminService adminService;
    private final OAuthTokenPolicyService tokenPolicyService;
    private final ChoiceLists choices;
    private final PageSessions pageSessions;
    private final Clock clock;

    public OAuthScreens(OAuthConsentService consentService, OAuthAdminService adminService,
            OAuthTokenPolicyService tokenPolicyService, ChoiceLists choices, PageSessions pageSessions, Clock clock) {
        this.consentService = consentService;
        this.adminService = adminService;
        this.tokenPolicyService = tokenPolicyService;
        this.choices = choices;
        this.pageSessions = pageSessions;
        this.clock = clock;
    }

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
     * assignable scopes, and a fresh suggested {@code oauth:<id>} session identifier.
     */
    @Transactional(readOnly = true)
    public PageModel consentPage(AuthorizeQuery query) {
        ValidatedAuthorizeRequest checked = consentService.validateAuthorizeRequest(query);
        ConsentFormState form = new ConsentFormState(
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
                "");
        return PageModel.of(consentModel(checked, form));
    }

    /**
     * Processes {@code POST /oauth/authorize/consent} (owner approval or denial) and returns the internal {@code 303}
     * redirect target ({@code /oauth/complete?...} by default, or {@code /oauth/authorize/ready?...} when submitted in
     * browser page mode so CSP {@code form-action 'self'} never blocks cross-origin callback redirects).
     */
    public String submitConsent(ConsentSubmission submission, OwnerIdentity actor, FailurePage<PageModel> failure) {
        if (submission == null) {
            throw ValidationException.invalid("authorize", ValidationReason.REQUIRED);
        }
        ValidatedAuthorizeRequest checked = consentService.validateAuthorizeRequest(submission.query());
        ConsentFormState preserved = new ConsentFormState(
                submission.query().clientId(),
                submission.query().redirectUri(),
                submission.query().responseType(),
                submission.query().state(),
                submission.query().codeChallenge(),
                submission.query().codeChallengeMethod(),
                submission.query().resource(),
                submission.query().scope(),
                submission.author() == null ? "" : submission.author(),
                normalizeSelectedTokens(submission.projectScopes()),
                submission.note() == null ? "" : submission.note());
        failure.show(() -> PageModel.of(consentModel(checked, preserved)));

        boolean pageMode = "page".equals(submission.handoffMode());
        if ("deny".equals(submission.decision())) {
            String queryPart = buildDenyQuery(checked.client().clientId(), checked.redirectUri(), checked.state());
            return (pageMode ? "/oauth/authorize/ready?" : "/oauth/complete?") + queryPart;
        }
        if (!"approve".equals(submission.decision())) {
            throw ValidationException.invalid("decision", ValidationReason.UNKNOWN_VALUE, List.of("approve", "deny"),
                    String.valueOf(submission.decision()));
        }

        requireSessionAuthorFormat(submission.author());
        List<ProjectGrantSelection> selections = parseProjectScopeSelections(submission.projectScopes());
        ApprovalHandoff handoff = consentService.approve(
                new ApproveCommand(submission.query(), submission.author(), selections, submission.note()),
                actor);
        String queryPart = "handoff=" + encode(handoff.rawHandoff());
        return (pageMode ? "/oauth/authorize/ready?" : "/oauth/complete?") + queryPart;
    }

    /**
     * Renders the same-origin completion bridge page ({@code GET /oauth/authorize/ready}) that navigates via a top-level
     * {@code GET} link to {@code /oauth/complete} without consuming the single-use handoff prematurely.
     */
    @Transactional(readOnly = true)
    public PageModel readyPage(CompleteRequest request) {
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
            if (request.handoff() == null || request.handoff().isBlank()) {
                throw ValidationException.invalid("handoff", ValidationReason.OAUTH_HANDOFF_INVALID);
            }
            completeHref = "/oauth/complete?handoff=" + encode(request.handoff().strip());
        }
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("completeHref", completeHref);
        return PageModel.of(model);
    }

    /**
     * Executes {@code GET /oauth/complete}: redeems a single-use {@code handoff} token into an authorization code (or
     * completes a verified {@code access_denied} response) and returns the exact client redirect URI.
     */
    public CompletedRedirect complete(CompleteRequest request, OwnerIdentity actor) {
        if (request != null && "true".equals(request.denied())) {
            return consentService.deny(new AuthorizeQuery(request.clientId(), request.redirectUri(), "code",
                    request.state(), null, "S256", null, null, request.expectedResourceUri()));
        }
        return consentService.completeHandoff(request == null ? null : request.handoff(), actor);
    }

    /** Renders the {@code /oauth} owner management page (registered clients and token families, a page of each). */
    @Transactional(readOnly = true)
    public PageModel consolePage(String mcpResourceUrl, ConsoleQuery query) {
        return consoleModel(mcpResourceUrl, query, new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()));
    }

    /** Registers a manual OAuth client from {@code POST /oauth/clients} and returns its one-time credentials. */
    public CreatedManualClient createManualClient(ManualClientInput form, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        ManualClientInput preserved = form == null
                ? new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())
                : new ManualClientInput(
                        form.clientName() == null ? "" : form.clientName(),
                        form.redirectUrisText() == null ? "" : form.redirectUrisText(),
                        form.authMethod() == null ? OAuthClientAuthMethod.NONE.wireValue() : form.authMethod());
        failure.show(() -> consoleModel(mcpResourceUrl, query, preserved));
        if (form == null || form.clientName() == null || form.clientName().isBlank()) {
            throw ValidationException.invalid("clientName", ValidationReason.REQUIRED);
        }
        List<String> uris = splitRedirectUris(form.redirectUrisText());
        if (uris.isEmpty()) {
            throw ValidationException.invalid("redirectUrisText", ValidationReason.REQUIRED);
        }
        requireValidLines(form.redirectUrisText());
        String rawMethod = form.authMethod() == null || form.authMethod().isBlank()
                ? OAuthClientAuthMethod.NONE.wireValue()
                : form.authMethod().strip();
        Optional<OAuthClientAuthMethod> parsedMethod = OAuthClientAuthMethod.fromWireValue(rawMethod);
        if (parsedMethod.isEmpty()) {
            throw ValidationException.invalid("authMethod", ValidationReason.UNKNOWN_VALUE,
                    Arrays.stream(OAuthClientAuthMethod.values()).map(OAuthClientAuthMethod::wireValue).toList(),
                    rawMethod);
        }
        RegisteredClient created = adminService.registerManualClient(
                new ManualClientCommand(form.clientName(), uris, parsedMethod.orElseThrow()), actor);
        return new CreatedManualClient(created.client().clientId(), created.client().clientName(),
                created.client().authMethod().wireValue(), created.clientSecret());
    }

    /** Updates a live manual OAuth client's display name and redirect URIs from the owner console. */
    public OAuthClient updateManualClient(EditManualClientInput form, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())));
        if (form == null || form.clientId() == null || form.clientId().isBlank()) {
            throw ValidationException.invalid("clientId", ValidationReason.REQUIRED);
        }
        if (form.clientName() == null || form.clientName().isBlank()) {
            throw ValidationException.invalid("clientName", ValidationReason.REQUIRED);
        }
        List<String> uris = splitRedirectUris(form.redirectUrisText());
        if (uris.isEmpty()) {
            throw ValidationException.invalid("redirectUrisText", ValidationReason.REQUIRED);
        }
        requireValidLines(form.redirectUrisText());
        return adminService.updateManualClient(
                new UpdateManualClientCommand(form.clientId(), form.clientName(), uris), actor);
    }

    /**
     * Revokes an OAuth client and cascades revocation to its active token families, once {@code confirmName} is the name of
     * the client; any other text refuses the revocation and changes nothing. A client that does not exist is left to the
     * revocation, which refuses it.
     */
    public void revokeClient(String clientId, String confirmName, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())));
        boolean otherName = adminService.findClient(clientId).map(OAuthClient::clientName)
                .filter(name -> confirmName == null || !Objects.equals(confirmName.strip(), name.strip())).isPresent();
        if (otherName) {
            throw ValidationException.invalid("confirmName", ValidationReason.MUST_MATCH);
        }
        adminService.revokeClient(clientId, actor);
    }

    /** Revokes an individual OAuth token family immediately. */
    public void revokeFamily(String familyId, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())));
        adminService.revokeTokenFamily(familyId, actor);
    }

    /** Saves owner-configured OAuth access and refresh token lifetimes from {@code POST /oauth/token-policy}. */
    public StoredTokenPolicy updateTokenPolicy(TokenPolicyInput form, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        TokenPolicyInput preserved = form == null
                ? new TokenPolicyInput("", "")
                : new TokenPolicyInput(
                        form.accessTokenTtl() == null ? "" : form.accessTokenTtl(),
                        form.refreshTokenTtl() == null ? "" : form.refreshTokenTtl());
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()), preserved));
        return tokenPolicyService.updatePolicy(preserved.accessTokenTtl(), preserved.refreshTokenTtl(), actor);
    }

    /** Clears the database token lifetime override so the MCP server uses {@code local.yaml} / defaults. */
    public StoredTokenPolicy resetTokenPolicy(String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())));
        return tokenPolicyService.resetPolicy(actor);
    }

    private Map<String, Object> consentModel(ValidatedAuthorizeRequest checked, ConsentFormState form) {
        List<ProjectView> activeProjects = choices.project(null).projects();
        Map<String, Object> model = new LinkedHashMap<>();
        putRequestFacts(model, checked);
        model.put("projects", activeProjects);
        model.put("scopes", Scope.assignable());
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

    private PageModel consoleModel(String mcpResourceUrl, ConsoleQuery query, ManualClientInput form) {
        return consoleModel(mcpResourceUrl, query, form, null);
    }

    private PageModel consoleModel(String mcpResourceUrl, ConsoleQuery query, ManualClientInput form,
            TokenPolicyInput tokenPolicyOverrideForm) {
        Instant now = clock.instant();
        ConsolePage<OAuthClient> clients = CreatedCursor.decode(query.clientCursor())
                .map(after -> adminService.clientPage(!query.allClients(), after, query.limit()))
                .orElseGet(() -> adminService.clientPage(!query.allClients(), null, query.limit()));
        ConsolePage<OAuthTokenFamily> families = CreatedCursor.decode(query.connectionCursor())
                .map(after -> adminService.familyPage(!query.allConnections(), after, query.limit()))
                .orElseGet(() -> adminService.familyPage(!query.allConnections(), null, query.limit()));
        Map<String, OAuthClient> familyClients = adminService.clientsOf(
                families.rows().stream().map(OAuthTokenFamily::clientId).toList());
        Map<String, String> clientNames = new LinkedHashMap<>();
        familyClients.forEach((id, client) -> clientNames.put(id, client.clientName()));
        Map<String, Boolean> familyLive = new LinkedHashMap<>();
        for (OAuthTokenFamily family : families.rows()) {
            OAuthClient client = familyClients.get(family.clientId());
            familyLive.put(family.familyId(), family.isLiveAt(now) && client != null && client.isLive());
        }
        List<LedgerSession> sessions = pageSessions.of(families.rows().stream().map(f -> f.authorId().value()));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("clients", clients.rows());
        model.put("clientTotal", clients.total());
        model.put("liveClientCount", clients.live());
        model.put("clientNextCursor", CreatedCursor.encode(clients.next()));
        model.put("liveFamiliesByClient", adminService.liveFamilyCounts(
                clients.rows().stream().map(OAuthClient::clientId).toList()));
        model.put("families", families.rows());
        model.put("familyTotal", families.total());
        model.put("liveFamilyCount", families.live());
        model.put("familyNextCursor", CreatedCursor.encode(families.next()));
        model.put("clientNames", clientNames);
        model.put("familyLive", familyLive);
        model.put("mcpResourceUrl", mcpResourceUrl);
        model.put("authMethods", List.of(OAuthClientAuthMethod.values()));
        model.put("manualClientForm", form);
        StoredTokenPolicy storedPolicy = tokenPolicyService.currentStoredPolicy();
        TokenPolicyInput policyForm = tokenPolicyOverrideForm != null
                ? tokenPolicyOverrideForm
                : new TokenPolicyInput(
                        storedPolicy.overridden()
                                ? OAuthTokenPolicyService.formatDuration(storedPolicy.accessTokenTtl())
                                : OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.DEFAULT_ACCESS_TTL),
                        storedPolicy.overridden()
                                ? OAuthTokenPolicyService.formatDuration(storedPolicy.refreshTokenTtl())
                                : OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.DEFAULT_REFRESH_TTL));
        model.put("tokenPolicy", storedPolicy);
        model.put("tokenPolicyForm", policyForm);
        model.put("tokenPolicyAccessRange", OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.MIN_ACCESS_TTL)
                + " – " + OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.MAX_ACCESS_TTL));
        model.put("tokenPolicyRefreshRange", OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.MIN_REFRESH_TTL)
                + " – " + OAuthTokenPolicyService.formatDuration(OAuthTokenPolicyService.MAX_REFRESH_TTL));
        return new PageModel(model, sessions);
    }

    /**
     * A typed author that is no session author at all is refused as a failure of the {@code author} input, so the page
     * marks the field (the prefix {@code oauth:} itself is the consent service's rule, reported on the same input). A blank
     * author is left to the service, which suggests one.
     */
    private static void requireSessionAuthorFormat(String author) {
        if (author != null && !author.isBlank() && !AuthorId.isSessionId(author.strip())) {
            throw ValidationException.invalid("author", ValidationReason.MUST_MATCH, "oauth:<session-id>");
        }
    }

    private static Set<String> normalizeSelectedTokens(List<String> projectScopes) {
        if (projectScopes == null || projectScopes.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String item : projectScopes) {
            if (item != null && !item.isBlank()) {
                normalized.add(item.strip());
            }
        }
        return Set.copyOf(normalized);
    }

    private static List<ProjectGrantSelection> parseProjectScopeSelections(List<String> projectScopes) {
        if (projectScopes == null || projectScopes.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (String entry : projectScopes) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.strip();
            int colon = trimmed.indexOf(':');
            if (colon <= 0 || colon == trimmed.length() - 1) {
                throw ValidationException.invalid("projectScopes", ValidationReason.MUST_MATCH, "<project>:<scope>");
            }
            String project = trimmed.substring(0, colon).strip();
            String scope = trimmed.substring(colon + 1).strip();
            grouped.computeIfAbsent(project, ignored -> new ArrayList<>()).add(scope);
        }
        List<ProjectGrantSelection> selections = new ArrayList<>(grouped.size());
        grouped.forEach((project, scopes) -> selections.add(new ProjectGrantSelection(project, List.copyOf(scopes))));
        return List.copyOf(selections);
    }

    /**
     * Refuses the redirect URIs as typed when a line holds one that the policy does not accept, naming the lines (counted
     * from 1) so the owner sees which to correct; the policy itself is checked again when the client is registered.
     */
    static void requireValidLines(String rawText) {
        String[] lines = rawText.split("\\r\\n|\\r|\\n", -1);
        List<String> wrong = new ArrayList<>();
        for (int line = 0; line < lines.length; line++) {
            for (String part : lines[line].split(",")) {
                String uri = part.strip();
                if (!uri.isEmpty() && OAuthUriPolicy.validateManualRedirectUri(uri).isEmpty()) {
                    wrong.add(Integer.toString(line + 1));
                    break;
                }
            }
        }
        if (!wrong.isEmpty()) {
            throw ValidationException.invalid("redirectUrisText", ValidationReason.OAUTH_REDIRECT_URI_INVALID,
                    String.join(", ", wrong));
        }
    }

    private static List<String> splitRedirectUris(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return List.of();
        }
        List<String> uris = new ArrayList<>();
        for (String part : rawText.split("[\\r\\n,]+")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                uris.add(trimmed);
            }
        }
        return List.copyOf(uris);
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

    private static String buildDenyQuery(String clientId, String redirectUri, String state) {
        StringBuilder sb = new StringBuilder();
        char sep = 0;
        sep = appendRawParam(sb, sep, "denied", "true");
        sep = appendRawParam(sb, sep, "client_id", clientId);
        sep = appendRawParam(sb, sep, "redirect_uri", redirectUri);
        appendRawParam(sb, sep, "state", state);
        return sb.toString();
    }

    private static char appendQueryParam(StringBuilder sb, char sep, String name, String value) {
        if (value == null || value.isBlank()) {
            return sep;
        }
        sb.append(sep).append(name).append('=').append(encode(value));
        return '&';
    }

    private static char appendRawParam(StringBuilder sb, char sep, String name, String value) {
        if (value == null || value.isBlank()) {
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
