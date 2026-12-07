// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.stereotype.Component;

/**
 * What an application does about the schema at startup: it only looks, it never changes anything. The schema is
 * up to date when every file has a history whose latest outcome is SUCCEEDED with the digest of the file, and the
 * history knows no version without a file ({@link SchemaHistory} judges it). Anything else stops the application, naming the
 * command that the operator runs ({@code ledger-cli migrate}; the server never holds the password of the DDL account, see
 * {@link SchemaMigrator}). An up-to-date schema is also probed for the tables that an upgrade made again
 * ({@link #REBUILT_TABLES}): their grants went with the old tables, so an account that was not granted again stops here
 * ({@code SCHEMA_TABLE_NOT_GRANTED}) instead of failing on its first read of them.
 */
@Component
public class SchemaVerifier {

    /** The tables that a schema file dropped and made again under the same name (V36: the release criteria). */
    static final List<String> REBUILT_TABLES = List.of("milestone_criterion");

    private final SchemaHistoryRepository repository;
    private final ResourcePatternResolver resolver;
    private final SchemaProperties properties;

    public SchemaVerifier(SchemaHistoryRepository repository, ResourcePatternResolver resolver,
            SchemaProperties properties) {
        this.repository = repository;
        this.resolver = resolver;
        this.properties = properties;
    }

    /**
     * @throws InfrastructureException one of the schema codes ({@code SCHEMA_*}) when the schema is not up to date
     */
    public void verify() {
        List<MigrationFile> files = MigrationFile.load(resolver, properties.location());
        MigrationFile.requireContiguous(files);
        try {
            if (!repository.tableExists()) {
                throw new InfrastructureException(InfrastructureCode.SCHEMA_HISTORY_MISSING, List.of());
            }
            SchemaHistory history = new SchemaHistory(repository.rows());
            history.requireFileForEveryVersion(files);
            for (MigrationFile file : files) {
                switch (history.verdictOf(file)) {
                    case INTACT -> {
                    }
                    case PENDING -> throw SchemaHistory.pending(file);
                    case FAILED_ONLY, LATEST_FAILED -> throw SchemaHistory.recordedFailed(file);
                    case DIGEST_CHANGED -> throw history.digestMismatch(file);
                }
            }
            for (String table : REBUILT_TABLES) {
                if (!repository.tableExists(table)) {
                    // a schema without the table (a test schema of other files) has nothing to probe
                    continue;
                }
                try {
                    repository.probeRead(table);
                } catch (DataAccessException refused) {
                    if (refused instanceof CannotGetJdbcConnectionException unreachable) {
                        throw unreachable;
                    }
                    throw new InfrastructureException(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED, List.of(table),
                            refused);
                }
            }
        } catch (CannotGetJdbcConnectionException e) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE, List.of(), e);
        }
    }
}
