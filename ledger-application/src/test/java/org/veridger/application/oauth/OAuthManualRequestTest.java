// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

/** The owner's own registration checks its input before the owner audit lock, and is never limited like dynamic ones. */
class OAuthManualRequestTest {

    private static final List<String> REDIRECTS = List.of("http://127.0.0.1:51234/oauth/callback");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("owner");

    private final OAuthClientRepository clients = mock(OAuthClientRepository.class);
    private final OwnerAuditWriter audit = mock(OwnerAuditWriter.class);
    private final OAuthAdminService service = new OAuthAdminService(clients, null, null, audit, Clock.systemUTC());

    private void refused(ManualClientCommand command, String path, ValidationReason reason) {
        assertThatThrownBy(() -> service.registerManualClient(command, OWNER))
                .isInstanceOfSatisfying(ValidationException.class, invalid -> {
                    assertThat(invalid.issues().getFirst().path()).isEqualTo(path);
                    assertThat(invalid.issues().getFirst().reason()).isEqualTo(reason);
                });
    }

    @Test
    @DisplayName("OAS-29: an owner registration without a command or a name, or with a name over 200 characters, is refused before the audit; a valid one goes to the audit with the stripped name and is not counted against the dynamic registration limit")
    void manualRegistrationChecks() {
        refused(null, "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand(null, REDIRECTS, null), "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand("  ", REDIRECTS, null), "client_name", ValidationReason.REQUIRED);
        refused(new ManualClientCommand("x".repeat(201), REDIRECTS, null), "client_name",
                ValidationReason.MUST_BE_AT_MOST_CHARS);
        verifyNoInteractions(clients, audit);

        service.registerManualClient(new ManualClientCommand(" Desk ", REDIRECTS, null), OWNER);
        service.registerManualClient(new ManualClientCommand("x".repeat(200), REDIRECTS,
                OAuthClientAuthMethod.CLIENT_SECRET_BASIC), OWNER);
        verify(audit).recordFirst(eq(OWNER), eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("Desk"), any(), any());
        verify(audit).recordFirst(eq(OWNER), eq(OwnerAction.OAUTH_CLIENT_ADDED), eq("x".repeat(200)), any(), any());
        verifyNoInteractions(clients);
    }
}
