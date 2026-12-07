// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.time.Instant;
import java.util.List;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;

/**
 * The mark that a {@code migrate} (or {@code setup}) of this release completed on the database: one row of {@code schema_history}
 * for the last schema version of the release ({@value #VERSION}), with the script {@value #SCRIPT}, the digest of that version's
 * file and the outcome SUCCEEDED, at the attempt after the highest one of the version. A later major release accepts an upgrade
 * only from a database that holds it, because several releases end at the same schema version.
 *
 * <p>Why a row of the schema history. Only the DDL account writes the table (the application account may only read it, see the
 * grant template), so a service cannot add or remove the mark. Every reader of the history judges a version by its latest
 * successful attempt and its digest ({@link SchemaHistory#verdictOf}), and the mark carries the digest of the file it follows,
 * so the version stays intact for this release, the releases before it that end at the same version, and the verifier of the
 * applications; no version is added. The script names no file, so nothing reads the row as an attempt that ran a file.
 */
public final class ReleaseLine {

    /** The last schema version of this release: the version the mark is a row of. */
    public static final int VERSION = 35;
    /** The release line that the mark names. */
    public static final String LINE = "14.2.2";
    /** The script of the mark: {@code release-line:} and the line. */
    public static final String SCRIPT = "release-line:" + LINE;

    private ReleaseLine() {
    }

    /** Whether the history holds the mark: a SUCCEEDED row of {@link #VERSION} with the script {@link #SCRIPT}. */
    public static boolean isMarked(List<Row> rows) {
        return rows.stream().anyMatch(row -> row.version() == VERSION && SCRIPT.equals(row.script())
                && row.outcome() == Outcome.SUCCEEDED);
    }

    /** The row that marks the history, after its attempts of {@link #VERSION}, with the digest of that version's file. */
    static Row markOf(SchemaHistory history, MigrationFile last, Instant at) {
        return new Row(VERSION, history.nextAttemptOf(VERSION), SCRIPT, last.digest(), at, Outcome.SUCCEEDED);
    }
}
