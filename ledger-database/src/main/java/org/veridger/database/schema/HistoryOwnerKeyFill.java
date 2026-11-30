// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.ArrayList;
import java.util.List;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * The rule that fills {@code history.owner_key} of rows that were written without it, in one place: the {@code UPDATE}
 * statements of the schema file that adds the column ({@code V28__history_owner_key.sql}). The migration runs them on the rows
 * that exist when the column is added; the import of a 1.x ledger runs the same statements on the rows it has copied, so a
 * database that was imported has the owners that a database migrated from 2.0 has (a row whose owner is certain stores it, the
 * others stay NULL and are read by the rule of the key). The statements are read from the file, never copied, so the two cannot
 * differ. The file is found by the end of its name, so a renumbering of the schema files does not break this class.
 */
public final class HistoryOwnerKeyFill {

    private static final String FILE_NAME_END = "__history_owner_key.sql";
    private static final String UPDATE = "UPDATE ";

    private HistoryOwnerKeyFill() {
    }

    /**
     * The {@code UPDATE} statements of the schema file, in the order of the file, without the final separator and without comments;
     * every statement fills the rows that have no owner yet and sets one only when the owner is certain.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when the file is not among the schema files or has no {@code UPDATE}
     *         (a schema file that is missing or changed in shape is a defect of the build, never an empty fill)
     */
    public static List<String> statements() {
        List<String> found = new ArrayList<>();
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.fileName().endsWith(FILE_NAME_END)) {
                List<String> statements = new ArrayList<>();
                ScriptUtils.splitSqlScript(file.text(), ScriptUtils.DEFAULT_STATEMENT_SEPARATOR, statements);
                for (String statement : statements) {
                    String text = statement.strip();
                    if (text.startsWith(UPDATE)) {
                        found.add(text);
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
