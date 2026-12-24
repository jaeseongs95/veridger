// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.util.List;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectCode;
import org.springframework.dao.DuplicateKeyException;

/**
 * The insert of a record whose id the counter of its project has just issued. The counter is the one source of the numbers
 * the server issues: an explicit id is taken against it (one at or below it is a past number, the next one moves it on) and
 * the import continues it after the highest number in use, so a number it issues is held by no record. When the insert still
 * finds the id taken, the counter is behind the records (the database was changed by hand, or records were restored without
 * the counters of their project): that is an integrity failure, not a number to step over. It is thrown as
 * {@code INTEGRITY_VIOLATION} naming the id and the counter; the transaction rolls back with the number it took and nothing
 * is written. The failure is logged once, where the failure of the call is mapped, as every infrastructure failure is. No
 * existence query is run before the insert: the unique key of the table decides.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class IssuedIds {

    /**
     * Runs {@code insert} of the record with the issued id {@code id} of {@code project}.
     *
     * @throws InfrastructureException INTEGRITY_VIOLATION when a record already holds the id
     */
    static <T> T insert(Supplier<T> insert, HistoryEntity entity, ProjectCode project, String id) {
        try {
            return insert.get();
        } catch (DuplicateKeyException e) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("issued id already in use: " + entity.token() + " " + id + "; the " + entity.token()
                            + " counter of project " + project.value() + " is behind its records"),
                    e);
        }
    }
}
