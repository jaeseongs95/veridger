// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.ci.OidcTrustService;
import org.veridger.application.oauth.OAuthAdminService.AuditPage;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentScreens.ConsentSubmission;
import org.veridger.application.oauth.OAuthScreens.ConsoleQuery;
import org.veridger.application.oauth.OAuthScreens.SettingInput;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Security and validation boundary tests for {@link OAuthUriPolicy} and {@link OAuthScreens}:
 * recursion-free hostname validation, loopback/DCR allowlist policy, Unicode control/format/surrogate client_name
 * rejection, console query filters, refreshed window parsing, actor method labels, setting/key/CI state parsing,
 * and step-up enforcement.
 */
@VeridgerKind("UNIT")
class OAuthScreensAndPolicyBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");
    /** A session whose proof is never used up: these tests are about the checks that come after the gate. */
    private static final StepUpState VERIFIED = StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> true);
    private static final String MCP_URL = "https://mcp.example/mcp";
    private static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, Duration.ofDays(7));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6024")
    @Test
    @DisplayName("OAuthUriPolicy enforces recursion-free hostname validation, loopback/DCR rules, host extraction, and client_name hygiene")
    void oauthUriPolicyBoundaries() {
        // isLoopbackRedirectUri
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("not-a-uri")).isFalse();
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("http://evil.example/cb")).isFalse();
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("https://app.example/cb")).isFalse();
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("http://127.0.0.1:8080/cb")).isTrue();
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("http://localhost:9000/cb")).isTrue();
        assertThat(OAuthUriPolicy.isLoopbackRedirectUri("http://[::1]:9000/cb")).isTrue();

        // isAllowedDcrRedirectUri with null vs empty vs matching vs non-matching allowlist
        assertThat(OAuthUriPolicy.isAllowedDcrRedirectUri("https://app.example/cb", null)).isFalse();
        assertThat(OAuthUriPolicy.isAllowedDcrRedirectUri("https://app.example/cb", List.of())).isFalse();
        assertThat(OAuthUriPolicy.isAllowedDcrRedirectUri("https://app.example/cb", List.of("app.example"))).isTrue();
        assertThat(OAuthUriPolicy.isAllowedDcrRedirectUri("http://127.0.0.1:4321/cb", null)).isTrue();

        // validateRedirectHost (linear label validation replacing recursive regex)
        assertThat(OAuthUriPolicy.validateRedirectHost(null)).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("   ")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("App-1.Example.COM")).contains("app-1.example.com");
        assertThat(OAuthUriPolicy.validateRedirectHost("a.b")).contains("a.b");
        assertThat(OAuthUriPolicy.validateRedirectHost("0.9")).contains("0.9");
        assertThat(OAuthUriPolicy.validateRedirectHost("a".repeat(63) + ".com")).isPresent();
        assertThat(OAuthUriPolicy.validateRedirectHost("a".repeat(64) + ".com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("a.".repeat(126) + "a")).isPresent(); // 253 chars
        assertThat(OAuthUriPolicy.validateRedirectHost("a.".repeat(127) + "a")).isEmpty(); // 255 chars > 253
        assertThat(OAuthUriPolicy.validateRedirectHost("a.".repeat(5000))).isEmpty(); // large input without stack overflow
        assertThat(OAuthUriPolicy.validateRedirectHost(".example.com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("example.com.")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("example..com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("-bad.example.com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("bad-.example.com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("bad_host.example.com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("*.example.com")).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectHost("app.example:443")).isEmpty();

        // requireValidDcrRedirectHosts: null, empty, null/blank entries skipped, dedup, >32 rejected
        assertThat(OAuthUriPolicy.requireValidDcrRedirectHosts(null)).isEmpty();
        assertThat(OAuthUriPolicy.requireValidDcrRedirectHosts(List.of())).isEmpty();
        List<@Nullable String> withBlanks = new ArrayList<>();
        withBlanks.add(null);
        withBlanks.add("   ");
        withBlanks.add("App.Example.com");
        withBlanks.add("app.example.com");
        assertThat(OAuthUriPolicy.requireValidDcrRedirectHosts(withBlanks)).containsExactly("app.example.com");

        List<String> tooManyHosts = new ArrayList<>();
        for (int i = 0; i <= OAuthUriPolicy.MAX_DCR_REDIRECT_HOSTS; i++) {
            tooManyHosts.add("h" + i + ".example.com");
        }
        assertThatThrownBy(() -> OAuthUriPolicy.requireValidDcrRedirectHosts(tooManyHosts))
                .satisfies(refusal("dcr_redirect_hosts", ValidationReason.MUST_HOLD_ITEMS, "0", "32"));

        // extractRedirectHost: null, blank, no host, malformed URI, valid URI
        assertThat(OAuthUriPolicy.extractRedirectHost(null)).isEmpty();
        assertThat(OAuthUriPolicy.extractRedirectHost("   ")).isEmpty();
        assertThat(OAuthUriPolicy.extractRedirectHost("urn:no-host")).isEmpty();
        assertThat(OAuthUriPolicy.extractRedirectHost("https://[::bad")).isEmpty();
        assertThat(OAuthUriPolicy.extractRedirectHost("https://Client.Example.COM/cb")).isEqualTo("client.example.com");

        // isValidDcrClientName: all forbidden Unicode categories (CONTROL, FORMAT, SURROGATE, LINE_SEPARATOR, PARAGRAPH_SEPARATOR)
        assertThat(OAuthUriPolicy.isValidDcrClientName(null)).isTrue();
        assertThat(OAuthUriPolicy.isValidDcrClientName("My MCP Client")).isTrue();
        assertThat(OAuthUriPolicy.isValidDcrClientName("bad\u0007ctrl")).isFalse();
        assertThat(OAuthUriPolicy.isValidDcrClientName("bad\u202Ebidi")).isFalse();
        assertThat(OAuthUriPolicy.isValidDcrClientName("bad\uD800surrogate")).isFalse();
        assertThat(OAuthUriPolicy.isValidDcrClientName("bad\u2028linesep")).isFalse();
        assertThat(OAuthUriPolicy.isValidDcrClientName("bad\u2029parasep")).isFalse();
        assertThat(OAuthUriPolicy.isValidDcrClientName("a".repeat(OAuthUriPolicy.DCR_CLIENT_NAME_MAX + 1))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6025")
    @Test
    @DisplayName("OAuthScreens covers ConsoleQuery filters, 6-arg constructors, audit method labels, refreshed windows, and setting/key/CI input validation")
    void oauthScreensBoundaries() {
        // 6-arg ConsentSubmission backward-compatible constructor
        AuthorizeQuery authQ = new AuthorizeQuery("oc_1", "http://127.0.0.1:8080/cb", "code", "st", "c".repeat(43),
                "S256", "https://mcp.example/mcp", "mcp:tools", "https://mcp.example/mcp");
        ConsentSubmission sub = new ConsentSubmission(authQ, "oauth:abc", List.of(), "", "approve", "direct");
        assertThat(sub.consentId()).isNull();

        // ConsoleQuery.hasConnectionFilters across every field combination
        assertThat(new ConsoleQuery(false, null, false, null, 50, null, "  ", "  ", "  ", "  ", null)
                .hasConnectionFilters()).isFalse();
        assertThat(new ConsoleQuery(false, null, false, null, 50, null, "oc_1", null, null, null, null)
                .hasConnectionFilters()).isTrue();
        assertThat(new ConsoleQuery(false, null, false, null, 50, null, null, "oauth:a", null, null, null)
                .hasConnectionFilters()).isTrue();
        assertThat(new ConsoleQuery(false, null, false, null, 50, null, null, null, "DEMO", null, null)
                .hasConnectionFilters()).isTrue();
        assertThat(new ConsoleQuery(false, null, false, null, 50, null, null, null, null, "24h", null)
                .hasConnectionFilters()).isTrue();

        OAuthScreensFixture fixture = new OAuthScreensFixture();
        OAuthAdminService adminService = fixture.admin;
        OAuthSettingService settingService = fixture.settings;
        OAuthKeyAdminService keyAdminService = fixture.keyAdmin;
        OAuthKeyBootstrapService keyBootstrapService = fixture.keyBootstrap;
        OAuthKeyStore keyStore = fixture.keyStore;
        CiTokenService ciTokenService = fixture.ciTokens;
        OidcTrustService oidcTrustService = fixture.oidcTrust;
        OAuthScreens screens = fixture.screens(FIXED_CLOCK);

        when(adminService.auditPage(any(), anyInt())).thenReturn(new AuditPage(List.of(
                new OwnerAuditEntry(2L, NOW, "passkey:owner", OwnerAction.OAUTH_SETTING_SET, "s", "d"),
                new OwnerAuditEntry(3L, NOW, "oidc:sub", OwnerAction.OAUTH_SETTING_SET, "s", "d"),
                new OwnerAuditEntry(4L, NOW, "token:t1", OwnerAction.OAUTH_SETTING_SET, "s", "d"),
                new OwnerAuditEntry(5L, NOW, "cli:host", OwnerAction.OAUTH_SETTING_SET, "s", "d"),
                new OwnerAuditEntry(6L, NOW, "dcr:anonymous", OwnerAction.OAUTH_CLIENT_ADDED, "s", "d"),
                new OwnerAuditEntry(7L, NOW, "custom:actor", OwnerAction.OAUTH_SETTING_SET, "s", "d")), null));

        PageModel offModel = screens.consolePage("https://mcp.example/mcp", ConsoleQuery.NONE,
                new YamlCeiling(false, false, 10, Duration.ofDays(1)));
        assertThat(offModel.attributes().get("jwksPreviewJson")).isEqualTo("{\"keys\":[]}");
        assertThat(offModel.attributes().get("auditActorMethods")).isEqualTo(Map.of(
                2L, "PASSKEY", 3L, "OIDC", 4L, "TOKEN", 5L, "CLI", 6L, "DCR", 7L, "OTHER"));

        // filtered queries with cursor & every refreshed window
        String encodedCursor = CreatedCursor.encode(new CreatedPosition(NOW, "fam_1"));
        List<String> windows = List.of("24h", "7d", "30d", " 7d ", "invalid", "   ");
        for (String window : windows) {
            screens.consolePage("https://mcp.example/mcp",
                    new ConsoleQuery(false, null, false, encodedCursor, 50, null, "oc_1", "  ", null, window, null),
                    CEILING);
        }
        ArgumentCaptor<ConnectionFilter> filters = ArgumentCaptor.forClass(ConnectionFilter.class);
        verify(adminService, atLeast(windows.size())).familyPageFiltered(filters.capture(), any(), anyInt());
        List<ConnectionFilter> captured = filters.getAllValues();
        assertThat(captured.subList(captured.size() - windows.size(), captured.size()))
                .extracting(ConnectionFilter::refreshedAfter)
                .as("a window the select list offers starts that long before now; any other value filters nothing")
                .containsExactly(NOW.minus(Duration.ofHours(24)), NOW.minus(Duration.ofDays(7)),
                        NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofDays(7)), null, null);

        // storedSetting non-null fields (dcrEnabledFlag=1 and 0, dcrMaxClients, pruneRetentionSec)
        OAuthSetting storedOn = new OAuthSetting(OAuthOperationalState.ON, 1, 25, 3600, List.of("app.example"),
                ACTOR.value(), NOW);
        when(settingService.readStored()).thenReturn(storedOn);
        when(settingService.resolveEffective(any())).thenReturn(
                new EffectiveSetting(OAuthOperationalState.ON, true, 25, Duration.ofSeconds(3600),
                        List.of("app.example"), ACTOR.value(), NOW));
        when(keyAdminService.listAllKeys()).thenReturn(List.of());
        when(keyAdminService.listPendingRequests()).thenReturn(List.of());
        when(keyAdminService.listRecentRequests(10)).thenReturn(List.of());
        when(keyBootstrapService.listVerifyingKeys(any())).thenReturn(List.of());
        when(keyStore.toJwks(any())).thenReturn(List.of());
        // one row more than each list shows is read, and the page knows of the list that is cut
        CiToken token = new CiToken("ct_1", "DEMO", null, "CI", "vdu_abcd", "0".repeat(64), CiToken.UPLOAD_SCOPE, ACTOR.value(),
                NOW, NOW.plusSeconds(60), null, null, null);
        OidcTrustPolicy listed = new OidcTrustPolicy("tp_1", "DEMO", "Main", "https://idp.example", "aud",
                "repo:acme/*", List.of(), 0, 0, null, null, OidcTrustState.ACTIVE, 4L, ACTOR.value(), NOW, ACTOR.value(), NOW);
        when(ciTokenService.listAll(201)).thenReturn(Collections.nCopies(201, token));
        when(oidcTrustService.listAll(201)).thenReturn(Collections.nCopies(200, listed));

        PageModel fullOn = screens.consolePage("https://mcp.example/mcp", ConsoleQuery.NONE, CEILING);
        assertThat(fullOn.attributes()).containsEntry("ciTokens", Collections.nCopies(200, token))
                .containsEntry("ciTokensCut", true)
                .containsEntry("ciTrustPolicies", Collections.nCopies(200, listed))
                .containsEntry("ciTrustPoliciesCut", false).containsEntry("ciListLimit", 200);
        SettingInput renderedOn = (SettingInput) Objects.requireNonNull(fullOn.attributes().get("settingForm"));
        assertThat(renderedOn.dcrEnabled()).isEqualTo("true");
        assertThat(renderedOn.dcrMaxClients()).isEqualTo("25");
        assertThat(renderedOn.pruneRetention()).isEqualTo("1h");

        OAuthSetting storedOff = new OAuthSetting(OAuthOperationalState.PAUSED, 0, null, null, List.of(), null, null);
        when(settingService.readStored()).thenReturn(storedOff);
        PageModel fullOff = screens.consolePage("https://mcp.example/mcp", ConsoleQuery.NONE, CEILING);
        assertThat(((SettingInput) Objects.requireNonNull(fullOff.attributes().get("settingForm"))).dcrEnabled())
                .isEqualTo("false");

        // updateSetting validation: null form + failure callback, blank/invalid opState, all boolean tokens, invalid int, splitLines
        AtomicReference<@Nullable Supplier<PageModel>> lastRecovery = new AtomicReference<>();
        FailurePage<PageModel> captureFailure = lastRecovery::set;

        screens.updateSetting(null, CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure);
        assertThat(Objects.requireNonNull(lastRecovery.get()).get().attributes()).containsKey("settingForm");

        record BadSetting(SettingInput input, Consumer<Throwable> refusal) {
        }
        for (BadSetting bad : List.of(
                new BadSetting(new SettingInput(null, "", "", "", "", "seen"), refusal("opState", ValidationReason.REQUIRED)),
                new BadSetting(new SettingInput("  ", "", "", "", "", "seen"), refusal("opState", ValidationReason.REQUIRED)),
                new BadSetting(new SettingInput("BOGUS", "", "", "", "", "seen"),
                        refusal("opState", ValidationReason.UNKNOWN_VALUE, "BOGUS")),
                new BadSetting(new SettingInput("ON", "maybe", "", "", "", "seen"),
                        refusal("dcrEnabled", ValidationReason.UNKNOWN_VALUE, "maybe")))) {
            assertThatThrownBy(() -> screens.updateSetting(bad.input(), CEILING, "https://mcp.example/mcp",
                    ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure)).satisfies(bad.refusal());
        }
        assertThatThrownBy(() -> screens.updateSetting(new SettingInput("ON", "true", "not-int", "", "", "seen"), CEILING,
                "https://mcp.example/mcp", ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure))
                .satisfies(refusal("dcrMaxClients", ValidationReason.NOT_AN_INTEGER))
                .hasCauseInstanceOf(NumberFormatException.class);
        clearInvocations(settingService);
        for (String boolToken : List.of("true", "1", "on", "false", "0", "off")) {
            screens.updateSetting(new SettingInput("ON", boolToken, "10", "1h", "a.example\n , \nb.example", "seen"),
                    CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure);
        }
        ArgumentCaptor<UpdateSettingCommand> updates = ArgumentCaptor.forClass(UpdateSettingCommand.class);
        verify(settingService, times(6)).update(updates.capture(), eq("seen"), eq(CEILING), eq(ACTOR), any());
        assertThat(updates.getAllValues()).as("the words for on, then the words for off")
                .extracting(UpdateSettingCommand::dcrEnabled).containsExactly(true, true, true, false, false, false);
        assertThat(updates.getAllValues()).allSatisfy(update -> {
            assertThat(update.opState()).isEqualTo(OAuthOperationalState.ON);
            assertThat(update.dcrMaxClients()).isEqualTo(10);
            assertThat(update.pruneRetentionText()).isEqualTo("1h");
            assertThat(update.dcrRedirectHosts()).containsExactly("a.example", "b.example");
        });

        // retireKey validation: null/blank keyId & mismatched confirmKeyId
        assertThatThrownBy(() -> screens.retireKey(null, "k1", CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE,
                ACTOR, captureFailure)).satisfies(refusal("keyId", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.retireKey("  ", "k1", CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE,
                ACTOR, captureFailure)).satisfies(refusal("keyId", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.retireKey("k1", "k2", CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE,
                ACTOR, captureFailure)).satisfies(refusal("confirmKeyId", ValidationReason.MUST_MATCH, "k1"));

        // setCiTrustState validation: no policy, a policy that is not there, blank/unknown state, blank/valid/invalid version
        for (@Nullable String none : new @Nullable String[] {null, "", "  "}) {
            assertThatThrownBy(() -> screens.setCiTrustState(none, "paused", "4", CEILING, "https://mcp.example/mcp",
                    ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure)).satisfies(refusal("policyId", ValidationReason.REQUIRED));
        }
        doThrow(new LookupException(LookupCode.NOT_FOUND, List.of("oidc_trust", "tp_missing")))
                .when(oidcTrustService).setState(eq("tp_missing"), any(), anyLong(), any(), any());
        assertThatThrownBy(() -> screens.setCiTrustState("tp_missing", "paused", "4", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "oidc_trust", "tp_missing"));
        clearInvocations(oidcTrustService);
        assertThatThrownBy(() -> screens.setCiTrustState("tp_1", "paused", "  ", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure)).satisfies(refusal("version", ValidationReason.REQUIRED));
        verify(oidcTrustService, never()).setState(any(), any(), anyLong(), any(), any());
        screens.setCiTrustState("tp_1", "paused", "4", CEILING, "https://mcp.example/mcp", ConsoleQuery.NONE, ACTOR,
                VERIFIED, captureFailure);
        verify(oidcTrustService).setState(eq("tp_1"), eq(OidcTrustState.PAUSED), eq(4L), eq(ACTOR), any());

        assertThatThrownBy(() -> screens.setCiTrustState("tp_1", null, "4", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure)).satisfies(refusal("state", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.setCiTrustState("tp_1", "  ", "4", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure)).satisfies(refusal("state", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> screens.setCiTrustState("tp_1", "BOGUS", "4", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure))
                .satisfies(refusal("state", ValidationReason.UNKNOWN_VALUE, "BOGUS"));
        assertThatThrownBy(() -> screens.setCiTrustState("tp_1", "PAUSED", "bad-ver", CEILING, "https://mcp.example/mcp",
                ConsoleQuery.NONE, ACTOR, VERIFIED, captureFailure))
                .satisfies(refusal("version", ValidationReason.NOT_AN_INTEGER))
                .hasCauseInstanceOf(NumberFormatException.class);

        // OAuthTokenPolicyService.parseDuration preserves NumberFormatException and ArithmeticException causes
        assertThatThrownBy(() -> OAuthTokenPolicyService.parseDuration("ttl", "999999999999999999999999s"))
                .satisfies(refusal("ttl", ValidationReason.MUST_BE_DURATION))
                .hasCauseInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> OAuthTokenPolicyService.parseDuration("ttl", "9223372036854775807d"))
                .satisfies(refusal("ttl", ValidationReason.MUST_BE_DURATION))
                .hasCauseInstanceOf(ArithmeticException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7649")
    @Test
    @DisplayName("every step-up action of the OAuth console spends the proof of one re-authentication: after any one of them, every other one on the same proof is refused with REAUTH_REQUIRED")
    void stepUpActionsSpendOneReauthentication() {
        OAuthScreensFixture fixture = new OAuthScreensFixture();
        OAuthScreens screens = fixture.screens(FIXED_CLOCK);
        FailurePage<PageModel> noRecovery = _ -> {
        };
        when(fixture.settings.readStored()).thenReturn(
                new OAuthSetting(OAuthOperationalState.ON, 0, null, null, List.of(), null, null));
        List<Consumer<StepUpState>> actions = List.of(
                stepUp -> screens.pruneUnusedDcr(CEILING, MCP_URL, ConsoleQuery.NONE, ACTOR, stepUp, noRecovery),
                stepUp -> screens.clearPendingConsents(CEILING, MCP_URL, ConsoleQuery.NONE, ACTOR, stepUp, noRecovery),
                stepUp -> screens.revokeAllFamilies("Quarterly key rotation", CEILING, MCP_URL, ConsoleQuery.NONE, ACTOR,
                        stepUp, noRecovery),
                stepUp -> screens.setCiTrustState("tp_1", "paused", "4", CEILING, MCP_URL, ConsoleQuery.NONE, ACTOR,
                        stepUp, noRecovery),
                // switching DCR on changes the DCR settings, the part of the settings that needs a re-authentication
                stepUp -> screens.updateSetting(new SettingInput("ON", "true", "10", "1h", "a.example", "seen"), CEILING, MCP_URL,
                        ConsoleQuery.NONE, ACTOR, stepUp, noRecovery));

        for (Consumer<StepUpState> first : actions) {
            for (Consumer<StepUpState> second : actions) {
                StepUpState oneProof = singleUse();
                first.accept(oneProof);
                assertThatThrownBy(() -> second.accept(oneProof))
                        .isInstanceOf(AdminException.class)
                        .extracting(ex -> ((AdminException) ex).code())
                        .isEqualTo(AdminCode.REAUTH_REQUIRED);
            }
        }
    }

    /** The proof of one re-authentication: it can be spent once. */
    private static StepUpState singleUse() {
        AtomicBoolean live = new AtomicBoolean(true);
        return StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> live.getAndSet(false));
    }
}
