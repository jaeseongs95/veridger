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
import java.util.stream.Collectors;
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
import org.veridger.domain.model.GrantPreset;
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
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.DurationText;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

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
@RequiredArgsConstructor
public class OAuthScreens {

    /** The most upload tokens, and the most trust policies, that the list of all projects shows. */
    private static final int CI_LIST_LIMIT = 200;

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

    /** Form payload for manual client registration on {@code /oauth}. */
    public record ManualClientInput(@Nullable String clientName, @Nullable String redirectUrisText,
            @Nullable String authMethod) {
    }

    /**
     * Form payload for editing a live manual client on {@code /oauth}; {@code shown} is the fingerprint of the values that the page
     * showed ({@link OAuthAdminService#shown}).
     */
    public record EditManualClientInput(@Nullable String clientId, @Nullable String clientName,
            @Nullable String redirectUrisText, @Nullable String shown) {
    }

    /**
     * Form payload for updating the OAuth access and refresh token lifetimes on {@code /oauth}; {@code shown} is the fingerprint of
     * the stored policy that the page showed ({@link StoredTokenPolicy#shown}).
     */
    public record TokenPolicyInput(@Nullable String accessTokenTtl, @Nullable String refreshTokenTtl, @Nullable String shown) {
    }

    /**
     * Form payload for updating {@code oauth_setting} within the server YAML ceiling; {@code shown} is the fingerprint of the stored
     * values that the page showed ({@link OAuthSettingService#shown}).
     */
    public record SettingInput(@Nullable String opState, @Nullable String dcrEnabled, @Nullable String dcrMaxClients,
            @Nullable String pruneRetention, @Nullable String dcrRedirectHostsText, @Nullable String shown) {
    }

    /**
     * What the console lists show: each list all its rows or only the live ones, the cursor of its page, optional
     * connection filters, audit cursor, and the rows a page holds.
     */
    public record ConsoleQuery(boolean allClients, @Nullable String clientCursor, boolean allConnections,
            @Nullable String connectionCursor, int limit, @Nullable String tab, @Nullable String filterClientId,
            @Nullable String filterAuthorId, @Nullable String filterProjectId, @Nullable String filterRefreshedSince,
            @Nullable Long auditAfterId) {

        /** Rows a page holds when no size is asked for. */
        public static final int DEFAULT_LIMIT = 50;

        /** The live rows of both lists, on their first pages. */
        public static final ConsoleQuery NONE = new ConsoleQuery(false, null, false, null, DEFAULT_LIMIT);

        public ConsoleQuery(boolean allClients, @Nullable String clientCursor, boolean allConnections,
                @Nullable String connectionCursor, int limit) {
            this(allClients, clientCursor, allConnections, connectionCursor, limit, null, null, null, null, null, null);
        }

        public boolean hasConnectionFilters() {
            return !VisibleText.token(filterClientId).isEmpty()
                    || !VisibleText.token(filterAuthorId).isEmpty()
                    || !VisibleText.token(filterProjectId).isEmpty()
                    || !VisibleText.token(filterRefreshedSince).isEmpty();
        }
    }

    /** One-time result shown to the owner immediately after manual client registration. */
    public record CreatedManualClient(String clientId, String clientName, String authMethod,
            @Nullable String clientSecret) {
    }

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

