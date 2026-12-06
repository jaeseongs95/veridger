// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.value.AuthorId;

/** OAP-07 (domain): the reserved {@code oauth} client of the authors. */
class OAuthProtocolDomainTest {

    @Test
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
