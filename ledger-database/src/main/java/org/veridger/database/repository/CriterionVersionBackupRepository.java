// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Repository;
import org.veridger.database.driver.BackupConnections;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Reads the 12.x links of a release criterion to a version other than its own milestone from a copy of the ledger database
 * that the operator restored from a backup made before the upgrade to milestones (schema file V32). The copy is the complete
 * source: it holds every such link, also those that the 12.x admin console made without a history row.
 *
 * <p>A link of this kind, as the upgrade decision of the last 14.x release selects it: a row of {@code project_version_item}
 * of kind {@code criterion} that names a criterion and a version id with a name of its own project, where no name of that id
 * is the milestone name of the criterion. A version id with several names in one project stood for each of them, so such a
 * link is one entry per name. A link to a criterion or a version that the copy does not hold is not one.
 *
 * <p>The copy is read over one read-only connection of the registered driver ({@link BackupConnections}) with plain ANSI
 * statements; it is a second database, so the reads do not take part in a transaction of the ledger. The schema version of the
 * copy is read first: a copy whose schema is already past the upgrade has no such links left and is reported, not read.
 */
@Repository
public class CriterionVersionBackupRepository {

    /** The first schema version with links of versions to their items ({@code V16__project_version_items.sql}). */
    public static final int FIRST_LINKED_VERSION = 16;
    /** The schema version that turned versions into milestones and dropped the links ({@code V32__unify_milestones.sql}). */
    public static final int UPGRADE_VERSION = 32;

    /** Where the copy is and how to sign in (the password is used for the connection only and is never kept). */
    public record Access(String url, String account, char[] password, String schema) {

        /** Never prints the password, nor a password inside the URL. */
        @Override
        public String toString() {
            return "Access[url=" + RegisteredDriver.sanitize(url) + ", account=" + account + ", schema=" + schema
                    + ", password=<hidden>]";
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Access(String thatUrl, String thatAccount, char[] thatPassword, String thatSchema)
                    && Objects.equals(url, thatUrl) && Objects.equals(account, thatAccount)
                    && Arrays.equals(password, thatPassword) && Objects.equals(schema, thatSchema);
        }

        @Override
        public int hashCode() {
            return Objects.hash(url, account, schema);
        }
    }

    /** One link and one name of the version it names, as the copy holds them. */
    public record BackupLink(String projectId, String criterionId, String versionId, String versionName) {
    }

    /**
     * What the copy answered: its schema version (0 when it holds no ledger schema history) and its links; a copy whose schema
     * is at {@link #UPGRADE_VERSION} or later is {@code beforeUpgrade = false} and has no links read.
     */
    public record Read(int schemaVersion, boolean beforeUpgrade, List<BackupLink> links) {
    }

    private static final String LINKS = """
            SELECT DISTINCT pvi.project_id, pvi.item_id, pvi.version_id, pv.name FROM project_version_item pvi
            JOIN project_version pv ON pv.project_id = pvi.project_id AND pv.id = pvi.version_id
            WHERE pvi.item_kind = 'criterion' AND pvi.item_id IS NOT NULL AND pv.name IS NOT NULL
              AND EXISTS (SELECT 1 FROM project p WHERE p.id = pvi.project_id)
              AND EXISTS (SELECT 1 FROM milestone_criterion c WHERE c.project_id = pvi.project_id AND c.id = pvi.item_id)
              AND NOT EXISTS (
                SELECT 1 FROM project_version k
                JOIN milestone_criterion m ON m.project_id = k.project_id AND m.milestone_name = k.name
                WHERE k.project_id = pvi.project_id AND k.id = pvi.version_id AND m.id = pvi.item_id
              )
            """;
    private static final String ORDER = " ORDER BY pvi.project_id, pvi.item_id, pvi.version_id, pv.name";

    private final ObjectProvider<DriverLoader> loader;
    private final ObjectProvider<LedgerJdbcProperties> settings;

    public CriterionVersionBackupRepository(ObjectProvider<DriverLoader> loader,
            ObjectProvider<LedgerJdbcProperties> settings) {
        this.loader = loader;
        this.settings = settings;
    }

    /**
     * Reads the links of one project ({@code project}) or of all ({@code null}) from the copy.
     *
     * @throws InfrastructureException DRIVER_NOT_CONFIGURED when this program has no registered driver; the failures of
     *         {@link BackupConnections#read}
     */
    public Read read(Access access, String project) {
        DriverLoader drivers = loader.getIfAvailable();
        LedgerJdbcProperties jdbc = settings.getIfAvailable();
        if (drivers == null || jdbc == null) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED,
                    List.of("no registered driver to read the copy with"));
        }
        return BackupConnections.read(drivers, jdbc.driver(), access.url(), access.account(), access.password(),
                access.schema(), connection -> {
            int version = schemaVersion(connection);
            if (version >= UPGRADE_VERSION) {
                return new Read(version, false, List.of());
            }
            if (version < FIRST_LINKED_VERSION) {
                return new Read(version, true, List.of());
            }
            return new Read(version, true, links(connection, project));
        });
    }

    /** The highest schema version that the copy applied, or 0 when it has no schema history of the ledger. */
    private static int schemaVersion(Connection connection) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        String table = SchemaHistoryRepository.fold(metaData, "schema_history");
        String schema = connection.getSchema();
        try (ResultSet tables = metaData.getTables(connection.getCatalog(),
                SchemaHistoryRepository.exactPattern(metaData, schema),
                SchemaHistoryRepository.exactPattern(metaData, table), new String[] {"TABLE"})) {
            if (!tables.next()) {
                return 0;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT MAX(version) FROM schema_history WHERE outcome = 'SUCCEEDED'");
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static List<BackupLink> links(Connection connection, String project) throws SQLException {
        String sql = LINKS + (project == null ? "" : " AND pvi.project_id = ?") + ORDER;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (project != null) {
                statement.setString(1, project);
            }
            List<BackupLink> links = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    links.add(new BackupLink(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4)));
                }
            }
            return links;
        }
    }
}
