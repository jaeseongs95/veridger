// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.Seed;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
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
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.TestSql;

/**
 * REPO-023, REPO-024, REPO-038 and SCH-014: the application runs on a least-privilege account (the owner applies
 * the schema and the grants of {@code db-templates/dml-grants.sql} through {@code GrantApplier}, INS-001 to INS-003); the history cannot be changed through it.
 */
@VeridgerKind("INT")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DmlAccountTest {

    /** PostgreSQL SQLState 42501: insufficient privilege. */
    private static final String PERMISSION_DENIED = "42501";

    /** The one database that every statement test runs its statement on. */
    private final SchemaCopy shared = granted();

    @AfterAll
    void closeSharedCopy() {
        shared.close();
    }

    /**
     * A copy of the schema with the application account of the tests ({@code ledger.test.app-user}) as the restricted account. The
     * owner account cannot create roles, so the account is the login that the tests are configured with; what it may do exists only
     * in this database and goes with the drop of it.
     */
    private static SchemaCopy granted() {
        SchemaCopy schema = SchemaCopy.latest();
        // the real path of the installer: the grant template applied by GrantApplier through the owner (DDL) account
        TestSchemaServices.grants(schema.dataSource()).apply(TestDatabase.shared().settings().appUser());
        return schema;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0438")
    @DisplayName("REPO-023 / VER-26: the application account holds the rights of the grant template on each table and no other right in the schema")
    @Test
    void repo023_theApplicationAccountHoldsTheRightsOfTheTemplate() {
        Map<String, Set<String>> held = new HashMap<>();
        TestSql.client(shared.dataSource()).sql("""
                SELECT t.relname, a.privilege_type
                FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace, aclexplode(t.relacl) a
                WHERE n.nspname = current_schema() AND a.grantee IN (0, (SELECT oid FROM pg_roles WHERE rolname = :account))
                """).param("account", TestDatabase.shared().settings().appUser())
                .query(row -> {
                    held.computeIfAbsent(row.getString(1), _ -> new TreeSet<>()).add(row.getString(2));
                });

        assertThat(held).isEqualTo(GrantTemplateTest.rights());
    }

    /** The login of the application is held to its rights; the test before this one has the rights of every table. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0440")
    @DisplayName("REPO-023 / REPO-024 / REPO-038: the application account cannot change the history or the schema")
    @ParameterizedTest
    @ValueSource(strings = {"UPDATE history SET reason = 'changed by the application'", "CREATE TABLE stolen (id INTEGER)",
            "DROP TABLE project", "ALTER TABLE project ADD COLUMN extra INTEGER"})
    void repo023_024_038_theApplicationAccountCannotChangeHistoryOrTheSchema(String sql) {
        refused(shared.app(), sql);
    }

    /** PostgreSQL checks the right of an UPDATE also when no row matches, so this changes nothing and needs no seed. */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10461")
    @DisplayName("the application account may move the scope drops and the requests to have a case back to a new case number")
    @ParameterizedTest
    @EnumSource(CaseRecords.class)
    void theApplicationAccountMovesDropsAndDemandsToANewCaseNumber(CaseRecords records) throws SQLException {
        String sql = switch (records) {
            case SCOPE_DROPS -> "UPDATE test_scope_drop SET case_id = case_id WHERE case_id = ''";
            case CASE_DEMANDS -> "UPDATE test_case_demand SET case_id = case_id WHERE case_id = ''";
        };
        try (Connection c = shared.app().getConnection(); Statement s = c.createStatement()) {
            assertThat(s.executeUpdate(sql)).isZero();
        }
    }

    /** The records that name a case and move with it to a new number. */
    private enum CaseRecords {
        SCOPE_DROPS, CASE_DEMANDS
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0439")
    @Test
    void theWholeWorkflowRunsOnTheRestrictedAccount() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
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
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9471")
    @DisplayName("SCH-014: the migration is refused for the application account")
    @Test
    void sch014_theMigrationIsRefusedForTheApplicationAccount() {
        TestDatabase database = TestDatabase.shared();
        try (TestSchema fresh = database.newSchema()) {
            fresh.allowUsage(database.settings().appUser());
            DataSource app = TestDatabase.scoped(database.appPool(), fresh.name());
            assertThatThrownBy(() -> TestSchemaServices.migrator(app,
                    new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, fresh.name()), Clock.systemUTC()).migrate())
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_NOT_OWNED));
        }
    }
}
