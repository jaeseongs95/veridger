// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * Runtime OAuth 2.1 settings stored in the singleton table {@code oauth_setting}.
 * Nullable numeric/flag columns mean "use the server configuration default"; non-null values can only narrow the
 * server configuration ceiling.
 */
public record OAuthSetting(OAuthOperationalState opState, Integer dcrEnabledFlag, Integer dcrMaxClients,
        Integer pruneRetentionSec, List<String> dcrRedirectHosts, String updatedBy, Instant updatedAt) {

    public OAuthSetting {
        Objects.requireNonNull(opState, "opState");
        if (dcrEnabledFlag != null && dcrEnabledFlag != 0 && dcrEnabledFlag != 1) {
            throw ValidationException.invalid("dcr_enabled", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
        dcrRedirectHosts = dcrRedirectHosts == null ? List.of() : List.copyOf(dcrRedirectHosts);
    }

    public static OAuthSetting defaults() {
        return new OAuthSetting(OAuthOperationalState.ON, null, null, null, List.of(), null, null);
    }
}
