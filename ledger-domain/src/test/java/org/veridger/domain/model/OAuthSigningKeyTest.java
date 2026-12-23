// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.OAuthKeyState;

/** The signing keys of OAuth. */
@VeridgerKind("UNIT")
class OAuthSigningKeyTest {

    private static final Instant CREATED = Instant.parse("2026-11-01T00:00:00Z");

    private static final Instant RETIRED = Instant.parse("2026-11-02T00:00:00Z");

    private static final Duration LIFETIME = Duration.ofMinutes(15);

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2271")
    @DisplayName("OAP-09: active and verify-only keys verify at any time; a retired key until one token lifetime after its retirement")
    void retiredKeyVerifiesForOneLifetime() {
        OAuthSigningKey active = new OAuthSigningKey("k1", "pk", OAuthKeyState.ACTIVE, CREATED, null);
        OAuthSigningKey verifyOnly = new OAuthSigningKey("k2", "pk", OAuthKeyState.VERIFY_ONLY, CREATED, null);
        OAuthSigningKey retired = new OAuthSigningKey("k3", "pk", OAuthKeyState.RETIRED, CREATED, RETIRED);
        OAuthSigningKey retiredWithoutTime = new OAuthSigningKey("k4", "pk", OAuthKeyState.RETIRED, CREATED, null);
        Instant later = RETIRED.plus(Duration.ofDays(365));

        assertThat(active.canVerifyAt(later, Duration.ZERO)).isTrue();
        assertThat(verifyOnly.canVerifyAt(later, Duration.ZERO)).isTrue();
        assertThat(retired.canVerifyAt(RETIRED, LIFETIME)).isTrue();
        assertThat(retired.canVerifyAt(RETIRED.plus(LIFETIME).minusMillis(1), LIFETIME)).isTrue();
        assertThat(retired.canVerifyAt(RETIRED.plus(LIFETIME), LIFETIME)).isFalse();
        assertThat(retired.canVerifyAt(RETIRED, Duration.ZERO)).isFalse();
        assertThat(retired.canVerify()).isFalse();
        assertThat(retiredWithoutTime.canVerifyAt(RETIRED, LIFETIME)).isFalse();
    }
}
