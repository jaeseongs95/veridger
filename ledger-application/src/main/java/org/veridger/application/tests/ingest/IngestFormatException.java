// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.Serial;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A file of test results or a test manifest was refused: the problem, the line (0 when the file as a whole is refused) and,
 * for {@link IngestProblem#BAD_FIELD}, the name of the field of the format. The exception carries no cause and no text of
 * the file, so neither its message nor a log line of it shows what the file holds.
 */
public final class IngestFormatException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final IngestProblem problem;
    private final long line;
    private final @Nullable String field;

    public IngestFormatException(IngestProblem problem, long line) {
        this(problem, line, null);
    }

    /** @param field the name of a field of the format (a constant of this package), never a name read from the file */
    public IngestFormatException(IngestProblem problem, long line, @Nullable String field) {
        super(problem + " at line " + line + (field == null ? "" : " (" + field + ")"), null, false, false);
        this.problem = problem;
        this.line = line;
        this.field = field;
    }

    public IngestProblem problem() {
        return problem;
    }

    public long line() {
        return line;
    }

    public Optional<String> field() {
        return Optional.ofNullable(field);
    }
}
