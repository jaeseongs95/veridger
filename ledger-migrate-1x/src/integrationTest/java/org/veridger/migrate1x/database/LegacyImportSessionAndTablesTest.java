// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.SessionPage;
import org.veridger.application.admin.SessionListFilter;
import org.veridger.application.admin.SessionListSort;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.service.LegacyImportService;
import org.veridger.migrate1x.support.ImportRunners;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * Verifies post-import {@code ledger_session} backfill and full v15 data-table coverage in
 * {@link LegacyTargetRepository#dataTables()} against a real migrated PostgreSQL schema.
 */
class LegacyImportSessionAndTablesTest {

    /**
     * Infrastructure, migration-seeded, singleton policy/quota, and owner-auth bootstrap tables that are intentionally
     * excluded from the empty-ledger pre-import check (owner_audit is checked specifically for IMPORT rows).
     */
    private static final Set<String> NON_DATA_TABLES = Set.of(
            "schema_history",
            "id_counter",
            "code_revision",
            "common_code",
            "project_attr_def",
            "owner_audit",
            "driver_audit_key",
            "admin_session_policy",
            "default_project",
            "upload_quota_gate",
            "work_rule_lock",
            "attachment_storage",
            "attachment_location",
            "owner_passkey",
            "owner_passkey_code",
            "owner_passkey_counter",
            "owner_passkey_revocation",
            "owner_passkey_user",
            "admin_session_family",
            "admin_session_token",
            "oauth_signing_key",
            "oauth_token_policy",
            "oauth_setting",
            "oauth_key_request");

    @Test
    @DisplayName("LegacyTargetRepository.dataTables() stays synchronized with every operational data table in the live schema")
    void dataTablesMatchesLiveSchemaOperationalTables() {
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            TestSchemaServices.migrator(schema.dataSource(),
                    new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null), Clock.systemUTC()).migrate();
            List<String> allTables = org.springframework.jdbc.core.simple.JdbcClient.create(schema.dataSource())
                    .sql("SELECT table_name FROM information_schema.tables WHERE table_schema = :schema AND table_type = 'BASE TABLE'")
                    .param("schema", schema.name())
                    .query((rs, _) -> rs.getString("table_name")).list();

            Set<String> expectedOperational = new TreeSet<>(allTables);
            expectedOperational.removeAll(NON_DATA_TABLES);
            Set<String> actualDataTables = new TreeSet<>(LegacyTargetRepository.dataTables());

            assertThat(actualDataTables)
                    .as("LegacyTargetRepository.dataTables() must cover every operational data table in the schema")
                    .containsExactlyInAnyOrderElementsOf(expectedOperational)
                    .contains("test_case_seq", "test_case_milestone")
                    .doesNotContain("test_plan_rev", "test_plan_decision", "test_plan_head", "test_plan_member",
                            "test_plan_diff");
        }
    }

    @Test
    @DisplayName("importLegacy backfills generation-1 ledger_session rows so GrantService session listing, revoke, and delete work immediately")
    void importLegacyBackfillsLedgerSessionsForGrantService() {
        try (LegacyLedger legacy = LegacyFixtures.rich()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                ctx.bean(LegacyImportService.class).importLegacy(TestOwners.OWNER);

                GrantService grants = ctx.bean(GrantService.class);
                List<String> importedGrantAuthors = ctx.jdbc()
                        .sql("SELECT DISTINCT author_id FROM session_grant ORDER BY author_id")
                        .query((rs, _) -> rs.getString("author_id")).list();
                assertThat(importedGrantAuthors).isNotEmpty();

                int total = grants.countSessions(SessionListFilter.ALL);
                assertThat(total).isEqualTo(importedGrantAuthors.size());

                SessionPage page = grants.sessionPage(SessionListFilter.ALL, SessionListSort.ALIAS, null, 50);
                assertThat(page.sessions()).extracting(row -> row.session().author())
                        .containsExactlyInAnyOrderElementsOf(importedGrantAuthors);

                String targetAuthor = importedGrantAuthors.getFirst();
                grants.deleteSession(targetAuthor, 1L, TestOwners.OWNER);
                assertThat(grants.countSessions(SessionListFilter.ALL)).isEqualTo(importedGrantAuthors.size() - 1);
            });
        }
    }
}
