// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.value.AuthorId;

/**
 * Sole {@link McpCallerResolver} supporting both trust paths side by side:
 * <ol>
 *   <li>When {@code _hostAttestation} is non-blank, verifies the Ed25519 host signature and call binding via
 *       {@link AttestationVerifier}.</li>
 *   <li>Otherwise, when an OAuth 2.1 access token authenticated the caller at the transport layer and bound its
 *       {@link AuthorId} into {@link CallerScope}, returns that proven author.</li>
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
    public Proof prove(String presented, ToolCall call, String operationKey) {
        if (presented != null && !presented.isBlank()) {
            return attestationVerifier.prove(presented, call, operationKey);
        }
        Optional<AuthorId> oauthCaller = CallerScope.currentAuthor();
        if (oauthCaller.isPresent()) {
            return new Proof.Proven(oauthCaller.orElseThrow());
        }
        throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
    }

    @Override
    public AuthorId verifyForWrite(String presented, ToolCall call, String operationKey) {
        if (presented != null && !presented.isBlank()) {
            return attestationVerifier.verifyForWrite(presented, call, operationKey);
        }
        Optional<AuthorId> oauthCaller = CallerScope.currentAuthor();
        if (oauthCaller.isPresent()) {
            return oauthCaller.orElseThrow();
        }
        throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
    }
}
