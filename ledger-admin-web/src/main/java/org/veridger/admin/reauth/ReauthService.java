// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import com.webauthn4j.util.exception.WebAuthnException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorAttachment;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialDescriptor;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialRequestOptionsRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations;
import org.springframework.stereotype.Service;
import org.springframework.web.util.WebUtils;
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
    public record PasskeyOptionsBody(String challenge, @Nullable String rpId, long timeout, String userVerification,
            List<AllowCredential> allowCredentials) {
    }

    /** Nested assertion response payload posted by the browser during passkey step-up. */
    public record PasskeyAssertionResponse(@Nullable String authenticatorData, @Nullable String clientDataJSON, @Nullable String signature,
            @Nullable String userHandle) {
    }

    /** Browser WebAuthn assertion payload posted to {@code POST /reauth/passkey/verify}. */
    public record PasskeyAssertionBody(@Nullable String id, @Nullable String rawId, @Nullable PasskeyAssertionResponse response, @Nullable String credType,
            @Nullable String authenticatorAttachment, @Nullable Map<String, Object> clientExtensionResults) {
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
    public String verifyToken(@Nullable String token, @Nullable String returnTo, OwnerIdentity actor,
            HttpServletRequest request) {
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
        synchronized (WebUtils.getSessionMutex(session)) {
            session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, options);
        }
        List<AllowCredential> allow = new ArrayList<>();
        for (PublicKeyCredentialDescriptor desc : options.getAllowCredentials()) {
            Bytes id = desc.getId();
            if (id == null) {
                continue;
            }
            Set<AuthenticatorTransport> declared = desc.getTransports();
            List<String> transports = declared == null ? List.of()
                    : declared.stream().map(AuthenticatorTransport::getValue).toList();
            allow.add(new AllowCredential(id.toBase64UrlString(), "public-key", transports));
        }
        long timeoutMs = options.getTimeout().toMillis();
        String uv = options.getUserVerification() == null ? "required" : options.getUserVerification().getValue();
        return new PasskeyOptionsBody(options.getChallenge().toBase64UrlString(), options.getRpId(), timeoutMs, uv,
                List.copyOf(allow));
    }

    /** Verifies a single-use WebAuthn assertion for a passkey-signed-in owner and stamps step-up verification. */
    public Map<String, Object> verifyPasskey(@Nullable PasskeyAssertionBody body, OwnerIdentity actor,
            HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_PASSKEY);
        WebAuthnRelyingPartyOperations operations = webAuthn.getIfAvailable();
        if (operations == null) {
            throw new AdminException(AdminCode.PASSKEY_NONE_REGISTERED, List.of());
        }
        HttpSession session = request.getSession(false);
        if (session == null) {
            throw assertionInvalid("session");
        }
        Object stored;
        synchronized (WebUtils.getSessionMutex(session)) {
            stored = session.getAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR);
            session.removeAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR);
        }
        if (!(stored instanceof PublicKeyCredentialRequestOptions options)) {
            throw assertionInvalid("challenge");
        }
        if (body == null) {
            throw assertionInvalid("response");
        }
        PasskeyAssertionResponse response = body.response();
        String id = body.id();
        String rawId = body.rawId();
        if (response == null || id == null || rawId == null || response.authenticatorData() == null
                || response.clientDataJSON() == null || response.signature() == null) {
            throw assertionInvalid("response");
        }
        String authenticatorData = response.authenticatorData();
        String clientDataJson = response.clientDataJSON();
        String signature = response.signature();
        String userHandle = response.userHandle();
        awaitDelay();
        try {
            AuthenticatorAssertionResponse.AuthenticatorAssertionResponseBuilder respBuilder =
                    AuthenticatorAssertionResponse.builder()
                            .authenticatorData(Bytes.fromBase64(authenticatorData))
                            .clientDataJSON(Bytes.fromBase64(clientDataJson))
                            .signature(Bytes.fromBase64(signature));
            if (userHandle != null && !userHandle.isBlank()) {
                respBuilder.userHandle(Bytes.fromBase64(userHandle));
            }
            PublicKeyCredential.PublicKeyCredentialBuilder<AuthenticatorAssertionResponse> credBuilder =
                    PublicKeyCredential.builder();
            credBuilder.id(id);
            credBuilder.rawId(Bytes.fromBase64(rawId));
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
            throw assertionInvalid("signature");
        }
        attempts.succeeded();
        ReauthSession.markVerified(session, StepUpState.METHOD_PASSKEY, clock.instant());
        return Map.of("verified", true, "method", StepUpState.METHOD_PASSKEY);
    }

    /** Begins forced OIDC re-login ({@code max_age=0}, {@code prompt=login}) for an OIDC-signed-in owner. */
    public String beginOidc(@Nullable String returnTo, OwnerIdentity actor, HttpServletRequest request) {
        requireMethod(actor, StepUpState.METHOD_OIDC);
        ClientRegistrationRepository repo = oidcClients.getIfAvailable();
        String registrationId = firstRegistrationId(repo);
        if (registrationId == null) {
            throw ValidationException.invalid("reauth", ValidationReason.REAUTH_REQUIRED);
        }
        ReauthSession.requestOidc(request.getSession(true), actor, returnTo);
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

    /** The refusal of an assertion, with the part of the ceremony that is missing or wrong: its sentence shows it. */
    private static AdminException assertionInvalid(String part) {
        return new AdminException(AdminCode.PASSKEY_ASSERTION_INVALID, List.of(part));
    }

    private static void requireMethod(OwnerIdentity actor, String expectedMethod) {
        if (!Objects.equals(expectedMethod, ReauthSession.methodOf(actor))) {
            throw ValidationException.invalid("reauth", ValidationReason.REAUTH_REQUIRED);
        }
    }

    private static @Nullable String firstRegistrationId(@Nullable ClientRegistrationRepository repo) {
        if (repo instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                if (entry instanceof ClientRegistration registration) {
                    return registration.getRegistrationId();
                }
            }
        }
        return null;
    }
}
