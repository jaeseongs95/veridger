// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.value.AuthorId;

/**
 * Sole {@link McpCallerResolver} supporting both trust paths side by side:
 * <ol>
 *   <li>When an OAuth 2.1 access token authenticated the caller at the transport layer and bound its {@link AuthorId}
 *       into {@link CallerScope}, returns that proven author and unconditionally refuses any non-blank
 *       {@code _hostAttestation} regardless of signature validity.</li>
 *   <li>Otherwise, when {@code _hostAttestation} is non-blank, verifies the Ed25519 host signature and call binding via
 *       {@link AttestationVerifier}.</li>
 *   <li>Otherwise refuses with {@link TrustCode#HOST_ATTESTATION_REQUIRED}.</li>
 * </ol>
 */
@Component
public class CompositeMcpCallerResolver implements McpCallerResolver {

    private final AttestationVerifier attestationVerifier;

    public CompositeMcpCallerResolver(AttestationVerifier attestationVerifier) {
        this.attestationVerifier = attestationVerifier;
    }

    @Override
    public Proof prove(@Nullable String presented, ToolCall call, String operationKey) {
        Optional<AuthorId> oauthCaller = CallerScope.currentAuthor();
        if (oauthCaller.isPresent()) {
            rejectAttestationInOAuthSession(presented);
            return new Proof.Proven(oauthCaller.orElseThrow());
        }
        if (presented != null && !presented.isBlank()) {
            return attestationVerifier.prove(presented, call, operationKey);
        }
        throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
    }

    @Override
    public AuthorId verifyForWrite(@Nullable String presented, ToolCall call, String operationKey) {
        Optional<AuthorId> oauthCaller = CallerScope.currentAuthor();
        if (oauthCaller.isPresent()) {
            rejectAttestationInOAuthSession(presented);
            return oauthCaller.orElseThrow();
        }
        if (presented != null && !presented.isBlank()) {
            return attestationVerifier.verifyForWrite(presented, call, operationKey);
        }
        throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
    }

    private static void rejectAttestationInOAuthSession(@Nullable String presented) {
        if (presented != null && !presented.isBlank()) {
            throw new TrustException(TrustCode.ATTESTATION_BINDING_MISMATCH, List.of("session"),
                    Map.of("field", List.of("session")));
        }
    }
}
