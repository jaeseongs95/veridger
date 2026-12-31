// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.AuditDetail;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.oauth.OAuthAdminService.AuditPage;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OwnerAction;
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
            @Nullable Long auditAfterId, @Nullable List<OwnerAction> auditAction, @Nullable Integer auditDays,
            @Nullable String auditText) {

        /** A query without a text to look for in the audit records. */
        public static ConsoleQuery of(boolean allClients, @Nullable String clientCursor, boolean allConnections,
                @Nullable String connectionCursor, int limit, @Nullable String tab, @Nullable String filterClientId,
                @Nullable String filterAuthorId, @Nullable String filterProjectId, @Nullable String filterRefreshedSince,
                @Nullable Long auditAfterId, @Nullable List<OwnerAction> auditAction, @Nullable Integer auditDays) {
            return new ConsoleQuery(allClients, clientCursor, allConnections, connectionCursor, limit, tab, filterClientId, filterAuthorId,
                    filterProjectId, filterRefreshedSince, auditAfterId, auditAction, auditDays, null);
        }

        /** Rows a page holds when no size is asked for: as many as every list of the console (Paging). */
        public static final int DEFAULT_LIMIT = 25;

        /** The periods the audit records can be narrowed to, in days back from now. */
        public static final List<Integer> AUDIT_DAYS = List.of(7, 30, 90);

        /** The live rows of both lists, on their first pages. */
        public static final ConsoleQuery NONE = ConsoleQuery.of(false, null, false, null, DEFAULT_LIMIT);

        public static ConsoleQuery of(boolean allClients, @Nullable String clientCursor, boolean allConnections,
                @Nullable String connectionCursor, int limit) {
            return ConsoleQuery.of(allClients, clientCursor, allConnections, connectionCursor, limit, null, null, null, null, null, null, null,
                    null);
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
    private final Clock clock;
    private final OAuthSettingService settingService;
    private final SigningKeysTab signingKeys;
    private final CiCredentialsTab ciCredentials;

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
        failure.show(() -> consoleModel(mcpResourceUrl, query,
                new ManualClientInput("", "", OAuthClientAuthMethod.NONE.wireValue()), preserved, null, ceiling));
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
        signingKeys.retire(keyId, confirmKeyId, actor);
    }

    /** Queues a signing-key rotation request for the MCP server's next startup (no private key access here). */
    public void requestKeyRotation(@Nullable String note, YamlCeiling ceiling, String mcpResourceUrl,
            ConsoleQuery query, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        signingKeys.requestRotation(note, actor);
    }

    /** Revokes a project CI upload token from the cross-project CI Credentials tab. */
    public void revokeCiToken(@Nullable String tokenId, YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        ciCredentials.revokeToken(tokenId, actor);
    }

    /** Pauses, resumes, or revokes a project OIDC trust policy from the cross-project CI Credentials tab. */
    public void setCiTrustState(@Nullable String policyId, @Nullable String stateText, @Nullable String versionText,
            YamlCeiling ceiling, String mcpResourceUrl, ConsoleQuery query, OwnerIdentity actor, StepUpState stepUp,
            FailurePage<PageModel> failure) {
        failure.show(() -> consolePage(mcpResourceUrl, query, ceiling));
        ciCredentials.setTrustState(policyId, stateText, versionText, actor, stepUp);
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
        if (query.hasConnectionFilters()) {
            // the totals above are of all families; the pages of a filtered list are of those that match
            model.put("familyMatching", adminService.countFamilies(connectionFilter(query, now)));
        }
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
        return PageModel.of(model);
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
        ConnectionFilter filter = connectionFilter(query, now);
        return CreatedCursor.decode(query.connectionCursor())
                .map(after -> adminService.familyPageFiltered(filter, after, query.limit()))
                .orElseGet(() -> adminService.familyPageFiltered(filter, null, query.limit()));
    }

    private static ConnectionFilter connectionFilter(ConsoleQuery query, Instant now) {
        return new ConnectionFilter(
                !query.allConnections(),
                blankToNull(query.filterClientId()),
                blankToNull(query.filterAuthorId()),
                blankToNull(query.filterProjectId()),
                RefreshedWindow.startBefore(query.filterRefreshedSince(), now));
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

        signingKeys.put(model);
        Map<String, String> allProjectNames = ChoiceLists.projectNamesById(allProjects);
        model.put("projectNames", allProjectNames);
        ciCredentials.put(model);

        Instant auditSince = query.auditDays() == null ? null : clock.instant().minus(Duration.ofDays(query.auditDays()));
        String auditText = blankToNull(query.auditText());
        AuditPage auditPage = auditText == null
                ? adminService.auditPage(query.auditAfterId(), query.auditAction(), auditSince, query.limit())
                : adminService.auditPage(query.auditAfterId(), query.auditAction(), auditSince, auditText, query.limit());
        Map<Long, String> auditMethods = new LinkedHashMap<>();
        for (OwnerAuditEntry entry : auditPage.rows()) {
            auditMethods.put(entry.id(), signInMethodLabel(entry.actor()));
        }
        // a record whose subject is a client is told by the name of that client, not by a piece of its id
        List<String> auditClientIds = auditPage.rows().stream().map(entry -> VisibleText.stripEdges(entry.subject()))
                .filter(subject -> subject.startsWith("oc_")).toList();
        Map<String, String> auditClientNames = new LinkedHashMap<>();
        if (!auditClientIds.isEmpty()) {
            adminService.clientsOf(auditClientIds)
                    .forEach((id, client) -> auditClientNames.put(id, client.clientName()));
        }
        model.put("auditClientNames", auditClientNames);
        model.put("auditEntries", auditPage.rows().stream().map(AuditEntryView::of).toList());
        model.put("auditNextAfterId", auditPage.nextAfterId());
        model.put("auditActorMethods", auditMethods);
        model.put("auditActions", OAuthAdminService.OAUTH_AND_CI_AUDIT_ACTIONS.stream().map(OwnerAction::name).toList());
        model.put("auditDayChoices", ConsoleQuery.AUDIT_DAYS);
    }

    /** A row of the audit trail with its detail also split into its pairs. */
    public record AuditEntryView(Long id, Instant at, String actor, OwnerAction operation, String subject,
            @Nullable String detail, List<AuditDetail.Pair> details) {

        static AuditEntryView of(OwnerAuditEntry entry) {
            return new AuditEntryView(entry.id(), entry.at(), entry.actor(), entry.operation(), entry.subject(),
                    entry.detail(), AuditDetail.pairs(entry.detail()));
        }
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

    private static @Nullable Boolean parseOptionalBoolean(@Nullable String raw) {
        String given = VisibleText.token(raw);
        return switch (given.toLowerCase(Locale.ROOT)) {
            case "" -> null;
            case "true", "1", "on" -> Boolean.TRUE;
            case "false", "0", "off" -> Boolean.FALSE;
            default -> throw ValidationException.invalid("dcrEnabled", ValidationReason.UNKNOWN_VALUE, List.of("true", "false"), given);
        };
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
}
