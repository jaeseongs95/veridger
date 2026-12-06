// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * OAP-14 (unit): the URI and scope rules of the OAuth server for every input the endpoints pass on. A resource or
 * endpoint URI is absolute, without user information, query or fragment, of scheme {@code https} or loopback
 * {@code http}; a redirect URI is a trimmed {@code https} or loopback {@code http} URI of at most 2000 characters
 * without user information or fragment; a scope is a space-delimited subset of the supported scopes.
 */
class OAuthUriPolicyEdgeTest {

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", "   ", "http://[::1", "mcp.example.test/mcp", "https:///mcp", "https://u@mcp.example.test/mcp",
        "https://mcp.example.test/mcp?x=1", "https://mcp.example.test/mcp#f", "ftp://mcp.example.test/mcp"})
    @DisplayName("OAP-14: a resource URI that is blank, malformed, relative, hostless, with user information, a query or a fragment, or of another scheme is refused")
    void malformedResourceUris(String raw) {
        assertThat(OAuthUriPolicy.canonicalHttpUri(raw)).isEmpty();
        assertThat(OAuthUriPolicy.canonicalHttpUri(null)).isEmpty();
    }

    @Test
    @DisplayName("OAP-14: the path of a resource URI loses its trailing slashes; a root path is dropped")
    void resourcePaths() {
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test/")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test//")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test/a/b///"))
                .contains("https://mcp.example.test/a/b");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", " ", " https://client.example.test/cb", "https://client.example.test/cb ",
        "https://client .example.test/cb", "client.example.test/cb", "https://u@client.example.test/cb",
        "https://client.example.test/cb#f", "http://client.example.test/cb", "custom://client/cb"})
    @DisplayName("OAP-14: a redirect URI that is blank, untrimmed, malformed, relative, with user information or a fragment, or not https or loopback http is refused")
    void malformedRedirectUris(String raw) {
        assertThat(OAuthUriPolicy.validateRedirectUri(raw)).isEmpty();
        assertThat(OAuthUriPolicy.redirectUriMatches(raw, "http://127.0.0.1:1/cb")).isFalse();
    }

    @Test
    @DisplayName("OAP-14: a redirect URI longer than 2000 characters and a missing one are refused, and nothing matches a missing URI")
    void longAndMissingRedirectUris() {
        String longUri = "https://client.example.test/" + "a".repeat(2000);
        assertThat(OAuthUriPolicy.validateRedirectUri(null)).isEmpty();
        assertThat(OAuthUriPolicy.validateRedirectUri(longUri)).isEmpty();
        assertThat(OAuthUriPolicy.redirectUriMatches(null, "https://client.example.test/cb")).isFalse();
        assertThat(OAuthUriPolicy.redirectUriMatches("https://client.example.test/cb", null)).isFalse();
        assertThat(OAuthUriPolicy.redirectUriMatches("https://client.example.test/cb", "https://client.example.test/cb"))
                .isTrue();
    }

    @Test
    @DisplayName("OAP-14: a list of redirect URIs holds 1 to 10 valid URIs and is answered without duplicates")
    void redirectUriLists() {
        assertThat(OAuthUriPolicy.requireValidRedirectUris(List.of("https://client.example.test/cb",
                "https://client.example.test/cb", "http://127.0.0.1/cb")))
                .containsExactly("https://client.example.test/cb", "http://127.0.0.1/cb");
        List<String> eleven = new ArrayList<>(Collections.nCopies(11, "https://client.example.test/cb"));
        for (List<String> wrongSize : List.of(List.<String>of(), eleven)) {
            assertThatThrownBy(() -> OAuthUriPolicy.requireValidRedirectUris(wrongSize))
                    .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(
                            refused.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS));
        }
        assertThatThrownBy(() -> OAuthUriPolicy.requireValidRedirectUris(null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> OAuthUriPolicy.requireValidRedirectUris(List.of("http://client.example.test/cb")))
                .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(
                        refused.issues().getFirst().reason()).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID));
    }

    @Test
    @DisplayName("OAP-14: a requested scope holds only supported scopes and always mcp:tools; a narrowed scope is a non-empty subset of the granted one")
    void scopes() {
        assertThat(OAuthUriPolicy.normalizeScopes(null)).contains("mcp:tools offline_access");
        assertThat(OAuthUriPolicy.normalizeScopes(" ")).contains("mcp:tools offline_access");
        assertThat(OAuthUriPolicy.normalizeScopes("offline_access")).contains("mcp:tools offline_access");
        assertThat(OAuthUriPolicy.normalizeScopes(" mcp:tools ")).contains("mcp:tools");
        assertThat(OAuthUriPolicy.normalizeScopes("mcp:tools admin")).isEmpty();

        assertThat(OAuthUriPolicy.narrowScopes(null, "mcp:tools offline_access")).contains("mcp:tools offline_access");
        assertThat(OAuthUriPolicy.narrowScopes(" ", "mcp:tools")).contains("mcp:tools");
        assertThat(OAuthUriPolicy.narrowScopes("offline_access  mcp:tools", "mcp:tools offline_access"))
                .contains("mcp:tools offline_access");
        assertThat(OAuthUriPolicy.narrowScopes("offline_access", "mcp:tools")).isEmpty();

        assertThat(OAuthUriPolicy.containsScope("mcp:tools  offline_access", "offline_access")).isTrue();
        assertThat(OAuthUriPolicy.containsScope("mcp:tools", "offline_access")).isFalse();
        assertThat(OAuthUriPolicy.containsScope("mcp:tools offline_accessx", "offline_access")).isFalse();
        assertThat(OAuthUriPolicy.containsScope(null, "mcp:tools")).isFalse();
        assertThat(OAuthUriPolicy.containsScope(" ", "mcp:tools")).isFalse();
    }
}
