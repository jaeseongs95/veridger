// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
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
    public void record(OwnerIdentity actor, OwnerAction operation, String subject, @Nullable String detail) {
        audit.insert(new OwnerAuditEntry(ids.next(Counter.OWNER_AUDIT), clock.instant(), actor.value(), operation,
                subject, truncate(detail)));
    }

    /**
     * Takes the number of the operation's audit row as the first write of its transaction (the lock of the counter
     * {@code OWNER_AUDIT}, which the owner's operations on the admin sessions and the passkeys take first), runs
     * {@code work}, and appends the row with the detail that its answer gives. For an operation whose detail is known only
     * once it has run (how many rows it changed); the row is written in every case, as {@link #record} would have written it
     * after the work.
     */
    public <T> T recordFirst(OwnerIdentity actor, OwnerAction operation, String subject, Supplier<T> work,
            Function<? super T, @Nullable String> detail) {
        long number = ids.next(Counter.OWNER_AUDIT);
        T answer = work.get();
        audit.insert(new OwnerAuditEntry(number, clock.instant(), actor.value(), operation, subject,
                truncate(detail.apply(answer))));
        return answer;
    }

    /**
     * For an operation that may find nothing left to change (another path changed it at the same moment): takes the number
     * of its audit row as the first write of its transaction, as {@link #recordFirst} does, runs {@code work}, and appends the
     * row only when {@code work} answers that it changed something. A call that changed nothing leaves its number unused (a
     * gap in the numbers of the trail) and writes no row.
     *
     * @return what {@code work} answered
     */
    public boolean recordFirstIf(OwnerIdentity actor, OwnerAction operation, String subject, BooleanSupplier work,
            @Nullable String detail) {
        long number = ids.next(Counter.OWNER_AUDIT);
        if (!work.getAsBoolean()) {
            return false;
        }
        audit.insert(new OwnerAuditEntry(number, clock.instant(), actor.value(), operation, subject, truncate(detail)));
        return true;
    }

    /**
     * Appends one row per detail entry using a single {@link IdAllocator#reserveRange} call so bulk owner operations
     * preserve 1:1 audit granularity without truncating concatenated names or multiplying {@code id_counter} round-trips.
     */
    public void recordAll(OwnerIdentity actor, OwnerAction operation, String subject,
            @Nullable List<@Nullable String> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        long nextId = ids.reserveRange(Counter.OWNER_AUDIT, details.size());
        Instant now = clock.instant();
        for (String detail : details) {
            audit.insert(new OwnerAuditEntry(nextId++, now, actor.value(), operation, subject, truncate(detail)));
        }
    }

    private static @Nullable String truncate(@Nullable String detail) {
        return detail == null || detail.length() <= DETAIL_MAX ? detail : detail.substring(0, DETAIL_MAX);
    }
}
