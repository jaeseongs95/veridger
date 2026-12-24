// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jdbc.core.JdbcAggregateOperations;

/** Spring Data fragment implementation of {@link Insertable}. */
@RequiredArgsConstructor
public class InsertableImpl<T> implements Insertable<T> {

    private final JdbcAggregateOperations operations;

    @Override
    public T insert(T aggregate) {
        return operations.insert(aggregate);
    }

    @Override
    public void insertAll(List<T> aggregates) {
        operations.insertAll(aggregates);
    }
}
