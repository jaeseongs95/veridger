// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import org.veridger.application.admin.OwnerAuditWriter;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.PageSessions;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthScreens.ConsoleQuery;
import org.veridger.application.oauth.OAuthScreens.EditManualClientInput;
import org.veridger.application.oauth.OAuthScreens.ManualClientInput;
import org.veridger.application.oauth.OAuthScreens.TokenPolicyInput;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.database.repository.CreatedKey;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;

/**
 * GRX-06: the OAuth console screen. A page holds one page of each list with the place of the next one and the totals; a
 * connection is active only while its client is; a refused registration names the lines of the redirect URIs that are not
 * allowed; a client is revoked only once its name is typed again, and every refusal registers the page it came from first.
 */
@VeridgerKind("UNIT")
class OAuthConsoleScreenTest {

    private static final Instant NOW = Instant.parse("2026-12-07T09:00:00Z");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("owner");
    private static final String RESOURCE = "https://mcp.example.test/mcp";

    private static final OAuthSettingService.YamlCeiling CEILING = OAuthScreensFixture.CEILING;

    private final OAuthScreensFixture fixture = new OAuthScreensFixture();
    private final OAuthAdminService admin = fixture.admin;
    private final PageSessions sessions = fixture.sessions;
    private final OAuthTokenPolicyService tokenPolicyService = fixture.tokenPolicy;
    private final OAuthScreens screens = fixture.screens(Clock.fixed(NOW, ZoneOffset.UTC));

    /** The console's side of {@link FailurePage}: keeps the page the service registered. */
    private static final class Registered implements FailurePage<PageModel> {

        private @Nullable Supplier<PageModel> page;

        @Override
        public void show(Supplier<PageModel> page) {
            this.page = page;
        }

