// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import org.veridger.application.json.LedgerJson;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.domain.rule.OwnerAction;

/**
 * The checks of a dynamic registration request come before anything is counted, locked or written, and the first
 * count refuses a request over the limit before the owner audit lock is taken.
 */
@VeridgerKind("UNIT")
class OAuthDynamicRequestTest {

    private static final String REDIRECT = "http://127.0.0.1:51234/oauth/callback";
    private static final int LIMIT = 5;

    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
    /** The settings of a running server: OAuth on, no extra DCR redirect hosts. */
    private static OAuthSettingRepository settingsOn() {
        OAuthSettingRepository settings = mock(OAuthSettingRepository.class);
        when(settings.read()).thenReturn(new OAuthSettingRepository.SettingRow(OAuthOperationalState.ON, null, null, null,
                null, null, null));
        return settings;
    }

    private final OAuthAdminService service = new OAuthAdminService(clients, mock(OAuthTokenRepository.class), mock(LedgerJson.class), audit, Clock.fixed(TestClock.START, ZoneOffset.UTC), settingsOn(), mock(OwnerAuditQueryRepository.class),
                new SecureRandom());

    private static DcrRequest request(@Nullable String name, @Nullable List<@Nullable String> redirects,
            @Nullable List<@Nullable String> grants, @Nullable List<@Nullable String> responses,
            @Nullable String authMethod) {
        return new DcrRequest(name, redirects, grants, responses, authMethod);
    }

    private static DcrRequest valid() {
        return request("Client", List.of(REDIRECT), null, null, null);
    }

    private DcrOutcome.Rejected rejected(@Nullable DcrRequest request) {
        DcrOutcome outcome = service.registerDynamicClient(request, LIMIT);
        assertThat(outcome).isInstanceOf(DcrOutcome.Rejected.class);
        return (DcrOutcome.Rejected) outcome;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1359")
    @Test
    @DisplayName("OAS-20: a request with no, too many or an unusable redirect URI, an unsupported grant or response type, an unknown client authentication method or a client name over 200 characters is refused with its RFC 7591 error before any client is counted or audit number taken")
    void invalidRequestsAreRefusedBeforeAnyWork() {
        List<String> eleven = Collections.nCopies(11, REDIRECT);
        List<@Nullable String> withNull = new ArrayList<>(Arrays.asList(REDIRECT, null));
        for (DcrRequest redirectError : List.of(
                request("Client", null, null, null, null),
                request("Client", List.of(), null, null, null),
                request("Client", eleven, null, null, null),
                request("Client", List.of("http://page.example/oauth/callback"), null, null, null),
                request("Client", List.of("https://unlisted.example.test/oauth/callback"), null, null, null),
                request("Client", List.of("https://oauth-redirect.googleusercontent.com/r/*"), null, null, null),
                request("Client", withNull, null, null, null))) {
            assertThat(rejected(redirectError).error()).as(String.valueOf(redirectError.redirectUris()))
                    .isEqualTo(OAuthProtocolError.INVALID_REDIRECT_URI);
        }
        assertThat(rejected(null).error()).isEqualTo(OAuthProtocolError.INVALID_REDIRECT_URI);

        List<@Nullable String> grantWithNull = new ArrayList<>(Arrays.asList("authorization_code", null));
        for (DcrRequest metadataError : List.of(
                request("Client", List.of(REDIRECT), List.of("refresh_token"), null, null),
                request("Client", List.of(REDIRECT), List.of("authorization_code", "password"), null, null),
                request("Client", List.of(REDIRECT), grantWithNull, null, null),
                request("Client", List.of(REDIRECT), null, List.of("token"), null),
                request("Client", List.of(REDIRECT), null, List.of("code", "token"), null),
                request("Client", List.of(REDIRECT), null, null, "private_key_jwt"),
                request("x".repeat(65), List.of(REDIRECT), null, null, null),
                request("  " + "x".repeat(65) + "  ", List.of(REDIRECT), null, null, null),
                request("x".repeat(201), List.of(REDIRECT), null, null, null),
                request("Bad\nName", List.of(REDIRECT), null, null, null),
                request("Spoof\u202EClient", List.of(REDIRECT), null, null, null),
                request("Zero\u200BWidth", List.of(REDIRECT), null, null, null))) {
            assertThat(rejected(metadataError).error()).as(metadataError.toString())
                    .isEqualTo(OAuthProtocolError.INVALID_CLIENT_METADATA);
        }
        verifyNoInteractions(clients, audit);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1360")
    @Test
    @DisplayName("OAS-21: a valid request is refused with temporarily_unavailable when the live dynamic clients already reach the limit, without the owner audit lock; below the limit it goes to the audit with the stripped name, or Dynamic MCP Client when the name is blank, and empty grant or response type lists, code alone and a known method in spaces are accepted")
    void limitAndAcceptedShapes() {
        when(clients.countLiveDynamic()).thenReturn((long) LIMIT);
        assertThat(rejected(valid()).error()).isEqualTo(OAuthProtocolError.TEMPORARILY_UNAVAILABLE);
        verifyNoInteractions(audit);

        when(clients.countLiveDynamic()).thenReturn((long) LIMIT - 1);
        assertThat(service.registerDynamicClient(request("  Named  ", List.of(REDIRECT, REDIRECT),
                List.of("authorization_code", "refresh_token"), List.of("code"), " client_secret_basic "), LIMIT))
                .isInstanceOf(DcrOutcome.Registered.class);
        verify(audit).recordFirst(eq(OAuthAdminService.DCR_ACTOR), eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("Named"),
                any(), any());
        service.registerDynamicClient(request("   ", List.of(REDIRECT), List.of(), List.of(), "  "), LIMIT);
        service.registerDynamicClient(request(null, List.of(REDIRECT), null, null, null), LIMIT);
        verify(audit, times(2)).recordFirst(eq(OAuthAdminService.DCR_ACTOR),
                eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("Dynamic MCP Client"), any(), any());
        verify(audit, times(3)).recordFirst(any(), any(), anyString(), any(), any());
    }
}
