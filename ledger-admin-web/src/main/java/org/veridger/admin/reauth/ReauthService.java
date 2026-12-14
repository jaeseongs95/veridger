// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import com.webauthn4j.util.exception.WebAuthnException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorAttachment;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialDescriptor;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialRequestOptionsRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations;
import org.springframework.stereotype.Service;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginAttempts;
import org.veridger.admin.security.LoginDelay;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Executes step-up re-authentication tailored to the owner's active sign-in method:
 * <ul>
 *   <li>{@code token}: re-verifies the owner admin token via {@link AdminTokenProvider} (constant-time + shared delay budget).</li>
 *   <li>{@code passkey}: issues a fresh WebAuthn assertion challenge and verifies it via {@link WebAuthnRelyingPartyOperations}.</li>
 *   <li>{@code oidc}: initiates forced re-login ({@code max_age=0}, {@code prompt=login}) via the configured OIDC provider.</li>
 * </ul>
 */
@Service
public class ReauthService {

    /** Credential descriptor returned inside {@link PasskeyOptionsBody}. */
    public record AllowCredential(String id, String type, List<String> transports) {
    }

    /** PublicKeyCredentialRequestOptions JSON payload for browser {@code navigator.credentials.get}. */
    public record PasskeyOptionsBody(String challenge, String rpId, long timeout, String userVerification,
            List<AllowCredential> allowCredentials) {
    }

    /** Nested assertion response payload posted by the browser during passkey step-up. */
    public record PasskeyAssertionResponse(String authenticatorData, String clientDataJSON, String signature,
            String userHandle) {
    }

    /** Browser WebAuthn assertion payload posted to {@code POST /reauth/passkey/verify}. */
    public record PasskeyAssertionBody(String id, String rawId, PasskeyAssertionResponse response, String credType,
            String authenticatorAttachment, Map<String, Object> clientExtensionResults) {
    }

    private final AdminTokenProvider tokenProvider;
    private final LoginAttempts attempts;
    private final LoginDelay delays;
    private final ObjectProvider<WebAuthnRelyingPartyOperations> webAuthn;
    private final ObjectProvider<ClientRegistrationRepository> oidcClients;
    private final Clock clock;

    public ReauthService(AdminTokenProvider tokenProvider, LoginAttempts attempts, LoginDelay delays,
            ObjectProvider<WebAuthnRelyingPartyOperations> webAuthn,
            ObjectProvider<ClientRegistrationRepository> oidcClients, Clock clock) {
        this.tokenProvider = tokenProvider;
        this.attempts = attempts;
        this.delays = delays;
        this.webAuthn = webAuthn;
        this.oidcClients = oidcClients;
        this.clock = clock;
    }

