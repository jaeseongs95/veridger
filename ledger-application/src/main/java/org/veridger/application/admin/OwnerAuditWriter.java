// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Component;

/**
 * The only writer of the owner's audit trail. A row is inserted in the transaction of the owner operation it records
 * (every caller is a {@code @Transactional} service), so an operation and its audit row commit or roll back together.
 */
@Component
public class OwnerAuditWriter {

    private static final int DETAIL_MAX = 1000;

    private final OwnerAuditRepository audit;
    private final IdAllocator ids;
    private final Clock clock;

    public OwnerAuditWriter(OwnerAuditRepository audit, IdAllocator ids, Clock clock) {
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** Appends one row; {@code detail} is cut to the length of its column. */
    public void record(OwnerIdentity actor, OwnerAction operation, String subject, String detail) {
        audit.insert(new OwnerAuditEntry(ids.next(Counter.OWNER_AUDIT), clock.instant(), actor.value(), operation,
                subject, truncate(detail)));
    }

    /**
     * Appends one row per detail entry using a single {@link IdAllocator#reserveRange} call so bulk owner operations
     * preserve 1:1 audit granularity without truncating concatenated names or multiplying {@code id_counter} round-trips.
     */
    public void recordAll(OwnerIdentity actor, OwnerAction operation, String subject, List<String> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        long nextId = ids.reserveRange(Counter.OWNER_AUDIT, details.size());
        Instant now = clock.instant();
        for (String detail : details) {
            audit.insert(new OwnerAuditEntry(nextId++, now, actor.value(), operation, subject, truncate(detail)));
        }
    }

    private static String truncate(String detail) {
        return detail == null || detail.length() <= DETAIL_MAX ? detail : detail.substring(0, DETAIL_MAX);
    }
}
