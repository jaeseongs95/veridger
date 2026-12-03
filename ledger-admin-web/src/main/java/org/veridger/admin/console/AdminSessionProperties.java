// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.validation.constraints.AssertTrue;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;
import org.veridger.application.admin.AdminSessionService;

/**
 * Retention and cleanup schedule settings for persisted admin sessions ({@code ledger.admin.sessions.*}).
 *
 * @param retention     grace period after expiry or revocation before records may be deleted (at least 1 day, default 30 days)
 * @param pruneInterval delay between cleanup runs after the previous run finishes (positive duration, default 6 hours)
 */
@Validated
@ConfigurationProperties(prefix = "ledger.admin.sessions")
public record AdminSessionProperties(
        @DefaultValue("30d") Duration retention,
        @DefaultValue("6h") Duration pruneInterval) {

    @AssertTrue(message = "ledger.admin.sessions.retention must be at least 1d")
    public boolean isRetentionUsable() {
        return retention != null && retention.compareTo(AdminSessionService.MIN_RETENTION) >= 0;
    }

    @AssertTrue(message = "ledger.admin.sessions.prune-interval must be positive")
    public boolean isPruneIntervalUsable() {
        return pruneInterval != null && !pruneInterval.isNegative() && !pruneInterval.isZero();
    }
}
