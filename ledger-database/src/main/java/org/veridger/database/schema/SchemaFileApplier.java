// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.veridger.database.repository.CriterionVersionLinkRepository;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.MigrationDataCheckRepository.Conflict;
import org.veridger.database.repository.ProjectVersionIdRepair;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The use case "apply one schema file": one attempt is one transaction (principle 4.4). Its first statement inserts the row of
 * its own {@code (version, attempt)} as FAILED, the claim of the attempt; then come the data checks of the file
 * ({@link MigrationDataCheckRepository}, most files have none), then the statements of the file; its last statement turns that one
 * row to SUCCEEDED. So a file that fails leaves neither a half-built schema (on a DBMS with transactional DDL) nor a SUCCEEDED
 * row, and a second runner that claims the same attempt waits in the database for the first one and then gets the duplicate key,
 * which is how it learns that the attempt is taken.
 *
 * <p>Before its checks the attempt locks the tables they read against writes of other transactions
 * ({@link MigrationDataCheckRepository#lockTablesOf}); the lock lasts until the attempt ends. So what the checks read is what the
 * file reads: a row that another transaction writes waits for the attempt, and one written before the lock is committed before the
 * checks run and is counted by them. Between the lock and the checks come what the operator decided for the rows that need a
 * choice ({@link CriterionVersionLinkRepository}, on the rows as they were stored) and then the repairs of the data that the file
 * would otherwise not carry and that can be repaired without a choice ({@link ProjectVersionIdRepair}); both are undone with the
 * attempt when a check refuses the file.
 *
 * <p>The data checks come after the claim on purpose: concurrent migration runs are serialized by the claim, so the checks of a
 * second runner only read the tables of the file once the first runner has ended its attempt, and never while that runner is in
 * the middle of the file and holds some of those tables (a check that waited there could hold another table the file still has
 * to change, and the two runners would wait for each other). A check that finds rows the file would drop or orphan throws
 * {@code SCHEMA_DATA_CONFLICT} before any statement of the file has run; the transaction is rolled back with the claim, so a
 * refused file changes nothing and leaves no row.
 *
 * <p>The loop over the files, the judgement of the history and the recording of a failure belong to the caller
 * ({@link SchemaMigrator}), which calls this service once per file; the container makes the service a proxy of its class, so a
 * call from outside goes through the transaction and a call from inside this class would not (there is none).
 */
@Service
public class SchemaFileApplier {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaFileApplier.class);

    private final DataSource dataSource;
    private final SchemaHistoryRepository history;
    private final MigrationDataCheckRepository dataChecks;
    private final ProjectVersionIdRepair versionIds;
    private final CriterionVersionLinkRepository versionLinks;

    public SchemaFileApplier(DataSource dataSource, SchemaHistoryRepository history, MigrationDataCheckRepository dataChecks,
            ProjectVersionIdRepair versionIds, CriterionVersionLinkRepository versionLinks) {
        this.dataSource = dataSource;
        this.history = history;
        this.dataChecks = dataChecks;
        this.versionIds = versionIds;
        this.versionLinks = versionLinks;
    }

    /**
     * Claims the attempt, locks the tables of its data checks, settles the decision of the operator and repairs the version ids
     * (V32), runs the checks and then the file, and turns the claim to
     * SUCCEEDED, in one transaction. The lock, the checks and the populator get their connection from Spring's {@code DataSourceUtils}, so they run on the connection of the
     * transaction, like the history statements. The file is applied with {@code longTextType} in place of
     * {@value SqlBuilder#LONG_TEXT_PLACEHOLDER}: a plain text replacement made before the file runs (the digest is of the file, so
     * it does not depend on the type).
     *
     * @param attempt   the number of this attempt of the version (1 for the first, then one more than the highest recorded)
     * @param appliedAt the time of the row (and of the history rows of the decision)
     * @param decision  what the operator decided for the links of release criteria to another version (V32 only)
     * @throws InfrastructureException SCHEMA_DATA_CONFLICT when a data check of the file finds rows; the transaction is rolled
     *         back, claim included
     * @throws org.springframework.dao.DataAccessException when a statement fails, or when the key of the attempt is taken by
     *         another runner (a {@code DuplicateKeyException}); the transaction is rolled back
     */
    @Transactional
    public void apply(MigrationFile file, int attempt, Instant appliedAt, String longTextType, Decision decision) {
        history.append(new Row(file.version(), attempt, file.fileName(), file.digest(), appliedAt, Outcome.FAILED));
        dataChecks.lockTablesOf(file.fileName());
        versionLinks.settleBefore(file.fileName(), decision, appliedAt);
        versionIds.repairBefore(file.fileName());
        requireNoDataConflict(file);
        String sql = file.text().replace(SqlBuilder.LONG_TEXT_PLACEHOLDER, longTextType);
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(false, false, "UTF-8",
                new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        DatabasePopulatorUtils.execute(populator, dataSource);
        history.succeed(file.version(), attempt);
    }

    /**
     * Marks that this release completed the migration ({@link ReleaseLine}), in one transaction that first reads the history again
     * and confirms that every file is applied with its digest and no later attempt failed; a history that holds the mark is left as
     * it is. Nothing is marked for a set of files that does not end at the last version of this release.
     *
     * @return whether this call added the mark
     * @throws org.springframework.dao.DuplicateKeyException when another runner marked it at the same time (the caller reads the
     *         history again)
     */
    @Transactional
    public boolean markReleaseLine(List<MigrationFile> files, Instant at) {
        MigrationFile last = files.getLast();
        if (last.version() != ReleaseLine.VERSION) {
            return false;
        }
        SchemaHistory now = new SchemaHistory(history.rows());
        if (ReleaseLine.isMarked(now.rows())) {
            return false;
        }
        for (MigrationFile file : files) {
            if (now.verdictOf(file) != SchemaHistory.Verdict.INTACT) {
                throw new IllegalStateException("V" + file.version() + " is not applied: the release line is not marked");
            }
        }
        history.append(ReleaseLine.markOf(now, last, at));
        LOG.info("marked the schema as migrated by release {}", ReleaseLine.LINE);
        return true;
    }

    /**
     * Runs the data checks of the file and refuses it when one of them finds rows that the file would drop or orphan. The checks
     * only read; a refusal is thrown before any statement of the file, so the rollback of the attempt leaves everything as it was.
     */
    private void requireNoDataConflict(MigrationFile file) {
        List<Conflict> conflicts = dataChecks.conflictsBefore(file.fileName());
        if (conflicts.isEmpty()) {
            return;
        }
        String checks = String.join(", ", conflicts.stream().map(c -> c.check() + "=" + c.rows()).toList());
        long rows = conflicts.stream().mapToLong(Conflict::rows).sum();
        LOG.warn("V{} {} not applied: data checks found rows it would drop or orphan: {}", file.version(), file.fileName(),
                checks);
        throw new InfrastructureException(InfrastructureCode.SCHEMA_DATA_CONFLICT,
                List.of(String.valueOf(file.version()), file.fileName(), checks, String.valueOf(rows)));
    }
}
