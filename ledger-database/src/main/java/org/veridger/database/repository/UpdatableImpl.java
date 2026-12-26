// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.jdbc.core.JdbcAggregateOperations;

/** Spring Data fragment implementation of {@link Updatable}. */
@RequiredArgsConstructor
public class UpdatableImpl<T> implements Updatable<T> {

    private final JdbcAggregateOperations operations;

    @Override
    public T update(T aggregate) {
        return operations.update(aggregate);
    }
}
