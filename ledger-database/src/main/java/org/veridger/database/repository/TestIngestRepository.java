// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * The uploaded files of test results and manifests ({@code test_ingest}) and the stored chunks of their bytes
 * ({@code test_ingest_file}, one row and one stored file for each chunk). A row of {@code test_ingest} is kept for good; the rows
 * of its chunks are deleted when its bytes are purged. Like every repository it joins the transaction of its caller and opens
 * none.
 */
@Repository
@Validated
public class TestIngestRepository {

    /** One uploaded file. */
    public record Ingest(String id, String projectId, @Nullable String milestoneId, @Nullable String runId,
            String fileSha256, @PositiveOrZero long byteSize, TestIngestFormat format, String parserVersion,
            TestIngestState state, @Positive @Nullable Long errorLine, @Nullable String errorText, String createdBy,
            Instant createdAt, Instant purgeAfter, @Nullable String targetMilestones, boolean unlinkMissing)
            implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when(format != TestIngestFormat.MANIFEST_NDJSON && milestoneId == null, "milestone_id",
                            ValidationReason.REQUIRED_WHEN_SET, "a file of results")
                    .list();
        }

        public Ingest(String id, String projectId, @Nullable String milestoneId, @Nullable String runId,
                String fileSha256, long byteSize, TestIngestFormat format, String parserVersion, TestIngestState state,
                @Nullable Long errorLine, @Nullable String errorText, String createdBy, Instant createdAt,
                Instant purgeAfter) {
            this(id, projectId, milestoneId, runId, fileSha256, byteSize, format, parserVersion, state, errorLine,
                    errorText, createdBy, createdAt, purgeAfter, null, false);
        }
    }

    /** One stored chunk of the bytes of a file. */
    public record Chunk(@PositiveOrZero int chunkNo, String storageKey, String keyId, @PositiveOrZero long byteSize, String chunkSha256) {
    }

    /** What the chunks of a file hold so far: their bytes, their count and the SHA-256 of the last one. */
    public record Received(long bytes, int chunks, @Nullable String lastChunkSha256) {
    }

    private static final String COLUMNS = "id, project_id, milestone_id, run_id, file_sha256, byte_size, file_format, "
            + "parser_version, state, error_line, error_text, created_by, created_at, purge_after, target_milestones, "
            + "unlink_missing_flag";

    private static final List<String> CHUNK_COLUMNS = List.of("ingest_id", "chunk_no", "storage_key", "key_id",
            "byte_size", "chunk_sha256", "created_at");

    /** Primary key of {@code test_ingest_file}; {@code uq_test_ingest_file_key} on {@code storage_key} still fails. */
    private static final List<String> CHUNK_KEY = List.of("ingest_id", "chunk_no");
    /** The states of a file whose bytes are kept. Nearly every old row is PURGED, so the reads name the others. */
    private static final List<String> KEPT = Arrays.stream(TestIngestState.values())
            .filter(state -> state != TestIngestState.PURGED).map(TestIngestState::name).toList();

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TestIngestRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public void insert(@Valid Ingest i) {
        jdbc.sql("INSERT INTO test_ingest (" + COLUMNS + ") VALUES (:id, :project, :milestone, :run, :sha, :size, :format, "
                + ":parser, :state, :line, :text, :by, :at, :purge, :targets, :unlink)")
                .param("id", i.id()).param("project", i.projectId()).param("milestone", i.milestoneId(), Types.VARCHAR)
                .param("run", i.runId(), Types.VARCHAR).param("sha", i.fileSha256()).param("size", i.byteSize())
                .param("format", i.format().name()).param("parser", i.parserVersion()).param("state", i.state().name())
                .param("line", i.errorLine(), Types.BIGINT).param("text", i.errorText(), Types.VARCHAR)
                .param("by", i.createdBy()).param("at", UtcTime.toDb(i.createdAt()))
                .param("purge", UtcTime.toDb(i.purgeAfter()))
                .param("targets", i.targetMilestones(), Types.VARCHAR)
                .param("unlink", i.unlinkMissing() ? 1 : 0).update();
    }

    public Optional<Ingest> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ingest WHERE id = :id").param("id", id)
                .query((rs, _) -> row(rs)).optional();
    }

    /** The latest file uploaded for a run (a run key that begins again after a failed file gets a new one). */
    public Optional<Ingest> ofRun(String project, String runId) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + COLUMNS + " FROM test_ingest "
                + "WHERE project_id = :project AND run_id = :run ORDER BY created_at DESC, id DESC", ":row_count"))
                .param("project", project).param("run", runId).param("row_count", 1)
                .query((rs, _) -> row(rs)).optional();
    }

    /** The latest uploaded file for each run of the project in {@code runIds}, keyed by run id (looked up in chunks). */
    public Map<String, Ingest> latestOfRuns(String project, Collection<String> runIds) {
        Map<String, Ingest> out = new LinkedHashMap<>();
        for (List<String> chunk : InLists.chunks(runIds)) {
            jdbc.sql("SELECT " + COLUMNS + " FROM test_ingest WHERE project_id = :project AND run_id IN (:ids) "
                    + "ORDER BY created_at DESC, id DESC")
                    .param("project", project).param("ids", chunk).query((rs, _) -> row(rs)).list()
                    .forEach(i -> out.putIfAbsent(Objects.requireNonNull(i.runId()), i));
        }
        return out;
    }

    /**
     * The latest staged file of a manifest of the author for the project (and optional milestone) with that SHA-256 and
     * size: a manifest staged again answers it.
     */
    public Optional<Ingest> stagedManifest(String project, @Nullable String milestone, String author, String sha256,
            long size) {
        return stagedManifest(project, milestone, null, false, author, sha256, size);
    }

    /**
     * The latest staged file of a manifest matching project, target milestones, unlink-missing flag, author, SHA-256,
     * and size.
     */
    public Optional<Ingest> stagedManifest(String project, @Nullable String milestone,
            @Nullable String targetMilestones, boolean unlinkMissing, String author, String sha256, long size) {
        StringBuilder sql = new StringBuilder("SELECT ").append(COLUMNS)
                .append(" FROM test_ingest WHERE project_id = :project AND created_by = :by AND file_sha256 = :sha ")
                .append("AND byte_size = :size AND file_format = :manifest AND run_id IS NULL ")
                .append("AND state = :staged AND unlink_missing_flag = :unlink ");
        if (milestone == null) {
            sql.append("AND milestone_id IS NULL ");
        } else {
            sql.append("AND milestone_id = :milestone ");
        }
        if (targetMilestones == null) {
            sql.append("AND target_milestones IS NULL ");
        } else {
            sql.append("AND target_milestones = :targets ");
        }
        sql.append("ORDER BY created_at DESC, id DESC");
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql.toString(), ":row_count"))
                .param("project", project).param("by", author).param("sha", sha256).param("size", size)
                .param("manifest", TestIngestFormat.MANIFEST_NDJSON.name()).param("staged", TestIngestState.STAGED.name())
                .param("unlink", unlinkMissing ? 1 : 0).param("row_count", 1);
        if (milestone != null) {
            spec = spec.param("milestone", milestone);
        }
        if (targetMilestones != null) {
            spec = spec.param("targets", targetMilestones);
        }
        return spec.query((rs, _) -> row(rs)).optional();
    }

    /** How many unexpired files of the project are staged: uploaded or being uploaded and not read yet. */
    public int stagedInProject(String project, Instant now) {
        return jdbc.sql("SELECT COUNT(*) FROM test_ingest WHERE project_id = :project AND state = :staged "
                + "AND purge_after > :now")
                .param("project", project).param("staged", TestIngestState.STAGED.name())
                .param("now", UtcTime.toDb(now)).query(Integer.class).single();
    }

    /** How many unexpired files of the author are staged, in any project. */
    public int stagedByAuthor(String author, Instant now) {
        return jdbc.sql("SELECT COUNT(*) FROM test_ingest WHERE created_by = :by AND state = :staged "
                + "AND purge_after > :now")
                .param("by", author).param("staged", TestIngestState.STAGED.name())
                .param("now", UtcTime.toDb(now)).query(Integer.class).single();
    }

    /** The declared bytes of every file whose bytes are kept (any state but PURGED): what the budget counts. */
    public long keptBytes() {
        return jdbc.sql("SELECT COALESCE(SUM(byte_size), 0) FROM test_ingest WHERE state IN (:kept)")
                .param("kept", KEPT).query(Long.class).single();
    }

    public Received received(String ingestId) {
        List<Chunk> chunks = chunks(ingestId);
        long bytes = chunks.stream().mapToLong(Chunk::byteSize).sum();
        return new Received(bytes, chunks.size(), chunks.isEmpty() ? null : chunks.getLast().chunkSha256());
    }

    /** The chunks of a file in their order. */
    public List<Chunk> chunks(String ingestId) {
        return jdbc.sql("SELECT chunk_no, storage_key, key_id, byte_size, chunk_sha256 FROM test_ingest_file "
                + "WHERE ingest_id = :id ORDER BY chunk_no").param("id", ingestId)
                .query((rs, _) -> new Chunk(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5)))
                .list();
    }

    /**
     * Records a stored chunk; returns {@code false} when {@code (ingest_id, chunk_no)} was already recorded (a race
     * this request lost) while keeping the transaction usable. A collision on {@code storage_key}
     * ({@code uq_test_ingest_file_key}) still fails with a unique-key error.
     */
    public boolean insertChunk(String ingestId, @Valid Chunk c, Instant at) {
        return sqlBuilder.generateInsertUnlessKey("test_ingest_file", CHUNK_COLUMNS, CHUNK_KEY).insert(jdbc,
                statement -> statement.param("ingest_id", ingestId).param("chunk_no", c.chunkNo())
                        .param("storage_key", c.storageKey()).param("key_id", c.keyId())
                        .param("byte_size", c.byteSize()).param("chunk_sha256", c.chunkSha256())
                        .param("created_at", UtcTime.toDb(at)));
    }

    /** The storage keys among {@code keys} that a chunk row names: a stored chunk file whose key is not here has no row. */
    public Set<String> recordedKeys(Collection<String> keys) {
        Set<String> found = new HashSet<>();
        for (List<String> chunk : InLists.chunks(keys)) {
            found.addAll(jdbc.sql("SELECT storage_key FROM test_ingest_file WHERE storage_key IN (:keys)")
                    .param("keys", chunk).query((rs, _) -> rs.getString(1)).list());
        }
        return found;
    }

    /** The file was read and its results published; its bytes are kept until {@code purgeAfter}. */
    public void markParsed(String id, String parserVersion, Instant purgeAfter) {
        requireOne(id, jdbc.sql("UPDATE test_ingest SET state = :parsed, parser_version = :parser, purge_after = :purge "
                + "WHERE id = :id AND state = :staged").param("parser", parserVersion)
                .param("parsed", TestIngestState.PARSED.name()).param("staged", TestIngestState.STAGED.name())
                .param("purge", UtcTime.toDb(purgeAfter)).param("id", id).update());
    }

    /** The file could not be read; only the line and a short reason are kept, never its content. */
    public void markFailed(String id, String parserVersion, Instant purgeAfter, @Positive @Nullable Long line,
            @Nullable String text) {
        requireOne(id, jdbc.sql("UPDATE test_ingest SET state = :failed, parser_version = :parser, purge_after = :purge, "
                + "error_line = :line, error_text = :text WHERE id = :id AND state = :staged")
                .param("failed", TestIngestState.FAILED.name()).param("staged", TestIngestState.STAGED.name())
                .param("parser", parserVersion).param("purge", UtcTime.toDb(purgeAfter)).param("line", line, Types.BIGINT)
                .param("text", text, Types.VARCHAR).param("id", id).update());
    }

    private static void requireOne(String id, int updated) {
        if (updated != 1) {
            throw new IllegalStateException("the upload is no longer staged: " + id);
        }
    }

    /** The bytes of the file were deleted; the row stays. */
    public void markPurged(String id) {
        jdbc.sql("DELETE FROM test_ingest_file WHERE ingest_id = :id").param("id", id).update();
        jdbc.sql("UPDATE test_ingest SET state = :purged WHERE id = :id").param("purged", TestIngestState.PURGED.name())
                .param("id", id).update();
    }

    /**
     * Files whose bytes are due to be deleted: read or failed files past their retention, and staged files past
     * {@code purge_after} (left unfinished), oldest first.
     */
    public List<Ingest> due(Instant now, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT " + COLUMNS + " FROM test_ingest WHERE state IN (:kept) "
                + "AND purge_after < :now ORDER BY purge_after, id", ":row_count"))
                .param("kept", KEPT).param("now", UtcTime.toDb(now)).param("row_count", limit)
                .query((rs, _) -> row(rs)).list();
    }

    private static Ingest row(ResultSet rs) throws SQLException {
        long line = rs.getLong("error_line");
        Long errorLine = rs.wasNull() ? null : line;
        return new Ingest(rs.getString("id"), rs.getString("project_id"), rs.getString("milestone_id"),
                rs.getString("run_id"), rs.getString("file_sha256"), rs.getLong("byte_size"),
                TestIngestFormat.valueOf(rs.getString("file_format")), rs.getString("parser_version"),
                TestIngestState.valueOf(rs.getString("state")), errorLine, rs.getString("error_text"),
                rs.getString("created_by"), Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "purge_after")),
                rs.getString("target_milestones"), rs.getInt("unlink_missing_flag") == 1);
    }
}
