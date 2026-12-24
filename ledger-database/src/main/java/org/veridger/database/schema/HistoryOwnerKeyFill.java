// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The rule that fills {@code history.owner_key} of rows that were written without it, in one place: the fill statements of the
 * schema file that adds the column ({@code V28__history_owner_key.sql}). The migration runs them on the rows that exist when the
 * column is added; the import of an older ledger runs the same statements on the rows it has copied, so a database that was
 * imported has the owners that a database migrated from 2.0 has (a row whose owner is certain stores it, the others stay NULL and
 * are read by the rule of the key). The statements are read from the file, never copied, so the two cannot differ. The file is
 * found by the end of its name, so a renumbering of the schema files does not break this class. A fill statement is a statement
 * of the file that has the guard {@code owner_key IS NULL}, which every one of them has because it fills only the rows without an owner.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HistoryOwnerKeyFill {

    private static final String FILE_NAME_END = "__history_owner_key.sql";
    private static final String GUARD = "owner_key IS NULL";

    /**
     * The fill statements of the schema file, in the order of the file, without the final separator and without comments; every
     * statement fills the rows that have no owner yet and sets one only when the owner is certain.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when the file is not among the schema files or has no fill statement
     *         (a schema file that is missing or changed in shape is a defect of the build, never an empty fill)
     */
    public static List<String> statements() {
        return statementsOf(MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION));
    }

    /**
     * The fill statements of the file among {@code files} that adds the column, as {@link #statements()} reads them from the schema
     * files of the build.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when none of the files is that file, or it has no fill statement
     */
    public static List<String> statementsOf(List<MigrationFile> files) {
        return statementsOf(files, FILE_NAME_END, GUARD);
    }

    static List<String> statementsOf(List<MigrationFile> files, String fileNameEnd, String guard) {
        List<String> found = new ArrayList<>();
        for (MigrationFile file : files) {
            if (file.fileName().endsWith(fileNameEnd)) {
                for (String statement : SqlScriptSplitter.split(file.text())) {
                    if (statement.contains(guard)) {
                        found.add(statement);
                    }
                }
            }
        }
        if (found.isEmpty()) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_FILES_UNREADABLE,
                    List.of(SchemaProperties.DEFAULT_LOCATION + "V*" + fileNameEnd));
        }
        return List.copyOf(found);
    }
}
