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

    private InLists() {
    }

    /** The distinct values in the order they came in, cut into lists of at most {@value #CHUNK_SIZE}. */
    static <T> List<List<T>> chunks(Collection<T> values) {
        List<T> distinct = new ArrayList<>(new LinkedHashSet<>(values));
        List<List<T>> out = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += CHUNK_SIZE) {
            out.add(distinct.subList(start, Math.min(start + CHUNK_SIZE, distinct.size())));
        }
        return out;
    }
}
