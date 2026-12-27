// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthUriPolicy;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * OAP-14 (unit): the URI and scope rules of the OAuth server for every input the endpoints pass on. A resource or
 * endpoint URI is absolute, without user information, query or fragment, of scheme {@code https} or loopback
 * {@code http}; a redirect URI is a trimmed {@code https} or loopback {@code http} URI of at most 2000 characters
 * without user information or fragment; a scope is a space-delimited subset of the supported scopes.
 */
@VeridgerKind("UNIT")
class OAuthUriPolicyEdgeTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1122")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", "   ", "https://[::1", "mcp.example.test/mcp", "https:///mcp", "https://u@mcp.example.test/mcp",
        "https://mcp.example.test/mcp?x=1", "https://mcp.example.test/mcp#f", "ftp://mcp.example.test/mcp"})
    @DisplayName("OAP-14: a resource URI that is blank, malformed, relative, hostless, with user information, a query or a fragment, or of another scheme is refused")
    void malformedResourceUris(String raw) {
        assertThat(OAuthUriPolicy.canonicalHttpUri(raw)).isEmpty();
        assertThat(OAuthUriPolicy.canonicalHttpUri(null)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1123")
    @Test
    @DisplayName("OAP-14: the path of a resource URI loses its trailing slashes; a root path is dropped")
    void resourcePaths() {
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test/")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test//")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test")).contains("https://mcp.example.test");
        assertThat(OAuthUriPolicy.canonicalHttpUri("https://mcp.example.test/a/b///"))
                .contains("https://mcp.example.test/a/b");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1125")
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", " ", " https://client.example.test/cb", "https://client.example.test/cb ",
        "https://client .example.test/cb", "client.example.test/cb", "https://u@client.example.test/cb",
        "https://client.example.test/cb#f", "http://client.example.test/cb", "custom://client/cb",
        "https://oauth-redirect.googleusercontent.com/r/*", "https://client.example.test/cb?x=*"})
    @DisplayName("OAP-14: a redirect URI that is blank, untrimmed, malformed, relative, with user information, a fragment, a wildcard, or not https or loopback http is refused")
    void malformedRedirectUris(String raw) {
        assertThat(OAuthUriPolicy.validateRedirectUri(raw)).isEmpty();
        assertThat(OAuthUriPolicy.redirectUriMatches(raw, "http://127.0.0.1:1/cb")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1126")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1119")
    @Test
    @DisplayName("OAP-14: a list of redirect URIs holds at least one valid URI and is answered without duplicates")
    void redirectUriLists() {
        assertThat(OAuthUriPolicy.requireValidManualRedirectUris(List.of("https://client.example.test/cb",
                "https://client.example.test/cb", "http://127.0.0.1/cb")))
                .containsExactly("https://client.example.test/cb", "http://127.0.0.1/cb");
        List<String> eleven = IntStream.rangeClosed(1, 11).mapToObj(i -> "https://client.example.test/cb/" + i).toList();
        assertThat(OAuthUriPolicy.requireValidManualRedirectUris(eleven)).isEqualTo(eleven);
        for (@Nullable List<String> missing : Arrays.<@Nullable List<String>>asList(null, List.of())) {
            assertThatThrownBy(() -> OAuthUriPolicy.requireValidManualRedirectUris(missing))
                    .satisfies(refusal("redirect_uris", ValidationReason.REQUIRED));
        }
        assertThatThrownBy(() -> OAuthUriPolicy.requireValidManualRedirectUris(List.of("http://client.example.test/cb")))
                .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(
                        refused.issues().getFirst().reason()).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1120")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8324")
    @ParameterizedTest(name = "[{index}]")
    @ValueSource(strings = {"\t", "\u000B", "\u2028", "\r\n"})
    @DisplayName("OAP-14: a control character at an edge of an address, a redirect host or a scope is refused, not trimmed away, "
            + "and a value of nothing else is not taken for one left out")
    void controlCharactersAreRefused(String control) {
        for (String raw : List.of(control, control + "https://mcp.example.test/mcp", "https://mcp.example.test/mcp" + control)) {
            assertThat(OAuthUriPolicy.canonicalHttpUri(raw)).isEmpty();
        }
        for (String raw : List.of(control, control + "app.example.com", "app.example.com" + control)) {
            assertThat(OAuthUriPolicy.validateRedirectHost(raw)).isEmpty();
            assertThatThrownBy(() -> OAuthUriPolicy.requireValidDcrRedirectHosts(List.of(raw)))
                    .satisfies(refusal("dcr_redirect_hosts", ValidationReason.OAUTH_REDIRECT_HOST_INVALID));
        }
        for (String raw : List.of(control, control + "mcp:tools", "mcp:tools" + control)) {
            assertThat(OAuthUriPolicy.normalizeScopes(raw)).isEmpty();
            assertThat(OAuthUriPolicy.narrowScopes(raw, "mcp:tools offline_access")).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1121")
    @Test
    @DisplayName("manual redirect URI policy accepts bounded trailing single-segment HTTPS path wildcards and rejects broader or malformed wildcards")
    void manualWildcardRedirectUriValidation() {
        for (String accepted : List.of(
                "https://oauth-redirect.googleusercontent.com/r/*",
                "https://example.com/oauth/r/*",
                "https://example.com:8443/oauth/r/*",
                "https://client.example.test/cb",
                "http://127.0.0.1:8080/cb")) {
            assertThat(OAuthUriPolicy.validateManualRedirectUri(accepted)).as(accepted).contains(accepted);
        }

        assertThat(OAuthUriPolicy.validateManualRedirectUri(null)).isEmpty();
        assertThat(OAuthUriPolicy.validateManualRedirectUri("https://example.com/" + "a".repeat(2000) + "/*")).isEmpty();

        for (String rejected : List.of(
                "",
                " ",
                " https://oauth-redirect.googleusercontent.com/r/*",
                "https://oauth-redirect.googleusercontent.com/r/* ",
                "https://example.com/*",
                "https://example.com/r/*/cb",
                "https://example.com/r/foo*",
                "https://*.google.com/r/cb",
                "https://*.google.com/r/*",
                "https://example.com/r/**",
                "http://127.0.0.1/r/*",
                "http://localhost/r/*",
                "http://client.example.test/r/*",
                "https://user@example.com/r/*",
                "https://example.com/r/?a=1/*",
                "https://example.com/r/#frag/*",
                "https://example.com//r/*",
                "https://example.com/r//*",
                "https://example.com/./*",
                "https://example.com/r/../*",
                "https://example.com/r/%2e%2e/*",
                "https://example.com/r/%2e/*",
                "https://example.com/r%2f/*",
                " https://example.com/r/* ",
                "https://example.com/bad path/*",
                "https:///r/*",
                "r/*")) {
            assertThat(OAuthUriPolicy.validateManualRedirectUri(rejected)).as(rejected).isEmpty();
        }

        assertThat(OAuthUriPolicy.requireValidManualRedirectUris(List.of(
                "https://oauth-redirect.googleusercontent.com/r/*",
                "https://oauth-redirect.googleusercontent.com/r/*",
                "https://client.example.test/cb")))
                .containsExactly("https://oauth-redirect.googleusercontent.com/r/*", "https://client.example.test/cb");

        List<String> eleven = IntStream.rangeClosed(1, 11).mapToObj(i -> "https://client.example.test/cb/" + i).toList();
        assertThat(OAuthUriPolicy.requireValidManualRedirectUris(eleven)).isEqualTo(eleven);
        for (@Nullable List<String> missing : Arrays.<@Nullable List<String>>asList(null, List.of())) {
            assertThatThrownBy(() -> OAuthUriPolicy.requireValidManualRedirectUris(missing))
                    .satisfies(refusal("redirect_uris", ValidationReason.REQUIRED));
        }
        assertThatThrownBy(() -> OAuthUriPolicy.requireValidManualRedirectUris(List.of("https://example.com/*")))
                .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(
                        refused.issues().getFirst().reason()).isEqualTo(ValidationReason.OAUTH_REDIRECT_URI_INVALID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1124")
    @Test
    @DisplayName("manual path wildcard matches only a single safe segment on the same HTTPS host, effective port, and fixed prefix")
    void manualWildcardRedirectUriMatching() {
        String pattern = "https://oauth-redirect.googleusercontent.com/r/*";

        for (String matched : List.of(
                "https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-123",
                "https://oauth-redirect.googleusercontent.com/r/a.b_c-1",
                "https://oauth-redirect.googleusercontent.com:443/r/abc",
                "HTTPS://OAUTH-REDIRECT.GOOGLEUSERCONTENT.COM/r/abc",
                "https://oauth-redirect.googleusercontent.com/r/" + "a".repeat(512))) {
            assertThat(OAuthUriPolicy.redirectUriMatches(pattern, matched)).as(matched).isTrue();
        }

        for (String rejected : List.of(
                pattern,
                "https://oauth-redirect.googleusercontent.com/r/",
                "https://oauth-redirect.googleusercontent.com/r/a/b",
                "https://oauth-redirect.googleusercontent.com/r/.",
                "https://oauth-redirect.googleusercontent.com/r/..",
                "https://oauth-redirect.googleusercontent.com/r/a%2fb",
                "https://oauth-redirect.googleusercontent.com/r/..%2fadmin",
                "https://oauth-redirect.googleusercontent.com/r/abc?x=1",
                "https://oauth-redirect.googleusercontent.com/r/abc#x",
                "https://user@oauth-redirect.googleusercontent.com/r/abc",
                "https://other.googleusercontent.com/r/abc",
                "https://oauth-redirect.googleusercontent.com:8443/r/abc",
                "https://oauth-redirect.googleusercontent.com/other/abc",
                "https://oauth-redirect.googleusercontent.com/r/" + "a".repeat(513))) {
            assertThat(OAuthUriPolicy.redirectUriMatches(pattern, rejected)).as(rejected).isFalse();
        }
        // the same host and path over plain http is another address
        assertThat(OAuthUriPolicy.redirectUriMatches("https://client.example.test/r/*", "https://client.example.test/r/abc"))
                .isTrue();
        assertThat(OAuthUriPolicy.redirectUriMatches("https://client.example.test/r/*", "http://client.example.test/r/abc"))
                .isFalse();

        // Explicit non-default port matches only the same port
        assertThat(OAuthUriPolicy.redirectUriMatches("https://example.com:8443/r/*", "https://example.com:8443/r/id1"))
                .isTrue();
        assertThat(OAuthUriPolicy.redirectUriMatches("https://example.com:8443/r/*", "https://example.com/r/id1"))
                .isFalse();
        // Requested URI containing '*' never matches even if identical to registered wildcard
        assertThat(OAuthUriPolicy.redirectUriMatches("https://example.com/*", "https://example.com/*")).isFalse();
    }
}
