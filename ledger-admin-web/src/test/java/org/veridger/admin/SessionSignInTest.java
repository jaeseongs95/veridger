// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.value.Sha256;

/**
 * I0230-04: the binding of a persistent session family to the configured sign-in and the digest of its credential, without
 * a database: what each setting gives, that the digest is one-way and that it changes exactly when the credential does.
 */
class SessionSignInTest {

    private static final String TOKEN = "a-token-of-sixteen-chars";
    private static final String ISSUER = "https://issuer.example";
    private static final String EMAIL = "owner@example.test";

    static LedgerAdminProperties properties(SignInMethod method, String issuer, String email) {
        return properties(method, TOKEN, issuer, email);
    }

    static LedgerAdminProperties properties(SignInMethod method, String token, String issuer, String email) {
        return new LedgerAdminProperties(token, "an-agent-token-of-sixteen", List.of("localhost"),
                DataSize.ofKilobytes(64), java.nio.file.Path.of("/unused"), java.nio.file.Path.of("/unused-drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(issuer, email), new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                method, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"), null);
    }

    @Test
    @DisplayName("I0230-04: a passkey sign-in has no digest; a token sign-in has a 64-hex digest that holds neither the token nor its plain SHA-256 and changes with the token; an OpenID Connect sign-in has a digest that ignores the case and the surrounding blanks of the address and changes with the address or the issuer; a missing credential gives no digest; a family of another sign-in gets no digest")
    void bindingFollowsTheConfiguredCredential() {
        SessionSignIn passkey = new SessionSignIn(properties(SignInMethod.PASSKEY, ISSUER, EMAIL));
        assertThat(passkey.configured()).isEqualTo(new SignInBinding("PASSKEY", null));
        assertThat(new SessionSignIn(properties(null, null, null)).configured().method())
                .as("no choice is the passkey sign-in").isEqualTo("PASSKEY");
        assertThat(passkey.forSignIn("TOKEN")).isEqualTo(new SignInBinding("TOKEN", null));

        SignInBinding token = new SessionSignIn(properties(SignInMethod.TOKEN, null, null)).configured();
        assertThat(token.method()).isEqualTo("TOKEN");
        assertThat(token.credential()).matches("[0-9a-f]{64}").doesNotContain(TOKEN)
                .isNotEqualTo(Sha256.ofText(TOKEN).hex());
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, TOKEN, null, null)).isEqualTo(token);
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, "another-token-of-sixteen", null, null).credential())
                .isNotEqualTo(token.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.TOKEN, " ", null, null).credential()).isNull();
        SessionSignIn tokenSignIn = new SessionSignIn(properties(SignInMethod.TOKEN, null, null));
        assertThat(tokenSignIn.forSignIn("TOKEN")).isEqualTo(token);
        assertThat(tokenSignIn.forSignIn("OIDC")).isEqualTo(new SignInBinding("OIDC", null));

        SignInBinding oidc = new SessionSignIn(properties(SignInMethod.OIDC, ISSUER, EMAIL)).configured();
        assertThat(oidc.method()).isEqualTo("OIDC");
        assertThat(oidc.credential()).matches("[0-9a-f]{64}").doesNotContain("owner");
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, "other-token-of-sixteen", " " + ISSUER + " ",
                " Owner@Example.TEST ")).as("the admin token and the case of the address do not matter").isEqualTo(oidc);
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, ISSUER, "other@example.test").credential())
                .isNotEqualTo(oidc.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, "https://other.example", EMAIL).credential())
                .isNotEqualTo(oidc.credential());
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, ISSUER, null).credential()).isNull();
        assertThat(SessionSignIn.bindingOf(SignInMethod.OIDC, TOKEN, null, EMAIL).credential()).isNull();
    }
}
