// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.AttestationVerifier;
import org.veridger.application.gate.CompositeMcpCallerResolver;
import org.veridger.application.gate.McpCallerResolver.Proof;
import org.veridger.application.gate.ToolCall;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.value.AuthorId;

/**
 * Verifies that an OAuth 2.1 transport-bound caller in {@link CallerScope} can never be overridden by a
 * {@code _hostAttestation} argument, even when that attestation would otherwise verify as another author.
 */
@VeridgerKind("UNIT")
class CompositeMcpCallerResolverTest {

    private static final ToolCall CALL = new ToolCall.Named("ledger_issue_save");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6003")
    @Test
    @DisplayName("OAuth CallerScope unconditionally refuses non-blank _hostAttestation without consulting AttestationVerifier")
    void oauthCallerScopeRejectsHostAttestation() throws Exception {
        AttestationVerifier verifier = mock(AttestationVerifier.class);
        AuthorId victimAdmin = AuthorId.of("claude:victim-admin");
        when(verifier.prove(anyString(), any(), anyString())).thenReturn(new Proof.Proven(victimAdmin));
        when(verifier.verifyForWrite(anyString(), any(), anyString())).thenReturn(victimAdmin);

        CompositeMcpCallerResolver resolver = new CompositeMcpCallerResolver(verifier);
        AuthorId oauthAlice = AuthorId.of("oauth:readonly-alice");

        assertThatThrownBy(() -> CallerScope.callAs(oauthAlice,
                () -> resolver.verifyForWrite("ala5.valid-signed-token", CALL, "op-1")))
                .isInstanceOfSatisfying(TrustException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(TrustCode.ATTESTATION_BINDING_MISMATCH);
                    assertThat(failure.details()).containsEntry("field", java.util.List.of("session"));
                });

        assertThatThrownBy(() -> CallerScope.callAs(oauthAlice,
                () -> resolver.prove("ala5.valid-signed-token", CALL, "op-1")))
                .isInstanceOfSatisfying(TrustException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(TrustCode.ATTESTATION_BINDING_MISMATCH);
                    assertThat(failure.details()).containsEntry("field", java.util.List.of("session"));
                });

        // Omitting or sending blank _hostAttestation in an OAuth session resolves cleanly to the OAuth author
        assertThat(CallerScope.callAs(oauthAlice, () -> resolver.verifyForWrite(null, CALL, "op-2")))
                .isEqualTo(oauthAlice);
        assertThat(CallerScope.callAs(oauthAlice, () -> resolver.prove("   ", CALL, "op-2")))
                .isEqualTo(new Proof.Proven(oauthAlice));
        verifyNoInteractions(verifier);
    }
}