    /** Renders the expanded 7-tab {@code /oauth} owner management page using the server's {@link YamlCeiling}. */
    @Transactional(readOnly = true)
    public PageModel consolePage(String mcpResourceUrl, ConsoleQuery query, YamlCeiling ceiling) {
        return consoleModel(mcpResourceUrl, query, new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()),
                null, null, ceiling);
    }

    /** Registers a manual OAuth client from {@code POST /oauth/clients} and returns its one-time credentials. */
    public CreatedManualClient createManualClient(@Nullable ManualClientInput form, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        ManualClientInput preserved = form == null
                ? new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue())
                : new ManualClientInput(
                        form.clientName() == null ? "" : form.clientName(),
                        form.redirectUrisText() == null ? "" : form.redirectUrisText(),
                        form.authMethod() == null ? OAuthClientAuthMethod.NONE.wireValue() : form.authMethod());
        failure.show(() -> consoleModel(mcpResourceUrl, query, preserved, null, null, ceiling));
        if (form == null || VisibleText.token(form.clientName()).isEmpty()) {
            throw ValidationException.invalid("clientName", ValidationReason.REQUIRED);
        }
        List<String> uris = splitLines(preserved.redirectUrisText());
        if (uris.isEmpty()) {
            throw ValidationException.invalid("redirectUrisText", ValidationReason.REQUIRED);
        }
        requireValidLines(preserved.redirectUrisText());
        String rawMethod = VisibleText.token(preserved.authMethod());
        Optional<OAuthClientAuthMethod> parsedMethod = rawMethod.isEmpty() ? Optional.of(OAuthClientAuthMethod.NONE)
                : OAuthClientAuthMethod.fromWireValue(rawMethod);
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
    public OAuthClient updateManualClient(@Nullable EditManualClientInput form, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        if (form == null || VisibleText.token(form.clientId()).isEmpty()) {
            throw ValidationException.invalid("clientId", ValidationReason.REQUIRED);
        }
        if (VisibleText.token(form.clientName()).isEmpty()) {
            throw ValidationException.invalid("clientName", ValidationReason.REQUIRED);
        }
        String redirectUrisText = form.redirectUrisText();
        List<String> uris = splitLines(redirectUrisText);
        if (redirectUrisText == null || uris.isEmpty()) {
            throw ValidationException.invalid("redirectUrisText", ValidationReason.REQUIRED);
        }
        requireValidLines(redirectUrisText);
        return adminService.updateManualClient(
                new UpdateManualClientCommand(form.clientId(), form.clientName(), uris), form.shown(), actor);
    }

    /**
     * Revokes an OAuth client and cascades revocation to its active token families, once {@code confirmName} is the name of
     * the client; any other text refuses the revocation and changes nothing. A client that does not exist is left to the
     * revocation, which refuses it.
     */
    public void revokeClient(@Nullable String clientId, @Nullable String confirmName, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        adminService.findClient(clientId).map(client -> VisibleText.token(client.clientName()))
                .filter(name -> !Objects.equals(VisibleText.token(confirmName), name)).ifPresent(name -> {
                    throw ValidationException.invalid("confirmName", ValidationReason.MUST_MATCH, name);
                });
        adminService.revokeClient(clientId, actor);
    }

    /** Revokes an individual OAuth token family immediately. */
    public void revokeFamily(@Nullable String familyId, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        adminService.revokeTokenFamily(familyId, actor);
    }

    /** Saves owner-configured OAuth access and refresh token lifetimes from {@code POST /oauth/token-policy}. */
    public StoredTokenPolicy updateTokenPolicy(@Nullable TokenPolicyInput form, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        TokenPolicyInput preserved = form == null
                ? new TokenPolicyInput("", "", null)
                : new TokenPolicyInput(
                        form.accessTokenTtl() == null ? "" : form.accessTokenTtl(),
                        form.refreshTokenTtl() == null ? "" : form.refreshTokenTtl(), form.shown());
        failure.show(() -> consoleModel(mcpResourceUrl, query, new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()), preserved, null,
                ceiling));
        return tokenPolicyService.updatePolicy(preserved.accessTokenTtl(), preserved.refreshTokenTtl(), preserved.shown(),
                actor);
    }

    /**
     * Clears the database token lifetime override so the MCP server uses {@code local.yaml} / defaults, when the stored policy is
     * still the one that the page showed ({@code shown}).
     */
    public StoredTokenPolicy resetTokenPolicy(@Nullable String shown, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        return tokenPolicyService.resetPolicy(shown, actor);
    }

    /** Updates {@code oauth_setting} within {@code ceiling}; changing DCR settings requires step-up re-authentication. */
    public void updateSetting(@Nullable SettingInput form, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, StepUpState stepUp, FailurePage<PageModel> failure) {
        SettingInput preserved = form == null ? new SettingInput(OAuthOperationalState.ON.name(), "", "", "", "", null) : form;
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()), null, preserved, ceiling));
        OAuthOperationalState opState = parseOpState(preserved.opState());
        Boolean dcrEnabled = parseOptionalBoolean(preserved.dcrEnabled());
        Integer dcrMax = parseDcrMaxClients(preserved.dcrMaxClients());
        List<String> redirectHosts = splitLines(preserved.dcrRedirectHostsText());
        UpdateSettingCommand cmd = new UpdateSettingCommand(opState, dcrEnabled, dcrMax, preserved.pruneRetention(),
                redirectHosts);
        settingService.update(cmd, preserved.shown(), ceiling, actor, stepUp::requireAndConsume);
    }

    /** Immediately prunes never-used DCR clients; requires step-up re-authentication. */
    public void pruneUnusedDcr(YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireAndConsume();
        adminService.pruneUnusedDcrNow(actor);
    }

    /** Clears all unconsumed pending OAuth consents; requires step-up re-authentication. */
    public void clearPendingConsents(YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor,
            StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        stepUp.requireAndConsume();
        consentService.clearPendingConsents(actor);
    }

    /** Revokes the selected OAuth token families in canonical lock order. */
    public void revokeSelectedFamilies(@Nullable List<@Nullable String> familyIds, YamlCeiling ceiling,
            String mcpResourceUrl,
            ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        adminService.revokeSelectedFamilies(familyIds, actor);
    }

    /** Revokes all live OAuth token families; requires mandatory reason and step-up re-authentication. */
    public void revokeAllFamilies(@Nullable String reason, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, StepUpState stepUp, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        adminService.revokeAllFamilies(reason, actor, stepUp::requireAndConsume);
    }

    /** Retires a {@code VERIFY_ONLY} signing key after exact typed-key-ID confirmation. */
    public void retireKey(@Nullable String keyId, @Nullable String confirmKeyId, YamlCeiling ceiling,
            String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        String id = VisibleText.token(keyId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("keyId", ValidationReason.REQUIRED);
        }
        if (!Objects.equals(VisibleText.token(confirmKeyId), id)) {
            throw ValidationException.invalid("confirmKeyId", ValidationReason.MUST_MATCH, id);
        }
        keyAdminService.retire(id, actor);
    }

    /** Queues a signing-key rotation request for the MCP server's next startup (no private key access here). */
    public void requestKeyRotation(@Nullable String note, YamlCeiling ceiling, String mcpResourceUrl,
            ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        keyAdminService.requestRotation(note, actor);
    }

    /** Revokes a project CI upload token from the cross-project CI Credentials tab. */
    public void revokeCiToken(@Nullable String tokenId, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        ciTokenService.revoke(tokenId, actor);
    }

    /** Pauses, resumes, or revokes a project OIDC trust policy from the cross-project CI Credentials tab. */
    public void setCiTrustState(@Nullable String policyId, @Nullable String stateText, @Nullable String versionText,
            YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, StepUpState stepUp,
            FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        String id = VisibleText.token(policyId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("policyId", ValidationReason.REQUIRED);
        }
        OidcTrustState next = parseTrustState(stateText);
        long version = parseVersion(versionText);
        // refuses an id that names no policy
        oidcTrustService.setState(id, next, version, actor, stepUp::requireAndConsume);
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

    private PageModel consoleModel(String mcpResourceUrl, ConsoleQuery query, ManualClientInput form,
            @Nullable TokenPolicyInput tokenPolicyOverrideForm, @Nullable SettingInput settingOverrideForm,
            YamlCeiling ceiling) {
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
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("now", now);
        model.put("clients", clients.rows());
        model.put("clientShown", clients.rows().stream()
                .collect(Collectors.toMap(OAuthClient::clientId, OAuthAdminService::shown)));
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
        model.put("tokenPolicy", storedPolicy);
        model.put("tokenPolicyForm", tokenPolicyOverrideForm != null ? tokenPolicyOverrideForm : formOf(storedPolicy));
        model.put("tokenPolicyAccessRange", DurationText.format(OAuthTokenLifetimes.MIN_ACCESS)
                + " – " + DurationText.format(OAuthTokenLifetimes.MAX_ACCESS));
        model.put("tokenPolicyRefreshRange", DurationText.format(OAuthTokenLifetimes.MIN_REFRESH)
                + " – " + DurationText.format(OAuthTokenLifetimes.MAX_REFRESH));
        putExtendedConsoleModel(model, query, settingOverrideForm, ceiling);
        return new PageModel(model, sessions);
    }

    /** The form of the stored policy, which shows the defaults while none is stored. */
    private static TokenPolicyInput formOf(StoredTokenPolicy stored) {
        Duration access = stored.accessTokenTtl();
        Duration refresh = stored.refreshTokenTtl();
        return access == null || refresh == null
                ? new TokenPolicyInput(DurationText.format(OAuthTokenPolicyService.DEFAULT_ACCESS_TTL),
                        DurationText.format(OAuthTokenPolicyService.DEFAULT_REFRESH_TTL), stored.shown())
                : new TokenPolicyInput(DurationText.format(access), DurationText.format(refresh), stored.shown());
    }

    private ConsolePage<OAuthTokenFamily> loadFamilies(ConsoleQuery query, Instant now) {
        if (!query.hasConnectionFilters()) {
            return CreatedCursor.decode(query.connectionCursor())
                    .map(after -> adminService.familyPage(!query.allConnections(), after, query.limit()))
                    .orElseGet(() -> adminService.familyPage(!query.allConnections(), null, query.limit()));
        }
        Instant refreshedAfter = RefreshedWindow.startBefore(query.filterRefreshedSince(), now);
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

    private void putExtendedConsoleModel(Map<String, @Nullable Object> model, ConsoleQuery query,
            @Nullable SettingInput settingOverrideForm, YamlCeiling ceiling) {
        model.put("yamlCeiling", ceiling);
        model.put("livePendingConsents", consentService.countLivePendingConsents());
        model.put("liveDynamicClients", adminService.liveDynamicClientCount());
        List<ProjectView> allProjects = choices.projects();
        model.put("oauthProjects", ChoiceLists.activeOf(allProjects, null).projects());

        OAuthSetting storedSetting = settingService.readStored();
        EffectiveSetting effectiveSetting = settingService.resolveEffective(ceiling);
        model.put("oauthSetting", storedSetting);
        model.put("effectiveOAuthSetting", effectiveSetting);
        SettingInput settingForm = settingOverrideForm != null
                ? settingOverrideForm
                : new SettingInput(
                        storedSetting.opState().name(),
                        storedSetting.dcrEnabledFlag() == null ? ""
                                : Boolean.toString(storedSetting.dcrEnabledFlag() == 1),
                        storedSetting.dcrMaxClients() == null ? "" : Integer.toString(storedSetting.dcrMaxClients()),
                        storedSetting.pruneRetentionSec() == null ? ""
                                : DurationText.format(
                                        Duration.ofSeconds(storedSetting.pruneRetentionSec())),
                        String.join("\n", storedSetting.dcrRedirectHosts()), OAuthSettingService.shown(storedSetting));
        model.put("settingForm", settingForm);
        model.put("ceilingPruneRetentionText", DurationText.format(ceiling.pruneRetention()));

        List<OAuthSigningKey> keys = keyAdminService.listAllKeys();
        List<OAuthKeyRequest> pendingKeyReqs = keyAdminService.listPendingRequests();
        List<OAuthKeyRequest> recentKeyReqs = keyAdminService.listRecentRequests(10);
        model.put("signingKeys", keys);
        model.put("pendingKeyRequests", pendingKeyReqs);
        model.put("recentKeyRequests", recentKeyReqs);
        List<OAuthKeyStore.JwkKey> jwks = keyStore.toJwks(
                keyBootstrapService.listVerifyingKeys(OAuthTokenLifetimes.MAX_ACCESS));
        model.put("jwksPreviewJson", json.write(Map.of("keys", jwks)).text());

        // one more than the lists show, so that the page can say when a list is cut
        List<CiToken> readTokens = ciTokenService.listAll(CI_LIST_LIMIT + 1);
        List<OidcTrustPolicy> readPolicies = oidcTrustService.listAll(CI_LIST_LIMIT + 1);
        List<CiToken> ciTokens = readTokens.stream().limit(CI_LIST_LIMIT).toList();
        model.put("ciTokens", ciTokens);
        model.put("ciTokensCut", readTokens.size() > CI_LIST_LIMIT);
        model.put("ciTrustPolicies", readPolicies.stream().limit(CI_LIST_LIMIT).toList());
        model.put("ciTrustPoliciesCut", readPolicies.size() > CI_LIST_LIMIT);
        model.put("ciListLimit", CI_LIST_LIMIT);
        Map<String, String> allProjectNames = ChoiceLists.projectNamesById(allProjects);
        model.put("projectNames", allProjectNames);
        Set<String> ciMilestoneProjects = new LinkedHashSet<>();
        for (CiToken token : ciTokens) {
            if (token.milestoneId() != null) {
                ciMilestoneProjects.add(token.projectId());
            }
        }
        model.put("milestoneNames", ciMilestoneProjects.isEmpty() ? Map.of()
                : choices.milestoneNamesById(ciMilestoneProjects));

        AuditPage auditPage = adminService.auditPage(query.auditAfterId(), query.limit());
        Map<Long, String> auditMethods = new LinkedHashMap<>();
        for (OwnerAuditEntry entry : auditPage.rows()) {
            auditMethods.put(entry.id(), signInMethodLabel(entry.actor()));
        }
        model.put("auditEntries", auditPage.rows());
        model.put("auditNextAfterId", auditPage.nextAfterId());
        model.put("auditActorMethods", auditMethods);
    }

    private static String signInMethodLabel(String actor) {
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

    private static OAuthOperationalState parseOpState(@Nullable String raw) {
        String state = VisibleText.token(raw);
        if (state.isEmpty()) {
            throw ValidationException.invalid("opState", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("opState", state.toUpperCase(Locale.ROOT), OAuthOperationalState.values());
    }

    private static OidcTrustState parseTrustState(@Nullable String raw) {
        String state = VisibleText.token(raw);
        if (state.isEmpty()) {
            throw ValidationException.invalid("state", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("state", state.toUpperCase(Locale.ROOT), OidcTrustState.values());
    }

    private static @Nullable Boolean parseOptionalBoolean(@Nullable String raw) {
        String lower = VisibleText.token(raw).toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return null;
        }
        if ("true".equals(lower) || "1".equals(lower) || "on".equals(lower)) {
            return Boolean.TRUE;
        }
        if ("false".equals(lower) || "0".equals(lower) || "off".equals(lower)) {
            return Boolean.FALSE;
        }
        throw ValidationException.invalid("dcrEnabled", ValidationReason.UNKNOWN_VALUE, List.of("true", "false"), raw);
    }

    private static @Nullable Integer parseDcrMaxClients(@Nullable String raw) {
        String max = VisibleText.token(raw);
        if (max.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(max);
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid("dcrMaxClients", ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static long parseVersion(@Nullable String raw) {
        String version = VisibleText.token(raw);
        if (version.isEmpty()) {
            throw ValidationException.invalid("version", ValidationReason.REQUIRED);
        }
        try {
            return Long.parseLong(version);
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid("version", ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static List<String> splitLines(@Nullable String rawText) {
        if (rawText == null) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String part : rawText.split("[\\r\\n,]+")) {
            String trimmed = VisibleText.token(part);
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        return List.copyOf(lines);
    }

    private static @Nullable String blankToNull(@Nullable String raw) {
        String text = VisibleText.token(raw);
        return text.isEmpty() ? null : text;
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

    /**
     * Refuses the redirect URIs as typed when a line holds one that the policy does not accept, naming the lines (counted
     * from 1) so the owner sees which to correct; the policy itself is checked again when the client is registered.
     */
    static void requireValidLines(String rawText) {
        String[] lines = rawText.split("\\r\\n|\\r|\\n", -1);
        List<String> wrong = new ArrayList<>();
        for (int line = 0; line < lines.length; line++) {
            for (String part : lines[line].split(",")) {
                String uri = VisibleText.token(part);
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
