// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Where this release upgrades a database from (docs/compatibility.md): within its major version from any release, across
 * major versions only from the last release of the previous major version. The database tells which release migrated it last
 * by its schema history alone: {@code minimumVersion} is the schema version of that last release, the highest schema version
 * of the previous major version, and that release marks the history when its {@code migrate} completes.
 *
 * <p>For 15.x the last release of 14.x is 14.2.2. It adds no schema version: 14.2.0, 14.2.1 and 14.2.2 leave the same schema,
 * V35. What tells them apart is the mark of the release line that 14.2.2 writes at the end of every complete {@code migrate}
 * and {@code setup} (also when it applied nothing): a SUCCEEDED row of V35 whose script is {@code release-line:14.2.2}
 * ({@link #markScript}) and whose digest is the digest of the V35 file, at the attempt after the last one of V35. The row
 * carries the digest of the file, so every reader that judges a version by its latest successful attempt still finds V35
 * intact; this release only reads the row and never writes or deletes one. A database is a start of this path when it is
 * beyond V35 (it was upgraded already) or at V35 with the mark. A database at V35 without the mark (14.2.0, 14.2.1, or a
 * 14.2.2 whose run stopped before the mark) or below V35 (12.x, 13.x, 14.0, 14.1), that holds ledger data, is refused before
 * anything is changed: the operator runs the {@code migrate} of 14.2.2 once and upgrades then.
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

    /** 15.x upgrades from 14.2.2, the last release of 14.x, whose schema version is V35 and which marks the history. */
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
     *         version, when the run goes beyond {@link #minimumVersion}, the database has a version applied, is not beyond the
     *         minimum, is not at it with the mark of {@link #minimumRelease}, and holds ledger data
     */
    public void require(SchemaHistory history, List<MigrationFile> files, BooleanSupplier holdsData) {
        if (!guards(files)) {
            return;
        }
        int applied = history.highestApplied();
        if (applied == 0 || startsHere(history, files) || !holdsData.getAsBoolean()) {
            return;
        }
        throw new InfrastructureException(InfrastructureCode.SCHEMA_UPGRADE_PATH,
                List.of(String.valueOf(applied), minimumRelease, String.valueOf(minimumVersion)));
    }

    /** The script of the mark that the {@code migrate} of {@link #minimumRelease} leaves: {@code release-line:} and the release. */
    public String markScript() {
        return "release-line:" + minimumRelease;
    }

    /**
     * Whether a database that a release has migrated is a start of this path: the one place that decides it. A database beyond
     * {@link #minimumVersion} was upgraded already; one at it is a start only with the mark of {@link #minimumRelease}, with
     * the digest of the file of that version.
     */
    private boolean startsHere(SchemaHistory history, List<MigrationFile> files) {
        int applied = history.highestApplied();
        if (applied != minimumVersion) {
            return applied > minimumVersion;
        }
        // the files of a checked run go beyond the minimum without a gap (MigrationFile.requireContiguous), so it has a file
        Sha256 digest = files.stream().filter(file -> file.version() == minimumVersion).map(MigrationFile::digest)
                .findFirst().orElseThrow();
        return history.attemptsOf(minimumVersion).stream().anyMatch(row -> row.outcome() == Outcome.SUCCEEDED
                && Objects.equals(markScript(), row.script()) && Objects.equals(digest, row.digest()));
    }
}
