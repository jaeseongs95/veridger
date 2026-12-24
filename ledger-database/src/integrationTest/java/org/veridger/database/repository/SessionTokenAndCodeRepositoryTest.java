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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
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
import org.veridger.domain.model.SessionToken;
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

/**
 * Database and boundary tests for {@link SessionTokenStateRepository}, {@link CommonCodeRepository},
 * {@link SchemaHistoryRepository}, and {@link ReceiptCompletionRepository}.
 */
@VeridgerKind("INT")
@DatabaseTest
class SessionTokenAndCodeRepositoryTest {

    private static final Instant T0 = LedgerTestContext.START;
    private static final Pattern SCHEMA_NAME = Pattern.compile("[a-z][a-z0-9_]{0,29}");

    private LedgerTestContext ctx;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0201")
    @Test
    @DisplayName("session token state repository queries live tokens, touches last used, and revokes once")
    void sessionTokenLifecycleQueriesTouchAndRevoke() {
        SessionTokenRepository tokens = ctx.bean(SessionTokenRepository.class);
        SessionTokenStateRepository state = ctx.bean(SessionTokenStateRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        AuthorId authorA = AuthorId.of("codex:toka-" + suffix);
        AuthorId authorB = AuthorId.of("codex:tokb-" + suffix);
        AuthorId issuer = AuthorId.of("user:owner");

        String hashNoExpiry = Sha256.ofText("no-expiry-" + suffix).hex();
        String hashFuture = Sha256.ofText("future-" + suffix).hex();
        String hashExpired = Sha256.ofText("expired-" + suffix).hex();
        String hashAuthorB = Sha256.ofText("author-b-" + suffix).hex();

        long idNoExpiry = ctx.tx(() -> {
            long id = ids.next(Counter.SESSION_TOKEN);
            tokens.insert(SessionToken.issue(id, authorA, hashNoExpiry, "vt_noexp", issuer, T0, null, "never expires"));
            return id;
        });
        long idFuture = ctx.tx(() -> {
            long id = ids.next(Counter.SESSION_TOKEN);
            tokens.insert(SessionToken.issue(id, authorA, hashFuture, "vt_futur", issuer, T0,
                    T0.plusSeconds(3600), "future expiry"));
            return id;
        });
        long idExpired = ctx.tx(() -> {
            long id = ids.next(Counter.SESSION_TOKEN);
            tokens.insert(SessionToken.issue(id, authorA, hashExpired, "vt_expir", issuer, T0,
                    T0.plusSeconds(60), "expires at 60s"));
            return id;
        });
        long idAuthorB = ctx.tx(() -> {
            long id = ids.next(Counter.SESSION_TOKEN);
            tokens.insert(SessionToken.issue(id, authorB, hashAuthorB, "vt_authb", issuer, T0,
                    T0.plusSeconds(7200), "second author"));
            return id;
        });

        Instant checkAt = T0.plusSeconds(60);

        Optional<SessionToken> foundNoExpiry = state.findLiveByHash(hashNoExpiry, checkAt);
        assertThat(foundNoExpiry).isPresent();
        assertThat(foundNoExpiry.orElseThrow().id()).isEqualTo(idNoExpiry);
        assertThat(foundNoExpiry.orElseThrow().authorId()).isEqualTo(authorA);
        assertThat(foundNoExpiry.orElseThrow().tokenPrefix()).isEqualTo("vt_noexp");
        assertThat(foundNoExpiry.orElseThrow().issuedBy()).isEqualTo(issuer);
        assertThat(foundNoExpiry.orElseThrow().note()).isEqualTo("never expires");
        assertThat(foundNoExpiry.orElseThrow().lastUsedAt()).isNull();

        assertThat(state.findLiveByHash(hashFuture, checkAt)).isPresent();
        assertThat(state.findLiveByHash(hashExpired, checkAt))
                .as("token expiring exactly at now is no longer live").isEmpty();
        assertThat(state.findLiveByHash(Sha256.ofText("absent-" + suffix).hex(), checkAt)).isEmpty();

        assertThat(state.findLiveByAuthor(authorA, checkAt))
                .extracting(SessionToken::id)
                .containsExactly(idNoExpiry, idFuture);
        assertThat(state.findLiveByAuthor(authorB, checkAt))
                .extracting(SessionToken::id)
                .containsExactly(idAuthorB);

        List<SessionToken> unrevokedBefore = state.findAllUnrevoked();
        assertThat(unrevokedBefore).extracting(SessionToken::id)
                .contains(idNoExpiry, idFuture, idExpired, idAuthorB);
        int idxA = indexOfId(unrevokedBefore, idNoExpiry);
        int idxB = indexOfId(unrevokedBefore, idAuthorB);
        assertThat(idxA).isLessThan(idxB);

        Instant usedAt = T0.plusSeconds(90);
        ctx.txVoid(() -> state.touchLastUsed(idFuture, usedAt));
        assertThat(state.findLiveByHash(hashFuture, checkAt).orElseThrow().lastUsedAt()).isEqualTo(usedAt);

        Instant revokedAt = T0.plusSeconds(120);
        assertThat(ctx.tx(() -> state.revoke(idFuture, revokedAt))).isTrue();
        assertThat(ctx.tx(() -> state.revoke(idFuture, revokedAt.plusSeconds(10))))
                .as("revoking an already revoked token returns false").isFalse();
        assertThat(ctx.tx(() -> state.revoke(999_999_999L, revokedAt)))
                .as("revoking a missing token returns false").isFalse();

        assertThat(state.findLiveByHash(hashFuture, checkAt)).isEmpty();
        assertThat(state.findLiveByAuthor(authorA, checkAt)).extracting(SessionToken::id).containsExactly(idNoExpiry);
        assertThat(state.findAllUnrevoked()).extracting(SessionToken::id).doesNotContain(idFuture);

        // Touching a revoked token must not overwrite last_used_at
        ctx.txVoid(() -> state.touchLastUsed(idFuture, revokedAt.plusSeconds(30)));
        SessionToken storedRevoked = tokens.findById(idFuture).orElseThrow();
        assertThat(storedRevoked.revokedAt()).isEqualTo(revokedAt);
        assertThat(storedRevoked.lastUsedAt()).isEqualTo(usedAt);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9958")
    @Test
    @DisplayName("a session token that is revoked after the clock was set back is revoked, at the time it was issued")
    void aTokenIsRevokedAlthoughTheClockWentBack() {
        SessionTokenRepository tokens = ctx.bean(SessionTokenRepository.class);
        SessionTokenStateRepository state = ctx.bean(SessionTokenStateRepository.class);
        String hash = Sha256.ofText("clock-" + UUID.randomUUID()).hex();
        long id = ctx.tx(() -> {
            long next = ctx.bean(IdAllocator.class).next(Counter.SESSION_TOKEN);
            tokens.insert(SessionToken.issue(next, AuthorId.of("codex:tokc-" + UUID.randomUUID().toString().substring(0, 8)),
                    hash, "vt_clock", AuthorId.OWNER, T0, null, "clock"));
            return next;
        });

        assertThat(ctx.tx(() -> state.revoke(id, T0.minusSeconds(1)))).isTrue();

        assertThat(state.findLiveByHash(hash, T0)).isEmpty();
        assertThat(tokens.findById(id).orElseThrow().revokedAt()).isEqualTo(T0);
    }

    private static int indexOfId(List<SessionToken> list, long id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id() == id) {
                return i;
            }
        }
        return -1;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0202")
    @Test
    @DisplayName("common code repository supports transactional reads, versioned updates, direction holds, and cache fallbacks")
    void commonCodeRepositoryHandlesTransactionsOptimisticLockingAndCacheFallbacks() {
        CommonCodeRepository codes = ctx.bean(CommonCodeRepository.class);
        CodeRevisionRepository revisions = ctx.bean(CodeRevisionRepository.class);
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
        CodeValue codeValue = CodeValue.of("bnd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        CommonCode initial = new CommonCode(CodeGroup.RELATION_KIND, codeValue, "초기", "Initial",
                "설명", "Desc", 500, CodeState.ACTIVE, CodeDirection.GIVEN, AuthorId.of("user:owner"));

        try {
            ctx.txVoid(() -> {
                codes.insert(initial);
                revisions.bump();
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

        // Unit check for missing code_revision row and concurrent revision change during loadAll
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
        when(groupSpec.param("g", CodeGroup.ISSUE_CATEGORY.name())).thenReturn(groupSpec);
        when(groupSpec.query(org.mockito.ArgumentMatchers.<RowMapper<CommonCode>>any())).thenReturn(groupQuery);
        when(groupQuery.list()).thenReturn(List.of());
        when(allSpec.query(org.mockito.ArgumentMatchers.<RowMapper<CommonCode>>any())).thenReturn(allQuery);
        when(allQuery.list()).thenReturn(List.of());

        CommonCodeRepository isolated = new CommonCodeRepository(mockJdbc);
        // Missing code_revision row falls back to direct queryCatalog
        when(revQuery.optional()).thenReturn(Optional.empty());
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).isEmpty();

        // Revision changes mid-load (revBefore=1, revAfter=2): returns loaded snapshot without caching stale revision
        when(revQuery.optional()).thenReturn(Optional.of(1L))
                .thenReturn(Optional.of(2L))
                .thenReturn(Optional.of(2L))
                .thenReturn(Optional.of(2L));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).isEmpty();
        // Subsequent stable read (2 -> 2) caches snapshot
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).isEmpty();
        // Lower revision seen after that (1 -> 1) does not regress cache via accumulateAndGet
        when(revQuery.optional()).thenReturn(Optional.of(1L)).thenReturn(Optional.of(1L));
        assertThat(isolated.catalog(CodeGroup.ISSUE_CATEGORY).entries()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0200")
    @Test
    @DisplayName("schema history repository folds identifiers, escapes patterns, validates schema names, and guards succeed")
    void schemaHistoryRepositoryCoversMetadataHelpersValidationAndSucceedFailure(Databases databases)
            throws SQLException {
        DatabaseMetaData upperMeta = mock(DatabaseMetaData.class);
        when(upperMeta.storesUpperCaseIdentifiers()).thenReturn(true);
        assertThat(SchemaHistoryRepository.fold(upperMeta, "ledger_s")).isEqualTo("LEDGER_S");

        DatabaseMetaData lowerMeta = mock(DatabaseMetaData.class);
        when(lowerMeta.storesUpperCaseIdentifiers()).thenReturn(false);
        when(lowerMeta.storesLowerCaseIdentifiers()).thenReturn(true);
        assertThat(SchemaHistoryRepository.fold(lowerMeta, "Ledger_S")).isEqualTo("ledger_s");

        DatabaseMetaData mixedMeta = mock(DatabaseMetaData.class);
        when(mixedMeta.storesUpperCaseIdentifiers()).thenReturn(false);
        when(mixedMeta.storesLowerCaseIdentifiers()).thenReturn(false);
        assertThat(SchemaHistoryRepository.fold(mixedMeta, "Ledger_S")).isEqualTo("Ledger_S");

        DatabaseMetaData nullEscapeMeta = mock(DatabaseMetaData.class);
        when(nullEscapeMeta.getSearchStringEscape()).thenReturn(null);
        assertThat(SchemaHistoryRepository.exactPattern(nullEscapeMeta, "schema_history")).isEqualTo("schema_history");

        DatabaseMetaData emptyEscapeMeta = mock(DatabaseMetaData.class);
        when(emptyEscapeMeta.getSearchStringEscape()).thenReturn("");
        assertThat(SchemaHistoryRepository.exactPattern(emptyEscapeMeta, "schema_history")).isEqualTo("schema_history");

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
        SchemaHistoryRepository repo = new SchemaHistoryRepository(JdbcClient.create(freshSchema.dataSource()),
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
    @DisplayName("receipt completion finishAll handles empty, single, a missing receipt, and short or partial batch counts")
    void receiptCompletionFinishAllCoversBatchErrorPaths() {
        ReceiptRepository receipts = ctx.bean(ReceiptRepository.class);
        ReceiptCompletionRepository completion = ctx.bean(ReceiptCompletionRepository.class);
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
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

        // Batch driver returning [1, 0] reports second key
        JdbcTemplate secondFailedBatch = new JdbcTemplate() {
            @Override
            public <T> int[][] batchUpdate(String sql, Collection<T> batchArgs, int batchSize,
                    ParameterizedPreparedStatementSetter<T> pss) {
                return new int[][] {{1, 0}};
            }
        };
        ReceiptCompletionRepository partialFailRepo = new ReceiptCompletionRepository(jdbc, secondFailedBatch);
        assertThat(partialFailRepo.finishAll(List.of(r3, r4))).isEqualTo(k4);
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
