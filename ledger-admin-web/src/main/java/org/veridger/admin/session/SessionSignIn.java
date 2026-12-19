// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.Sha256;

/**
 * The sign-in that this admin web offers ({@code ledger.admin.sign-in}) and the digest of the credential it checks, which a
 * persistent session family is bound to: a family restores only while both are still the ones it signed in with. The
 * digest never holds the credential and names its algorithm first, so a later one can replace it:
 *
 * <ul>
 * <li>a token sign-in: {@code pbkdf2-sha256$<iterations>$<salt>$<key>}, PBKDF2-HMAC-SHA-256 of the admin token with
 *     {@value #ITERATIONS} iterations (the current OWASP recommendation for it) over a fixed label and the salt of the
 *     installation ({@link AdminSessionService#credentialSalt()}, random and kept in the database), so that each guess of
 *     the token from a stored digest costs as much as the derivation, and work done for one installation is of no use for
 *     another one;</li>
 * <li>an OpenID Connect sign-in: {@code sha256$<hash>}, the SHA-256 of a fixed label, the issuer and the owner's address in
 *     lower case (as {@code OwnerOidcUserService} compares them);</li>
 * <li>a passkey sign-in: none; closing or resetting a passkey revokes the passkey families.</li>
 * </ul>
 *
 * <p>The digest of the configured sign-in is derived once, the first time it is needed (the slow derivation then runs once for
 * the life of the server), and kept; a sign-in and a restore only compare it.
 */
@Component
public final class SessionSignIn {

    /** The iterations of the derivation of the token digest. */
    public static final int ITERATIONS = 600_000;

    private static final String LABEL = "veridger-admin-session-binding/v1\n";
    private static final String KDF = "PBKDF2WithHmacSHA256";
    private static final String TOKEN_ALGORITHM = "pbkdf2-sha256";
    private static final String OIDC_ALGORITHM = "sha256";
    private static final int KEY_BITS = 256;

    private final SignInMethod method;
    private final @Nullable String adminToken;
    private final @Nullable String issuer;
    private final @Nullable String ownerEmail;
    private final Supplier<@Nullable String> salt;
    private final Object lock = new Object();
    private @Nullable SignInBinding configured;

    /**
     * @param sessions the session service, absent in setup mode (no database), where a token sign-in then has no digest
     */
    @Autowired
    public SessionSignIn(LedgerAdminProperties properties, ObjectProvider<AdminSessionService> sessions) {
        this(properties, () -> {
            AdminSessionService service = sessions.getIfAvailable();
            return service == null ? null : service.credentialSalt();
        });
    }

    /**
     * @param salt the salt of the installation, asked for only by a token sign-in and only once
     */
    public SessionSignIn(LedgerAdminProperties properties, Supplier<@Nullable String> salt) {
        LedgerAdminProperties.Oidc oidc = properties.oidc();
        this.method = properties.effectiveSignIn();
        this.adminToken = properties.token();
        this.issuer = oidc.issuer();
        this.ownerEmail = oidc.ownerEmail();
        this.salt = salt;
    }

    /** The sign-in that is configured now, which a restored family must match. */
    public SignInBinding configured() {
        synchronized (lock) {
            SignInBinding binding = configured;
            if (binding == null) {
                binding = bindingOf(method, adminToken, issuer, ownerEmail,
                        method == SignInMethod.TOKEN && !isBlank(adminToken) ? salt.get() : null);
                configured = binding;
            }
            return binding;
        }
    }

    /**
     * The binding of a family that signed in with {@code signInMethod} just now: the configured digest when it is the
     * configured sign-in, none otherwise (such a family restores never).
     */
    public SignInBinding forSignIn(AdminSignInMethod signInMethod) {
        Objects.requireNonNull(signInMethod, "signInMethod");
        return method.toAdminSignInMethod() == signInMethod ? configured() : new SignInBinding(signInMethod, null);
    }

    /**
     * The binding of a sign-in with these settings. A credential that is not set gives no digest, and a family bound to no
     * digest restores never (except a passkey family); so does a token sign-in without a salt.
     *
     * @param installationSalt the salt of the installation as hex (only a token sign-in uses it)
     */
    public static SignInBinding bindingOf(SignInMethod method, @Nullable String adminToken, @Nullable String issuer,
            @Nullable String ownerEmail, @Nullable String installationSalt) {
        return switch (method) {
            case PASSKEY -> SignInBinding.ofPasskey();
            case TOKEN -> new SignInBinding(AdminSignInMethod.TOKEN,
                    isBlank(adminToken) || isBlank(installationSalt) ? null : tokenDigest(adminToken, installationSalt));
            case OIDC -> new SignInBinding(AdminSignInMethod.OIDC, isBlank(issuer) || isBlank(ownerEmail) ? null
                    : OIDC_ALGORITHM + "$" + Sha256.ofText(LABEL + AdminSignInMethod.OIDC.name() + "\n" + issuer.strip() + "\n"
                            + ownerEmail.strip().toLowerCase(Locale.ROOT)).hex());
        };
    }

    private static String tokenDigest(String adminToken, String installationSalt) {
        byte[] label = (LABEL + AdminSignInMethod.TOKEN.name() + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] saltBytes = HexFormat.of().parseHex(installationSalt.strip());
        byte[] kdfSalt = Arrays.copyOf(label, label.length + saltBytes.length);
        System.arraycopy(saltBytes, 0, kdfSalt, label.length, saltBytes.length);
        char[] password = adminToken.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(password, kdfSalt, ITERATIONS, KEY_BITS);
        try {
            byte[] key = SecretKeyFactory.getInstance(KDF).generateSecret(spec).getEncoded();
            return TOKEN_ALGORITHM + "$" + ITERATIONS + "$" + HexFormat.of().formatHex(saltBytes) + "$"
                    + HexFormat.of().formatHex(key);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("PBKDF2-HMAC-SHA-256 is not available", unavailable);
        } finally {
            spec.clearPassword();
            Arrays.fill(password, '\0');
        }
    }

    private static boolean isBlank(@Nullable String text) {
        return text == null || text.isBlank();
    }
}
