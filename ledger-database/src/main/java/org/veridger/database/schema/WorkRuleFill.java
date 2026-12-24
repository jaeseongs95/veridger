// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.domain.error.InfrastructureException;

/**
 * The backfill statements that create the namespace row, PROJECT work rule set, and initial rev-0 head for every
 * existing project, extracted directly from the schema migration whose name ends with {@code __work_rules.sql} using
 * the {@code wrf_src} source-alias guard. Both the migration and the data importer execute the exact same SQL
 * statements without copying or hardcoding a migration number.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorkRuleFill {

    private static final String FILE_NAME_END = "__work_rules.sql";
    private static final String GUARD = "wrf_src";

    /**
     * The backfill statements from the packaged {@code *__work_rules.sql} migration, in file order.
     *
     * @throws InfrastructureException SCHEMA_FILES_UNREADABLE when the file is missing or contains no guarded statement
     */
    public static List<String> statements() {
        return statementsOf(MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION));
    }

    /** Extracts the guarded work-rule backfill statements from {@code files}. */
    public static List<String> statementsOf(List<MigrationFile> files) {
        return HistoryOwnerKeyFill.statementsOf(files, FILE_NAME_END, GUARD);
    }
}
