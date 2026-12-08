// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The one place that cuts the values of an {@code IN} list into portable chunks (at most {@value #CHUNK_SIZE} per
 * statement, within the 1,000-item limit of Oracle and the 2,100-parameter limit of SQL Server). Every value is read once,
 * in the order it came in.
 */
final class InLists {

    static final int CHUNK_SIZE = 500;
    /** Safe ceiling on bound IN-list parameters per statement (below SQL Server's 2,100 limit). */
    static final int MAX_SQL_PARAMETERS = 2000;

    private InLists() {
    }

    /** The distinct values in the order they came in, cut into lists of at most {@value #CHUNK_SIZE}. */
    static <T> List<List<T>> chunks(Collection<T> values) {
        return chunks(values, 1);
    }

    /**
     * The distinct values in the order they came in, cut into lists sized so that binding the same collection
     * {@code occurrences} times in one SQL statement stays within both {@value #CHUNK_SIZE} items per {@code IN} clause
     * and {@value #MAX_SQL_PARAMETERS} total bound parameters.
     */
    static <T> List<List<T>> chunks(Collection<T> values, int occurrences) {
        if (occurrences < 1) {
            throw new IllegalArgumentException("occurrences must be at least 1: " + occurrences);
        }
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        int limit = Math.min(CHUNK_SIZE, Math.max(1, MAX_SQL_PARAMETERS / occurrences));
        List<T> distinct = new ArrayList<>(new LinkedHashSet<>(values));
        List<List<T>> out = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += limit) {
            out.add(distinct.subList(start, Math.min(start + limit, distinct.size())));
        }
        return out;
    }
}
