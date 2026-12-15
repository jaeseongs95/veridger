// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.GrantPresetService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthAdminService.AuditPage;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthConsentService.PendingConsentView;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthConsentService.ValidatedAuthorizeRequest;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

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
            String decision, String handoffMode, String consentId) {

        public ConsentSubmission(AuthorizeQuery query, String author, List<String> projectScopes, String note,
                String decision, String handoffMode) {
            this(query, author, projectScopes, note, decision, handoffMode, null);
        }
    }

    /** Preserved consent form state rendered on {@code oauth-consent.html}. */
    public record ConsentFormState(String clientId, String redirectUri, String responseType, String state,
            String codeChallenge, String codeChallengeMethod, String resource, String scope, String author,
            Set<String> selectedProjectScopes, String note, String consentId) {

        public ConsentFormState(String clientId, String redirectUri, String responseType, String state,
                String codeChallenge, String codeChallengeMethod, String resource, String scope, String author,
                Set<String> selectedProjectScopes, String note) {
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

    /** Form payload for updating {@code oauth_setting} within the server YAML ceiling. */
    public record SettingInput(String opState, String dcrEnabled, String dcrMaxClients, String pruneRetention,
            String dcrRedirectHostsText) {
    }

    /**
     * What the console lists show: each list all its rows or only the live ones, the cursor of its page, optional
     * connection filters, audit cursor, and the rows a page holds.
     */
    public record ConsoleQuery(boolean allClients, String clientCursor, boolean allConnections, String connectionCursor,
            int limit, String tab, String filterClientId, String filterAuthorId, String filterProjectId,
            String filterRefreshedSince, Long auditAfterId) {

        /** Rows a page holds when no size is asked for. */
        public static final int DEFAULT_LIMIT = 50;

        /** The live rows of both lists, on their first pages. */
        public static final ConsoleQuery NONE = new ConsoleQuery(false, null, false, null, DEFAULT_LIMIT);

        public ConsoleQuery(boolean allClients, String clientCursor, boolean allConnections, String connectionCursor,
                int limit) {
            this(allClients, clientCursor, allConnections, connectionCursor, limit, null, null, null, null, null, null);
        }

        public boolean hasConnectionFilters() {
            return (filterClientId != null && !filterClientId.isBlank())
                    || (filterAuthorId != null && !filterAuthorId.isBlank())
                    || (filterProjectId != null && !filterProjectId.isBlank())
                    || (filterRefreshedSince != null && !filterRefreshedSince.isBlank());
        }
    }

    /** One-time result shown to the owner immediately after manual client registration. */
    public record CreatedManualClient(String clientId, String clientName, String authMethod, String clientSecret) {
    }

    private static final YamlCeiling FALLBACK_CEILING = new YamlCeiling(true, false,
            OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS, OAuthSettingService.DEFAULT_PRUNE_RETENTION);

    private final OAuthConsentService consentService;
    private final OAuthAdminService adminService;
    private final OAuthTokenPolicyService tokenPolicyService;
    private final ChoiceLists choices;
    private final PageSessions pageSessions;
    private final Clock clock;
    private final OAuthSettingService settingService;
    private final OAuthKeyAdminService keyAdminService;
    private final OAuthKeyBootstrapService keyBootstrapService;
    private final OAuthKeyStore keyStore;
    private final CiTokenService ciTokenService;
    private final OidcTrustService oidcTrustService;
    private final LedgerJson json;
    private final GrantPresetService grantPresetService;

    public OAuthScreens(OAuthConsentService consentService, OAuthAdminService adminService,
            OAuthTokenPolicyService tokenPolicyService, ChoiceLists choices, PageSessions pageSessions, Clock clock) {
        this(consentService, adminService, tokenPolicyService, choices, pageSessions, clock, null, null, null, null,
                null, null, null, null);
    }

    public OAuthScreens(OAuthConsentService consentService, OAuthAdminService adminService,
            OAuthTokenPolicyService tokenPolicyService, ChoiceLists choices, PageSessions pageSessions, Clock clock,
            OAuthSettingService settingService, OAuthKeyAdminService keyAdminService,
            OAuthKeyBootstrapService keyBootstrapService, OAuthKeyStore keyStore, CiTokenService ciTokenService,
            OidcTrustService oidcTrustService, LedgerJson json) {
        this(consentService, adminService, tokenPolicyService, choices, pageSessions, clock, settingService,
                keyAdminService, keyBootstrapService, keyStore, ciTokenService, oidcTrustService, json, null);
    }

    @Autowired
    public OAuthScreens(OAuthConsentService consentService, OAuthAdminService adminService,
            OAuthTokenPolicyService tokenPolicyService, ChoiceLists choices, PageSessions pageSessions, Clock clock,
            OAuthSettingService settingService, OAuthKeyAdminService keyAdminService,
            OAuthKeyBootstrapService keyBootstrapService, OAuthKeyStore keyStore, CiTokenService ciTokenService,
            OidcTrustService oidcTrustService, LedgerJson json, GrantPresetService grantPresetService) {
        this.consentService = consentService;
        this.adminService = adminService;
        this.tokenPolicyService = tokenPolicyService;
        this.choices = choices;
        this.pageSessions = pageSessions;
        this.clock = clock;
        this.settingService = settingService;
        this.keyAdminService = keyAdminService;
        this.keyBootstrapService = keyBootstrapService;
        this.keyStore = keyStore;
        this.ciTokenService = ciTokenService;
        this.oidcTrustService = oidcTrustService;
        this.json = json;
        this.grantPresetService = grantPresetService;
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
     * assignable scopes, a fresh suggested {@code oauth:<id>} session identifier, and a bound {@code consentId}.
     */
    public PageModel consentPage(AuthorizeQuery query, OwnerIdentity actor) {
        PendingConsentView pending = consentService.createPendingConsent(query, actor);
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
                "",
                pending.consentId());
        return PageModel.of(consentModel(pending.request(), form));
    }

    /** Read-only consent page rendering without pending consent creation (unit-test compatibility). */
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
                "",
                "");
        return PageModel.of(consentModel(checked, form));
    }

    /**
     * Processes {@code POST /oauth/authorize/consent} (owner approval or denial) enforcing {@code consentId} binding
     * and returns the internal {@code 303} redirect target.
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
                submission.note() == null ? "" : submission.note(),
                submission.consentId() == null ? "" : submission.consentId());
        failure.show(() -> {
            String liveId = consentService.ensureLiveConsentId(submission.query(), submission.consentId(), actor);
            ConsentFormState recovered = new ConsentFormState(preserved.clientId(), preserved.redirectUri(),
                    preserved.responseType(), preserved.state(), preserved.codeChallenge(),
                    preserved.codeChallengeMethod(), preserved.resource(), preserved.scope(), preserved.author(),
                    preserved.selectedProjectScopes(), preserved.note(), liveId);
            return PageModel.of(consentModel(checked, recovered));
        });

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
        return consolePage(mcpResourceUrl, query, FALLBACK_CEILING);
    }

    /** Renders the expanded 7-tab {@code /oauth} owner management page using the server's {@link YamlCeiling}. */
    @Transactional(readOnly = true)
    public PageModel consolePage(String mcpResourceUrl, ConsoleQuery query, YamlCeiling ceiling) {
        return consoleModel(mcpResourceUrl, query, new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()),
                null, null, ceiling);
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

    /** Updates {@code oauth_setting} within {@code ceiling}; changing DCR settings requires step-up re-authentication. */
    public OAuthSetting updateSetting(SettingInput form, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, StepUpState stepUp, FailurePage<PageModel> failure) {
        SettingInput preserved = form == null ? new SettingInput("ON", "", "", "", "") : form;
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()), null, preserved, ceiling));
        OAuthOperationalState opState = parseOpState(preserved.opState());
        Boolean dcrEnabled = parseOptionalBoolean(preserved.dcrEnabled());
        Integer dcrMax = parseOptionalInt("dcrMaxClients", preserved.dcrMaxClients());
        List<String> redirectHosts = splitLines(preserved.dcrRedirectHostsText());
        UpdateSettingCommand cmd = new UpdateSettingCommand(opState, dcrEnabled, dcrMax, preserved.pruneRetention(),
                redirectHosts);
        OAuthSetting before = settingService.readStored();
        if (OAuthSettingService.changesDcrSettings(before, cmd)) {
            stepUp.requireVerified();
        }
        return settingService.update(cmd, ceiling, actor);
    }

    /** Immediately prunes never-used DCR clients; requires step-up re-authentication. */
    public int pruneUnusedDcr(YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireVerified();
        return adminService.pruneUnusedDcrNow(actor);
    }

    /** Clears all unconsumed pending OAuth consents; requires step-up re-authentication. */
    public int clearPendingConsents(YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireVerified();
        return consentService.clearPendingConsents(actor);
    }

    /** Revokes the selected OAuth token families in canonical lock order. */
    public int revokeSelectedFamilies(List<String> familyIds, YamlCeiling ceiling, String mcpResourceUrl,
            ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        return adminService.revokeSelectedFamilies(familyIds, actor);
    }

    /** Revokes all live OAuth token families; requires mandatory reason and step-up re-authentication. */
    public int revokeAllFamilies(String reason, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireVerified();
        return adminService.revokeAllFamilies(reason, actor);
    }

    /** Retires a {@code VERIFY_ONLY} signing key after exact typed-key-ID confirmation. */
    public OAuthKeyAdminService.Retired retireKey(String keyId, String confirmKeyId, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        if (keyId == null || keyId.isBlank()) {
            throw ValidationException.invalid("keyId", ValidationReason.REQUIRED);
        }
        if (confirmKeyId == null || !Objects.equals(confirmKeyId.strip(), keyId.strip())) {
            throw ValidationException.invalid("confirmKeyId", ValidationReason.MUST_MATCH);
        }
        return keyAdminService.retire(keyId, actor);
    }

    /** Queues a signing-key rotation request for the MCP server's next startup (no private key access here). */
    public OAuthKeyRequest requestKeyRotation(String note, YamlCeiling ceiling, String mcpResourceUrl,
            ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        return keyAdminService.requestRotation(note, actor);
    }

    /** Revokes a project CI upload token from the cross-project CI Credentials tab. */
    public void revokeCiToken(String tokenId, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        ciTokenService.revoke(tokenId, actor);
    }

    /** Pauses, resumes, or revokes a project OIDC trust policy from the cross-project CI Credentials tab. */
    public OidcTrustPolicy setCiTrustState(String policyId, String stateText, String versionText, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, StepUpState stepUp,
            FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireVerified();
        OidcTrustPolicy existing = oidcTrustService.findById(policyId)
                .orElseThrow(() -> ValidationException.invalid("policyId", ValidationReason.REQUIRED));
        OidcTrustState next = parseTrustState(stateText);
        long version = parseOptionalLong(versionText, existing.version());
        return oidcTrustService.setState(existing.id(), next, version, actor);
    }

    private Map<String, Object> consentModel(ValidatedAuthorizeRequest checked, ConsentFormState form) {
        List<ProjectView> activeProjects = choices.project(null).projects();
        Map<String, Object> model = new LinkedHashMap<>();
        putRequestFacts(model, checked);
        model.put("projects", activeProjects);
        model.put("scopes", Scope.assignable());
        model.put("presets", grantPresetService == null ? List.of() : grantPresetService.list());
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
        return consoleModel(mcpResourceUrl, query, form, null, null, FALLBACK_CEILING);
    }

    private PageModel consoleModel(String mcpResourceUrl, ConsoleQuery query, ManualClientInput form,
            TokenPolicyInput tokenPolicyOverrideForm) {
        return consoleModel(mcpResourceUrl, query, form, tokenPolicyOverrideForm, null, FALLBACK_CEILING);
    }

    private PageModel consoleModel(String mcpResourceUrl, ConsoleQuery query, ManualClientInput form,
            TokenPolicyInput tokenPolicyOverrideForm, SettingInput settingOverrideForm, YamlCeiling ceiling) {
        YamlCeiling effectiveCeiling = ceiling == null ? FALLBACK_CEILING : ceiling;
        Instant now = clock.instant();
        ConsolePage<OAuthClient> clients = CreatedCursor.decode(query.clientCursor())
                .map(after -> adminService.clientPage(!query.allClients(), after, query.limit()))
                .orElseGet(() -> adminService.clientPage(!query.allClients(), null, query.limit()));
        ConsolePage<OAuthTokenFamily> families = loadFamilies(query, now);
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
        model.put("now", now);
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
        putExtendedConsoleModel(model, query, settingOverrideForm, effectiveCeiling);
        return new PageModel(model, sessions);
    }

    private ConsolePage<OAuthTokenFamily> loadFamilies(ConsoleQuery query, Instant now) {
        if (!query.hasConnectionFilters()) {
            return CreatedCursor.decode(query.connectionCursor())
                    .map(after -> adminService.familyPage(!query.allConnections(), after, query.limit()))
                    .orElseGet(() -> adminService.familyPage(!query.allConnections(), null, query.limit()));
        }
        Instant refreshedAfter = parseRefreshedWindow(query.filterRefreshedSince(), now);
        ConnectionFilter filter = new ConnectionFilter(
                !query.allConnections(),
                blankToNull(query.filterClientId()),
                blankToNull(query.filterAuthorId()),
                blankToNull(query.filterProjectId()),
                refreshedAfter);
        return CreatedCursor.decode(query.connectionCursor())
                .map(after -> adminService.familyPageFiltered(filter, after, query.limit()))
                .orElseGet(() -> adminService.familyPageFiltered(filter, null, query.limit()));
    }

    private void putExtendedConsoleModel(Map<String, Object> model, ConsoleQuery query,
            SettingInput settingOverrideForm, YamlCeiling ceiling) {
        model.put("yamlCeiling", ceiling);
        model.put("maxPendingConsentsGlobal", OAuthConsentService.MAX_PENDING_CONSENTS_GLOBAL);
        model.put("maxPendingConsentsPerClient", OAuthConsentService.MAX_PENDING_CONSENTS_PER_CLIENT);
        model.put("livePendingConsents", consentService == null ? 0L : consentService.countLivePendingConsents());
        model.put("liveDynamicClients", adminService.liveDynamicClientCount());
        List<ProjectView> allProjects = choices == null ? List.of() : choices.projects();
        ChoiceLists.ProjectChoice projectChoice = choices == null ? null : ChoiceLists.activeOf(allProjects, null);
        model.put("oauthProjects", projectChoice == null ? List.of() : projectChoice.projects());

        OAuthSetting storedSetting = settingService == null ? OAuthSetting.defaults() : settingService.readStored();
        EffectiveSetting effectiveSetting = settingService == null
                ? new EffectiveSetting(ceiling.enabled() ? OAuthOperationalState.ON : OAuthOperationalState.OFF,
                        ceiling.dcrEnabled(), ceiling.dcrMaxClients(), ceiling.pruneRetention(), List.of(), null, null)
                : settingService.resolveEffective(ceiling);
        model.put("oauthSetting", storedSetting);
        model.put("effectiveOAuthSetting", effectiveSetting);
        SettingInput settingForm = settingOverrideForm != null
                ? settingOverrideForm
                : new SettingInput(
                        storedSetting.opState().name(),
                        storedSetting.dcrEnabledFlag() == null ? ""
                                : (storedSetting.dcrEnabledFlag() == 1 ? "true" : "false"),
                        storedSetting.dcrMaxClients() == null ? "" : Integer.toString(storedSetting.dcrMaxClients()),
                        storedSetting.pruneRetentionSec() == null ? ""
                                : OAuthTokenPolicyService.formatDuration(
                                        Duration.ofSeconds(storedSetting.pruneRetentionSec())),
                        String.join("\n", storedSetting.dcrRedirectHosts()));
        model.put("settingForm", settingForm);
        model.put("ceilingPruneRetentionText", OAuthTokenPolicyService.formatDuration(ceiling.pruneRetention()));

        List<OAuthSigningKey> keys = keyAdminService == null ? List.of() : keyAdminService.listAllKeys();
        List<OAuthKeyRequest> pendingKeyReqs = keyAdminService == null ? List.of()
                : keyAdminService.listPendingRequests();
        List<OAuthKeyRequest> recentKeyReqs = keyAdminService == null ? List.of()
                : keyAdminService.listRecentRequests(10);
        model.put("signingKeys", keys);
        model.put("pendingKeyRequests", pendingKeyReqs);
        model.put("recentKeyRequests", recentKeyReqs);
        if (keyBootstrapService != null && keyStore != null && json != null) {
            List<OAuthKeyStore.JwkKey> jwks = keyStore.toJwks(
                    keyBootstrapService.listVerifyingKeys(OAuthTokenPolicyService.MAX_ACCESS_TTL));
            model.put("jwksPreviewJson", json.write(Map.of("keys", jwks)).text());
        } else {
            model.put("jwksPreviewJson", "{\"keys\":[]}");
        }

        List<CiToken> ciTokens = ciTokenService == null ? List.of() : ciTokenService.listAll(200);
        List<OidcTrustPolicy> ciTrustPolicies = oidcTrustService == null ? List.of() : oidcTrustService.listAll(200);
        model.put("ciTokens", ciTokens);
        model.put("ciTrustPolicies", ciTrustPolicies);
        Map<String, String> allProjectNames = ChoiceLists.projectNamesById(allProjects);
        model.put("projectNames", allProjectNames);
        Set<String> ciMilestoneProjects = new LinkedHashSet<>();
        for (CiToken token : ciTokens) {
            if (token.milestoneId() != null) {
                ciMilestoneProjects.add(token.projectId());
            }
        }
        model.put("milestoneNames", choices == null || ciMilestoneProjects.isEmpty() ? Map.of()
                : choices.milestoneNamesById(ciMilestoneProjects));

        AuditPage auditPage = adminService.auditPage(query.auditAfterId(), query.limit());
        if (auditPage == null) {
            auditPage = new AuditPage(List.of(), null);
        }
        Map<Long, String> auditMethods = new LinkedHashMap<>();
        for (OwnerAuditEntry entry : auditPage.rows()) {
            auditMethods.put(entry.id(), signInMethodLabel(entry.actor()));
        }
        model.put("auditEntries", auditPage.rows());
        model.put("auditNextAfterId", auditPage.nextAfterId());
        model.put("auditActorMethods", auditMethods);
    }

    private static String signInMethodLabel(String actor) {
        if (actor == null) {
            return "unknown";
        }
        if (actor.startsWith("passkey:")) {
            return "PASSKEY";
        }
        if (actor.startsWith("oidc:")) {
            return "OIDC";
        }
        if (actor.startsWith("token:")) {
            return "TOKEN";
        }
        if (actor.startsWith("cli:")) {
            return "CLI";
        }
        if (actor.startsWith("dcr:")) {
            return "DCR";
        }
        return "OTHER";
    }

    private static Instant parseRefreshedWindow(String window, Instant now) {
        if (window == null || window.isBlank()) {
            return null;
        }
        String trimmed = window.strip();
        if ("24h".equals(trimmed)) {
            return now.minus(Duration.ofHours(24));
        }
        if ("7d".equals(trimmed)) {
            return now.minus(Duration.ofDays(7));
        }
        if ("30d".equals(trimmed)) {
            return now.minus(Duration.ofDays(30));
        }
        return null;
    }

    private static OAuthOperationalState parseOpState(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid("opState", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("opState", raw.strip().toUpperCase(Locale.ROOT), OAuthOperationalState.values());
    }

    private static OidcTrustState parseTrustState(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ValidationException.invalid("state", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("state", raw.strip().toUpperCase(Locale.ROOT), OidcTrustState.values());
    }

    private static Boolean parseOptionalBoolean(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String lower = raw.strip().toLowerCase(Locale.ROOT);
        if ("true".equals(lower) || "1".equals(lower) || "on".equals(lower)) {
            return Boolean.TRUE;
        }
        if ("false".equals(lower) || "0".equals(lower) || "off".equals(lower)) {
            return Boolean.FALSE;
        }
        throw ValidationException.invalid("dcrEnabled", ValidationReason.UNKNOWN_VALUE, List.of("true", "false"), raw);
    }

    private static Integer parseOptionalInt(String field, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid(field, ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static long parseOptionalLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid("version", ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static List<String> splitLines(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String part : rawText.split("[\\r\\n,]+")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        return List.copyOf(lines);
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.strip();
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
