// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.AuditPage;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.PendingConsentView;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.PreparedKeys;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.TestClock;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testplatform.database.StoredRows;

/**
 * Integration tests for OAuth runtime settings ceiling narrowing, signing-key rotation requests, DCR redirect-host
 * allowlist, pending consent binding, unused DCR pruning, bulk family revocation, and audit
 * paging.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthAdminAndDcrHardeningTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final OwnerIdentity OTHER_OWNER = OwnerIdentity.of("token:other");
    private static final YamlCeiling FULL_CEILING = new YamlCeiling(true, true, 50, Duration.ofDays(7));
    private static final YamlCeiling DISABLED_CEILING = new YamlCeiling(false, false, 100, Duration.ofDays(7));

    private static void resetSettings(OAuthSettingService settings) {
        settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { });
    }

    private static List<String> rotationRequestIds(LedgerAppContext ctx) {
        return ctx.jdbc().sql("SELECT id FROM oauth_key_request").query(String.class).list().stream()
                .<String>map(Objects::requireNonNull).toList();
    }

    private static void deleteRotationRequest(LedgerAppContext ctx, String id) {
        ctx.jdbc().sql("DELETE FROM oauth_key_request WHERE id = :id").param("id", id).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8391")
    @Test
    @DisplayName("OAuthSettingService enforces YAML ceiling narrowing and CLI local recovery narrowing")
    void oauthSettingCeilingAndNarrowing(LedgerAppContext ctx) {
        OAuthSettingService settings = ctx.bean(OAuthSettingService.class);
        try {
            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, List.of()),
                    OAuthSettingService.shown(settings.readStored()), DISABLED_CEILING, OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));

            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, true, null, null, List.of()),
                    OAuthSettingService.shown(settings.readStored()), new YamlCeiling(true, false, 50, Duration.ofDays(7)), OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));

            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, true, 51, null, List.of()),
                    OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));

            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, true, 10, "8d", List.of()),
                    OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));

            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, true, 10, "10m", List.of()),
                    OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OUT_OF_RANGE));

            assertThatThrownBy(() -> settings.update(
                    new UpdateSettingCommand(OAuthOperationalState.ON, true, 10, "1d", List.of("*.example.com")),
                    OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { }))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_REDIRECT_HOST_INVALID));

            settings.update(new UpdateSettingCommand(OAuthOperationalState.PAUSED, false, 20, "2d",
                    List.of("App.Example.Test")), OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { });
            EffectiveSetting effective = settings.resolveEffective(FULL_CEILING);
            assertThat(effective.opState()).isEqualTo(OAuthOperationalState.PAUSED);
            assertThat(effective.dcrEnabled()).isFalse();
            assertThat(effective.dcrMaxClients()).isEqualTo(20);
            assertThat(effective.pruneRetention()).isEqualTo(Duration.ofDays(2));
            assertThat(effective.dcrRedirectHosts()).containsExactly("app.example.test");

            EffectiveSetting underDisabled = settings.resolveEffective(DISABLED_CEILING);
            assertThat(underDisabled.opState()).isEqualTo(OAuthOperationalState.OFF);
            assertThat(underDisabled.dcrEnabled()).isFalse();

            // Local CLI recovery can narrow to OFF/PAUSED, never lift to ON
            assertThatThrownBy(() -> settings.narrowOperationalState(OAuthOperationalState.ON, OWNER))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_SETTING_ABOVE_CONFIG));
            settings.narrowOperationalState(OAuthOperationalState.OFF, OWNER);
            assertThat(settings.readStored().opState()).isEqualTo(OAuthOperationalState.OFF);
            assertThat(settings.readStored().dcrRedirectHosts()).containsExactly("app.example.test");
        } finally {
            resetSettings(settings);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8392")
    @Test
    @DisplayName("DCR redirect-host allowlist is enforced at register and authorize; removing host blocks existing DCR client but not manual client")
    void dcrRedirectHostAllowlistRegisterAndAuthorize(LedgerAppContext ctx) {
        OAuthSettingService settings = ctx.bean(OAuthSettingService.class);
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        try {
            resetSettings(settings);
            String remoteCallback = "https://remote-app.example.test/oauth/cb";
            DcrOutcome blockedRegister = admin.registerDynamicClient(
                    new DcrRequest("Remote App", List.of(remoteCallback), null, null, null), Integer.MAX_VALUE);
            assertThat(blockedRegister).isEqualTo(new DcrOutcome.Rejected(OAuthProtocolError.INVALID_REDIRECT_URI));

            // Manual client is NOT restricted by DCR redirect host allowlist
            String manualId = admin.registerManualClient(new ManualClientCommand("Manual Remote",
                    List.of(remoteCallback), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
            assertThat(consent.validateAuthorizeRequest(OAuthFlows.query(manualId, remoteCallback, null))
                    .client().clientId()).isEqualTo(manualId);

            // Allow remote-app.example.test -> DCR registration and authorize succeed
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, true, 50, "7d",
                    List.of("remote-app.example.test")), OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { });
            DcrOutcome allowedRegister = admin.registerDynamicClient(
                    new DcrRequest("Remote App", List.of(remoteCallback), null, null, null), Integer.MAX_VALUE);
            assertThat(allowedRegister).isInstanceOf(DcrOutcome.Registered.class);
            String dcrId = ((DcrOutcome.Registered) allowedRegister).client().client().clientId();
            assertThat(consent.validateAuthorizeRequest(OAuthFlows.query(dcrId, remoteCallback, null))
                    .client().clientId()).isEqualTo(dcrId);

            // Removing the host immediately blocks /oauth/authorize for the existing DCR client
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, true, 50, "7d", List.of()),
                    OAuthSettingService.shown(settings.readStored()), FULL_CEILING, OWNER, () -> { });
            assertThatThrownBy(() -> consent.validateAuthorizeRequest(OAuthFlows.query(dcrId, remoteCallback, null)))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_DCR_HOST_NOT_ALLOWED));

            // PAUSED refuses the authorization request with OAUTH_PAUSED; OFF refuses it with NOT_FOUND
            settings.narrowOperationalState(OAuthOperationalState.PAUSED, OWNER);
            assertThatThrownBy(() -> consent.validateAuthorizeRequest(OAuthFlows.query(manualId, remoteCallback, null)))
                    .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues().getFirst().reason())
                            .isEqualTo(ValidationReason.OAUTH_PAUSED));
            settings.narrowOperationalState(OAuthOperationalState.OFF, OWNER);
            assertThatThrownBy(() -> consent.validateAuthorizeRequest(OAuthFlows.query(manualId, remoteCallback, null)))
                    .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code())
                            .isEqualTo(LookupCode.NOT_FOUND));
        } finally {
            resetSettings(settings);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8393")
    @Test
    @DisplayName("Pending consent binding enforces consentId match, 409 OAUTH_CONSENT_CHANGED without consumption, any number of waiting consents, and clear")
    void pendingConsentBindingAndClear(LedgerAppContext ctx) {
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        OAuthSettingService settings = ctx.bean(OAuthSettingService.class);
        try {
            resetSettings(settings);
            String callback = "http://127.0.0.1:44111/cb";
            String clientA = OAuthFlows.dynamicPublicClient(ctx, callback);
            String clientB = OAuthFlows.dynamicPublicClient(ctx, callback);
            AuthorizeQuery queryA = OAuthFlows.query(clientA, callback, null);
            AuthorizeQuery queryB = OAuthFlows.query(clientB, callback, null);

            PendingConsentView pendingA = consent.createPendingConsent(queryA, OWNER);
            PendingConsentView pendingB = consent.createPendingConsent(queryB, OWNER);

            // Mismatching consentId (submitting B's consentId for A, or missing, or wrong owner) returns 409 and consumes neither
            assertThatThrownBy(() -> consent.approveWithConsent(
                    new ApproveCommand(queryA, "oauth:mismatch-1", List.of(), null), pendingB.consentId(), OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED));
            assertThatThrownBy(() -> consent.approveWithConsent(
                    new ApproveCommand(queryA, "oauth:mismatch-2", List.of(), null), "", OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED));
            assertThatThrownBy(() -> consent.approveWithConsent(
                    new ApproveCommand(queryA, "oauth:mismatch-3", List.of(), null), pendingA.consentId(), OTHER_OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED));

            // Both pendingA and pendingB are still unconsumed and usable!
            ApprovalHandoff approved = consent.approveWithConsent(
                    new ApproveCommand(queryA, "oauth:match-a1", List.of(), null), pendingA.consentId(), OWNER);
            assertThat(approved.rawHandoff()).isNotBlank();
            // Double-submit of consumed consentId returns 409
            assertThatThrownBy(() -> consent.approveWithConsent(
                    new ApproveCommand(queryA, "oauth:match-a2", List.of(), null), pendingA.consentId(), OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED));
            // Deny with matching consentId succeeds and consumes pendingB
            assertThat(consent.denyWithConsent(queryB, pendingB.consentId(), OWNER).locationUri())
                    .contains("error=access_denied");
            assertThatThrownBy(() -> consent.denyWithConsent(queryB, pendingB.consentId(), OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_CONSENT_CHANGED));

            // the owner may open the consent page of a client again and again: the number of waiting consents has no limit
            int opened = 17;
            for (int i = 0; i < opened; i++) {
                consent.createPendingConsent(queryB, OWNER);
            }

            // Clearing pending consents removes them and writes OAUTH_CONSENT_CLEAR audit
            assertThat(consent.clearPendingConsents(OWNER))
                    .isGreaterThanOrEqualTo(opened);
            assertThat(consent.countLivePendingConsents()).isZero();
        } finally {
            resetSettings(settings);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8394")
    @Test
    @DisplayName("Signing-key rotation request is rate-limited and fulfilled on next startup while prior key keeps verifying")
    void signingKeyRotationRequestAndStartupFulfillment(LedgerAppContext ctx, @TempDir Path keyDir) {
        OAuthKeyStore keyStore = ctx.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = ctx.bean(OAuthKeyBootstrapService.class);
        OAuthKeyAdminService keyAdmin = ctx.bean(OAuthKeyAdminService.class);
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.bean(TestClock.class);

        // any earlier request, fulfilled or not, holds back the next rotation: no other test writes one and this one removes
        // its own, so every row found at the end is of this test
        assertThat(rotationRequestIds(ctx)).as("no rotation request is left over").isEmpty();

        // Initial startup key
        OAuthSigningKey key1 = OAuthFlows.installKey(ctx, keyDir);
        TokenOutcome.Issued tokenFromKey1 = OAuthFlows.issued(ctx, "https://client.example.test/rot", null);
        assertThat(tokens.authenticateAccessToken(tokenFromKey1.accessToken(), OAuthFlows.POLICY)).isPresent();

        try {
            // Request rotation; duplicate pending request refused with OAUTH_KEY_ROTATE_LIMIT
            OAuthKeyRequest req = keyAdmin.requestRotation("scheduled rotation", OWNER);
            assertThat(req.isPending()).isTrue();
            assertThat(bootstrap.hasPendingRotationRequest()).isTrue();
            assertThatThrownBy(() -> keyAdmin.requestRotation("duplicate", OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_KEY_ROTATE_LIMIT));

            // Simulated MCP server restart fulfills the rotation request
            PreparedKeys prepared = keyStore.prepareOnDisk(keyDir, bootstrap.retiredKeyIds(),
                    bootstrap.hasPendingRotationRequest());
            assertThat(prepared.newlyGeneratedKeyId()).isNotNull().isNotEqualTo(key1.keyId());
            OAuthSigningKey key2 = bootstrap.reconcileDatabase(prepared.keys(), prepared.newlyGeneratedKeyId());
            keyStore.selectActiveKey(key2.keyId());

            assertThat(key2.keyId()).isEqualTo(prepared.newlyGeneratedKeyId());
            assertThat(bootstrap.hasPendingRotationRequest()).isFalse();
            assertThat(keyAdmin.listAllKeys())
                    .anySatisfy(k -> {
                        assertThat(k.keyId()).isEqualTo(key1.keyId());
                        assertThat(k.state()).isEqualTo(OAuthKeyState.VERIFY_ONLY);
                    })
                    .anySatisfy(k -> {
                        assertThat(k.keyId()).isEqualTo(key2.keyId());
                        assertThat(k.state()).isEqualTo(OAuthKeyState.ACTIVE);
                    });
            // Token minted by key1 still verifies, and new tokens mint with key2
            assertThat(tokens.authenticateAccessToken(tokenFromKey1.accessToken(), OAuthFlows.POLICY)).isPresent();
            TokenOutcome.Issued tokenFromKey2 = OAuthFlows.issued(ctx, "https://client.example.test/rot", null);
            assertThat(tokens.authenticateAccessToken(tokenFromKey2.accessToken(), OAuthFlows.POLICY)).isPresent();

            // Cooldown prevents immediate second rotation even after fulfillment
            assertThatThrownBy(() -> keyAdmin.requestRotation("too soon", OWNER))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OAUTH_KEY_ROTATE_LIMIT));
            clock.set(clock.instant().plus(OAuthKeyAdminService.ROTATION_COOLDOWN).plusSeconds(1));
            OAuthKeyRequest req2 = keyAdmin.requestRotation("after cooldown", OWNER);
            assertThat(req2.isPending()).isTrue();
        } finally {
            // the requests are dated by a clock that was moved forward: they would refuse the rotations of later tests
            rotationRequestIds(ctx).forEach(id -> deleteRotationRequest(ctx, id));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8395")
    @Test
    @DisplayName("Unused DCR clients are pruned when the retention has passed and not before, immediate prune works, and revoke-all/filters/audit work")
    void unusedDcrPruneBulkRevokeAndAudit(LedgerAppContext ctx, @TempDir Path keyDir) {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthPruner pruner = ctx.bean(OAuthPruner.class);
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.bean(TestClock.class);

        OAuthFlows.installKey(ctx, keyDir);
        String unusedClient = OAuthFlows.dynamicPublicClient(ctx, "http://127.0.0.1:44222/cb");
        clock.set(clock.instant().plus(Duration.ofHours(25)));
        pruner.prune(Duration.ofDays(7), 200, 10);
        assertThat(admin.findClient(unusedClient)).as("younger than the retention").isPresent();
        clock.set(clock.instant().plus(Duration.ofDays(6)));
        pruner.prune(Duration.ofDays(7), 200, 10);
        assertThat(admin.findClient(unusedClient)).isEmpty();

        // Immediate unused DCR prune removes freshly registered unused DCR client
        String freshUnused = OAuthFlows.dynamicPublicClient(ctx, "http://127.0.0.1:44223/cb");
        assertThat(admin.pruneUnusedDcrNow(OWNER)).isGreaterThanOrEqualTo(1);
        assertThat(admin.findClient(freshUnused)).isEmpty();

        // Issue two connections, filter by client, revoke selected, then revoke all with mandatory reason
        String clientOne = OAuthFlows.publicClient(ctx, "https://client.example.test/one");
        String code1 = OAuthFlows.approvedCode(ctx, OAuthFlows.query(clientOne, "https://client.example.test/one", null));
        TokenOutcome.Issued t1 = (TokenOutcome.Issued) OAuthFlows.exchange(ctx, clientOne, code1,
                "https://client.example.test/one", OAuthFlows.VERIFIER, null);
        String code2 = OAuthFlows.approvedCode(ctx, OAuthFlows.query(clientOne, "https://client.example.test/one", null));
        TokenOutcome.Issued t2 = (TokenOutcome.Issued) OAuthFlows.exchange(ctx, clientOne, code2,
                "https://client.example.test/one", OAuthFlows.VERIFIER, null);
        String fam1 = tokens.authenticateAccessToken(t1.accessToken(), OAuthFlows.POLICY).orElseThrow().familyId();

        ConsolePage<OAuthTokenFamily> filtered = admin.familyPageFiltered(
                new ConnectionFilter(true, clientOne, null, null, Instant.EPOCH), null, 20);
        assertThat(filtered.rows()).hasSize(2);

        assertThat(admin.revokeSelectedFamilies(List.of(fam1), OWNER)).isEqualTo(1);
        assertThat(tokens.authenticateAccessToken(t1.accessToken(), OAuthFlows.POLICY)).isEmpty();
        assertThat(tokens.authenticateAccessToken(t2.accessToken(), OAuthFlows.POLICY)).isPresent();

        assertThatThrownBy(() -> admin.revokeAllFamilies("   ", OWNER))
                .satisfies(refusal("reason", ValidationReason.REQUIRED));
        assertThat(admin.revokeAllFamilies("emergency revoke " + UUID.randomUUID(), OWNER)).isGreaterThanOrEqualTo(1);
        assertThat(tokens.authenticateAccessToken(t2.accessToken(), OAuthFlows.POLICY)).isEmpty();

        AuditPage audit = admin.auditPage(null, null, null, 50);
        assertThat(audit.rows()).extracting(OwnerAuditEntry::operation)
                .contains(OwnerAction.OAUTH_DCR_PRUNED, OwnerAction.OAUTH_GRANT_REV_ALL);
    }
}
