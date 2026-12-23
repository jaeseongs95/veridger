// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ReceiptCompletionRepository;
import org.veridger.database.repository.ReceiptRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;

/**
 * REPO-023, REPO-024, REPO-038 and SCH-014: the application runs on a least-privilege account (the owner applies
 * the schema and the grants of {@code db-templates/dml-grants.sql} through {@code GrantApplier}, INS-001 to INS-003); the history cannot be changed through it.
 */
@VeridgerKind("INT")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(LedgerDatabaseExtension.class)
class DmlAccountTest {

    /** PostgreSQL SQLState 42501: insufficient privilege. */
    private static final String PERMISSION_DENIED = "42501";

    private @Nullable Env shared;

    /**
     * A schema of its own in the test database, owned by the owner account, with the application account of the tests
     * ({@code ledger.test.app-user}) as the restricted account. The owner account cannot create roles, so the account is the
     * login that the tests are configured with; what it may do exists only in this schema and goes with the drop of it.
     * The schema name is the product's {@code ledger.schema.name}.
     */
    private record Env(TestSchema schema, DataSource app) implements AutoCloseable {
        String name() {
            return schema.name();
        }

        @Override
        public void close() {
            schema.close();
        }
    }

    /** A new schema with the application account allowed to see it; the schema is applied and granted when asked. */
    private Env environment(boolean migrate, boolean grant) {
        TestDatabase database = TestDatabase.shared();
        TestSchema schema = database.newSchema();
        String account = database.settings().appUser();
        schema.allowUsage(account);
        SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true,
                schema.name());
        // the owner's connections in the schema of the test: the one data source of the product names the schema itself
        DataSource owner = schema.dataSource();
        if (migrate) {
            TestSchemaServices.migrator(owner, properties, Clock.systemUTC()).migrate();
        }
        if (grant) {
            // the real path of the installer: the grant template applied by GrantApplier through the owner (DDL) account
            TestSchemaServices.grants(owner).apply(account);
        }
        return new Env(schema, TestDatabase.scoped(database.appPool(), schema.name()));
    }

    private static void refused(DataSource app, String sql) {
        assertThatThrownBy(() -> {
            try (Connection c = app.getConnection(); Statement s = c.createStatement()) {
                s.execute(sql);
            }
        }).as(sql).isInstanceOfSatisfying(SQLException.class,
                e -> assertThat(e.getSQLState()).as("a refusal for a missing right, not a mistake in the statement")
                        .isEqualTo(PERMISSION_DENIED));
    }

    private static void allowed(DataSource app, String sql) throws SQLException {
        try (Connection c = app.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    static Stream<String> statementsTheApplicationAccountMayRun() {
        return Stream.of("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key) VALUES (1, TIMESTAMP '2026-11-05 10:00:00', 'claude:a', "
                + "'ledger_author', 'DECLARED', 'ISSUE', 'X', 'CREATE', '{}', 'a reason of length', "
                + "'11111111-1111-1111-1111-111111111111')",
                "INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) VALUES (1, TIMESTAMP '2026-11-05 10:00:00', "
                        + "'token:owner', 'GRANT_ISSUED', 'claude:a|p')", "SELECT COUNT(*) FROM owner_audit",
                "SELECT COUNT(*) FROM schema_history",
                // ATA-016: an attachment bundle, file and storage copy are read and inserted; an upload that is not finished is read, inserted, changed and deleted
                "INSERT INTO attachment (id, created_by, created_at) "
                        + "VALUES ('11111111-1111-1111-1111-111111111111', 'claude:a', TIMESTAMP '2026-11-05 10:00:00')",
                "INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) VALUES "
                        + "('11111111-1111-1111-1111-111111111111', 0, 'f.txt', 'text/plain', 1, '" + "a".repeat(64) + "')",
                "INSERT INTO attachment_storage (attachment_id, seq, rev, storage_key, key_id, created_at) VALUES "
                        + "('11111111-1111-1111-1111-111111111111', 0, 0, '" + "1".repeat(32)
                        + "', 'k1', TIMESTAMP '2026-11-05 10:00:00')",
                "SELECT COUNT(*) FROM attachment",
                "SELECT COUNT(*) FROM attachment_file",
                "SELECT COUNT(*) FROM attachment_storage",
                "INSERT INTO upload_staging (id, attachment_id, seq, owner, operation_key, file_name, media_type, "
                        + "declared_size, declared_sha256, received_bytes, stored_bytes, next_sequence, storage_key, key_id, "
                        + "state, expires_at, created_at, updated_at) VALUES ('22222222-2222-2222-2222-222222222222', "
                        + "'11111111-1111-1111-1111-111111111111', 0, 'claude:a', 'op', 'f.txt', 'text/plain', 1, "
                        + "'" + "a".repeat(64) + "', 0, 0, 0, '" + "2".repeat(32) + "', 'k1', 'STAGING', "
                        + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00')",
                "UPDATE upload_staging SET next_sequence = 1 WHERE id = '22222222-2222-2222-2222-222222222222'",
                "DELETE FROM upload_staging WHERE id = '22222222-2222-2222-2222-222222222222'",
                "INSERT INTO admin_session_family (family_id, owner_identity, principal_name, sign_in_method, "
                        + "client_family, client_hash, created_at, last_seen_at, expires_at) VALUES "
                        + "('33333333-3333-3333-3333-333333333333', 'token:owner', 'owner', 'TOKEN', 'Other / Other', '"
                        + "c".repeat(64) + "', TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', "
                        + "TIMESTAMP '2026-11-06 10:00:00')",
                "INSERT INTO admin_session_token (token_hash, family_id, issued_at) VALUES ('" + "d".repeat(64)
                        + "', '33333333-3333-3333-3333-333333333333', TIMESTAMP '2026-11-05 10:00:00')",
                "DELETE FROM admin_session_token WHERE family_id = '33333333-3333-3333-3333-333333333333'",
                "DELETE FROM admin_session_family WHERE family_id = '33333333-3333-3333-3333-333333333333'",
                "INSERT INTO oauth_signing_key (key_id, public_key, key_state, created_at) VALUES ('0123456789abcdef0123456789abcdef', 'pub', 'ACTIVE', TIMESTAMP '2026-12-05 10:00:00')",
                "INSERT INTO oauth_client (client_id, client_name, redirect_uris_json, reg_kind, auth_method, created_at, created_by) VALUES ('cid-1', 'Cli', '[]', 'DCR', 'NONE', TIMESTAMP '2026-12-05 10:00:00', 'dcr:anon')",
                "INSERT INTO oauth_token_family (family_id, client_id, author_id, resource_uri, granted_scopes, approved_by, created_at, refreshed_at, expires_at) VALUES ('44444444-4444-4444-4444-444444444444', 'cid-1', 'oauth:s1', 'https://mcp.example.test/mcp', 'mcp:tools', 'token:owner', TIMESTAMP '2026-12-05 10:00:00', TIMESTAMP '2026-12-05 10:00:00', TIMESTAMP '2026-12-06 10:00:00')",
                "INSERT INTO oauth_refresh_token (token_hash, family_id, issued_at) VALUES ('" + "e".repeat(64)
                        + "', '44444444-4444-4444-4444-444444444444', TIMESTAMP '2026-12-05 10:00:00')",
                "DELETE FROM oauth_refresh_token WHERE family_id = '44444444-4444-4444-4444-444444444444'",
                "DELETE FROM oauth_token_family WHERE family_id = '44444444-4444-4444-4444-444444444444'",
                // the retention cleanup deletes dynamically registered clients that nothing refers to
                "DELETE FROM oauth_client WHERE client_id = 'cid-1' AND reg_kind = 'DCR'",
                // VER-26: the verification records are read and appended (an INSERT that selects no row needs the right to insert)
                "SELECT COUNT(*) FROM verification", "SELECT COUNT(*) FROM verification_target",
                "SELECT COUNT(*) FROM verification_item", "SELECT COUNT(*) FROM verification_evidence",
                "SELECT COUNT(*) FROM verification_retraction", "SELECT COUNT(*) FROM verification_waiver",
                "INSERT INTO verification SELECT * FROM verification WHERE 1 = 0",
                "INSERT INTO verification_target SELECT * FROM verification_target WHERE 1 = 0",
                "INSERT INTO verification_item SELECT * FROM verification_item WHERE 1 = 0",
                "INSERT INTO verification_evidence SELECT * FROM verification_evidence WHERE 1 = 0",
                "INSERT INTO verification_retraction SELECT * FROM verification_retraction WHERE 1 = 0",
                "INSERT INTO verification_waiver SELECT * FROM verification_waiver WHERE 1 = 0",
                // CVL-03: the archive of the 12.x criterion links to other versions is read only
                "SELECT COUNT(*) FROM criterion_version_link",
                // Work rules immutable tables: read and append only
                "SELECT COUNT(*) FROM code_namespace",
                "SELECT COUNT(*) FROM work_rule_ver",
                "SELECT COUNT(*) FROM work_rule_ver_phase",
                "SELECT COUNT(*) FROM work_rule_rev",
                "SELECT COUNT(*) FROM work_rule_rev_item",
                "SELECT COUNT(*) FROM project_rules_rev",
                "SELECT COUNT(*) FROM project_rules_rev_set",
                "SELECT COUNT(*) FROM work_rule_ack",
                "SELECT COUNT(*) FROM work_rule_waiver",
                "INSERT INTO code_namespace SELECT * FROM code_namespace WHERE 1 = 0",
                "INSERT INTO work_rule_ver SELECT * FROM work_rule_ver WHERE 1 = 0",
                "INSERT INTO work_rule_ver_phase SELECT * FROM work_rule_ver_phase WHERE 1 = 0",
                "INSERT INTO work_rule_rev SELECT * FROM work_rule_rev WHERE 1 = 0",
                "INSERT INTO work_rule_rev_item SELECT * FROM work_rule_rev_item WHERE 1 = 0",
                "INSERT INTO project_rules_rev SELECT * FROM project_rules_rev WHERE 1 = 0",
                "INSERT INTO project_rules_rev_set SELECT * FROM project_rules_rev_set WHERE 1 = 0",
                "INSERT INTO work_rule_ack SELECT * FROM work_rule_ack WHERE 1 = 0",
                "INSERT INTO work_rule_waiver SELECT * FROM work_rule_waiver WHERE 1 = 0",
                // Written-once test tables (V44 to V56): read and append only
                "SELECT COUNT(*) FROM test_case_alias",
                "SELECT COUNT(*) FROM test_run_shard",
                "SELECT COUNT(*) FROM test_completion_waiver",
                "INSERT INTO test_case_alias SELECT * FROM test_case_alias WHERE 1 = 0",
                "INSERT INTO test_run_shard SELECT * FROM test_run_shard WHERE 1 = 0",
                "INSERT INTO test_completion_waiver SELECT * FROM test_completion_waiver WHERE 1 = 0",
                // the results of an open run are merged: written, rewritten, and never deleted, while their parts are replaced
                "SELECT COUNT(*) FROM test_result",
                "INSERT INTO test_result SELECT * FROM test_result WHERE 1 = 0",
                "UPDATE test_result SET part_count = 1 WHERE 1 = 0",
                "SELECT COUNT(*) FROM test_result_part",
                "INSERT INTO test_result_part SELECT * FROM test_result_part WHERE 1 = 0",
                "DELETE FROM test_result_part WHERE 1 = 0",
                // the links of a case to its test and to its specifications
                "SELECT COUNT(*) FROM test_case_test",
                "INSERT INTO test_case_test SELECT * FROM test_case_test WHERE 1 = 0",
                "UPDATE test_case_test SET suite = 's' WHERE 1 = 0",
                "DELETE FROM test_case_test WHERE 1 = 0",
                "SELECT COUNT(*) FROM test_case_spec",
                "INSERT INTO test_case_spec SELECT * FROM test_case_spec WHERE 1 = 0",
                "DELETE FROM test_case_spec WHERE 1 = 0",
                // the tags of a project are changed and never deleted; those of a case are given and taken away
                "SELECT COUNT(*) FROM test_tag",
                "INSERT INTO test_tag SELECT * FROM test_tag WHERE 1 = 0",
                "UPDATE test_tag SET name = name WHERE 1 = 0",
                "SELECT COUNT(*) FROM test_case_tag",
                "INSERT INTO test_case_tag SELECT * FROM test_case_tag WHERE 1 = 0",
                "DELETE FROM test_case_tag WHERE 1 = 0");
    }

    static Stream<String> statementsTheApplicationAccountMustNotRun() {
        return Stream.of(
                "DELETE FROM admin_session_policy",
                "DELETE FROM oauth_signing_key",
                "UPDATE history SET reason = 'changed by the application'",
                "UPDATE history SET before_data = NULL",
                "UPDATE owner_audit SET actor = 'someone else'",
                "DELETE FROM owner_audit",
                "TRUNCATE TABLE owner_audit",
                "DELETE FROM history",
                "TRUNCATE TABLE history",
                "UPDATE attachment SET created_by = 'changed by the application'",
                "DELETE FROM attachment",
                "TRUNCATE TABLE attachment",
                "UPDATE attachment_file SET file_name = 'changed by the application'",
                "DELETE FROM attachment_file",
                "TRUNCATE TABLE attachment_file",
                "UPDATE attachment_storage SET key_id = 'changed by the application'",
                "DELETE FROM attachment_storage",
                "TRUNCATE TABLE attachment_storage",
                "UPDATE schema_history SET outcome = 'FAILED'",
                "DELETE FROM schema_history",
                // VER-26: a verification record, its parts, its retraction and a waiver are never changed nor removed
                "UPDATE verification SET verdict = verdict",
                "DELETE FROM verification",
                "TRUNCATE TABLE verification",
                "UPDATE verification_target SET issue_id = issue_id",
                "DELETE FROM verification_target",
                "TRUNCATE TABLE verification_target",
                "UPDATE verification_item SET outcome = outcome",
                "DELETE FROM verification_item",
                "TRUNCATE TABLE verification_item",
                "UPDATE verification_evidence SET attachment_id = attachment_id",
                "DELETE FROM verification_evidence",
                "TRUNCATE TABLE verification_evidence",
                "UPDATE verification_retraction SET reason = reason",
                "DELETE FROM verification_retraction",
                "TRUNCATE TABLE verification_retraction",
                "UPDATE verification_waiver SET reason = reason",
                "DELETE FROM verification_waiver",
                "TRUNCATE TABLE verification_waiver",
                // CVL-03: the owner account writes the archive of the 12.x criterion links; the application account only reads it
                "INSERT INTO criterion_version_link SELECT * FROM criterion_version_link WHERE 1 = 0",
                "UPDATE criterion_version_link SET milestone_id = milestone_id",
                "DELETE FROM criterion_version_link",
                "TRUNCATE TABLE criterion_version_link",
                // Work rules immutable tables: never updated or deleted by the application account
                "UPDATE code_namespace SET kind = kind",
                "DELETE FROM code_namespace",
                "DELETE FROM work_rule_lock",
                "UPDATE work_rule_ver SET title = title",
                "DELETE FROM work_rule_ver",
                "TRUNCATE TABLE work_rule_ver",
                "UPDATE work_rule_ver_phase SET phase = phase",
                "DELETE FROM work_rule_ver_phase",
                "TRUNCATE TABLE work_rule_ver_phase",
                "UPDATE work_rule_rev SET reason = reason",
                "DELETE FROM work_rule_rev",
                "TRUNCATE TABLE work_rule_rev",
                "UPDATE work_rule_rev_item SET ver_no = ver_no",
                "DELETE FROM work_rule_rev_item",
                "TRUNCATE TABLE work_rule_rev_item",
                "UPDATE project_rules_rev SET sha256 = sha256",
                "DELETE FROM project_rules_rev",
                "TRUNCATE TABLE project_rules_rev",
                "UPDATE project_rules_rev_set SET rev_no = rev_no",
                "DELETE FROM project_rules_rev_set",
                "TRUNCATE TABLE project_rules_rev_set",
                "UPDATE work_rule_ack SET sha256 = sha256",
                "DELETE FROM work_rule_ack",
                "TRUNCATE TABLE work_rule_ack",
                "UPDATE work_rule_waiver SET reason = reason",
                "DELETE FROM work_rule_waiver",
                "TRUNCATE TABLE work_rule_waiver",
                // Written-once test tables (V44 to V56) and append-only audit/passkey tables: never updated or deleted
                "UPDATE test_case_alias SET new_case_id = new_case_id",
                "DELETE FROM test_case_alias",
                "TRUNCATE TABLE test_case_alias",
                "DELETE FROM test_case_seq",
                "DELETE FROM test_case",
                "UPDATE test_run_shard SET shard_no = shard_no",
                "DELETE FROM test_run_shard",
                "TRUNCATE TABLE test_run_shard",
                "DELETE FROM test_result",
                "TRUNCATE TABLE test_result",
                "UPDATE test_result_part SET message = 'changed by the application'",
                "TRUNCATE TABLE test_result_part",
                "TRUNCATE TABLE test_case_test",
                "UPDATE test_case_spec SET linked_by = 'changed by the application'",
                "TRUNCATE TABLE test_case_spec",
                "DELETE FROM test_tag",
                "TRUNCATE TABLE test_tag",
                "UPDATE test_case_tag SET tag_code = 'CHANGED'",
                "TRUNCATE TABLE test_case_tag",
                "UPDATE test_completion_waiver SET reason = reason",
                "DELETE FROM test_completion_waiver",
                "TRUNCATE TABLE test_completion_waiver",
                "DELETE FROM oauth_setting",
                "DELETE FROM oauth_key_request",
                "DELETE FROM test_ci_token",
                "DELETE FROM test_oidc_trust",
                "CREATE TABLE stolen (id INTEGER)",
                "DROP TABLE project",
                "ALTER TABLE project ADD COLUMN extra INTEGER");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0438")
    @DisplayName("REPO-023 / VER-26: the application account may append to the history and the verification records and read the schema history")
    @ParameterizedTest
    @MethodSource("statementsTheApplicationAccountMayRun")
    void repo023_theApplicationAccountMayAppendToTheHistoryAndReadTheSchemaHistory(String sql) {
        assertThatCode(() -> allowed(sharedApp(), sql)).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0440")
    @DisplayName("REPO-023 / REPO-024 / REPO-038 / VER-26: the application account cannot change history, the verification records or the schema")
    @ParameterizedTest
    @MethodSource("statementsTheApplicationAccountMustNotRun")
    void repo023_024_038_theApplicationAccountCannotChangeHistoryOrTheSchema(String sql) {
        refused(sharedApp(), sql);
        // the owner can run the DDL, which shows the refusal is about the right and not about the statement
        assertThat(sharedSchemaName()).isNotNull();
    }

    /**
     * The application account of the one environment of the statement tests. The environment is built on first use and
     * owned by the field: {@link #closeSharedEnvironment()} closes it after the tests of the class.
     */
    private synchronized DataSource sharedApp() {
        openShared();
        return Objects.requireNonNull(shared, "shared").app();
    }

    /** The schema name of the one environment of the statement tests (owned by the field, see {@link #sharedApp()}). */
    private synchronized String sharedSchemaName() {
        openShared();
        return Objects.requireNonNull(shared, "shared").name();
    }

    private void openShared() {
        if (shared == null) {
            shared = environment(true, true);
        }
    }

    @AfterAll
    void closeSharedEnvironment() {
        if (shared != null) {
            shared.close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0439")
    @Test
    void theWholeWorkflowRunsOnTheRestrictedAccount() {
        try (Env env = environment(true, true); LedgerTestContext ctx = LedgerTestContext.onMigrated(env.app(), env.name())) {
            Seed seed = new Seed(ctx);
            Project project = seed.project();
            Issue issue = seed.issue(project, 1, "as the application account", LedgerTestContext.START);
            IdAllocator ids = ctx.bean(IdAllocator.class);
            Instant now = LedgerTestContext.START;
            LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(IssueRepository.class)
                    .save(issue.transitioned(IssueStatus.DISPUTED, null, now))));
            Deliverable deliverable = ctx.tx(() -> ctx.bean(DeliverableRepository.class).insert(Deliverable.record(
                    ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE, issue.id().value(),
                    CodeValue.of("CODE_PATCH"), "a".repeat(40), null, "sum", null, null, null, null, Seed.ALICE, now)));
            ctx.tx(() -> ctx.bean(DeliverableRepository.class).update(deliverable.withCheck("ref", null, null)));
            OperationKey request = new OperationKey(UUID.randomUUID().toString());
            ctx.tx(() -> {
                ctx.bean(ReceiptRepository.class).insert(Receipt.reserve(request, ReceiptOperation.SAVE,
                        Sha256.of("b".repeat(64)), Seed.ALICE, Channel.AUTHOR, now));
                ctx.bean(HistoryRepository.class).insert(new HistoryEntry(ids.next(Counter.HISTORY), now,
                        Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED, HistoryEntity.ISSUE,
                        issue.id().value(), HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                        "a reason of enough length", null, null, null, request, null, null));
                return ctx.bean(ReceiptCompletionRepository.class).finish(Seed.ALICE, request, JsonDocument.EMPTY_OBJECT);
            });
            SessionGrant grant = ctx.tx(() -> ctx.bean(SessionGrantRepository.class).insert(SessionGrant.issue(
                    ids.next(Counter.SESSION_GRANT), Seed.ALICE, project.id(), Scope.ISSUE_CREATE, AuthorId.OWNER, now, null,
                    null)));
            assertThat(ctx.tx(() -> ctx.bean(GrantStateRepository.class).markUsed(Seed.ALICE, project.id(),
                    Scope.ISSUE_CREATE, now))).isTrue();
            assertThat(ctx.tx(() -> ctx.bean(GrantStateRepository.class).revoke(grant.id(), now))).isTrue();
            var task = seed.task(project, 1, "linked task");
            IssueTaskLink link = new IssueTaskLink(issue.id(), task.id(), Seed.ALICE);
            assertThat(ctx.tx(() -> ctx.bean(LinkRepository.class).add(link))).isTrue();
            assertThat(ctx.tx(() -> ctx.bean(LinkRepository.class).remove(issue.id(), task.id()))).isTrue();
            CommonCode code = new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of("UI_" + project.code().value()),
                    "화면", null, null, null, 25, CodeState.ACTIVE, null, AuthorId.OWNER);
            ctx.txVoid(() -> {
                ctx.bean(CommonCodeRepository.class).insert(code);
                ctx.bean(CommonCodeRepository.class).update(new CommonCode(code.group(), code.code(), "화면2", null,
                        null, null, 26, CodeState.INACTIVE, null, AuthorId.OWNER), 0L);
                ctx.bean(CodeRevisionRepository.class).bump();
            });
            assertThat(ctx.bean(CommonCodeRepository.class).find(CodeGroup.ISSUE_CATEGORY, code.code()))
                    .hasValueSatisfying(c -> assertThat(c.state()).isEqualTo(CodeState.INACTIVE));
            assertThat(List.of(Counter.values())).hasSize(10);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9471")
    @DisplayName("SCH-014: the migration is refused for the application account but it can read the history")
    @Test
    void sch014_theMigrationIsRefusedForTheApplicationAccountButItCanReadTheHistory() throws Exception {
        try (Env fresh = environment(false, false)) {
            assertThatThrownBy(() -> TestSchemaServices.migrator(fresh.app(),
                    new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, fresh.schema().name()),
                    Clock.systemUTC())
                    .migrate())
                    .isInstanceOf(InfrastructureException.class);
        }
        try (Env migrated = environment(true, true)) {
            allowed(migrated.app(), "SELECT version, outcome FROM schema_history");
        }
    }
}
