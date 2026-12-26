// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthOperationalState;

/** The OAuth settings. */
@VeridgerKind("UNIT")
class OAuthSettingTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2090")
    @DisplayName("OAuthSetting validates dcrEnabledFlag in {null, 0, 1} and normalizes null host lists")
    void oauthSettingBoundaries() {
        OAuthSetting defaults = OAuthSetting.defaults();
        assertThat(defaults.opState()).isEqualTo(OAuthOperationalState.ON);
        assertThat(defaults.dcrEnabledFlag()).isNull();
        assertThat(defaults.dcrRedirectHosts()).isEmpty();

        OAuthSetting nullHosts = new OAuthSetting(OAuthOperationalState.PAUSED, 0, 10, 900, null, "owner", T0);
        assertThat(nullHosts.dcrRedirectHosts()).isEmpty();

        OAuthSetting enabled = new OAuthSetting(OAuthOperationalState.ON, 1, 50, 3600, List.of("app.example"),
                "owner", T0);
        assertThat(enabled.dcrRedirectHosts()).containsExactly("app.example");

        assertThatThrownBy(() -> new OAuthSetting(OAuthOperationalState.ON, 2, null, null, List.of(), null, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("dcr_enabled", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
        assertThatThrownBy(() -> new OAuthSetting(OAuthOperationalState.ON, -1, null, null, List.of(), null, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("dcr_enabled", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
    }
}
