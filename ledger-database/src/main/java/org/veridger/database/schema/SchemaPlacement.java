// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.SchemaPlacementRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Puts the tables of the ledger in the schema of the ledger before any schema file runs, as one transaction (principle 4.4): the
 * schema is made when it is missing, the tables that an installation of an earlier release keeps in {@code public} are moved
 * there, and the schema becomes the default schema of the database, so that the tools of the database system find the tables
 * without being told the schema. A failure takes all of it back: the tables stay where they were.
 *
 * <p>Only an installation that uses the default schema ({@link SchemaProperties#DEFAULT_NAME}) is moved: before 18.0 a missing
 * {@code ledger.schema.name} meant the default schema of the account ({@code public}), and the same missing setting means
 * {@code ledger} now. An installation that named its schema keeps its tables there.
 */
@Service
public class SchemaPlacement {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaPlacement.class);

    private final SchemaPlacementRepository repository;

    public SchemaPlacement(SchemaPlacementRepository repository) {
        this.repository = repository;
    }

    /**
     * Refuses an account that does not own the database before anything is changed: making the schema the default schema of the
     * database needs the owner.
     *
     * @throws InfrastructureException SCHEMA_DATABASE_NOT_OWNED, naming the account and the database
     */
    @Transactional(readOnly = true)
    public void requireDatabaseOwner() {
        if (!repository.ownsDatabase()) {
            SchemaPlacementRepository.Names names = repository.names();
            throw new InfrastructureException(InfrastructureCode.SCHEMA_DATABASE_NOT_OWNED,
                    List.of(names.account(), names.database()));
        }
    }

    /**
     * Makes the schema, moves the tables of an earlier installation from {@code public} into it and makes it the default schema of
     * the database. A ledger that stays in {@code public} (the schema already holds a ledger, or the installation named another
     * schema) and a default {@code search_path} of the database that is replaced are logged as warnings: the first is a second
     * ledger that nothing reads any more, the second changes what other users of the database see.
     *
     * @param schema       the schema of the ledger
     * @param ledgerTables the names of the tables of the ledger (those of the schema files and the history table)
     * @param acceptance   asked when the tables are in the schema, where the history can be read, and in the same transaction: when
     *                     it throws, the schema, the move and the default schema are all taken back
     */
    @Transactional
    public void place(String schema, Collection<String> ledgerTables, Runnable acceptance) {
        repository.lock();
        repository.name(schema);
        repository.createNamedSchema();
        if (repository.publicHasHistory()) {
            if (SchemaProperties.DEFAULT_NAME.equals(schema) && !repository.namedSchemaHasHistory()) {
                int moved = repository.movePublicTables(ledgerTables);
                LOG.info("moved {} tables of the ledger from the schema public to the schema {}", moved, schema);
            } else {
                LOG.warn("the schema public holds a ledger of its own (schema_history): its tables are left as they are, and only "
                        + "the schema {} is migrated and used", schema);
            }
        }
        repository.grantSchemaUsageToTableOwners();
        acceptance.run();
        repository.databaseDefaultSearchPath().filter(previous -> !Objects.equals(previous, schema)).ifPresent(previous ->
                LOG.warn("the default search_path of the database was {} and is now {}", previous, schema));
        repository.makeNamedSchemaTheDatabaseDefault();
    }
}
