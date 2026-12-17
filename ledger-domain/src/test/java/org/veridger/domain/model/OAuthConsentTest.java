// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** The pending consents and key requests of OAuth. */
class OAuthConsentTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private static final Instant T_EXP = T0.plusSeconds(3600);

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.CiAndOAuthDomainBoundaryTest.pendingConsentAndKeyRequestBoundaries()")
    @DisplayName("OAuthPendingConsent and OAuthKeyRequest distinguish live/pending from expired/consumed/fulfilled")
    void pendingConsentAndKeyRequestBoundaries() {
        OAuthPendingConsent live = new OAuthPendingConsent("ocn_1", "oc_1", "passkey:owner",
                "http://127.0.0.1:8080/cb", "st", "challenge", "https://mcp.example/mcp", "mcp:tools",
                T0, T_EXP, null);
        assertThat(live.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP)).isFalse();

        OAuthPendingConsent consumed = new OAuthPendingConsent("ocn_2", "oc_1", "passkey:owner",
                "http://127.0.0.1:8080/cb", null, "challenge", "https://mcp.example/mcp", "mcp:tools",
                T0, T_EXP, T0.plusSeconds(30));
        assertThat(consumed.isLive(T0.plusSeconds(10))).isFalse();

        OAuthKeyRequest pending = new OAuthKeyRequest("kr_1", "passkey:owner", T0, null, null, "quarterly");
        assertThat(pending.isPending()).isTrue();

        OAuthKeyRequest fulfilled = new OAuthKeyRequest("kr_2", "passkey:owner", T0, T0.plusSeconds(60), "k_new", null);
        assertThat(fulfilled.isPending()).isFalse();
    }
}
