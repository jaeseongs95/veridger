// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * Runtime OAuth 2.1 settings stored in the singleton table {@code oauth_setting}.
 * Nullable numeric/flag columns mean "use the server configuration default"; non-null values can only narrow the
 * server configuration ceiling.
 */
public record OAuthSetting(OAuthOperationalState opState, @Nullable Integer dcrEnabledFlag,
        @Nullable Integer dcrMaxClients, @Nullable Integer pruneRetentionSec, List<String> dcrRedirectHosts,
        @Nullable String updatedBy, @Nullable Instant updatedAt) {

    public OAuthSetting(OAuthOperationalState opState, @Nullable Integer dcrEnabledFlag,
            @Nullable Integer dcrMaxClients, @Nullable Integer pruneRetentionSec,
            @Nullable List<String> dcrRedirectHosts, @Nullable String updatedBy, @Nullable Instant updatedAt) {
        Objects.requireNonNull(opState, "opState");
        if (dcrEnabledFlag != null && dcrEnabledFlag != 0 && dcrEnabledFlag != 1) {
            throw ValidationException.invalid("dcr_enabled", ValidationReason.OUT_OF_RANGE, "0", "1");
        }
        this.opState = opState;
        this.dcrEnabledFlag = dcrEnabledFlag;
        this.dcrMaxClients = dcrMaxClients;
        this.pruneRetentionSec = pruneRetentionSec;
        this.dcrRedirectHosts = dcrRedirectHosts == null ? List.of() : List.copyOf(dcrRedirectHosts);
        this.updatedBy = updatedBy;
        this.updatedAt = updatedAt;
    }

    public static OAuthSetting defaults() {
        return new OAuthSetting(OAuthOperationalState.ON, null, null, null, List.of(), null, null);
    }
}