    /** Re-authenticates a token-signed-in owner by checking the re-entered admin token. */
    public String verifyToken(String token, String returnTo, OwnerIdentity actor, HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_TOKEN);
        if (token == null || token.isBlank()) {
            throw ValidationException.invalid("token", ValidationReason.REQUIRED);
        }
        try {
            tokenProvider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated("owner", token));
        } catch (AuthenticationException invalid) {
            throw new AdminException(AdminCode.UNAUTHORIZED, List.of());
        }
        HttpSession session = request.getSession(true);
        ReauthSession.markVerified(session, StepUpState.METHOD_TOKEN, clock.instant());
        return ReauthSession.safeReturnTo(returnTo);
    }

    /** Starts a fresh passkey assertion challenge for a passkey-signed-in owner. */
    public PasskeyOptionsBody passkeyOptions(OwnerIdentity actor, HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_PASSKEY);
        WebAuthnRelyingPartyOperations operations = webAuthn.getIfAvailable();
        if (operations == null) {
            throw new AdminException(AdminCode.PASSKEY_NONE_REGISTERED, List.of());
        }
        PublicKeyCredentialRequestOptions options = operations.createCredentialRequestOptions(
                new ImmutablePublicKeyCredentialRequestOptionsRequest(null));
        HttpSession session = request.getSession(true);
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, options);
        List<AllowCredential> allow = new ArrayList<>();
        if (options.getAllowCredentials() != null) {
            for (PublicKeyCredentialDescriptor desc : options.getAllowCredentials()) {
                List<String> transports = desc.getTransports() == null ? List.of()
                        : desc.getTransports().stream().filter(Objects::nonNull).map(t -> t.getValue()).toList();
                allow.add(new AllowCredential(desc.getId().toBase64UrlString(), "public-key", transports));
            }
        }
        long timeoutMs = options.getTimeout() == null ? 60_000L : options.getTimeout().toMillis();
        String uv = options.getUserVerification() == null ? "required" : options.getUserVerification().getValue();
        return new PasskeyOptionsBody(options.getChallenge().toBase64UrlString(), options.getRpId(), timeoutMs, uv,
                List.copyOf(allow));
    }

    /** Verifies a single-use WebAuthn assertion for a passkey-signed-in owner and stamps step-up verification. */
    public Map<String, Object> verifyPasskey(PasskeyAssertionBody body, OwnerIdentity actor, HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_PASSKEY);
        WebAuthnRelyingPartyOperations operations = webAuthn.getIfAvailable();
        if (operations == null) {
            throw new AdminException(AdminCode.PASSKEY_NONE_REGISTERED, List.of());
        }
        HttpSession session = request.getSession(false);
        if (session == null) {
            throw new AdminException(AdminCode.PASSKEY_ASSERTION_INVALID, List.of());
        }
        Object stored = session.getAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR);
        session.removeAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR);
        if (!(stored instanceof PublicKeyCredentialRequestOptions options) || body == null || body.response() == null
                || body.id() == null || body.rawId() == null) {
            throw new AdminException(AdminCode.PASSKEY_ASSERTION_INVALID, List.of());
        }
        awaitDelay();
        try {
            AuthenticatorAssertionResponse.AuthenticatorAssertionResponseBuilder respBuilder =
                    AuthenticatorAssertionResponse.builder()
                            .authenticatorData(Bytes.fromBase64(body.response().authenticatorData()))
                            .clientDataJSON(Bytes.fromBase64(body.response().clientDataJSON()))
                            .signature(Bytes.fromBase64(body.response().signature()));
            if (body.response().userHandle() != null && !body.response().userHandle().isBlank()) {
                respBuilder.userHandle(Bytes.fromBase64(body.response().userHandle()));
            }
            PublicKeyCredential.PublicKeyCredentialBuilder<AuthenticatorAssertionResponse> credBuilder =
                    PublicKeyCredential.builder();
            credBuilder.id(body.id());
            credBuilder.rawId(Bytes.fromBase64(body.rawId()));
            credBuilder.type(PublicKeyCredentialType.PUBLIC_KEY);
            credBuilder.response(respBuilder.build());
            if ("platform".equals(body.authenticatorAttachment())) {
                credBuilder.authenticatorAttachment(AuthenticatorAttachment.PLATFORM);
            } else if ("cross-platform".equals(body.authenticatorAttachment())) {
                credBuilder.authenticatorAttachment(AuthenticatorAttachment.CROSS_PLATFORM);
            }
            PublicKeyCredential<AuthenticatorAssertionResponse> credential = credBuilder.build();
            operations.authenticate(new RelyingPartyAuthenticationRequest(options, credential));
        } catch (AuthenticationException | IllegalArgumentException | WebAuthnException invalid) {
            throw new AdminException(AdminCode.PASSKEY_ASSERTION_INVALID, List.of());
        }
        attempts.succeeded();
        ReauthSession.markVerified(session, StepUpState.METHOD_PASSKEY, clock.instant());
        return Map.of("verified", true, "method", StepUpState.METHOD_PASSKEY);
    }

    /** Begins forced OIDC re-login ({@code max_age=0}, {@code prompt=login}) for an OIDC-signed-in owner. */
    public String beginOidc(String returnTo, OwnerIdentity actor, HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_OIDC);
        ClientRegistrationRepository repo = oidcClients.getIfAvailable();
        String registrationId = firstRegistrationId(repo);
        if (registrationId == null) {
            throw ValidationException.invalid("reauth", ValidationReason.REAUTH_REQUIRED);
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        session.setAttribute(ReauthSession.OIDC_RETURN_ATTR, ReauthSession.safeReturnTo(returnTo));
        session.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, actor.value());
        return "/oauth2/authorization/" + registrationId;
    }

    private void awaitDelay() {
        try {
            delays.await(attempts.admit());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AdminException(AdminCode.TOO_MANY_AUTH_FAILURES, List.of()); // interrupted
        }
    }

    private static void requireMethod(OwnerIdentity actor, String expectedMethod) {
        if (!Objects.equals(expectedMethod, ReauthSession.methodOf(actor))) {
            throw ValidationException.invalid("reauth", ValidationReason.REAUTH_REQUIRED);
        }
    }

    private static String firstRegistrationId(ClientRegistrationRepository repo) {
        if (repo instanceof Iterable<?> iterable) {
            Iterator<?> it = iterable.iterator();
            while (it.hasNext()) {
                Object entry = it.next();
                if (entry instanceof ClientRegistration registration) {
                    return registration.getRegistrationId();
                }
            }
        }
        return null;
    }
}
