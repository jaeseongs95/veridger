// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.OidcJtiRepository;

/** Bounded cleanup of expired OIDC {@code jti} replay entries and expired/revoked CI exchange credentials. */
@Service
@Transactional
public class CiPruneService {

    public static final int DEFAULT_BATCH_SIZE = 500;
    private static final Duration EXCHANGE_RETENTION = Duration.ofHours(24);

    public record PruneCounts(int deletedJtis, int deletedExchanges) {
    }

    private final OidcJtiRepository jtis;
    private final CiExchangeTokenRepository exchanges;
    private final Clock clock;

    public CiPruneService(OidcJtiRepository jtis, CiExchangeTokenRepository exchanges, Clock clock) {
        this.jtis = jtis;
        this.exchanges = exchanges;
        this.clock = clock;
    }

    public PruneCounts pruneBatch(int batchSize) {
        Instant now = clock.instant();
        int deletedJtis = jtis.pruneExpired(now, batchSize);
        int deletedExchanges = exchanges.pruneExpired(now.minus(EXCHANGE_RETENTION), batchSize);
        return new PruneCounts(deletedJtis, deletedExchanges);
    }
}
