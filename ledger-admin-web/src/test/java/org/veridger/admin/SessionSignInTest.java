// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.Sha256;

/**
 * ASB-KDF-01 and ASB-KDF-02: the binding of a persistent session family to the configured sign-in and the digest of
 * its credential, without a database: what each setting gives, that the digest is one-way, slow to derive and salted per
 * installation, that it changes exactly when the credential does, and that it is derived once.
 */
@VeridgerKind("UNIT")
class SessionSignInTest {

    private static final String TOKEN = "a-token-of-sixteen-chars";
    private static final String ISSUER = "https://issuer.example";
    private static final String EMAIL = "owner@example.test";
    private static final String SALT = "00112233445566778899aabbccddeeff";
    /** How often {@link #TOKEN_SIGN_IN} has asked for the salt of the installation. */
    private static final AtomicInteger SALT_ASKED = new AtomicInteger();
    /** The container of the sign-in that the tests share. */
    @AutoClose
    private static final AdminTestBeans SHARED = new AdminTestBeans();
    /** The token sign-in of the installation, shared by the tests: it derives the digest once, and the derivation is slow. */
    private static final SessionSignIn TOKEN_SIGN_IN = signIn(SHARED, properties(SignInMethod.TOKEN, null, null), () -> {
        SALT_ASKED.incrementAndGet();
        return SALT;
    });
    /** A salt source that a sign-in must not ask. */
    private static final Supplier<String> NO_SALT = () -> {
        throw new AssertionError("the salt was asked for");
    };

    /**
     * The sign-in of an installation as Spring connects it.
     *
     * @param salt what the session service gives each time it is asked for the salt of the installation, or null where
     *             there is no session service
     */
    private static SessionSignIn signIn(AdminTestBeans beans, LedgerAdminProperties properties,
            @Nullable Supplier<String> salt) {
        return beans.open(givens -> {
            givens.registerBean(LedgerAdminProperties.class, () -> properties);
            if (salt != null) {
                AdminSessionService service = mock(AdminSessionService.class);
                when(service.credentialSalt()).thenAnswer(_ -> salt.get());
                givens.registerBean(AdminSessionService.class, () -> service);
            }
        }, SessionSignIn.class).getBean(SessionSignIn.class);
    }

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    static LedgerAdminProperties properties(@Nullable SignInMethod method, @Nullable String issuer, @Nullable String email) {
        return properties(method, TOKEN, issuer, email);
    }

    static LedgerAdminProperties properties(@Nullable SignInMethod method, @Nullable String token, @Nullable String issuer,
            @Nullable String email) {
        return new LedgerAdminProperties(token, "an-agent-token-of-sixteen", List.of("localhost"),
                DataSize.ofKilobytes(64), java.nio.file.Path.of("/unused"), java.nio.file.Path.of("/unused-drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(issuer, email), new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                method, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"), new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com", List.of("github.com"),
                Path.of("update"), Duration.ofSeconds(10), "0.0.0", null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0087")
    @Test
    @DisplayName("a passkey sign-in has no digest; a token sign-in has a digest that holds neither the token nor its plain SHA-256 and changes with the token; an OpenID Connect sign-in has a digest that ignores the case and the surrounding blanks of the address and changes with the address or the issuer; a missing credential gives no digest; a family of another sign-in gets no digest")
    void bindingFollowsTheConfiguredCredential() {
        SessionSignIn passkey = signIn(beans, properties(SignInMethod.PASSKEY, ISSUER, EMAIL), NO_SALT);
        assertThat(passkey.configured()).isEqualTo(new SignInBinding(AdminSignInMethod.PASSKEY, null));
        assertThat(signIn(beans, properties(null, null, null), NO_SALT).configured().method())
                .as("no choice is the passkey sign-in").isEqualTo(AdminSignInMethod.PASSKEY);
        assertThat(passkey.forSignIn(AdminSignInMethod.TOKEN)).isEqualTo(new SignInBinding(AdminSignInMethod.TOKEN, null));

        SignInBinding token = TOKEN_SIGN_IN.forSignIn(AdminSignInMethod.TOKEN);
        assertThat(token.method()).isEqualTo(AdminSignInMethod.TOKEN);
        assertThat(token.credential()).doesNotContain(TOKEN).doesNotContain(Sha256.ofText(TOKEN).hex());
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, "another-token-of-sixteen", null, null, SALT).credential())
                .isNotEqualTo(token.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, " ", null, null, SALT).credential()).isNull();
        assertThat(TOKEN_SIGN_IN.configured()).isEqualTo(token);
        assertThat(TOKEN_SIGN_IN.forSignIn(AdminSignInMethod.OIDC))
                .isEqualTo(new SignInBinding(AdminSignInMethod.OIDC, null));

