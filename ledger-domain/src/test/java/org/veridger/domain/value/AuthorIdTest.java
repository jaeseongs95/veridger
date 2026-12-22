// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TrustCode;

/** DOM-001, DOM-002, DOM-037: the author of a change, its client and its session, and the authors of CI and OAuth. */
class AuthorIdTest {

    @DisplayName("DOM-001: valid author ids are accepted")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom001_validAuthorIdsAreAccepted()")
    void dom001_validAuthorIdsAreAccepted() {
        for (String ok : List.of("claude:1234abcd", "a:x", "user:owner", "a".repeat(32) + ":x",
                "claude:" + "s".repeat(128), "my-vendor:A.b_c-9")) {
            assertThat(AuthorId.of(ok).value()).isEqualTo(ok);
        }
    }

    @DisplayName("DOM-002: invalid author ids are rejected and absent is a different failure")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom002_invalidAuthorIdsAreRejectedAndAbsentIsADifferentFailure()")
    void dom002_invalidAuthorIdsAreRejectedAndAbsentIsADifferentFailure() {
        for (String bad : List.of("claude", "user:someone", "Claude:x", ":x", "a:", "a".repeat(33) + ":x",
                "claude:" + "s".repeat(129), "claude:a b", "claude:a:b", "claude:한글", "user:owner ", "")) {
            Expect.assertFailsWith(TrustCode.AUTHOR_ID_FORMAT, () -> AuthorId.of(bad));
        }
        Expect.assertFailsWith(TrustCode.HOST_ATTESTATION_REQUIRED, () -> AuthorId.of(null));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.authorParts()")
    @DisplayName("DOM-037 an author answers its client and its session; the owner is client user, session owner")
    void authorParts() {
        AuthorId session = AuthorId.of("claude:1234abcd");
        assertThat(session.client()).isEqualTo("claude");
        assertThat(session.session()).isEqualTo("1234abcd");
        assertThat(AuthorId.of("my-vendor:A.b_c-9").client()).isEqualTo("my-vendor");
        assertThat(AuthorId.of("my-vendor:A.b_c-9").session()).isEqualTo("A.b_c-9");
        assertThat(AuthorId.OWNER.client()).isEqualTo("user");
        assertThat(AuthorId.OWNER.session()).isEqualTo("owner");
        assertThat(AuthorId.of("a:" + "s".repeat(128)).session()).hasSize(128);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.authorIdRecognizesCiNamespaces()")
    @DisplayName("AuthorId.isCiSessionId recognizes ci and ci-oidc namespaces and rejects all other authors")
    void authorIdRecognizesCiNamespaces() {
        assertThat(AuthorId.isCiSessionId("ci:tok-1")).isTrue();
        assertThat(AuthorId.isCiSessionId("ci-oidc:policy-1")).isTrue();
        assertThat(AuthorId.isCiSessionId("claude:sess-1")).isFalse();
        assertThat(AuthorId.isCiSessionId("oauth:conn-1")).isFalse();
        assertThat(AuthorId.isCiSessionId("user:owner")).isFalse();
        assertThat(AuthorId.isCiSessionId(null)).isFalse();
        assertThat(AuthorId.isCiSessionId("invalid-no-colon")).isFalse();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.OAuthProtocolDomainTest.oauthSessionAuthors()")
    @DisplayName("OAP-07: only session authors of the client oauth are OAuth session authors")
    void oauthSessionAuthors() {
        assertThat(AuthorId.isOAuthSessionId("oauth:remote-1")).isTrue();
        assertThat(AuthorId.isOAuthSessionId("oauth-tool:remote-1")).isFalse();
        assertThat(AuthorId.isOAuthSessionId("oauthx:remote-1")).isFalse();
        assertThat(AuthorId.isOAuthSessionId("claude:remote-1")).isFalse();
        assertThat(AuthorId.isOAuthSessionId("oauth:")).isFalse();
        assertThat(AuthorId.isOAuthSessionId("oauth:bad id")).isFalse();
        assertThat(AuthorId.isOAuthSessionId("user:owner")).isFalse();
        assertThat(AuthorId.isOAuthSessionId(null)).isFalse();
        assertThat(AuthorId.OAUTH_PREFIX).isEqualTo("oauth:");
    }
}
