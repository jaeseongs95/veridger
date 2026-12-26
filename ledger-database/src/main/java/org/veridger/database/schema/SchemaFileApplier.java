// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.database.repository.HistoryMilestoneFillRepository;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.MigrationDataCheckRepository.Conflict;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestTagFillRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a migration writes, one transaction per method: the attempt to apply one schema file ({@link #apply}), the record of an
 * attempt that failed, and the history table itself.
 *
 * <p>One attempt is one transaction (principle 4.4). Its first statement inserts the row of
 * its own {@code (version, attempt)} as FAILED, the claim of the attempt; then come the data checks of the file
 * ({@link MigrationDataCheckRepository}, most files have none), then the statements of the file; its last statement gives that one
 * row the outcome SUCCEEDED. The DDL of PostgreSQL is transactional, so a file that fails leaves neither a half-built schema nor a
 * SUCCEEDED row. A second runner that claims the same attempt waits in the database for the first one and then gets the duplicate
 * key, which is how it learns that the attempt is taken.
 *
 * <p>Before its checks the attempt locks the tables they read against writes of other transactions
 * ({@link MigrationDataCheckRepository#lockTablesOf}); the lock lasts until the attempt ends. So what the checks read is what the
 * file reads: a row that another transaction writes waits for the attempt, and one written before the lock is committed before the
 * checks run and is counted by them.
 *
 * <p>The data checks come after the claim on purpose: concurrent migration runs are serialized by the claim, so the checks of a
 * second runner only read the tables of the file once the first runner has ended its attempt, and never while that runner is in
 * the middle of the file and holds some of those tables (a check that waited there could hold another table the file still has
 * to change, and the two runners would wait for each other). A check that finds rows the file would drop or orphan throws
 * {@code SCHEMA_DATA_CONFLICT} before any statement of the file has run; the transaction is rolled back with the claim, so a
 * refused file changes nothing and leaves no row.
 *
 * <p>The loop over the files and the judgment of the history belong to the caller ({@link SchemaMigrator}); the container makes the service a proxy of its class, so a
 * call from outside goes through the transaction and a call from inside this class would not (there is none).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SchemaFileApplier {

    private final DataSource dataSource;
    private final SchemaHistoryRepository history;
    private final MigrationDataCheckRepository dataChecks;
    private final HistoryMilestoneFillRepository historyMilestones;
    private final TestTagFillRepository testTags;

    /**
     * Claims the attempt, locks the tables of its data checks, runs the checks, the file and the steps that belong to it
     * ({@link HistoryMilestoneFillRepository#fillAfter}; {@link TestTagFillRepository}, which reads before the file what it writes
     * after it; nothing for most files), and turns the claim to SUCCEEDED, in one transaction. The lock, the checks, the
     * populator and the steps get their connection from Spring's {@code DataSourceUtils}, so they run on the connection of the
     * transaction, like the history statements. The file is applied with {@link SqlBuilder#LONG_TEXT_TYPE} in place of
     * {@value SqlBuilder#LONG_TEXT_PLACEHOLDER}: a plain text replacement made before the file runs (the digest is of the file, so
     * it does not depend on the type).
     *
     * @param attempt   the number of this attempt of the version (1 for the first, then one more than the highest recorded)
     * @param appliedAt the time of the row
     * @throws InfrastructureException SCHEMA_DATA_CONFLICT when a data check of the file finds rows; the transaction is rolled
     *         back, claim included
     * @throws org.springframework.dao.DataAccessException when a statement fails, or when the key of the attempt is taken by
     *         another runner (a {@code DuplicateKeyException}); the transaction is rolled back
     */
    @Transactional
    public void apply(MigrationFile file, int attempt, Instant appliedAt) {
        history.append(new Row(file.version(), attempt, file.fileName(), file.digest(), appliedAt, Outcome.FAILED));
        dataChecks.lockTablesOf(file.fileName());
        requireNoDataConflict(file);
        TestTagFillRepository.Names tagNames = testTags.readBefore(file.fileName());
        String sql = file.text().replace(SqlBuilder.LONG_TEXT_PLACEHOLDER, SqlBuilder.LONG_TEXT_TYPE);
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(false, false, "UTF-8",
                new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        DatabasePopulatorUtils.execute(populator, dataSource);
        historyMilestones.fillAfter(file.fileName());
        testTags.writeAfter(tagNames, appliedAt);
        history.succeed(file.version(), attempt);
    }

    /** Makes the history table. */
    @Transactional
    public void createHistory() {
        history.createTable();
    }

    /** Drops the check of the outcome that an earlier release made; its own transaction and never part of an attempt. */
    @Transactional
    public void dropOutcomeCheck() {
        history.dropOutcomeCheck();
    }

    /** Records an attempt that failed, after its own transaction was rolled back. */
    @Transactional
    public void recordFailure(MigrationFile file, int attempt, Instant appliedAt) {
        history.append(new Row(file.version(), attempt, file.fileName(), file.digest(), appliedAt, Outcome.FAILED));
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
