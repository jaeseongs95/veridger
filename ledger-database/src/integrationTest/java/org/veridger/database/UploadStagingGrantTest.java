// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * ATA-016: what the application account of the tests may do with the attachment tables, in one case: it reads and inserts
 * {@code attachment}, {@code attachment_file} and {@code attachment_storage} and cannot change, delete or truncate them, and it
 * reads, inserts, changes and deletes {@code upload_staging}. The statement lists of {@code DmlAccountTest} hold the same
 * statements one by one; this case adds the read of {@code upload_staging} and puts the whole row of the catalogue in one place.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class UploadStagingGrantTest {

    /** PostgreSQL SQLState 42501: insufficient privilege. */
    private static final String PERMISSION_DENIED = "42501";
    private static final String BUNDLE = "11111111-1111-1111-1111-111111111111";
    private static final String UPLOAD = "22222222-2222-2222-2222-222222222222";

    private static void run(DataSource app, String sql) throws SQLException {
        try (Connection c = app.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static long count(DataSource app, String table) throws SQLException {
        try (Connection c = app.getConnection(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void refused(DataSource app, String sql) {
        assertThatThrownBy(() -> run(app, sql)).as(sql).isInstanceOfSatisfying(SQLException.class,
                e -> assertThat(e.getSQLState()).as("a refusal for a missing right").isEqualTo(PERMISSION_DENIED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0098")
    @Test
    @DisplayName("ATA-016: the application account reads and inserts attachment, attachment_file and attachment_storage and is refused UPDATE, DELETE and TRUNCATE on them; it reads, inserts, changes and deletes upload_staging")
    void ata016_theAttachmentTablesAndTheStagingTable() throws Exception {
        TestDatabase database = TestDatabase.shared();
        try (TestSchema schema = database.newSchema()) {
            String account = database.settings().appUser();
            schema.allowUsage(account);
            SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name());
            DataSource owner = schema.dataSource();
            TestSchemaServices.migrator(owner, properties, Clock.systemUTC()).migrate();
            TestSchemaServices.grants(owner).apply(account);
            DataSource app = TestDatabase.scoped(database.appPool(), schema.name());

            run(app, "INSERT INTO attachment (id, created_by, created_at) VALUES ('" + BUNDLE
                    + "', 'claude:a', TIMESTAMP '2026-11-05 10:00:00')");
            run(app, "INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) "
                    + "VALUES ('" + BUNDLE + "', 0, 'f.txt', 'text/plain', 1, '" + "a".repeat(64) + "')");
            run(app, "INSERT INTO attachment_storage (attachment_id, seq, rev, storage_key, key_id, created_at) VALUES ('"
                    + BUNDLE + "', 0, 0, '" + "1".repeat(32) + "', 'k1', TIMESTAMP '2026-11-05 10:00:00')");
            for (String table : List.of("attachment", "attachment_file", "attachment_storage")) {
                assertThat(count(app, table)).as("SELECT on %s", table).isEqualTo(1);
            }

            assertThat(count(app, "upload_staging")).as("SELECT on upload_staging").isZero();
            run(app, "INSERT INTO upload_staging (id, attachment_id, seq, owner, operation_key, file_name, media_type, "
                    + "declared_size, declared_sha256, received_bytes, stored_bytes, next_sequence, storage_key, key_id, "
                    + "state, expires_at, created_at, updated_at) VALUES ('" + UPLOAD + "', '" + BUNDLE
                    + "', 0, 'claude:a', 'op', 'f.txt', 'text/plain', 1, '" + "a".repeat(64) + "', 0, 0, 0, '"
                    + "2".repeat(32) + "', 'k1', 'STAGING', TIMESTAMP '2026-11-05 10:00:00', "
                    + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00')");
            assertThat(count(app, "upload_staging")).isEqualTo(1);
            run(app, "UPDATE upload_staging SET next_sequence = 1 WHERE id = '" + UPLOAD + "'");
            run(app, "DELETE FROM upload_staging WHERE id = '" + UPLOAD + "'");
            assertThat(count(app, "upload_staging")).isZero();

            Map<String, String> changed = new LinkedHashMap<>();
            changed.put("attachment", "created_by");
            changed.put("attachment_file", "file_name");
            changed.put("attachment_storage", "key_id");
            for (Map.Entry<String, String> entry : changed.entrySet()) {
                String table = entry.getKey();
                refused(app, "UPDATE " + table + " SET " + entry.getValue() + " = 'changed'");
                refused(app, "DELETE FROM " + table);
                refused(app, "TRUNCATE TABLE " + table);
                assertThat(count(app, table)).as("%s is as it was", table).isEqualTo(1);
            }
        }
    }
}
