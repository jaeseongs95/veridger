// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import java.util.function.BooleanSupplier;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Where this release upgrades a database from (docs/compatibility.md): within its major version from any release, across
 * major versions only from the last release of the previous major version. The database tells which release migrated it last
 * by its schema history alone: {@code minimumVersion} is the schema version of that last release, the highest schema version
 * of the previous major version.
 *
 * <p>For 15.x the last release of 14.x is 14.2.2. It adds no schema version: 14.2.0, 14.2.1 and 14.2.2 leave the same schema,
 * V35, which 14.2.0 introduced, and every schema version up to V35 is applied by the same files in every release (a released
 * file is never changed, its digest is recorded). So V35 applied is the mark that a 14.2 release migrated the database
 * last, and nothing in the database tells 14.2.0 from 14.2.2: a database left by either is the same database, and 15.x
 * applies its files to it in the same way. A database whose highest applied version is lower (12.x, 13.x, 14.0, 14.1, or a
 * 14.2 upgrade that stopped before V35) and that holds ledger data is refused before anything is changed, and the operator
 * upgrades step by step.
 *
 * <p>Ledger data is a project: every record of the ledger belongs to one. A database below the minimum without a project has
 * nothing that the upgrade could carry wrongly, and it cannot be told from a new installation that is being migrated: a second
 * {@code migrate} that starts while the first one is still applying the early versions of an empty database sees the same
 * history. Both are migrated like a new installation (the files are the same files a new installation runs, in the same order).
 *
 * <p>The check is made only when the files of the run go beyond {@code minimumVersion}: a run of the files of an earlier
 * release (a test of an upgrade that an earlier release made) applies nothing of this major version and is not refused. A
 * database that no release migrated (no history, or no version applied yet) is a new installation and is not refused either.
 *
 * <p>When the next major version is prepared, {@link #CURRENT} becomes the highest schema version and the version of the last
 * release of this major version (the rule of AGENTS.md).
 */
public record UpgradePath(int minimumVersion, String minimumRelease) {

    /** 15.x upgrades from 14.2.2, the last release of 14.x, whose schema version is V35. */
    public static final UpgradePath CURRENT = new UpgradePath(35, "14.2.2");

    public UpgradePath {
        if (minimumVersion < 1 || minimumRelease == null || minimumRelease.isBlank()) {
            throw new IllegalArgumentException("an upgrade path needs a schema version and a release");
        }
    }

    /**
     * Whether the run goes beyond {@link #minimumVersion}: only such a run is checked, so the files of an earlier release
     * migrate as they did, and a run that is not checked does not read the history for it.
     *
     * @param files the schema files of the run, in the order of their versions
     */
    public boolean guards(List<MigrationFile> files) {
        return !files.isEmpty() && files.getLast().version() > minimumVersion;
    }

    /**
     * Passes when the run may apply its files to the database whose history this is.
     *
     * @param files     the schema files of the run, in the order of their versions (as {@link MigrationFile#load} reads them)
     * @param holdsData whether the database holds ledger data (a project); asked only for a database below the minimum
     * @throws InfrastructureException {@code SCHEMA_UPGRADE_PATH} with the highest applied version, the release and its schema
     *         version, when the run goes beyond {@link #minimumVersion} and the database has a version applied but none as
     *         high, and holds ledger data
     */
    public void require(SchemaHistory history, List<MigrationFile> files, BooleanSupplier holdsData) {
        if (!guards(files)) {
            return;
        }
        int applied = history.highestApplied();
        if (applied == 0 || startsHere(history) || !holdsData.getAsBoolean()) {
            return;
        }
        throw new InfrastructureException(InfrastructureCode.SCHEMA_UPGRADE_PATH,
                List.of(String.valueOf(applied), minimumRelease, String.valueOf(minimumVersion)));
    }

    /**
     * Whether a database that a release has migrated is a start of this path: the one place that decides it. Now its schema is
     * that of the last release of the previous major version or later; a mark that only that release leaves is checked here
     * too when it exists, and the refusal of {@link #require} stays the same.
     */
    private boolean startsHere(SchemaHistory history) {
        return history.highestApplied() >= minimumVersion;
    }
}
