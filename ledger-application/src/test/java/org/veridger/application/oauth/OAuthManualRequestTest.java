// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.security.SecureRandom;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OwnerAuditQueryRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OwnerIdentity;

/** The owner's own registration checks its input before the owner audit lock, and is never limited like dynamic ones. */
@VeridgerKind("UNIT")
class OAuthManualRequestTest {

    private static final List<String> REDIRECTS = List.of("http://127.0.0.1:51234/oauth/callback");
    private static final List<String> WILDCARD_REDIRECTS = List.of("https://oauth-redirect.googleusercontent.com/r/*");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("owner");
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final LedgerJson json = mock(LedgerJson.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
    private final OAuthAdminService service = new OAuthAdminService(clients, mock(OAuthTokenRepository.class), json, audit, Clock.fixed(TestClock.START, ZoneOffset.UTC), mock(OAuthSettingRepository.class), mock(OwnerAuditQueryRepository.class),
                new SecureRandom());

    private void refused(@Nullable ManualClientCommand command, String path, ValidationReason reason) {
        assertThatThrownBy(() -> service.registerManualClient(command, OWNER))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo(path);
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(reason);
                });
    }

    private void refusedUpdate(@Nullable UpdateManualClientCommand command, String path, ValidationReason reason) {
        assertThatThrownBy(() -> service.updateManualClient(command, "not compared", OWNER))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo(path);
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(reason);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0724")
    @Test
    @DisplayName("OAS-29: an owner registration without a command or a name, or with a name over 200 characters, is refused before the audit; a valid one (including a manual path wildcard) goes to the audit with the stripped name and is not counted against the dynamic registration limit")
    void manualRegistrationChecks() {
        refused(null, "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand(null, REDIRECTS, null), "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand("  ", REDIRECTS, null), "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand("x".repeat(201), REDIRECTS, null), "client_name",
                ValidationReason.MUST_BE_AT_MOST_CHARS);
        refused(new ManualClientCommand("Bad Wildcard", List.of("https://example.com/*"), null), "redirect_uris",
                ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        verifyNoInteractions(clients, audit);

        service.registerManualClient(new ManualClientCommand(" Desk ", WILDCARD_REDIRECTS, null), OWNER);
        service.registerManualClient(new ManualClientCommand("x".repeat(200), REDIRECTS,
                OAuthClientAuthMethod.CLIENT_SECRET_BASIC), OWNER);
        verify(audit).recordFirst(eq(OWNER), eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("Desk"), any(), any());
        verify(audit).recordFirst(eq(OWNER), eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("x".repeat(200)), any(), any());
        verifyNoInteractions(clients);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7648")
    @Test
    @DisplayName("the name of a manual client follows the rule of visible text on registration and edit: blank fillers are no name, a format character is refused")
    void clientNamesAreVisibleText() {
        String filler = Character.toString(0x3164);
        refused(new ManualClientCommand(filler, REDIRECTS, null), "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand("De\u202Esk", REDIRECTS, null), "client_name", ValidationReason.CONTAINS_CONTROL_CHAR);
        refusedUpdate(new UpdateManualClientCommand("oc_1", filler, REDIRECTS), "client_name", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand("oc_1", "De\u202Esk", REDIRECTS), "client_name",
                ValidationReason.CONTAINS_CONTROL_CHAR);
        verifyNoInteractions(clients, audit);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0725")
    @Test
    @DisplayName("manual client edit validates input before lookup, refuses missing/revoked/DCR clients, and audits OAUTH_CLIENT_EDITED for a live MANUAL client")
    void manualUpdateChecks() {
        refusedUpdate(null, "client_id", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand(null, "Desk", REDIRECTS), "client_id", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand(" ", "Desk", REDIRECTS), "client_id", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand("oc_1", null, REDIRECTS), "client_name", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand("oc_1", " ", REDIRECTS), "client_name", ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand("oc_1", "x".repeat(201), REDIRECTS), "client_name",
                ValidationReason.MUST_BE_AT_MOST_CHARS);
        refusedUpdate(new UpdateManualClientCommand("oc_1", "Desk", List.of()), "redirect_uris",
                ValidationReason.REQUIRED);
        refusedUpdate(new UpdateManualClientCommand("oc_1", "Desk", List.of("https://example.com/*")), "redirect_uris",
                ValidationReason.OAUTH_REDIRECT_URI_INVALID);
        verifyNoInteractions(clients, audit);

        when(clients.findByClientId("oc_missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateManualClient(
                new UpdateManualClientCommand("oc_missing", "Desk", REDIRECTS), "not compared", OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        ClientRow revoked = new ClientRow("oc_revoked", null, "Old", JsonDocument.of("[]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, NOW, "owner", NOW, "owner");
        when(clients.findByClientId("oc_revoked")).thenReturn(Optional.of(revoked));
        assertThatThrownBy(() -> service.updateManualClient(
                new UpdateManualClientCommand("oc_revoked", "Desk", REDIRECTS), "not compared", OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        ClientRow dcr = new ClientRow("oc_dcr", null, "Dynamic", JsonDocument.of("[]"),
                OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, NOW, "dcr:anonymous", null, null);
        when(clients.findByClientId("oc_dcr")).thenReturn(Optional.of(dcr));
        refusedUpdate(new UpdateManualClientCommand("oc_dcr", "Desk", REDIRECTS), "client_id",
                ValidationReason.CANNOT_BE_SAVED);
        verifyNoInteractions(audit);

        ClientRow liveManual = new ClientRow("oc_manual", "secret-hash", "Old Name",
                JsonDocument.of("[\"https://old.example/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.CLIENT_SECRET_POST, NOW, "owner", null, null);
        JsonDocument newJson = JsonDocument.of("[\"https://oauth-redirect.googleusercontent.com/r/*\"]");
        when(clients.findByClientId("oc_manual")).thenReturn(Optional.of(liveManual));
        when(json.write(WILDCARD_REDIRECTS)).thenReturn(newJson);
        when(json.read(liveManual.redirectUrisJson(), String[].class)).thenReturn(new String[] {"https://old.example/cb"});
        when(clients.lockLive("oc_manual")).thenReturn(true);
        when(clients.updateMetadata("oc_manual", "Gemini", newJson)).thenReturn(true);
        when(audit.recordFirst(eq(OWNER), eq(OwnerAction.OAUTH_CLIENT_EDITED), eq("oc_manual"), any(), any()))
                .thenAnswer(inv -> inv.getArgument(3, Supplier.class).get());

        OAuthClient updated = service.updateManualClient(
                new UpdateManualClientCommand(" oc_manual ", " Gemini ", WILDCARD_REDIRECTS),
                OAuthAdminService.shown(service.findClient("oc_manual").orElseThrow()), OWNER);
        assertThat(updated.clientId()).isEqualTo("oc_manual");
        assertThat(updated.secretHash()).isEqualTo("secret-hash");
        assertThat(updated.clientName()).isEqualTo("Gemini");
        assertThat(updated.redirectUris()).containsExactly("https://oauth-redirect.googleusercontent.com/r/*");
        assertThat(updated.authMethod()).isEqualTo(OAuthClientAuthMethod.CLIENT_SECRET_POST);
        verify(clients).lockLive("oc_manual");
        verify(clients).updateMetadata("oc_manual", "Gemini", newJson);

        // Concurrent revocation between lookup and lock/update fails cleanly with NOT_FOUND
        when(clients.lockLive("oc_manual")).thenReturn(false);
        assertThatThrownBy(() -> service.updateManualClient(
                new UpdateManualClientCommand("oc_manual", "Gemini", WILDCARD_REDIRECTS),
                OAuthAdminService.shown(service.findClient("oc_manual").orElseThrow()), OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        when(clients.lockLive("oc_manual")).thenReturn(true);
        when(clients.updateMetadata("oc_manual", "Gemini", newJson)).thenReturn(false);
        assertThatThrownBy(() -> service.updateManualClient(
                new UpdateManualClientCommand("oc_manual", "Gemini", WILDCARD_REDIRECTS),
                OAuthAdminService.shown(service.findClient("oc_manual").orElseThrow()), OWNER))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }
}