        PageModel read() {
            return Objects.requireNonNull(page).get();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6018")
    @Test
    @DisplayName("GRX-06: the console page reads one page of each list from the place of its cursor, answers the cursor of the next page and the totals; a connection of a revoked or unknown client is not active")
    void grx06_consolePage() {
        OAuthClient live = client("oc_live", null);
        OAuthClient gone = client("oc_gone", NOW.minusSeconds(60));
        OAuthTokenFamily ofLive = family("f1", "oc_live");
        OAuthTokenFamily ofGone = family("f2", "oc_gone");
        OAuthTokenFamily ofUnknown = family("f3", "oc_unknown");
        CreatedPosition clientPlace = new CreatedPosition(NOW.minusSeconds(5), "oc_a");
        CreatedPosition next = new CreatedPosition(NOW.minusSeconds(9), "oc_live");
        when(admin.clientPage(false, clientPlace, 2)).thenReturn(new ConsolePage<>(List.of(live), next, 7, 3));
        when(admin.familyPage(true, null, 2)).thenReturn(new ConsolePage<>(List.of(ofLive, ofGone, ofUnknown), null, 4, 3));
        when(admin.clientsOf(List.of("oc_live", "oc_gone", "oc_unknown")))
                .thenReturn(Map.of("oc_live", live, "oc_gone", gone));
        when(admin.liveFamilyCounts(List.of("oc_live"))).thenReturn(Map.of("oc_live", 1L));
        when(sessions.of(any())).thenReturn(List.of());

        PageModel page = screens.consolePage(RESOURCE, new ConsoleQuery(true, CreatedCursor.encode(clientPlace), false,
                "not a cursor", 2), CEILING);

        Map<String, @Nullable Object> model = page.attributes();
        assertThat(model.get("clients")).isEqualTo(List.of(live));
        assertThat(model).containsEntry("clientTotal", 7L).containsEntry("liveClientCount", 3L)
                .containsEntry("clientNextCursor", CreatedCursor.encode(next)).containsEntry("familyNextCursor", null)
                .containsEntry("familyTotal", 4L).containsEntry("liveFamilyCount", 3L)
                .containsEntry("liveFamiliesByClient", Map.of("oc_live", 1L)).containsEntry("mcpResourceUrl", RESOURCE);
        assertThat(model.get("familyLive")).isEqualTo(Map.of("f1", true, "f2", false, "f3", false));
        assertThat(model.get("clientNames")).isEqualTo(Map.of("oc_live", "Client oc_live", "oc_gone", "Client oc_gone"));
        assertThat(ConsoleQuery.NONE).isEqualTo(new ConsoleQuery(false, null, false, null, ConsoleQuery.DEFAULT_LIMIT));

        CreatedPosition familyPlace = new CreatedPosition(NOW.minusSeconds(700), "f0");
        OAuthTokenFamily ended = new OAuthTokenFamily("f4", "oc_live", AuthorId.of("oauth:f4"), RESOURCE, "mcp:tools",
                "passkey:owner", NOW.minusSeconds(7200), NOW.minusSeconds(7200), NOW.minusSeconds(1), null, null, null);
        when(admin.clientPage(true, null, 2)).thenReturn(new ConsolePage<>(List.of(live), null, 7, 3));
        when(admin.familyPage(false, familyPlace, 2)).thenReturn(new ConsolePage<>(List.of(ended), null, 4, 3));
        when(admin.clientsOf(List.of("oc_live"))).thenReturn(Map.of("oc_live", live));
        PageModel later = screens.consolePage(RESOURCE, new ConsoleQuery(false, null, true,
                CreatedCursor.encode(familyPlace), 2), CEILING);
        assertThat(later.attributes().get("families")).isEqualTo(List.of(ended));
        assertThat(later.attributes().get("familyLive")).as("an ended connection of an active client is not active")
                .isEqualTo(Map.of("f4", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6019")
    @Test
    @DisplayName("GRX-06: a page of the connections reads one row more than it shows to know whether a next page exists; the next page starts after the last row shown, and the last page has none")
    void grx06_familyPageKnowsTheNextPage() {
        OAuthTokenRepository tokens = mock(OAuthTokenRepository.class);
        OAuthAdminService service = new OAuthAdminService(mock(OAuthClientRepository.class), tokens, mock(LedgerJson.class), mock(OwnerAuditWriter.class), Clock.fixed(NOW, ZoneOffset.UTC), mock(OAuthSettingRepository.class), mock(OwnerAuditQueryRepository.class),
                new SecureRandom());
        OAuthTokenFamily first = family("f1", "oc_1");
        OAuthTokenFamily second = family("f2", "oc_1");
        OAuthTokenFamily third = family("f3", "oc_1");
        CreatedPosition after = new CreatedPosition(NOW, "f0");
        when(tokens.familyPage(true, NOW, new CreatedKey(NOW, "f0"), 3)).thenReturn(List.of(first, second, third));
        when(tokens.familyPage(false, NOW, null, 3)).thenReturn(List.of(first, second));
        when(tokens.familyTotals(NOW)).thenReturn(new OAuthClientRepository.Totals(5, 2));

        ConsolePage<OAuthTokenFamily> more = service.familyPage(true, after, 2);
        assertThat(more.rows()).containsExactly(first, second);
        assertThat(more.next()).isEqualTo(new CreatedPosition(second.createdAt(), "f2"));
        assertThat(more.total()).isEqualTo(5);
        assertThat(more.live()).isEqualTo(2);
        ConsolePage<OAuthTokenFamily> last = service.familyPage(false, null, 2);
        assertThat(last.rows()).containsExactly(first, second);
        assertThat(last.next()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6020")
    @Test
    @DisplayName("GRX-06: a registration whose redirect URIs hold lines that are not allowed is refused on that field naming the lines, counted from 1 over blank lines, before anything is registered; a valid one is registered with the URIs of every line")
    void grx06_registrationNamesTheWrongLines() {
        stubEmptyPage();
        Registered failure = new Registered();

        assertThatThrownBy(() -> screens.createManualClient(new ManualClientInput("Desk",
                "https://ok.example/cb\r\nftp://bad.example/cb\n\nhttp://remote.example/cb, https://fine.example/cb\rjavascript:x",
                "none"), CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, failure))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("redirectUrisText");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
                    assertThat(invalid.issues().getFirst().reasonArgs()).containsExactly("2, 4, 5");
                });
        Map<String, @Nullable Object> refused = failure.read().attributes();
        assertThat(((ManualClientInput) Objects.requireNonNull(refused.get("manualClientForm"))).redirectUrisText())
                .startsWith("https://ok.example/cb");
        assertThat(refused).as("the refused page shows the ceiling of this server").containsEntry("yamlCeiling", CEILING);
        verify(fixture.settings).resolveEffective(CEILING);
        verify(admin, never()).registerManualClient(any(), any());

        when(admin.registerManualClient(any(), any())).thenReturn(new RegisteredClient(client("oc_new", null), "ocs_x"));
        assertThat(screens.createManualClient(new ManualClientInput("Desk", """
                https://ok.example/cb
                https://oauth-redirect.googleusercontent.com/r/*
                http://127.0.0.1:9/cb""", " client_secret_post "), CEILING, RESOURCE, ConsoleQuery.NONE, OWNER,
                new Registered())
                .clientSecret()).isEqualTo("ocs_x");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6021")
    @Test
    @DisplayName("editing a manual client validates clientId, clientName, and redirectUrisText lines (allowing bounded path wildcards) before delegating to adminService")
    void editManualClientScreenValidationAndDelegation() {
        stubEmptyPage();
        Registered failure = new Registered();

        assertThatThrownBy(() -> screens.updateManualClient(null, CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, failure))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("clientId");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });
        assertThat(failure.read().attributes()).containsKey("clients");

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput(null, "Gemini", "https://ok.example/cb", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("clientId");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput("  ", "Gemini", "https://ok.example/cb", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("clientId");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput("oc_1", null, "https://ok.example/cb", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("clientName");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput("oc_1", " ", "https://ok.example/cb", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("clientName");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput("oc_1", "Gemini", "  ", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("redirectUrisText");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> screens.updateManualClient(
                new EditManualClientInput("oc_1", "Gemini",
                        "https://oauth-redirect.googleusercontent.com/r/*\nhttps://example.com/*", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered()))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo("redirectUrisText");
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID);
                    assertThat(invalid.issues().getFirst().reasonArgs()).containsExactly("2");
                });
        verify(admin, never()).updateManualClient(any(), any(), any());

        OAuthClient edited = client("oc_1", null);
        UpdateManualClientCommand expected = new UpdateManualClientCommand("oc_1", "Gemini",
                List.of("https://oauth-redirect.googleusercontent.com/r/*", "https://ok.example/cb"));
        when(admin.updateManualClient(expected, "seen", OWNER)).thenReturn(edited);
        assertThat(screens.updateManualClient(
                new EditManualClientInput("oc_1", "Gemini",
                        "https://oauth-redirect.googleusercontent.com/r/*\nhttps://ok.example/cb", "seen"),
                CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered())).isEqualTo(edited);
        verify(admin).updateManualClient(expected, "seen", OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6022")
    @Test
    @DisplayName("GRX-06: a client is revoked only when the name typed is its name (spaces around it aside); another name, another case or none refuses the revocation and revokes nothing; an unknown client is left to the revocation, which refuses it")
    void grx06_revocationNeedsTheName() {
        stubEmptyPage();
        when(admin.findClient("oc_1")).thenReturn(Optional.of(client("oc_1", null)));
        when(admin.findClient("oc_missing")).thenReturn(Optional.empty());

        for (String typed : new @Nullable String[] {null, "", "Client", "client oc_1", "Client oc_1x"}) {
            Registered failure = new Registered();
            assertThatThrownBy(() -> screens.revokeClient("oc_1", typed, CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, failure))
                    .as("%s", typed)
                    .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                        assertThat(invalid.issues().getFirst().path()).isEqualTo("confirmName");
                        assertThat(invalid.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_MATCH);
                    });
            assertThat(failure.read().attributes()).containsKey("clients");
        }
        verify(admin, never()).revokeClient(any(), any());

        screens.revokeClient("oc_1", "  Client oc_1 ", CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered());
        verify(admin).revokeClient("oc_1", OWNER);
        screens.revokeClient("oc_missing", null, CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, new Registered());
        verify(admin).revokeClient("oc_missing", OWNER);
        Registered family = new Registered();
        screens.revokeFamily("f1", CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, family);
        verify(admin).revokeTokenFamily("f1", OWNER);
        assertThat(family.read().attributes()).containsKey("families").containsEntry("yamlCeiling", CEILING);
    }


    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6023")
    @Test
    @DisplayName("updateTokenPolicy and resetTokenPolicy normalize null form fields, preserve tokenPolicyForm on FailurePage, and delegate to OAuthTokenPolicyService")
    void tokenPolicyUpdateAndResetPreserveFailurePage() {
        stubEmptyPage();

        Registered nullFormFailure = new Registered();
        StoredTokenPolicy updated = new StoredTokenPolicy(Duration.ofHours(2), Duration.ofDays(14), OWNER.value(), NOW);
        when(tokenPolicyService.updatePolicy("", "", null, OWNER)).thenReturn(updated);

        assertThat(screens.updateTokenPolicy(null, CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, nullFormFailure))
                .isEqualTo(updated);
        assertThat(nullFormFailure.read().attributes().get("tokenPolicyForm"))
                .isEqualTo(new TokenPolicyInput("", "", null));

        Registered nullFieldsFailure = new Registered();
        assertThat(screens.updateTokenPolicy(new TokenPolicyInput(null, null, null), CEILING, RESOURCE, ConsoleQuery.NONE, OWNER,
                nullFieldsFailure)).isEqualTo(updated);
        assertThat(nullFieldsFailure.read().attributes().get("tokenPolicyForm"))
                .isEqualTo(new TokenPolicyInput("", "", null));

        Registered typedFailure = new Registered();
        when(tokenPolicyService.updatePolicy("2h", "14d", "seen", OWNER)).thenReturn(updated);
        assertThat(screens.updateTokenPolicy(new TokenPolicyInput("2h", "14d", "seen"), CEILING, RESOURCE, ConsoleQuery.NONE, OWNER,
                typedFailure)).isEqualTo(updated);
        assertThat(typedFailure.read().attributes().get("tokenPolicyForm"))
                .isEqualTo(new TokenPolicyInput("2h", "14d", "seen"));

        Registered resetFailure = new Registered();
        StoredTokenPolicy cleared = new StoredTokenPolicy(null, null, OWNER.value(), NOW);
        when(tokenPolicyService.resetPolicy("seen", OWNER)).thenReturn(cleared);
        assertThat(screens.resetTokenPolicy("seen", CEILING, RESOURCE, ConsoleQuery.NONE, OWNER, resetFailure))
                .isEqualTo(cleared);
        assertThat(resetFailure.read().attributes()).containsKey("clients");
        verify(tokenPolicyService).resetPolicy("seen", OWNER);
    }

    private void stubEmptyPage() {
        when(admin.clientPage(true, null, ConsoleQuery.DEFAULT_LIMIT)).thenReturn(new ConsolePage<>(List.of(), null, 0, 0));
        when(admin.familyPage(true, null, ConsoleQuery.DEFAULT_LIMIT)).thenReturn(new ConsolePage<>(List.of(), null, 0, 0));
        when(admin.clientsOf(anyList())).thenReturn(Map.of());
        when(admin.liveFamilyCounts(anyList())).thenReturn(Map.of());
        when(sessions.of(any())).thenReturn(List.of());
    }

    private static OAuthClient client(String id, @Nullable Instant revokedAt) {
        return new OAuthClient(id, null, "Client " + id, List.of("https://ok.example/cb"), OAuthRegistrationKind.MANUAL,
                OAuthClientAuthMethod.NONE, NOW.minusSeconds(3600), "passkey:owner", revokedAt,
                revokedAt == null ? null : "passkey:owner");
    }

    private static OAuthTokenFamily family(String id, String clientId) {
        return new OAuthTokenFamily(id, clientId, AuthorId.of("oauth:" + id), RESOURCE, "mcp:tools", "passkey:owner",
                NOW.minusSeconds(600), NOW.minusSeconds(600), NOW.plusSeconds(3600), null, null, null);
    }
}
