// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;

/**
 * Repository fragment for aggregates that are written once with an id the application assigned (receipts,
 * history, cases, grants ...). {@code save} cannot tell a new aggregate with an assigned id from an existing one, so
 * these repositories offer an explicit insert instead and no delete.
 */
public interface Insertable<T> {

    /** Inserts the aggregate and returns it as stored (versions and audit fields filled in). */
    T insert(T aggregate);

    /** Inserts the aggregates in their order, sent together. */
    void insertAll(List<T> aggregates);
}
