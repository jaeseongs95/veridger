// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.veridger.application.ci.CiPruneService;
import org.veridger.application.ci.CiPruneService.PruneCounts;

/** Periodically removes expired OIDC {@code jti} replay entries and expired/revoked CI exchange credentials. */
@Component
@Slf4j
@RequiredArgsConstructor
public class CiPruneSchedule {

    private final CiPruneService prune;

    @Scheduled(fixedDelay = 15, initialDelay = 2, timeUnit = TimeUnit.MINUTES)
    public void pruneExpired() {
        PruneCounts counts = prune.pruneBatch(CiPruneService.DEFAULT_BATCH_SIZE);
        if (counts.deletedJtis() > 0 || counts.deletedExchanges() > 0) {
            LOG.info("pruned expired CI rows: jtis={} exchanges={}", counts.deletedJtis(), counts.deletedExchanges());
        }
    }
}
