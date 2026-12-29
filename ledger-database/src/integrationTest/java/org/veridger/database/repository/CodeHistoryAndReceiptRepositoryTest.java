// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.ReceiptCompletionRepository.FinishedReceipt;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.TestSchema;
import org.veridger.testplatform.database.TestSql;

/**
 * Database and boundary tests for {@link CommonCodeRepository}, {@link SchemaHistoryRepository}, and {@link ReceiptCompletionRepository}.
 */
@VeridgerKind("INT")
@DatabaseTest
class CodeHistoryAndReceiptRepositoryTest {

    private static final Instant T0 = LedgerTestContext.START;
    private static final Pattern SCHEMA_NAME = Pattern.compile("[a-z][a-z0-9_]{0,29}");

    private LedgerTestContext ctx;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
    }

    /** A code of the group that the reads with prepared answers ask for. */
    private static CommonCode category(String code) {
        return new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of(code), "이름", null, null, null, 1, CodeState.ACTIVE, null,
                AuthorId.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0202")
    @Test
    @DisplayName("common code repository supports transactional reads, versioned updates and direction holds, and keeps only a catalog whose revision did not change while it was read, never an older one")
    void commonCodeRepositoryHandlesTransactionsOptimisticLockingAndCacheFallbacks() {
        CommonCodeRepository codes = ctx.bean(CommonCodeRepository.class);
        CodeRevisionRepository revisions = ctx.bean(CodeRevisionRepository.class);
        JdbcClient jdbc = ctx.jdbc();
        CodeValue codeValue = CodeValue.of("bnd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        CommonCode initial = new CommonCode(CodeGroup.RELATION_KIND, codeValue, "초기", "Initial",
                "설명", "Desc", 500, CodeState.ACTIVE, CodeDirection.GIVEN, AuthorId.of("user:owner"));

        try {
            ctx.txVoid(() -> {
                codes.insert(initial);
                revisions.bump();
                assertThat(codes.versioned(List.of())).as("no group asks for no code").isEmpty();
                // Read-write transaction bypasses cache on both catalog() and find()
                assertThat(codes.find(CodeGroup.RELATION_KIND, codeValue)).contains(initial);
                assertThat(codes.find(CodeGroup.RELATION_KIND, CodeValue.of("no_such_code_xyz"))).isEmpty();
                assertThat(codes.catalog(CodeGroup.RELATION_KIND).entries()).contains(initial);
            });

            // Non-transactional cache miss -> loadAll -> cache hit -> find()
            assertThat(codes.find(CodeGroup.RELATION_KIND, codeValue)).contains(initial);
            assertThat(codes.catalog(CodeGroup.RELATION_KIND).entries()).contains(initial);

            VersionedCode versioned = codes.findVersioned(CodeGroup.RELATION_KIND, codeValue).orElseThrow();
            assertThat(versioned.code()).isEqualTo(initial);
            assertThat(codes.findVersioned(CodeGroup.RELATION_KIND, CodeValue.of("no_such_code_xyz"))).isEmpty();

            // holdDirection matches GIVEN, rejects CANONICAL and missing code
            assertThat(ctx.tx(() -> codes.holdDirection(CodeGroup.RELATION_KIND, codeValue, CodeDirection.CANONICAL)))
                    .isFalse();
            assertThat(ctx.tx(() -> codes.holdDirection(CodeGroup.RELATION_KIND, CodeValue.of("no_such_code_xyz"),
                    CodeDirection.GIVEN))).isFalse();
            assertThat(ctx.tx(() -> codes.holdDirection(CodeGroup.RELATION_KIND, codeValue, CodeDirection.GIVEN)))
                    .isTrue();

            long bumpedVersion = codes.findVersioned(CodeGroup.RELATION_KIND, codeValue).orElseThrow().version();
            assertThat(bumpedVersion).isEqualTo(versioned.version() + 1);

            CommonCode updated = new CommonCode(CodeGroup.RELATION_KIND, codeValue, "변경", "Updated",
                    "변경설명", "Updated desc", 501, CodeState.INACTIVE, CodeDirection.CANONICAL,
                    AuthorId.of("user:owner"));
            // Stale expectedVersion must fail without modifying the row
            assertThat(ctx.tx(() -> codes.update(updated, versioned.version()))).isFalse();
            assertThat(ctx.tx(() -> {
                boolean ok = codes.update(updated, bumpedVersion);
                revisions.bump();
                return ok;
            })).isTrue();
            assertThat(codes.find(CodeGroup.RELATION_KIND, codeValue)).contains(updated);
        } finally {
            ctx.txVoid(() -> {
                jdbc.sql("DELETE FROM common_code WHERE code_group = 'RELATION_KIND' AND code = :c")
                        .param("c", codeValue.value()).update();
                revisions.bump();
            });
        }

        // the revision and the codes that the database answers one read after the other, which no real run can fix
        JdbcClient mockJdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec revSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<Long> revQuery = mockMappedQuerySpec();
        JdbcClient.StatementSpec groupSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<CommonCode> groupQuery = mockMappedQuerySpec();
        JdbcClient.StatementSpec allSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<CommonCode> allQuery = mockMappedQuerySpec();

        when(revSpec.query(Long.class)).thenReturn(revQuery);
        when(mockJdbc.sql(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if ("SELECT revision FROM code_revision WHERE id = 1".equals(sql)) {
                return revSpec;
            }
            if (sql.contains("WHERE code_group = :g")) {
                return groupSpec;
            }
            return allSpec;
        });
        CommonCode unrevised = category("unrevised");
        when(groupSpec.param("g", CodeGroup.ISSUE_CATEGORY.name())).thenReturn(groupSpec);
        when(groupSpec.query(org.mockito.ArgumentMatchers.<RowMapper<CommonCode>>any())).thenReturn(groupQuery);
        when(groupQuery.list()).thenReturn(List.of(unrevised));
        List<CommonCode> loaded = Stream.of("first", "second", "third", "fourth", "fifth")
                .map(CodeHistoryAndReceiptRepositoryTest::category).toList();
        Iterator<CommonCode> loads = loaded.iterator();
        when(allSpec.query(org.mockito.ArgumentMatchers.<RowMapper<CommonCode>>any())).thenReturn(allQuery);
        when(allQuery.list()).thenAnswer(_ -> List.of(loads.next()));

        CommonCodeRepository isolated = new CommonCodeRepository(mockJdbc);
        when(revQuery.optional()).thenReturn(Optional.empty());
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("no revision is stored: the group itself is read")
                .containsExactly(unrevised);

        // before and after each load, and once for a catalog that is kept
        Iterator<Long> revisionReads = List.of(1L, 2L, 1L, 1L, 1L, 3L, 3L, 2L, 2L, 3L).iterator();
        when(revQuery.optional()).thenAnswer(_ -> Optional.of(revisionReads.next()));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("the revision changes while the codes are read")
                .containsExactly(loaded.get(0));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("those codes were not kept")
                .containsExactly(loaded.get(1));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("codes of a stable revision are kept")
                .containsExactly(loaded.get(1));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("a new revision is read again")
                .containsExactly(loaded.get(2));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("a reader that still sees an older revision")
                .containsExactly(loaded.get(3));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).as("does not replace the newer codes")
                .containsExactly(loaded.get(2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0200")
    @Test
    @DisplayName("schema history repository escapes patterns, validates schema names, and guards succeed")
    void schemaHistoryRepositoryCoversMetadataHelpersValidationAndSucceedFailure(Databases databases)
            throws SQLException {
        DatabaseMetaData backslashEscapeMeta = mock(DatabaseMetaData.class);
        when(backslashEscapeMeta.getSearchStringEscape()).thenReturn("\\");
        assertThat(SchemaHistoryRepository.exactPattern(backslashEscapeMeta, null)).isNull();
        assertThat(SchemaHistoryRepository.exactPattern(backslashEscapeMeta, "a_b%c\\d"))
                .isEqualTo("a\\_b\\%c\\\\d");

        DataSource brokenDs = mock(DataSource.class);
        when(brokenDs.getConnection()).thenThrow(new SQLException("boom"));
        assertThatThrownBy(() -> SchemaHistoryRepository.inspect(brokenDs, DatabaseMetaData::getDatabaseProductName))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.INTERNAL_ERROR);
                    assertThat(e.args()).containsExactly("cannot inspect the database");
                });

        TestSchema freshSchema = databases.newSchema();
        SchemaHistoryRepository repo = new SchemaHistoryRepository(TestSql.client(freshSchema.dataSource()),
                freshSchema.dataSource());

        assertThatThrownBy(() -> repo.schemaExists("BadName"))
                .isInstanceOf(IllegalArgumentException.class);

        String reserved = databases.reserveSchemaName();
        assertThat(repo.schemaExists(reserved)).isFalse();
        createSchema(freshSchema.dataSource(), reserved);
        assertThat(repo.schemaExists(reserved)).isTrue();

        repo.createTable();
        assertThat(repo.tableExists()).isTrue();
        // Succeed on non-existent row throws IncorrectResultSizeDataAccessException
        assertThatThrownBy(() -> repo.succeed(99, 1))
                .isInstanceOf(IncorrectResultSizeDataAccessException.class);

        Row row = new Row(1, 1, "V1__init.sql", Sha256.ofText("SELECT 1"), T0, Outcome.FAILED);
        repo.append(row);
        repo.succeed(1, 1);
        assertThat(repo.rows()).singleElement().extracting(Row::outcome).isEqualTo(Outcome.SUCCEEDED);
        // Second succeed on already SUCCEEDED row throws IncorrectResultSizeDataAccessException
        assertThatThrownBy(() -> repo.succeed(1, 1))
                .isInstanceOf(IncorrectResultSizeDataAccessException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9959")
    @NullMarked
    @Test
    @DisplayName("receipt completion finishAll handles empty, single, and open receipts, names the receipt that is missing or finished, and refuses a batch whose counts are too few")
    void receiptCompletionFinishAllCoversBatchErrorPaths() {
        ReceiptRepository receipts = ctx.bean(ReceiptRepository.class);
        ReceiptCompletionRepository completion = ctx.bean(ReceiptCompletionRepository.class);
        JdbcClient jdbc = ctx.jdbc();
        AuthorId author = AuthorId.of("codex:rcpt-" + UUID.randomUUID().toString().substring(0, 8));
        Sha256 hash = Sha256.ofText("receipt-payload");

        assertThat(completion.finishAll(List.of())).isNull();

        OperationKey k1 = new OperationKey("rcpt-1-" + UUID.randomUUID());
        OperationKey k2 = new OperationKey("rcpt-2-" + UUID.randomUUID());
        OperationKey k3 = new OperationKey("rcpt-3-" + UUID.randomUUID());
        OperationKey k4 = new OperationKey("rcpt-4-" + UUID.randomUUID());
        OperationKey kMissing = new OperationKey("rcpt-missing-" + UUID.randomUUID());
        ctx.txVoid(() -> {
            for (OperationKey key : List.of(k1, k2, k3, k4)) {
                receipts.insert(Receipt.reserve(key, ReceiptOperation.SAVE, hash, author, Channel.AUTHOR, T0));
            }
        });

        // one receipt succeeds, then fails when already finished
        FinishedReceipt r1 = new FinishedReceipt(author, k1, JsonDocument.EMPTY_OBJECT);
        assertThat(ctx.tx(() -> Optional.ofNullable(completion.finishAll(List.of(r1))))).isEmpty();
        assertThat(ctx.tx(() -> Optional.ofNullable(completion.finishAll(List.of(r1))))).contains(k1);

        // a batch whose second receipt does not exist reports that key
        FinishedReceipt r2 = new FinishedReceipt(author, k2, JsonDocument.EMPTY_OBJECT);
        FinishedReceipt rMissing = new FinishedReceipt(author, kMissing, JsonDocument.EMPTY_OBJECT);
        assertThat(ctx.tx(() -> Optional.ofNullable(completion.finishAll(List.of(r2, rMissing))))).contains(kMissing);

        // a batch of two open receipts finishes both
        FinishedReceipt r3 = new FinishedReceipt(author, k3, JsonDocument.EMPTY_OBJECT);
        FinishedReceipt r4 = new FinishedReceipt(author, k4, JsonDocument.EMPTY_OBJECT);
        assertThat(ctx.tx(() -> Optional.ofNullable(completion.finishAll(List.of(r3, r4))))).isEmpty();
        assertThat(ctx.tx(() -> Optional.ofNullable(completion.finishAll(List.of(r3, r4))))).contains(k3);

        // Batch driver returning mismatched length fails closed with first key
        JdbcTemplate shortLengthBatch = new JdbcTemplate() {
            @Override
            public <T> int[][] batchUpdate(String sql, Collection<T> batchArgs, int batchSize,
                    ParameterizedPreparedStatementSetter<T> pss) {
                return new int[][] {{1}};
            }
        };
        ReceiptCompletionRepository shortBatchRepo = new ReceiptCompletionRepository(jdbc, shortLengthBatch);
        assertThat(shortBatchRepo.finishAll(List.of(r3, r4))).isEqualTo(k3);
    }

    private static void createSchema(DataSource dataSource, String schemaName) throws SQLException {
        if (!SCHEMA_NAME.matcher(schemaName).matches()) {
            throw new IllegalArgumentException("not a plain schema name: " + schemaName);
        }
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement setSchema = connection.prepareStatement(
                        "SELECT set_config('ledger.schema', ?, true)")) {
                    setSchema.setString(1, schemaName);
                    setSchema.execute();
                }
                try (Statement create = connection.createStatement()) {
                    create.execute("""
                            DO $$
                            BEGIN
                              EXECUTE format('CREATE SCHEMA %I', current_setting('ledger.schema'));
                            END
                            $$
                            """);
                }
                connection.commit();
            } catch (SQLException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        }
    }

    private static <T> JdbcClient.MappedQuerySpec<T> mockMappedQuerySpec() {
        return mock();
    }
}
