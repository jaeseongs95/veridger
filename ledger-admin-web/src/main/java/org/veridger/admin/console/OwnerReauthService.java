// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorAttachment;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialDescriptor;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationProvider;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationRequestToken;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialRequestOptionsRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations;
import org.springframework.stereotype.Service;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.security.AdminSecurityConfiguration;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.OidcReauthTarget;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;

/**
 * Per-sign-in-method owner re-authentication for high-impact console actions (global work-rule set toggling and
 * global work-rule set publishing): fresh passkey assertion ({@link SignInMethod#PASSKEY}), owner admin token
 * re-entry ({@link SignInMethod#TOKEN}), or forced OIDC login with {@code prompt=login&max_age=0}
 * ({@link SignInMethod#OIDC}). Fresh proofs live in the current {@link HttpSession} for at most
 * {@link #REAUTH_WINDOW} and are single-use when consumed by a protected action.
 */
@Service
public class OwnerReauthService {

    /** Maximum age of an explicit re-authentication proof before it must be renewed. */
    public static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);

    private static final Logger LOG = LoggerFactory.getLogger(OwnerReauthService.class);
    private static final String PASSKEY_OPTIONS_ATTR = OwnerReauthService.class.getName() + ".passkeyOptions";

    /** Wire JSON returned by {@code POST /reauth/passkey/options} for {@code navigator.credentials.get}. */
    public record PasskeyChallengeResponse(String challenge, long timeout, String rpId, String userVerification,
            List<AllowedCredential> allowCredentials) {
    }

    public record AllowedCredential(String type, String id, List<String> transports) {
    }

    /** Wire JSON submitted to {@code POST /reauth/passkey/verify}. */
    public record PasskeyAssertionPayload(String id, String rawId, AssertionResponsePayload response,
            String credType, String authenticatorAttachment) {
    }

    public record AssertionResponsePayload(String authenticatorData, String clientDataJSON, String signature,
            String userHandle) {
    }

    /** Wire JSON returned after verifying a passkey or token re-auth proof. */
    public record ReauthStatusResponse(boolean verified, String method) {
    }

    private final LedgerAdminProperties properties;
    private final AdminTokenProvider tokenProvider;
    private final ObjectProvider<WebAuthnRelyingPartyOperations> relyingPartyProvider;
    private final ObjectProvider<UserDetailsService> usersProvider;
    private final OidcReauthTarget oidcReauthTarget;
    private final Clock clock;

    public OwnerReauthService(LedgerAdminProperties properties, AdminTokenProvider tokenProvider,
            ObjectProvider<WebAuthnRelyingPartyOperations> relyingPartyProvider,
            ObjectProvider<UserDetailsService> usersProvider,
            OidcReauthTarget oidcReauthTarget, Clock clock) {
        this.properties = properties;
        this.tokenProvider = tokenProvider;
        this.relyingPartyProvider = relyingPartyProvider;
        this.usersProvider = usersProvider;
        this.oidcReauthTarget = oidcReauthTarget;
        this.clock = clock;
    }

    /** Active sign-in method configured for this admin web instance. */
    public SignInMethod activeMethod() {
        return properties.effectiveSignIn();
    }

    /** Whether the current HTTP session already holds an unexpired explicit re-auth stamp. */
    public boolean hasFreshReauth(HttpServletRequest request) {
        HttpSession session = request == null ? null : request.getSession(false);
        if (session == null) {
            return false;
        }
        Object stamped = session.getAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR);
        if (!(stamped instanceof Instant at)) {
            return false;
        }
        Instant now = clock.instant();
        return !at.isAfter(now) && !at.plus(REAUTH_WINDOW).isBefore(now);
    }

    /**
     * Requires and consumes fresh owner re-authentication for the active sign-in method.
     * For {@link SignInMethod#TOKEN}, an inline {@code inlineToken} submitted on the form is verified directly
     * without requiring a separate round-trip; otherwise a fresh session proof from {@code /reauth/*} is consumed.
     */
    public void requireAndConsume(HttpServletRequest request, String inlineToken) {
        SignInMethod method = activeMethod();
        if (method == SignInMethod.TOKEN && inlineToken != null && !inlineToken.isBlank()) {
            if (!tokenProvider.verifyOwnerToken(inlineToken)) {
                throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
            }
            clearStamp(request);
            return;
        }
        if (hasFreshReauth(request)) {
            clearStamp(request);
            return;
        }
        throw new AdminException(AdminCode.REAUTH_REQUIRED, List.of());
    }

    /** Verifies a re-entered admin token via {@code POST /reauth/token} and stamps the session. */
    public ReauthStatusResponse confirmToken(String token, HttpServletRequest request) {
        if (activeMethod() != SignInMethod.TOKEN) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        if (!tokenProvider.verifyOwnerToken(token)) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        stamp(request);
        return new ReauthStatusResponse(true, SignInMethod.TOKEN.name());
    }

    /** Creates a fresh WebAuthn authentication challenge and stores it in the owner's session for single-use verification. */
    public PasskeyChallengeResponse passkeyOptions(HttpServletRequest request) {
        if (activeMethod() != SignInMethod.PASSKEY) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        WebAuthnRelyingPartyOperations rp = relyingPartyProvider.getIfAvailable();
        if (rp == null) {
            throw new AdminException(AdminCode.PASSKEY_NONE_REGISTERED, List.of());
        }
        PublicKeyCredentialRequestOptions options = rp.createCredentialRequestOptions(
                new ImmutablePublicKeyCredentialRequestOptionsRequest(null));
        HttpSession session = request.getSession(true);
        session.setAttribute(PASSKEY_OPTIONS_ATTR, options);
        List<AllowedCredential> allowed = options.getAllowCredentials() == null ? List.of()
                : options.getAllowCredentials().stream().map(OwnerReauthService::toAllowed).toList();
        long timeoutMs = options.getTimeout() == null ? 300_000L : options.getTimeout().toMillis();
        String uv = options.getUserVerification() == null ? "required"
                : options.getUserVerification().getValue();
        return new PasskeyChallengeResponse(options.getChallenge().toBase64UrlString(), timeoutMs, options.getRpId(),
                uv, allowed);
    }

    /** Verifies a fresh WebAuthn assertion against the session challenge and stamps the session as re-authenticated. */
    public ReauthStatusResponse verifyPasskey(PasskeyAssertionPayload payload, HttpServletRequest request) {
        if (activeMethod() != SignInMethod.PASSKEY) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        WebAuthnRelyingPartyOperations rp = relyingPartyProvider.getIfAvailable();
        UserDetailsService users = usersProvider.getIfAvailable();
        if (rp == null || users == null) {
            throw new AdminException(AdminCode.PASSKEY_NONE_REGISTERED, List.of());
        }
        HttpSession session = request.getSession(false);
        Object saved = session == null ? null : session.getAttribute(PASSKEY_OPTIONS_ATTR);
        if (session != null) {
            session.removeAttribute(PASSKEY_OPTIONS_ATTR);
        }
        if (!(saved instanceof PublicKeyCredentialRequestOptions options) || payload == null
                || payload.response() == null) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        try {
            AuthenticatorAssertionResponse.AuthenticatorAssertionResponseBuilder respBuilder = AuthenticatorAssertionResponse
                    .builder()
                    .authenticatorData(Bytes.fromBase64(requireField(payload.response().authenticatorData())))
                    .clientDataJSON(Bytes.fromBase64(requireField(payload.response().clientDataJSON())))
                    .signature(Bytes.fromBase64(requireField(payload.response().signature())));
            if (payload.response().userHandle() != null && !payload.response().userHandle().isBlank()) {
                respBuilder.userHandle(Bytes.fromBase64(payload.response().userHandle()));
            }
            PublicKeyCredential.PublicKeyCredentialBuilder<AuthenticatorAssertionResponse> credBuilder = PublicKeyCredential
                    .<AuthenticatorAssertionResponse>builder();
            credBuilder.id(requireField(payload.id()));
            credBuilder.rawId(Bytes.fromBase64(requireField(payload.rawId())));
            credBuilder.type(PublicKeyCredentialType.PUBLIC_KEY);
            credBuilder.response(respBuilder.build());
            if ("platform".equals(payload.authenticatorAttachment())) {
                credBuilder.authenticatorAttachment(AuthenticatorAttachment.PLATFORM);
            } else if ("cross-platform".equals(payload.authenticatorAttachment())) {
                credBuilder.authenticatorAttachment(AuthenticatorAttachment.CROSS_PLATFORM);
            }
            WebAuthnAuthenticationProvider verifier = new WebAuthnAuthenticationProvider(rp, users);
            verifier.authenticate(new WebAuthnAuthenticationRequestToken(
                    new RelyingPartyAuthenticationRequest(options, credBuilder.build())));
        } catch (AuthenticationException | IllegalArgumentException failed) {
            LOG.debug("owner passkey re-authentication failed", failed);
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        stamp(request);
        return new ReauthStatusResponse(true, SignInMethod.PASSKEY.name());
    }

    /**
     * Initiates an explicit OIDC re-authentication redirect ({@code prompt=login&max_age=0}) returning to a validated
     * local rule-sets path upon success.
     */
    public String startOidcRedirect(String returnTo, HttpServletRequest request) {
        if (activeMethod() != SignInMethod.OIDC) {
            throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
        }
        String registrationId = oidcReauthTarget.firstRegistrationId()
                .orElseThrow(() -> new AdminException(AdminCode.REAUTH_INVALID, List.of()));
        String safeTarget = sanitizeReturnTarget(returnTo);
        request.getSession(true).setAttribute(AdminSecurityConfiguration.OIDC_REAUTH_RETURN_ATTR, safeTarget);
        return "redirect:/oauth2/authorization/" + registrationId;
    }

    private void stamp(HttpServletRequest request) {
        request.getSession(true).setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, clock.instant());
    }

    private static void clearStamp(HttpServletRequest request) {
        HttpSession session = request == null ? null : request.getSession(false);
        if (session != null) {
            session.removeAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR);
        }
    }

    private static String sanitizeReturnTarget(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > ReturnTo.MAX_LENGTH) {
            return "/rule-sets";
        }
        if (!raw.startsWith("/rule-sets") && !raw.startsWith("/projects/")) {
            return "/rule-sets";
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '\\' || c == '#') {
                return "/rule-sets";
            }
        }
        if (raw.startsWith("//")) {
            return "/rule-sets";
        }
        return raw;
    }

    private static String requireField(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing WebAuthn assertion field");
        }
        return value;
    }

    private static AllowedCredential toAllowed(PublicKeyCredentialDescriptor desc) {
        List<String> transports = desc.getTransports() == null ? List.of()
                : desc.getTransports().stream().filter(Objects::nonNull).map(t -> t.getValue()).toList();
        String type = desc.getType() == null ? "public-key" : desc.getType().getValue();
        return new AllowedCredential(type, desc.getId().toBase64UrlString(), transports);
    }
}
