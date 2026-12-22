// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthClientRepository.Totals;
import org.veridger.database.repository.OAuthKeyRequestRepository;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthSettingRepository.SettingRow;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.PruneResult;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security and edge-case boundary tests for {@link OAuthConsentService}, {@link OAuthSettingService},
 * {@link OAuthAdminService}, {@link OAuthKeyBootstrapService}, {@link OAuthKeyAdminService}, and
 * {@link OAuthPruneService}.
 */
class OAuthServicesBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final LedgerJson JSON = new LedgerJson(JsonMapper.builder().build());
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");
    private static final String CHALLENGE = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";
    private static final String RESOURCE = "https://mcp.example/mcp";
    private static final String REDIRECT = "http://127.0.0.1:8080/cb";

    private static OwnerAuditWriter auditWriter(IdAllocator ids) {
        OwnerAuditRepository auditRepo = mock(OwnerAuditRepository.class);
        when(ids.next(Counter.OWNER_AUDIT)).thenReturn(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
        return new OwnerAuditWriter(auditRepo, ids, FIXED_CLOCK);
    }

    private static AuthorizeQuery sampleQuery() {
        return new AuthorizeQuery("oc_1", REDIRECT, "code", "st1", CHALLENGE, "S256", RESOURCE, "mcp:tools", RESOURCE);
    }

    @Test
    @DisplayName("OAuthConsentService requires every collaborator, always applies the operational state, and enforces pending consent caps, lock races and field binding mismatches")
    void oauthConsentServiceBoundaries() {
        OAuthClientRepository clients = mock(OAuthClientRepository.class);
        OAuthAuthCodeRepository authCodes = mock(OAuthAuthCodeRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ProjectPinner pinner = mock(ProjectPinner.class);
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        SessionGrantRepository sessionGrants = mock(SessionGrantRepository.class);
        GrantStateRepository grantState = mock(GrantStateRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        OwnerAuditWriter audit = auditWriter(ids);
        OAuthPendingConsentRepository pending = mock(OAuthPendingConsentRepository.class);
        OAuthSettingRepository settings = mock(OAuthSettingRepository.class);

        ClientRow liveClient = new ClientRow("oc_1", null, "Test Client",
                JsonDocument.of("[\"" + REDIRECT + "\"]"), OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE,
                NOW, ACTOR.value(), null, null);
        when(clients.findByClientId("oc_1")).thenReturn(Optional.of(liveClient));

        // every collaborator is required: no constructor leaves the operational state or pending consents unchecked
        assertThatThrownBy(() -> new OAuthConsentService(clients, authCodes, projects, pinner, sessions, sessionGrants,
                grantState, ids, JSON, audit, FIXED_CLOCK, pending, null))
                .isInstanceOf(NullPointerException.class).hasMessage("settings");
        assertThatThrownBy(() -> new OAuthConsentService(clients, authCodes, projects, pinner, sessions, sessionGrants,
                grantState, ids, JSON, audit, FIXED_CLOCK, null, settings))
                .isInstanceOf(NullPointerException.class).hasMessage("pendingConsents");

        // Full constructor with settings that hold a list of hosts and settings that hold none
        OAuthConsentService service = new OAuthConsentService(clients, authCodes, projects, pinner, sessions,
                sessionGrants, grantState, ids, JSON, audit, FIXED_CLOCK, pending, settings);
        when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, null, null, null,
                JsonDocument.of("[\"app.example.com\"]"), null, null));
        assertThat(service.validateAuthorizeRequest(sampleQuery()).client()
                .clientId()).isEqualTo("oc_1");
        when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, null, null, null,
                null, null, null));
        assertThat(service.validateAuthorizeRequest(sampleQuery()).client()
                .clientId()).isEqualTo("oc_1");

        AuthorizeQuery query = sampleQuery();

        // the operational state is always read: OFF hides the flow, PAUSED refuses it
        when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.OFF, null, null, null, null, null, null));
        assertThatThrownBy(() -> service.validateAuthorizeRequest(query))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "oauth", "disabled"));
        when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.PAUSED, null, null, null, null, null, null));
        assertThatThrownBy(() -> service.validateAuthorizeRequest(query))
                .satisfies(refusal("oauth", ValidationReason.OAUTH_PAUSED));
        when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, null, null, null, null, null, null));
        assertThatThrownBy(() -> service.approveWithConsent(new ApproveCommand(query, null, List.of(), null), null, ACTOR))
                .isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED);

        // createPendingConsent: global cap before lock, global/per-client cap AFTER lock, lockLive=false race
        when(pending.countLive(NOW)).thenReturn((long) OAuthConsentService.MAX_PENDING_CONSENTS_GLOBAL);
        assertThatThrownBy(() -> service.createPendingConsent(query, ACTOR))
                .satisfies(refusal("consent", ValidationReason.OAUTH_PAUSED));

        when(pending.countLive(NOW)).thenReturn(0L, (long) OAuthConsentService.MAX_PENDING_CONSENTS_GLOBAL);
        when(pending.countLiveByClient("oc_1", NOW)).thenReturn(0L);
        when(ids.next(Counter.OAUTH_AUTH_CODE)).thenReturn(10L, 11L, 12L, 13L);
        assertThatThrownBy(() -> service.createPendingConsent(query, ACTOR))
                .satisfies(refusal("consent", ValidationReason.OAUTH_PAUSED));

        when(pending.countLive(NOW)).thenReturn(0L);
        when(pending.countLiveByClient("oc_1", NOW))
                .thenReturn(0L, (long) OAuthConsentService.MAX_PENDING_CONSENTS_PER_CLIENT);
        assertThatThrownBy(() -> service.createPendingConsent(query, ACTOR))
                .satisfies(refusal("consent", ValidationReason.OAUTH_PAUSED));

        when(pending.countLiveByClient("oc_1", NOW)).thenReturn(0L);
        when(clients.lockLive("oc_1")).thenReturn(false);
        assertThatThrownBy(() -> service.createPendingConsent(query, ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "oauth_client", "oc_1"));

        // approveWithConsent: null command & consume() race inside recordFirst
        assertThatThrownBy(() -> service.approveWithConsent(null, "ocn_1", ACTOR))
                .satisfies(refusal("authorize", ValidationReason.REQUIRED));
        OAuthPendingConsent matching = new OAuthPendingConsent("ocn_ok", "oc_1", ACTOR.value(), REDIRECT, "st1",
                CHALLENGE, RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null);
        when(pending.findByConsentId("ocn_ok")).thenReturn(Optional.of(matching));
        when(clients.lockLive("oc_1")).thenReturn(true);
        when(pending.consume("ocn_ok", ACTOR.value(), NOW)).thenReturn(false);
        assertThatThrownBy(() -> service.approveWithConsent(new ApproveCommand(query, null, List.of(), null),
                "ocn_ok", ACTOR))
                .satisfies(failedWith(ConflictCode.OAUTH_CONSENT_CHANGED, "oauth_pending_consent"));

        // denyWithConsent: lockLive=false -> NOT_FOUND, consume=false -> OAUTH_CONSENT_CHANGED
        when(clients.lockLive("oc_1")).thenReturn(false);
        assertThatThrownBy(() -> service.denyWithConsent(query, "ocn_ok", ACTOR))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "oauth_client", "oc_1"));
        when(clients.lockLive("oc_1")).thenReturn(true);
        assertThatThrownBy(() -> service.denyWithConsent(query, "ocn_ok", ACTOR))
                .satisfies(failedWith(ConflictCode.OAUTH_CONSENT_CHANGED, "oauth_pending_consent"));

        // Every single field mismatch in verifyPendingConsentMatches & ensureLiveConsentId
        List<OAuthPendingConsent> mismatchedRows = List.of(
                new OAuthPendingConsent("ocn_m", "oc_1", "passkey:other", REDIRECT, "st1", CHALLENGE, RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_other", ACTOR.value(), REDIRECT, "st1", CHALLENGE, RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), "http://127.0.0.1:9999/cb", "st1", CHALLENGE, RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), REDIRECT, "st_other", CHALLENGE, RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), REDIRECT, "st1", "X".repeat(43), RESOURCE, "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), REDIRECT, "st1", CHALLENGE, "https://other.example/mcp", "mcp:tools", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), REDIRECT, "st1", CHALLENGE, RESOURCE, "mcp:tools offline_access", NOW, NOW.plusSeconds(600), null),
                new OAuthPendingConsent("ocn_m", "oc_1", ACTOR.value(), REDIRECT, "st1", CHALLENGE, RESOURCE, "mcp:tools", NOW.minusSeconds(100), NOW.minusSeconds(1), null));
        for (OAuthPendingConsent bad : mismatchedRows) {
            when(pending.findByConsentId("ocn_m")).thenReturn(Optional.of(bad));
            assertThatThrownBy(() -> service.denyWithConsent(query, "ocn_m", ACTOR))
                    .satisfies(failedWith(ConflictCode.OAUTH_CONSENT_CHANGED, "oauth_pending_consent"));
            // ensureLiveConsentId recovers by creating a fresh consentId
            assertThat(service.ensureLiveConsentId(query, "ocn_m", ACTOR)).startsWith("ocn_");
        }
        // ensureLiveConsentId keeps matching live consentId & recreates when blank/null
        assertThat(service.ensureLiveConsentId(query, "ocn_ok", ACTOR)).isEqualTo("ocn_ok");
        assertThat(service.ensureLiveConsentId(query, null, ACTOR)).startsWith("ocn_");
        assertThat(service.ensureLiveConsentId(query, "  ", ACTOR)).startsWith("ocn_");
    }

    @Test
    @DisplayName("OAuthSettingService enforces YAML ceiling clamping, validation errors, narrow-only CLI recovery, and DCR change detection")
    void oauthSettingServiceBoundaries() {
        // YamlCeiling and EffectiveSetting compact constructors
        YamlCeiling clamped = new YamlCeiling(true, true, 0, null);
        assertThat(clamped.dcrMaxClients()).isEqualTo(OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS);
        assertThat(clamped.pruneRetention()).isEqualTo(OAuthSettingService.DEFAULT_PRUNE_RETENTION);

        YamlCeiling tooShortRet = new YamlCeiling(true, true, 999_999, Duration.ofMinutes(1));
        assertThat(tooShortRet.dcrMaxClients()).isEqualTo(OAuthSettingService.MAX_DCR_MAX_CLIENTS);
        assertThat(tooShortRet.pruneRetention()).isEqualTo(OAuthSettingService.DEFAULT_PRUNE_RETENTION);

        EffectiveSetting effNullHosts = new EffectiveSetting(OAuthOperationalState.ON, false, 10,
                Duration.ofDays(1), null, null, null);
        assertThat(effNullHosts.dcrRedirectHosts()).isEmpty();

        OAuthSettingRepository repo = mock(OAuthSettingRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        OAuthSettingService service = new OAuthSettingService(repo, JSON, auditWriter(ids), FIXED_CLOCK);

        // resolveEffective clamping: stored retention < MIN_RETENTION and > ceiling, with a stored list of hosts and with none
        YamlCeiling ceiling = new YamlCeiling(true, true, 50, Duration.ofDays(3));
        when(repo.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, 1, 20, 60,
                JsonDocument.of("[\"app.example.com\"]"), null, null));
        EffectiveSetting minClamped = service.resolveEffective(ceiling);
        assertThat(minClamped.pruneRetention()).isEqualTo(OAuthPruneService.MIN_RETENTION);
        assertThat(minClamped.dcrRedirectHosts()).containsExactly("app.example.com");

        when(repo.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, 1, 20, 86400 * 10, null, null, null));
        EffectiveSetting maxClamped = service.resolveEffective(ceiling);
        assertThat(maxClamped.pruneRetention()).isEqualTo(Duration.ofDays(3));
        assertThat(maxClamped.dcrRedirectHosts()).isEmpty();

        // resolveEffective with all-null stored settings (defaults) under enabled and disabled YAML ceilings
        when(repo.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, null, null, null, null, null, null));
        EffectiveSetting fromCeiling = service.resolveEffective(ceiling);
        assertThat(fromCeiling.dcrEnabled()).isTrue();
        assertThat(fromCeiling.dcrMaxClients()).isEqualTo(50);
        assertThat(fromCeiling.pruneRetention()).isEqualTo(Duration.ofDays(3));
        EffectiveSetting disabledEff = service.resolveEffective(new YamlCeiling(false, false, 50, Duration.ofDays(3)));
        assertThat(disabledEff.opState()).isEqualTo(OAuthOperationalState.OFF);
        assertThat(disabledEff.dcrEnabled()).isFalse();

        // update validation boundaries
        assertThatThrownBy(() -> service.update(null, ceiling, ACTOR))
                .satisfies(refusal("op_state", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.update(new UpdateSettingCommand(null, null, null, null, List.of()), ceiling, ACTOR))
                .satisfies(refusal("op_state", ValidationReason.REQUIRED));
        YamlCeiling disabledCeiling = new YamlCeiling(false, true, 50, Duration.ofDays(3));
        assertThatThrownBy(() -> service.update(new UpdateSettingCommand(OAuthOperationalState.PAUSED, true, null, null, List.of()),
                disabledCeiling, ACTOR)).satisfies(refusal("dcr_enabled", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));
        assertThatThrownBy(() -> service.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, 0, null, List.of()),
                ceiling, ACTOR)).satisfies(refusal("dcr_max_clients", ValidationReason.OUT_OF_RANGE, "1", "50"));

        // Blank pruneRetentionText leaves pruneSec=null
        when(repo.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, null, null, null, null, null, null));
        OAuthSetting saved = service.update(new UpdateSettingCommand(OAuthOperationalState.ON, false, 10, "   ", List.of()),
                ceiling, ACTOR);
        assertThat(saved.pruneRetentionSec()).isNull();

        // narrowOperationalState: null target rejected, ON rejected, PAUSED succeeds
        assertThatThrownBy(() -> service.narrowOperationalState(null, ACTOR))
                .satisfies(refusal("op_state", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> service.narrowOperationalState(OAuthOperationalState.ON, ACTOR))
                .satisfies(refusal("op_state", ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));
        assertThat(service.narrowOperationalState(OAuthOperationalState.PAUSED, ACTOR).opState())
                .isEqualTo(OAuthOperationalState.PAUSED);

        // changesDcrSettings across all combinations
        OAuthSetting base = new OAuthSetting(OAuthOperationalState.ON, 0, 20, null, List.of("a.example"), null, null);
        assertThat(OAuthSettingService.changesDcrSettings(null, new UpdateSettingCommand(OAuthOperationalState.ON, false, 20, null, List.of()))).isTrue();
        assertThat(OAuthSettingService.changesDcrSettings(base, null)).isTrue();
        assertThat(OAuthSettingService.changesDcrSettings(base, new UpdateSettingCommand(OAuthOperationalState.PAUSED, false, 20, null, List.of("a.example")))).isFalse();
        assertThat(OAuthSettingService.changesDcrSettings(base, new UpdateSettingCommand(OAuthOperationalState.ON, true, 20, null, List.of("a.example")))).isTrue();
        assertThat(OAuthSettingService.changesDcrSettings(base, new UpdateSettingCommand(OAuthOperationalState.ON, null, 20, null, List.of("a.example")))).isTrue();
        assertThat(OAuthSettingService.changesDcrSettings(base, new UpdateSettingCommand(OAuthOperationalState.ON, false, 30, null, List.of("a.example")))).isTrue();
        assertThat(OAuthSettingService.changesDcrSettings(base, new UpdateSettingCommand(OAuthOperationalState.ON, false, 20, null, null))).isTrue();
    }

    @Test
    @DisplayName("OAuthAdminService covers DCR host fallback, bulk revoke bounds, filtered paging cursor, and null auditQuery")
    void oauthAdminServiceBoundaries() {
        OAuthClientRepository clients = mock(OAuthClientRepository.class);
        OAuthTokenRepository tokens = mock(OAuthTokenRepository.class);
        OAuthSettingRepository settings = mock(OAuthSettingRepository.class);
        OwnerAuditQueryRepository auditQuery = mock(OwnerAuditQueryRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        OwnerAuditWriter audit = auditWriter(ids);

        // every collaborator is required: the audit page and the allowed DCR hosts are always read
        assertThatThrownBy(() -> new OAuthAdminService(clients, tokens, JSON, audit, FIXED_CLOCK, null, auditQuery))
                .isInstanceOf(NullPointerException.class).hasMessage("settings");
        assertThatThrownBy(() -> new OAuthAdminService(clients, tokens, JSON, audit, FIXED_CLOCK, settings, null))
                .isInstanceOf(NullPointerException.class).hasMessage("auditQuery");
        DcrRequest loopbackReq = new DcrRequest("App", List.of(REDIRECT), List.of("authorization_code"), List.of("code"), "none");
        when(clients.countLiveDynamic()).thenReturn(0L);

        // settings that hold no hosts and settings that hold a list of them
        OAuthAdminService full = new OAuthAdminService(clients, tokens, JSON, audit, FIXED_CLOCK, settings, auditQuery);
        for (JsonDocument hostsDoc : new @Nullable JsonDocument[] { null, JsonDocument.of("[\"app.example.com\"]") }) {
            when(settings.read()).thenReturn(new SettingRow(OAuthOperationalState.ON, 1, 10, null, hostsDoc, null, null));
            assertThat(full.registerDynamicClient(loopbackReq, 10)).isInstanceOf(OAuthAdminService.DcrOutcome.Registered.class);
        }

        // revokeSelectedFamilies validation: null, empty, only blanks, >200, partial revoke where one returns false
        assertThatThrownBy(() -> full.revokeSelectedFamilies(null, ACTOR))
                .satisfies(refusal("family_ids", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> full.revokeSelectedFamilies(List.of(), ACTOR))
                .satisfies(refusal("family_ids", ValidationReason.REQUIRED));
        List<@Nullable String> onlyBlanks = new ArrayList<>();
        onlyBlanks.add(null);
        onlyBlanks.add("   ");
        assertThatThrownBy(() -> full.revokeSelectedFamilies(onlyBlanks, ACTOR))
                .satisfies(refusal("family_ids", ValidationReason.REQUIRED));
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= 200; i++) {
            tooMany.add("fam_" + i);
        }
        assertThatThrownBy(() -> full.revokeSelectedFamilies(tooMany, ACTOR))
                .satisfies(refusal("family_ids", ValidationReason.MUST_HOLD_ITEMS, "1", "200"));

        when(tokens.revokeFamily(eq("fam_1"), any(), eq(ACTOR.value()), eq(OAuthRevocationReason.OWNER_REVOKED))).thenReturn(true);
        when(tokens.revokeFamily(eq("fam_2"), any(), eq(ACTOR.value()), eq(OAuthRevocationReason.OWNER_REVOKED))).thenReturn(false);
        assertThat(full.revokeSelectedFamilies(List.of("fam_1", "fam_2", " "), ACTOR)).isEqualTo(1);

        // revokeAllFamilies validation: null, blank, >400 chars
        assertThatThrownBy(() -> full.revokeAllFamilies(null, ACTOR))
                .satisfies(refusal("reason", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> full.revokeAllFamilies("   ", ACTOR))
                .satisfies(refusal("reason", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> full.revokeAllFamilies("r".repeat(401), ACTOR))
                .satisfies(refusal("reason", ValidationReason.MUST_BE_AT_MOST_CHARS, "400"));

        // familyPageFiltered pagination: more=true and more=false
        OAuthTokenFamily f1 = new OAuthTokenFamily("f1", "oc_1", AuthorId.of("oauth:a1"), ACTOR.value(), RESOURCE,
                "mcp:tools", NOW, NOW, NOW.plusSeconds(3600), null, null, null);
        OAuthTokenFamily f2 = new OAuthTokenFamily("f2", "oc_1", AuthorId.of("oauth:a2"), ACTOR.value(), RESOURCE,
                "mcp:tools", NOW.minusSeconds(10), NOW, NOW.plusSeconds(3600), null, null, null);
        when(tokens.familyTotals(NOW)).thenReturn(new Totals(2, 2));
        when(tokens.familyPageFiltered(any(), eq(NOW), any(), eq(2))).thenReturn(List.of(f1, f2));
        OAuthAdminService.ConsolePage<OAuthTokenFamily> page1 = full.familyPageFiltered(
                new ConnectionFilter(true, "oc_1", null, null, null), null, 1);
        assertThat(page1.rows()).hasSize(1);
        assertThat(page1.next()).isNotNull();

        when(clients.countLiveDynamic()).thenReturn(3L);
        assertThat(full.liveDynamicClientCount()).isEqualTo(3L);
        when(auditQuery.pageByActions(any(), any(), eq(2))).thenReturn(List.of(
                new org.veridger.domain.model.OwnerAuditEntry(10L, NOW, ACTOR.value(),
                        org.veridger.domain.rule.OwnerAction.OAUTH_SETTING_SET, "s", "d"),
                new org.veridger.domain.model.OwnerAuditEntry(9L, NOW, ACTOR.value(),
                        org.veridger.domain.rule.OwnerAction.OAUTH_SETTING_SET, "s", "d")));
        OAuthAdminService.AuditPage auditPage = full.auditPage(null, 1);
        assertThat(auditPage.rows()).hasSize(1);
        assertThat(auditPage.nextAfterId()).isEqualTo(10L);
    }

    @Test
    @DisplayName("OAuthKeyBootstrapService, OAuthKeyAdminService, and OAuthPruneService require every collaborator and cover rotation boundaries")
    void keyBootstrapAdminAndPruneBoundaries() {
        OAuthSigningKeyRepository signingKeys = mock(OAuthSigningKeyRepository.class);
        OAuthKeyRequestRepository keyRequests = mock(OAuthKeyRequestRepository.class);
        IdAllocator ids = mock(IdAllocator.class);
        when(ids.next(Counter.OAUTH_SIGNING_KEY)).thenReturn(1L, 2L, 3L, 4L);

        assertThatThrownBy(() -> new OAuthKeyBootstrapService(signingKeys, null, ids, FIXED_CLOCK))
                .isInstanceOf(NullPointerException.class).hasMessage("keyRequests");
        OAuthKeyBootstrapService bootstrap = new OAuthKeyBootstrapService(signingKeys, keyRequests, ids, FIXED_CLOCK);

        // Forced rotation promoting an existing VERIFY_ONLY key to ACTIVE fulfils the queued requests with it
        OAuthSigningKey activeOld = new OAuthSigningKey("k_old", "pub1", OAuthKeyState.ACTIVE, NOW.minusSeconds(100), null);
        OAuthSigningKey verifyCandidate = new OAuthSigningKey("k_v", "pub2", OAuthKeyState.VERIFY_ONLY, NOW.minusSeconds(50), null);
        when(signingKeys.findAllOrdered()).thenReturn(List.of(activeOld, verifyCandidate));
        OAuthSigningKey promoted = bootstrap.reconcileDatabase(
                List.of(new LoadedKey("k_old", "pub1"), new LoadedKey("k_v", "pub2")), "k_v");
        assertThat(promoted.keyId()).isEqualTo("k_v");
        assertThat(promoted.state()).isEqualTo(OAuthKeyState.ACTIVE);
        verify(signingKeys).transitionState("k_old", OAuthKeyState.ACTIVE, OAuthKeyState.VERIFY_ONLY, null);
        verify(signingKeys).transitionState("k_v", OAuthKeyState.VERIFY_ONLY, OAuthKeyState.ACTIVE, null);
        verify(keyRequests).fulfillAllPending(NOW, "k_v");

        // Forced rotation where forcedActiveKeyId is already ACTIVE or not on disk or RETIRED
        when(keyRequests.findPending()).thenReturn(List.of());
        assertThat(bootstrap.hasPendingRotationRequest()).isFalse();
        when(keyRequests.findPending()).thenReturn(List.of(new OAuthKeyRequest("kr_1", ACTOR.value(), NOW, null, null, null)));
        assertThat(bootstrap.hasPendingRotationRequest()).isTrue();

        when(signingKeys.findAllOrdered()).thenReturn(List.of(activeOld));
        OAuthSigningKey keptForced = bootstrap.reconcileDatabase(List.of(new LoadedKey("k_old", "pub1")), "k_old");
        assertThat(keptForced.keyId()).isEqualTo("k_old");
        verify(keyRequests).fulfillAllPending(NOW, "k_old");

        // forcedActiveKeyId not on disk -> forcingRotation=false, keeps existing active
        OAuthSigningKey ignoredForced = bootstrap.reconcileDatabase(List.of(new LoadedKey("k_old", "pub1")), "k_missing");
        assertThat(ignoredForced.keyId()).isEqualTo("k_old");

        // forcedActiveKeyId is RETIRED -> never revived, throws InfrastructureException
        OAuthSigningKey retired = new OAuthSigningKey("k_ret", "pub3", OAuthKeyState.RETIRED, NOW.minusSeconds(500), NOW.minusSeconds(10));
        when(signingKeys.findAllOrdered()).thenReturn(List.of(retired));
        assertThatThrownBy(() -> bootstrap.reconcileDatabase(List.of(new LoadedKey("k_ret", "pub3")), "k_ret"))
                .isInstanceOf(InfrastructureException.class);

        // OAuthKeyAdminService requires the request queue; requestRotation note bounds
        OwnerAuditWriter audit = auditWriter(ids);
        assertThatThrownBy(() -> new OAuthKeyAdminService(signingKeys, null, ids, audit, FIXED_CLOCK))
                .isInstanceOf(NullPointerException.class).hasMessage("keyRequests");

        OAuthKeyAdminService fullAdmin = new OAuthKeyAdminService(signingKeys, keyRequests, ids, audit, FIXED_CLOCK);
        assertThatThrownBy(() -> fullAdmin.requestRotation("n".repeat(401), ACTOR))
                .satisfies(refusal("note", ValidationReason.MUST_BE_AT_MOST_CHARS, "400"));
        when(keyRequests.findPending()).thenReturn(List.of());
        when(keyRequests.latestRequestedAt()).thenReturn(Optional.empty());
        assertThat(fullAdmin.requestRotation("   ", ACTOR).note()).isNull();
        assertThat(fullAdmin.requestRotation(null, ACTOR).note()).isNull();
        assertThat(fullAdmin.requestRotation("planned", ACTOR).note()).isEqualTo("planned");
        when(keyRequests.findRecent(10)).thenReturn(List.of());
        assertThat(fullAdmin.listRecentRequests(10)).isEmpty();
        assertThat(fullAdmin.listPendingRequests()).isEmpty();

        // OAuthPruneService always prunes the pending consents, against the time of its clock
        OAuthAuthCodeRepository authCodes = mock(OAuthAuthCodeRepository.class);
        OAuthTokenRepository tokens = mock(OAuthTokenRepository.class);
        OAuthClientRepository clients = mock(OAuthClientRepository.class);
        OAuthPendingConsentRepository pending = mock(OAuthPendingConsentRepository.class);
        when(tokens.pruneExpiredAndRevoked(any(), anyInt())).thenReturn(new PruneResult(0, 0));

        assertThatThrownBy(() -> new OAuthPruneService(authCodes, tokens, clients, null, FIXED_CLOCK))
                .isInstanceOf(NullPointerException.class).hasMessage("pendingConsents");
        assertThatThrownBy(() -> new OAuthPruneService(authCodes, tokens, clients, pending, null))
                .isInstanceOf(NullPointerException.class).hasMessage("clock");
        OAuthPruneService prune = new OAuthPruneService(authCodes, tokens, clients, pending, FIXED_CLOCK);
        prune.pruneCodesAndFamilies(NOW.minusSeconds(3600), 50);
        verify(pending).pruneExpiredOrConsumed(NOW, 50);
        verify(authCodes).pruneExpired(NOW.minusSeconds(3600), 50);
    }
}
