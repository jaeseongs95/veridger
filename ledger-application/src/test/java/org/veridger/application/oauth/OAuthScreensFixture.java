// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.GrantPresetService;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthAdminService.AuditPage;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.rule.OAuthOperationalState;
import tools.jackson.databind.json.JsonMapper;

/**
 * The collaborators of {@link OAuthScreens} as stubs of a running server with nothing stored yet: OAuth on, no clients,
 * connections, keys, CI tokens or audit rows. A test stubs further what it reads.
 */
final class OAuthScreensFixture {

    static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, Duration.ofDays(7));

    final OAuthConsentService consent = mock(OAuthConsentService.class);
    final OAuthAdminService admin = mock(OAuthAdminService.class);
    final OAuthTokenPolicyService tokenPolicy = mock(OAuthTokenPolicyService.class);
    final ChoiceLists choices = mock(ChoiceLists.class);
    final PageSessions sessions = mock(PageSessions.class);
    final OAuthSettingService settings = mock(OAuthSettingService.class);
    final OAuthKeyAdminService keyAdmin = mock(OAuthKeyAdminService.class);
    final OAuthKeyBootstrapService keyBootstrap = mock(OAuthKeyBootstrapService.class);
    final OAuthKeyStore keyStore = mock(OAuthKeyStore.class);
    final CiTokenService ciTokens = mock(CiTokenService.class);
    final OidcTrustService oidcTrust = mock(OidcTrustService.class);
    final GrantPresetService presets = mock(GrantPresetService.class);
    final LedgerJson json = new LedgerJson(JsonMapper.builder().build());

    OAuthScreensFixture() {
        when(admin.clientPage(anyBoolean(), any(), anyInt())).thenReturn(new ConsolePage<>(List.of(), null, 0, 0));
        when(admin.familyPage(anyBoolean(), any(), anyInt())).thenReturn(new ConsolePage<>(List.of(), null, 0, 0));
        when(admin.familyPageFiltered(any(), any(), anyInt())).thenReturn(new ConsolePage<>(List.of(), null, 0, 0));
        when(admin.clientsOf(any())).thenReturn(Map.of());
        when(admin.liveFamilyCounts(any())).thenReturn(Map.of());
        when(admin.auditPage(any(), anyInt())).thenReturn(new AuditPage(List.of(), null));
        when(sessions.of(any())).thenReturn(List.of());
        when(tokenPolicy.currentStoredPolicy()).thenReturn(new StoredTokenPolicy(null, null, null, Instant.EPOCH));
        when(choices.projects()).thenReturn(List.of());
        when(settings.readStored()).thenReturn(OAuthSetting.defaults());
        when(settings.resolveEffective(any())).thenReturn(new EffectiveSetting(OAuthOperationalState.ON, true, 100,
                Duration.ofDays(7), List.of(), null, null));
        // as the services do, a change runs the check it is given
        when(settings.update(any(), any(), any(), any(), any())).thenAnswer(change -> {
            if (OAuthSettingService.changesDcrSettings(settings.readStored(), change.getArgument(0))) {
                change.getArgument(4, Runnable.class).run();
            }
            return settings.readStored();
        });
        when(admin.revokeAllFamilies(any(), any(), any())).thenAnswer(change -> {
            change.getArgument(2, Runnable.class).run();
            return 0;
        });
        when(oidcTrust.setState(any(), any(), anyLong(), any(), any())).thenAnswer(change -> {
            change.getArgument(4, Runnable.class).run();
            return null;
        });
    }

    OAuthScreens screens(Clock clock) {
        return new OAuthScreens(consent, admin, tokenPolicy, choices, sessions, clock, settings, keyAdmin, keyBootstrap,
                keyStore, ciTokens, oidcTrust, json, presets);
    }
}
