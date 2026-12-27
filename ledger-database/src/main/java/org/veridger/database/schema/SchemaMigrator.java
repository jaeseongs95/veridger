// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.DatabaseEncodingRepository.EncodingProbe;
import org.veridger.database.repository.MigrationDataCheckRepository;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * Applies the ANSI schema files {@code V{n}__*.sql} in order and records every attempt as a row of {@code schema_history}, in the
 * form that the three products share (the common migration applier, edition 2). It is the run of the operator's {@code migrate}
 * command; the applications only verify (see {@link SchemaVerifier}) and refuse to start on a schema that is not up to date,
 * naming {@code ledger-server-tool migrate}. The run itself opens no transaction: it loops over the files and calls the service
 * {@link SchemaFileApplier}, each of whose methods is one transaction (principle 4.4): one attempt of one file, the record of a
 * FAILED attempt, the history table itself.
 *
 * <ul>
 * <li>A version is applied once. Its attempt inserts its own row {@code (version, attempt)} as FAILED first and gives that one row
 *     the outcome SUCCEEDED last; the file's SHA-256 is recorded. If the file changes later, the run stops before it applies anything
 *     and adds no row (a changed file is no attempt).
 * <li>A file that fails is rolled back with the claim of its attempt and recorded as a FAILED row; migration stops. The next run
 *     retries that version as the next attempt and keeps the earlier rows: no row is updated but the own row of an attempt, none
 *     is deleted.
 * <li>Two runners that apply the same version at once claim the same {@code (version, attempt)}: the second waits for the first in
 *     the database and then gets the duplicate key. It reads the history once: the version SUCCEEDED with the digest of its
 *     file means the other runner did it, so it goes on; otherwise it stops with {@code SCHEMA_MIGRATION_FAILED} and the next run
 *     tries again. The runners themselves never wait, poll or retry.
 * <li>A file that moves rows from one shape into another has data checks
 *     ({@link org.veridger.database.repository.MigrationDataCheckRepository}). They run inside its attempt, right after the claim
 *     and a lock of the tables they read against writes of other transactions, and before the first statement of the file
 *     ({@link SchemaFileApplier}), so nothing is written between the checks and the file, and concurrent migration runs are serialized by the
 *     claim: a second runner checks the file only after the first has ended its attempt, and then gets the duplicate key. When a
 *     check finds rows the file would drop or orphan the run stops with {@code SCHEMA_DATA_CONFLICT}: the attempt is rolled back
 *     with its claim, nothing is changed and no row is added (a refused file is no attempt). Released files are never edited
 *     (their digest is recorded), so this is how a released file is kept from losing rows on data it was not written for.
 * <li>A database with ledger data that a release before the one this release upgrades from migrated last is refused before
 *     anything is changed
 *     ({@link UpgradePath}, {@code SCHEMA_UPGRADE_PATH}): the operator upgrades step by step. So is one whose upgrade to that
 *     release stopped before every test case had its number ({@code SCHEMA_UPGRADE_UNFINISHED}): the operator finishes it there.
 * <li>A ledger that holds a project attribute of a name that a pending file adds is refused before anything is changed
 *     ({@code SCHEMA_ATTRIBUTE_NAME_TAKEN}): the operator renames the attribute.
 * <li>Gaps, files applied out of order and files that are missing are refused. The encoding of the database has to be UTF-8, and
 *     the long text type of the files is the one {@link SqlBuilder} names (edition 4).
 * </ul>
 *
 * <p>Why the explicit command. The ledger migrates PostgreSQL, the one database it supports ({@link SqlBuilder}), by the command
 * {@code ledger-server-tool migrate} and not when the server starts, because the server never holds the
 * password of the DDL account: the schema is changed by the DDL account of the operator, the servers run on the application account
 * that can read and write the tables and cannot change them, so a server that is taken over cannot change the schema.
 *
 * <p>What the history says about a file is {@link SchemaHistory}, the same judgment the verifier uses. Failures are an
 * {@link InfrastructureException} with a {@code SCHEMA_*} code.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class SchemaMigrator {

    /** The name of a table that a schema file creates (the files name their tables without a schema). */
    private static final Pattern CREATED_TABLE = Pattern.compile(
            "\\bCREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([a-z_][a-z0-9_]*)", Pattern.CASE_INSENSITIVE);

    private final SchemaHistoryRepository repository;
    private final SchemaFileApplier applier;
    private final SchemaPlacement placement;
    private final ResourcePatternResolver resolver;
    private final SchemaProperties properties;
    private final Clock clock;
    private final SqlBuilder sqlBuilder;
    private final DatabaseEncodingRepository encodings;
    private final MigrationDataCheckRepository dataChecks;

    /**
     * Applies every pending version and returns the versions applied by this call (empty when up to date, and for a version that
     * another runner applied at the same time).
     *
     * @throws InfrastructureException one of the schema codes ({@code SCHEMA_*}) when the files and the history disagree,
     *         a file failed or the database cannot be reached
     */
    public List<Integer> migrate() {
        List<MigrationFile> files = MigrationFile.load(resolver, properties.location());
        MigrationFile.requireContiguous(files);
        try {
            // before any statement that changes the database, so a product that is not PostgreSQL is refused
            // (DATABASE_PRODUCT_UNSUPPORTED) before a schema or a table is made
            sqlBuilder.requirePostgreSql();
            requireUtf8Database();
            // an identifier must compare exactly (IdentifierComparison): asked before anything is made, so a new database is
            // refused before its first file and an existing one before any file
            IdentifierComparison.require(repository);
            // asked before anything is made: the schema becomes the default schema of the database, which only its owner can do
            placement.requireDatabaseOwner();
            // the data source of the application already names this schema for every connection (DriverDataSources); the tables
            // of an earlier installation in public are moved into it here, and the move is taken back when the database is not on
            // the upgrade path of this release
            place(files);
            ensureTable();
            List<Integer> applied = new ArrayList<>();
            for (MigrationFile file : files) {
                SchemaHistory history = new SchemaHistory(repository.rows());
                history.requireFileForEveryVersion(files);
                if (settle(history, file)) {
                    continue;
                }
                if (apply(file, history.nextAttemptOf(file.version()))) {
                    applied.add(file.version());
                }
            }
            LOG.info("schema migration finished: applied={} total={}", applied, files.size());
            return applied;
        } catch (CannotGetJdbcConnectionException e) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE, List.of(), e);
        }
    }

    /**
     * Proves that the database stores UTF-8 before anything is changed: the probe text goes through the probe query and has to
     * come back whole ({@link DatabaseEncoding#requireUtf8}). The query is the builder's ({@link SqlBuilder}); no name of a
     * character set is compared here. A probe query that fails with a data exception is refused as well
     * ({@link DatabaseEncoding#probeFailure}).
     */
    private void requireUtf8Database() {
        try {
            EncodingProbe probe = encodings.encodingProbe();
            DatabaseEncoding.requireUtf8(probe.length(), probe.value());
        } catch (DataAccessException e) {
            // a data exception (SQLSTATE class 22) of a probe query is the database saying that it cannot store the text: refused as
            // an encoding problem; any other failure is thrown as it is
            throw DatabaseEncoding.probeFailure(e);
        }
    }

    /**
     * The database is on the upgrade path of this release ({@link UpgradePath#CURRENT}). It is asked inside the transaction of the
     * placement: only there can the connection read the history of a database whose tables were in {@code public}, and a refusal
     * takes the placement back, so a refused database is not changed at all. No history table is a new installation. A database
     * at the start of the path is refused as well while the release that made it has not given every test case its number: this
     * release has no way to finish that.
     */
    private void requireUpgradePath(List<MigrationFile> files) {
        if (!UpgradePath.CURRENT.guards(files) || !repository.tableExists()) {
            return;
        }
        SchemaHistory history = new SchemaHistory(repository.rows());
        UpgradePath.CURRENT.require(history, files, repository::holdsProject);
        if (history.highestApplied() == UpgradePath.CURRENT.minimumVersion()) {
            long unnumbered = repository.unnumberedTestCases();
            if (unnumbered > 0) {
                throw new InfrastructureException(InfrastructureCode.SCHEMA_UPGRADE_UNFINISHED,
                        List.of(String.valueOf(unnumbered), UpgradePath.CURRENT.minimumRelease()));
            }
        }
    }

    /**
     * No pending schema file adds a project attribute whose name an attribute of the ledger holds already
     * ({@link MigrationDataCheckRepository#takenAttributeNames}). It is asked with the upgrade path, before any file, so a ledger
     * that is refused is not changed. A ledger below the start of the upgrade path holds no project (else it is refused there)
     * and may not have the table of the definitions yet.
     *
     * @throws InfrastructureException SCHEMA_ATTRIBUTE_NAME_TAKEN, naming the attributes
     */
    private void requireFreeAttributeNames(List<MigrationFile> files) {
        if (!repository.tableExists()) {
            return;
        }
        SchemaHistory history = new SchemaHistory(repository.rows());
        if (history.highestApplied() < UpgradePath.CURRENT.minimumVersion()) {
            return;
        }
        List<String> pending = files.stream().filter(file -> {
            SchemaHistory.Verdict verdict = history.verdictOf(file);
            return verdict == SchemaHistory.Verdict.PENDING || verdict == SchemaHistory.Verdict.FAILED_ONLY;
        }).map(MigrationFile::fileName).toList();
        List<String> taken = dataChecks.takenAttributeNames(pending);
        if (!taken.isEmpty()) {
            throw new InfrastructureException(InfrastructureCode.SCHEMA_ATTRIBUTE_NAME_TAKEN, List.of(String.join(", ", taken)));
        }
    }

    /** The tables of the ledger: those the schema files create and the history table. */
    static Set<String> ledgerTables(List<MigrationFile> files) {
        Set<String> tables = new TreeSet<>();
        tables.add(SchemaHistoryRepository.HISTORY_TABLE);
        for (MigrationFile file : files) {
            Matcher created = CREATED_TABLE.matcher(file.text());
            while (created.find()) {
                tables.add(created.group(1).toLowerCase(Locale.ROOT));
            }
        }
        return tables;
    }

    /**
     * Places the tables in the schema ({@link SchemaPlacement#place}). A failure while the schema exists has one of two reasons that
     * this runner cannot tell apart: another session made the schema at the same time, or the schema was there and the move of the
     * tables failed. So the placement runs once more: in the first case it finds the schema and ends, in the second it fails again
     * and that failure is thrown with the first one attached. When the schema is not there, the failure is thrown as it is.
     */
    private void place(List<MigrationFile> files) {
        Set<String> tables = ledgerTables(files);
        Runnable acceptance = () -> {
            requireUpgradePath(files);
            requireFreeAttributeNames(files);
        };
        try {
            placement.place(properties.name(), tables, acceptance);
        } catch (DataAccessException e) {
            if (!repository.schemaExists(properties.name())) {
                throw e;
            }
            LOG.warn("the placement of the tables in the schema {} failed although the schema exists; it is tried once more",
                    properties.name(), e);
            try {
                placement.place(properties.name(), tables, acceptance);
            } catch (DataAccessException again) {
                again.addSuppressed(e);
                throw again;
            }
        }
    }

    /** The history table in the form of this release, before the first attempt claims a row of it. */
    private void ensureTable() {
        createMissingTable();
        dropOutcomeCheck();
    }

    /**
     * The check of the outcome that an earlier release made is dropped here and not in a schema file: the runners claim their
     * attempts in this table, so a file that altered it would do so inside an attempt, and two runners would wait for each other.
     * When the statement fails the check is looked for once: gone means that another runner dropped it.
     */
    private void dropOutcomeCheck() {
        if (!repository.hasOutcomeCheck()) {
            return;
        }
        try {
            applier.dropOutcomeCheck();
        } catch (DataAccessException | TransactionException e) {
            if (repository.hasOutcomeCheck()) {
                throw e;
            }
            LOG.info("the check of schema_history was dropped by another migration process at the same time", e);
        }
    }

    /** The same as for the schema: when the creation fails the table is looked for once; found means go on, else the failure. */
    private void createMissingTable() {
        if (repository.tableExists()) {
            return;
        }
        try {
            applier.createHistory();
        } catch (DataAccessException | TransactionException e) {
            if (!repository.tableExists()) {
                throw new InfrastructureException(InfrastructureCode.SCHEMA_HISTORY_NOT_CREATED, List.of(), e);
            }
            LOG.info("schema_history was created by another migration process at the same time", e);
        }
    }

    /**
     * Looks at the history of one version. Returns true when it is applied and intact; false when it must be
     * applied (never succeeded, or only failed attempts so far); throws when it must stop. A changed file stops the run and
     * records nothing.
     */
    private boolean settle(SchemaHistory history, MigrationFile file) {
        return switch (history.verdictOf(file)) {
            case PENDING, FAILED_ONLY -> {
                history.requireNothingLaterApplied(file);
                yield false;
            }
            case DIGEST_CHANGED -> throw history.digestMismatch(file);
            case LATEST_FAILED -> throw SchemaHistory.recordedFailed(file);
            case INTACT -> true;
        };
    }

    /**
     * Has the service run one attempt of one file, claim, data checks and SUCCEEDED row included (one transaction); true when
     * applied by this call. A failure rolls the transaction back; the FAILED row is then written in one of its own. A data check
     * that refuses the file throws {@code SCHEMA_DATA_CONFLICT}, which is not caught here: its attempt was rolled back with the
     * claim and is not recorded.
     */
    private boolean apply(MigrationFile file, int attempt) {
        try {
            applier.apply(file, attempt, now());
            LOG.info("applied V{} {} (attempt {})", file.version(), file.fileName(), attempt);
            return true;
        } catch (DataAccessException | TransactionException e) {
            requireAppliedByAnother(file, attempt, e);
            return false;
        }
    }

    /**
     * The attempt did not end. The history is read once. The duplicate key of the claim means that another runner has this
     * attempt: when it is the same version with the digest of this file, SUCCEEDED, it is applied and this runner goes on. Otherwise,
     * the attempt is recorded as FAILED unless its row is there already (the row of the runner that has the attempt) and the
     * failure is thrown; the next run tries again.
     *
     * <p>Catching the duplicate key here is not what principle 4.4 forbids: this is the migration runner, not a use case, the catch
     * is outside the transaction of the attempt (which is rolled back), and it only reads the history once and then skips or stops,
     * as the common format (edition 2, section 3) prescribes.
     */
    private void requireAppliedByAnother(MigrationFile file, int attempt, RuntimeException cause) {
        InfrastructureException failure = new InfrastructureException(InfrastructureCode.SCHEMA_MIGRATION_FAILED,
                List.of(String.valueOf(file.version()), file.fileName()), cause);
        try {
            SchemaHistory now = new SchemaHistory(repository.rows());
            if (cause instanceof DuplicateKeyException && now.isAppliedWithDigestOf(file)) {
                LOG.info("V{} was applied by another migration process", file.version(), cause);
                return;
            }
            if (now.attemptsOf(file.version()).stream().noneMatch(row -> row.attempt() == attempt)) {
                applier.recordFailure(file, attempt, now());
            }
        } catch (DataAccessException | TransactionException recording) {
            // the history cannot be read or written either: the failure of the file is still what the caller must learn,
            // so it stays the cause, and the failure of recording it is attached, not thrown in its place
            failure.addSuppressed(recording);
        }
        throw failure;
    }

    /** Now, to the microsecond (what the column holds). */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
