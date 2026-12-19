// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import java.io.Serial;
import java.util.List;
import org.springframework.dao.DataAccessException;

/**
 * A batch of copied rows that the new schema refused ({@link LegacyTargetRepository#insertAll},
 * {@link LegacyTargetRepository#putCommonCodes}): the table, the keys of the first and the last row of the batch, and the key of
 * the refused row when the update counts of the driver tell it. Every key is a list of {@code column=value}, one per
 * {@link LegacyTable#targetKey()} column. The cause is the database failure of the batch, whose error names the refused row in the
 * database's own words (PostgreSQL: the key or the failing row in its detail), as the failure of a write of that row alone did.
 */
public final class LegacyRowWriteException extends DataAccessException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final LegacyTable table;
    // arrays, not lists: an exception is serializable, and a list the caller gives need not be
    private final String[] key;
    private final String[] first;
    private final String[] last;

    LegacyRowWriteException(LegacyTable table, List<String> key, List<String> first, List<String> last,
            DataAccessException cause) {
        super(message(table, key, first, last), cause);
        this.table = table;
        this.key = key.toArray(String[]::new);
        this.first = first.toArray(String[]::new);
        this.last = last.toArray(String[]::new);
    }

    private static String message(LegacyTable table, List<String> key, List<String> first, List<String> last) {
        String batch = "the batch of " + table.targetName() + " from " + String.join(", ", first) + " to "
                + String.join(", ", last);
        return key.isEmpty()
                ? "a row of " + batch + " could not be written (the database error names it)"
                : "the row " + String.join(", ", key) + " of " + batch + " could not be written";
    }

    /** The table the rows were copied to. */
    public LegacyTable table() {
        return table;
    }

    /** The key of the refused row; empty when the driver does not tell which row of the batch it is. */
    public List<String> key() {
        return List.of(key);
    }

    /** The key of the first row of the batch. */
    public List<String> first() {
        return List.of(first);
    }

    /** The key of the last row of the batch. */
    public List<String> last() {
        return List.of(last);
    }
}
