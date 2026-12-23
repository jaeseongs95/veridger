// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The sign-in method, the session lifetime unit and the revocation reasons of the console of the owner. */
@VeridgerKind("UNIT")
class AdminSessionTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5898")
    @Test
    @DisplayName("a sign-in method is read in any case with white space around it; blank, none and an unknown text are no method")
    void theSignInMethod() {
        assertThat(AdminSignInMethod.parse(" passkey ")).contains(AdminSignInMethod.PASSKEY);
        assertThat(AdminSignInMethod.parse("oidc")).contains(AdminSignInMethod.OIDC);
        assertThat(AdminSignInMethod.parse("TOKEN")).contains(AdminSignInMethod.TOKEN);
        for (String other : new @Nullable String[] {null, "", "  ", "unknown", "pass key"}) {
            assertThat(AdminSignInMethod.parse(other)).as("%s", other).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5899")
    @Test
    @DisplayName("the lifetime units are minutes, hours and days of 1, 60 and 1440 minutes, read in any case; a lifetime is shown in the "
            + "largest unit that divides it")
    void theLifetimeUnit() {
        assertThat(AdminSessionTtlUnit.wireValues()).containsExactly("minutes", "hours", "days");
        assertThat(AdminSessionTtlUnit.MINUTES.minutes()).isEqualTo(1);
        assertThat(AdminSessionTtlUnit.HOURS.minutes()).isEqualTo(60);
        assertThat(AdminSessionTtlUnit.DAYS.minutes()).isEqualTo(1440);
        assertThat(AdminSessionTtlUnit.fromWireValue(" HOURS ")).contains(AdminSessionTtlUnit.HOURS);
        assertThat(AdminSessionTtlUnit.fromWireValue("days")).contains(AdminSessionTtlUnit.DAYS);
        for (String other : new @Nullable String[] {null, "", " ", "weeks"}) {
            assertThat(AdminSessionTtlUnit.fromWireValue(other)).as("%s", other).isEmpty();
        }
        assertThat(AdminSessionTtlUnit.displayUnitFor(1440)).isEqualTo(AdminSessionTtlUnit.DAYS);
        assertThat(AdminSessionTtlUnit.displayUnitFor(2880)).isEqualTo(AdminSessionTtlUnit.DAYS);
        assertThat(AdminSessionTtlUnit.displayUnitFor(120)).isEqualTo(AdminSessionTtlUnit.HOURS);
        assertThat(AdminSessionTtlUnit.displayUnitFor(1500)).isEqualTo(AdminSessionTtlUnit.HOURS);
        assertThat(AdminSessionTtlUnit.displayUnitFor(45)).isEqualTo(AdminSessionTtlUnit.MINUTES);
        assertThat(AdminSessionTtlUnit.displayUnitFor(61)).isEqualTo(AdminSessionTtlUnit.MINUTES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5900")
    @Test
    @DisplayName("a session ends by a logout, a revocation of it or of all, a reused refresh, another client, a changed passkey or a "
            + "changed sign-in")
    void theRevocationReasons() {
        assertThat(AdminSessionRevocationReason.values()).containsExactly(AdminSessionRevocationReason.LOGOUT,
                AdminSessionRevocationReason.REVOKED, AdminSessionRevocationReason.REVOKED_ALL, AdminSessionRevocationReason.REUSE_DETECTED,
                AdminSessionRevocationReason.CLIENT_MISMATCH, AdminSessionRevocationReason.PASSKEY_CHANGED,
                AdminSessionRevocationReason.SIGN_IN_CHANGED);
    }
}
