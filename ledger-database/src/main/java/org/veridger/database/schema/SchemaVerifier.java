// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import java.util.Set;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.stereotype.Component;

/**
 * What an application does about the schema at startup: it only looks, it never changes anything. The schema is
 * up to date when every file has a history whose latest outcome is SUCCEEDED with the digest of the file, and the
 * history knows no version without a file ({@link SchemaHistory} judges it). Anything else stops the application, naming the
 * command that the operator runs ({@code ledger-cli migrate}; the server never holds the password of the DDL account, see
 * {@link SchemaMigrator}), or the step that only the operator can do:
 * <ul>
 * <li>A configured schema ({@link SchemaProperties#name()}) that is there but that the account of the connection may not use
 * stops with {@code SCHEMA_NOT_USABLE}, naming the account and the schema: the connection is then in no schema (or in another
 * one), so the history is neither looked for elsewhere nor read without its schema. Running
 * {@code ledger-cli migrate --app-account=<account>} grants usage on the schema together with the table rights.</li>
 * <li>An up-to-date schema is also read, without a row, for every table that the grant template gives the account
 * ({@link GrantTemplate#tables()}, the one list of those tables): a table that the account was not granted (a table that an
 * upgrade made again lost its grants with the old one, a table that an upgrade added has none until the grants are applied
 * again) stops here ({@code SCHEMA_TABLE_NOT_GRANTED}) instead of failing on its first read.</li>
 * </ul>
 */
@Component
public class SchemaVerifier {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaVerifier.class);

    private final SchemaHistoryRepository repository;
    private final ResourcePatternResolver resolver;
    private final SchemaProperties properties;
    private final List<String> grantedTables;

    @Autowired
    public SchemaVerifier(SchemaHistoryRepository repository, ResourcePatternResolver resolver,
            SchemaProperties properties) {
        this(repository, resolver, properties, GrantTemplate.packaged());
    }

    SchemaVerifier(SchemaHistoryRepository repository, ResourcePatternResolver resolver, SchemaProperties properties,
            GrantTemplate grants) {
        this.repository = repository;
        this.resolver = resolver;
        this.properties = properties;
        this.grantedTables = grants.tables();
    }

    /**
     * @throws InfrastructureException one of the schema codes ({@code SCHEMA_*}) when the schema is not up to date
     */
    public void verify() {
        List<MigrationFile> files = MigrationFile.load(resolver, properties.location());
        MigrationFile.requireContiguous(files);
        try {
            requireUsableSchema();
            if (!repository.tableExists()) {
                throw new InfrastructureException(InfrastructureCode.SCHEMA_HISTORY_MISSING, List.of());
            }
            // the history is a table of the template too: a refused read of it names it, as for any other table
            requireReadable(SchemaHistoryRepository.HISTORY_TABLE);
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
            requireGrantedTables();
            IdentifierComparison.require(repository);
        } catch (CannotGetJdbcConnectionException e) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE, List.of(), e);
        }
    }

    /**
     * A configured schema must be the schema the connection is in. When it is not, the schema is either missing (nothing was
     * migrated: the history is missing) or there and refused to the account (the operator's step).
     */
    private void requireUsableSchema() {
        String configured = properties.name();
        SchemaHistoryRepository.Session session = repository.session();
        if (configured.equalsIgnoreCase(session.schema())) {
            return;
        }
        if (!repository.schemaExists(configured)) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_HISTORY_MISSING, List.of());
        }
        throw new InfrastructureException(InfrastructureCode.SCHEMA_NOT_USABLE,
                List.of(session.account(), configured));
    }

    /**
     * Reads every other table of the grant template that the schema holds (the history was read already): all of them in one
     * statement, as each one is a round trip to the database, and one by one only when that is refused, to name the table.
     */
    private void requireGrantedTables() {
        Set<String> present = repository.tableNames();
        // a schema without the table (a test schema of other files) has nothing to read
        List<String> tables = grantedTables.stream()
                .filter(table -> present.contains(table) && !SchemaHistoryRepository.HISTORY_TABLE.equals(table)).toList();
        if (tables.isEmpty()) {
            return;
        }
        try {
            repository.probeReads(tables);
        } catch (CannotGetJdbcConnectionException unreachable) {
            throw unreachable;
        } catch (DataAccessException refused) {
            LOG.debug("the tables cannot be read together, so each one is read alone", refused);
            tables.forEach(this::requireReadable);
        }
    }

    /** Reads no row of the table; a refused read names the table, a lost connection is the unreachable database. */
    private void requireReadable(String table) {
        try {
            repository.probeRead(table);
        } catch (DataAccessException refused) {
            if (refused instanceof CannotGetJdbcConnectionException unreachable) {
                throw unreachable;
            }
            throw new InfrastructureException(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED, List.of(table), refused);
        }
    }
}
