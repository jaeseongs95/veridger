// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The rule that fills {@code history.project_id} of rows that were written without it, in one place: the fill
 * statements of the schema file that adds the column ({@code V30__query_tuning_indexes_and_history_project.sql}). The
 * migration runs them on the rows that exist when the column is added; the import of an older ledger runs the same
 * statements on the rows it has copied after {@link HistoryOwnerKeyFill}, so an imported database has the project ids
 * that a migrated one has. The statements are read from the file, never copied, so the two cannot differ. The file is
 * found by the end of its name, so a renumbering of the schema files does not break this class. A fill statement is a
 * statement of the file that has the guard {@code project_id IS NULL}.
 */
public final class HistoryProjectIdFill {

    private static final String FILE_NAME_END = "__query_tuning_indexes_and_history_project.sql";
    private static final String GUARD = "project_id IS NULL";

    private HistoryProjectIdFill() {
    }

    /**
     * The fill statements of the schema file, in the order of the file, without the final separator and without
     * comments; every statement fills the rows that have no project id yet.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when the file is not among the schema files or has no
     *         fill statement
     */
    public static List<String> statements() {
        return statementsOf(MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION));
    }

    /**
     * The fill statements of the file among {@code files} that adds the column, as {@link #statements()} reads them
     * from the schema files of the build.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when none of the files is that file or it has no fill
     *         statement
     */
    public static List<String> statementsOf(List<MigrationFile> files) {
        List<String> found = new ArrayList<>();
        for (MigrationFile file : files) {
            if (file.fileName().endsWith(FILE_NAME_END)) {
                for (String statement : SqlScriptSplitter.split(file.text())) {
                    if (statement.contains(GUARD)) {
                        found.add(statement);
                    }
                }
            }
        }
        if (found.isEmpty()) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_FILES_UNREADABLE,
                    List.of(SchemaProperties.DEFAULT_LOCATION + "V*" + FILE_NAME_END));
        }
        return List.copyOf(found);
    }
}