        SignInBinding oidc = signIn(beans, properties(SignInMethod.OIDC, ISSUER, EMAIL), NO_SALT).configured();
        assertThat(oidc.method()).isEqualTo(AdminSignInMethod.OIDC);
        assertThat(oidc.credential()).matches("sha256\\$[0-9a-f]{64}").doesNotContain("owner");
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, "other-token-of-sixteen", " " + ISSUER + " ",
                " Owner@Example.TEST ", "ff".repeat(16)))
                .as("the admin token, the salt and the case of the address do not matter").isEqualTo(oidc);
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, ISSUER, "other@example.test", SALT).credential())
                .isNotEqualTo(oidc.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, "https://other.example", EMAIL, SALT).credential())
                .isNotEqualTo(oidc.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, ISSUER, null, SALT).credential()).isNull();
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, null, EMAIL, SALT).credential()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0086")
    @Test
    @DisplayName("ASB-KDF-01: the token digest names its algorithm and is PBKDF2-HMAC-SHA-256 of the admin token with at least 600000 iterations over the label and the salt of the installation, which it carries; another salt (another installation) gives another digest, no salt gives none")
    void tokenDigestIsASlowDerivationSaltedPerInstallation() throws Exception {
        String digest = Objects.requireNonNull(TOKEN_SIGN_IN.configured().credential());
        Matcher parts = Pattern.compile("pbkdf2-sha256\\$(\\d+)\\$([0-9a-f]{32})\\$([0-9a-f]{64})").matcher(digest);
        assertThat(parts.matches()).as("the form of %s", digest).isTrue();
        int iterations = Integer.parseInt(parts.group(1));
        assertThat(iterations).isEqualTo(SessionSignIn.ITERATIONS).isGreaterThanOrEqualTo(600_000);
        assertThat(parts.group(2)).isEqualTo(SALT);

        byte[] label = "veridger-admin-session-binding/v1\nTOKEN\n".getBytes(StandardCharsets.UTF_8);
        byte[] salt = HexFormat.of().parseHex(SALT);
        byte[] kdfSalt = new byte[label.length + salt.length];
        System.arraycopy(label, 0, kdfSalt, 0, label.length);
        System.arraycopy(salt, 0, kdfSalt, label.length, salt.length);
        byte[] expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new PBEKeySpec(TOKEN.toCharArray(), kdfSalt, iterations, 256)).getEncoded();
        assertThat(parts.group(3)).isEqualTo(HexFormat.of().formatHex(expected));

        String otherInstallation = Objects.requireNonNull(
                SessionSignIn.bindingOf(SignInMethod.TOKEN, TOKEN, null, null, "ab".repeat(16)).credential());
        assertThat(otherInstallation).startsWith("pbkdf2-sha256$" + iterations + "$" + "ab".repeat(16) + "$");
        assertThat(otherInstallation.substring(otherInstallation.lastIndexOf('$')))
                .isNotEqualTo(digest.substring(digest.lastIndexOf('$')));
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, TOKEN, null, null, null).credential()).isNull();
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, TOKEN, null, null, " ").credential()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0088")
    @Test
    @DisplayName("ASB-KDF-02: the salt of the installation is asked for once, by the first use of a token sign-in, and the digest is kept; a passkey or OpenID Connect sign-in and a token sign-in without a token never ask for it")
    void theSaltIsAskedForOnceAndOnlyByATokenSignIn() {
        // a sign-in that is only made asks for nothing
        signIn(beans, properties(SignInMethod.TOKEN, null, null), NO_SALT);
        SignInBinding first = TOKEN_SIGN_IN.configured();
        assertThat(TOKEN_SIGN_IN.forSignIn(AdminSignInMethod.TOKEN)).isSameAs(first);
        assertThat(TOKEN_SIGN_IN.configured()).isSameAs(first);
        assertThat(SALT_ASKED).as("the derivation runs once").hasValue(1);

        for (SessionSignIn other : List.of(signIn(beans, properties(SignInMethod.PASSKEY, ISSUER, EMAIL), NO_SALT),
                signIn(beans, properties(SignInMethod.OIDC, ISSUER, EMAIL), NO_SALT),
                signIn(beans, properties(SignInMethod.TOKEN, null, null, null), NO_SALT))) {
            other.configured();
            other.forSignIn(AdminSignInMethod.TOKEN);
        }
        assertThat(signIn(beans, properties(SignInMethod.TOKEN, null, null, null), NO_SALT).configured())
                .isEqualTo(new SignInBinding(AdminSignInMethod.TOKEN, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7299")
    @Test
    @DisplayName("in setup mode (no session service) a token sign-in has no digest, so no family of it restores")
    void aTokenSignInWithoutASessionServiceHasNoDigest() {
        SessionSignIn setup = signIn(beans, properties(SignInMethod.TOKEN, null, null), null);

        assertThat(setup.configured()).isEqualTo(new SignInBinding(AdminSignInMethod.TOKEN, null));
    }
}
