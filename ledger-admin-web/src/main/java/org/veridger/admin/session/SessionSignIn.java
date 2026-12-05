// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.value.Sha256;

/**
 * The sign-in that this admin web offers ({@code ledger.admin.sign-in}) and the digest of the credential it checks, which a
 * persistent session family is bound to: a family restores only while both are still the ones it signed in with. The
 * digest never holds the credential: for a token sign-in it is the HMAC-SHA-256 of a fixed label keyed with the admin token
 * (the server's own secret, which no database row holds), for an OpenID Connect sign-in the SHA-256 of a fixed label, the
 * issuer and the owner's address in lower case (as {@code OwnerOidcUserService} compares them). A passkey sign-in has no
 * digest: closing or resetting a passkey revokes the passkey families.
 */
@Component
public final class SessionSignIn {

    private static final String LABEL = "veridger-admin-session-binding/v1\n";
    private static final String HMAC = "HmacSHA256";

    private final SignInBinding configured;

    public SessionSignIn(LedgerAdminProperties properties) {
        LedgerAdminProperties.Oidc oidc = properties.oidc();
        this.configured = bindingOf(properties.effectiveSignIn(), properties.token(),
                oidc == null ? null : oidc.issuer(), oidc == null ? null : oidc.ownerEmail());
    }

    /** The sign-in that is configured now, which a restored family must match. */
    public SignInBinding configured() {
        return configured;
    }

    /**
     * The binding of a family that signed in with {@code method} just now: the configured digest when it is the configured
     * sign-in, none otherwise (such a family restores never).
     */
    public SignInBinding forSignIn(String method) {
        return Objects.equals(configured.method(), method) ? configured : new SignInBinding(method, null);
    }

    /**
     * The binding of a sign-in with these settings. A credential that is not set gives no digest, and a family bound to no
     * digest restores never (except a passkey family).
     */
    public static SignInBinding bindingOf(SignInMethod method, String adminToken, String issuer, String ownerEmail) {
        return switch (method) {
            case PASSKEY -> SignInBinding.passkey();
            case TOKEN -> new SignInBinding(SignInMethod.TOKEN.name(), isBlank(adminToken) ? null
                    : hmac(adminToken, LABEL + SignInMethod.TOKEN.name()));
            case OIDC -> new SignInBinding(SignInMethod.OIDC.name(), isBlank(issuer) || isBlank(ownerEmail) ? null
                    : Sha256.ofText(LABEL + SignInMethod.OIDC.name() + "\n" + issuer.strip() + "\n"
                            + ownerEmail.strip().toLowerCase(Locale.ROOT)).hex());
        };
    }

    private static String hmac(String key, String message) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), HMAC));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 is not available", unavailable);
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
