// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/** Staging rows of file uploads in progress (and finished rows waiting for the reaper). */
@Repository
@Validated
public class UploadStagingRepository {

    private static final String COLUMNS = "id, attachment_id, seq, owner, operation_key, file_name, media_type, "
            + "declared_size, declared_sha256, received_bytes, stored_bytes, next_sequence, last_chunk_sha256, "
            + "storage_key, key_id, state, expires_at, created_at, updated_at, storage_directory";

    private static final RowMapper<UploadStaging> MAPPER = (rs, _) -> {
        String lastChunkSha256 = rs.getString("last_chunk_sha256");
        return new UploadStaging(
                rs.getString("id"),
                rs.getString("attachment_id"),
                rs.getInt("seq"),
                AuthorId.of(rs.getString("owner")),
                rs.getString("operation_key"),
                rs.getString("file_name"),
                rs.getString("media_type"),
                rs.getLong("declared_size"),
                Sha256.of(rs.getString("declared_sha256")),
                rs.getLong("received_bytes"),
                rs.getLong("stored_bytes"),
                rs.getLong("next_sequence"),
                lastChunkSha256 == null ? null : Sha256.of(lastChunkSha256),
                StorageKey.of(rs.getString("storage_key")),
                rs.getString("key_id"),
                UploadState.valueOf(rs.getString("state")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "updated_at")),
                rs.getString("storage_directory"));
    };

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public UploadStagingRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    /**
     * Acquires an ANSI row lock on the single-row {@code upload_quota_gate} table for the caller's transaction so
     * concurrent {@code artifact_begin} requests serialize idempotent key lookup and quota accounting.
     */
    // ceiling: single-row ANSI gate serializing upload begin quota checks; shard by owner if begin throughput requires it.
    public void lockQuotaGate() {
        requireGateRow(jdbc.sql("UPDATE upload_quota_gate SET revision = revision + 1 WHERE id = 1").update());
    }

    /**
     * The two sums of the quota gate: the declared bytes of the open uploads and the bytes of the kept files. Read after
     * {@link #lockQuotaGate()} inside the serialized section, or without the lock for a pre-flight that may be stale.
     */
    public QuotaCounters quotaCounters() {
        return jdbc.sql("SELECT staging_bytes, kept_bytes FROM upload_quota_gate WHERE id = 1")
                .query((rs, _) -> new QuotaCounters(rs.getLong("staging_bytes"), rs.getLong("kept_bytes")))
                .single();
    }

    /** Adds {@code delta} (negative to release) to the bytes that open uploads hold; call in the transaction that changes the rows. */
    public void addStagingBytes(long delta) {
        changeCounters(delta, 0L);
    }

    /** Moves {@code bytes} from the open uploads to the kept files; call in the transaction that completes the rows. */
    public void moveStagingToKept(long bytes) {
        changeCounters(-bytes, bytes);
    }

    /** Replaces both counters (the correction of the attachment check); call after {@link #lockQuotaGate()}. */
    public void setQuotaCounters(@Valid QuotaCounters counters) {
        requireGateRow(jdbc.sql("UPDATE upload_quota_gate SET staging_bytes = ?, kept_bytes = ? WHERE id = 1")
                .param(counters.stagingBytes()).param(counters.keptBytes()).update());
    }

    private void changeCounters(long stagingDelta, long keptDelta) {
        requireGateRow(jdbc.sql("UPDATE upload_quota_gate SET staging_bytes = staging_bytes + ?, kept_bytes = kept_bytes + ? "
                + "WHERE id = 1").param(stagingDelta).param(keptDelta).update());
    }

    private static void requireGateRow(int rows) {
        if (rows != 1) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION,
                    List.of("upload_quota_gate row missing"));
        }
    }

    /** The bytes held by open uploads and by kept files, as the gate counts them. */
    public record QuotaCounters(@PositiveOrZero long stagingBytes, @PositiveOrZero long keptBytes) {
    }

    public int manifestLimitKiB() {
        return jdbc.sql("SELECT manifest_limit_kib FROM upload_quota_gate WHERE id = 1").query(Integer.class).single();
    }

    public void setManifestLimitKiB(int limit) {
        jdbc.sql("UPDATE upload_quota_gate SET manifest_limit_kib = ? WHERE id = 1").param(limit).update();
    }

    public void insert(@Valid UploadStaging row) {
        Sha256 lastChunkSha256 = row.lastChunkSha256();
        jdbc.sql("INSERT INTO upload_staging (id, attachment_id, seq, owner, operation_key, file_name, media_type, "
                + "declared_size, declared_sha256, received_bytes, stored_bytes, next_sequence, last_chunk_sha256, "
                + "storage_key, key_id, state, expires_at, created_at, updated_at, storage_directory) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .param(row.id())
                .param(row.attachmentId())
                .param(row.seq())
                .param(row.owner().value())
                .param(row.operationKey())
                .param(row.fileName())
                .param(row.mediaType())
                .param(row.declaredSize())
                .param(row.declaredSha256().hex())
                .param(row.receivedBytes())
                .param(row.storedBytes())
                .param(row.nextSequence())
                .param(lastChunkSha256 == null ? null : lastChunkSha256.hex())
                .param(row.storageKey().hex())
                .param(row.keyId())
                .param(row.state().name())
                .param(UtcTime.toDb(row.expiresAt()))
                .param(UtcTime.toDb(row.createdAt()))
                .param(UtcTime.toDb(row.updatedAt()))
                .param(row.storageDirectory())
                .update();
    }

    public Optional<UploadStaging> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM upload_staging WHERE id = ?")
                .param(id).query(MAPPER).optional();
    }

    public List<UploadStaging> findByOwnerAndOperationKey(String owner, String operationKey) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM upload_staging WHERE owner = ? AND operation_key = ? ORDER BY seq")
                .param(owner).param(operationKey).query(MAPPER).list();
    }

    public List<UploadStaging> findByAttachmentId(String attachmentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM upload_staging WHERE attachment_id = ? ORDER BY seq")
                .param(attachmentId).query(MAPPER).list();
    }

    /** Open bundles of {@code owner} (one begin creates one or more rows under the same {@code attachment_id}). */
    public long countOpenBundles(String owner) {
        return jdbc.sql("SELECT COUNT(DISTINCT attachment_id) FROM upload_staging WHERE owner = ? AND state = ?")
                .param(owner).param(UploadState.STAGING.name()).query(Long.class).single();
    }

    /** The sum that {@link QuotaCounters#stagingBytes()} counts: a scan of the open rows, for the check that compares the two. */
    public long declaredOpenBytes() {
        return jdbc.sql("SELECT COALESCE(SUM(declared_size), 0) FROM upload_staging WHERE state = ?")
                .param(UploadState.STAGING.name()).query(Long.class).single();
    }

    /** Conditional advance of one staging upload row (design 4.4 step 4). */
    public boolean advance(String id, @PositiveOrZero long expectedSequence, @PositiveOrZero long storedBytes,
            @PositiveOrZero long receivedBytes, Sha256 chunkSha256, Instant newExpiresAt, Instant updatedAt) {
        int rows = jdbc.sql("UPDATE upload_staging SET stored_bytes = ?, received_bytes = ?, next_sequence = ?, "
                + "last_chunk_sha256 = ?, expires_at = ?, updated_at = ? "
                + "WHERE id = ? AND state = ? AND next_sequence = ?")
                .param(storedBytes)
                .param(receivedBytes)
                .param(expectedSequence + 1)
                .param(chunkSha256.hex())
                .param(UtcTime.toDb(newExpiresAt))
                .param(UtcTime.toDb(updatedAt))
                .param(id)
                .param(UploadState.STAGING.name())
                .param(expectedSequence)
                .update();
        return rows == 1;
    }

    /** Extends the expiry of every open file of the same bundle together so no file expires before its siblings finish. */
    public void extendBundle(String attachmentId, Instant expiresAt, Instant updatedAt) {
        jdbc.sql("UPDATE upload_staging SET expires_at = ?, updated_at = ? WHERE attachment_id = ? AND state = ?")
                .param(UtcTime.toDb(expiresAt))
                .param(UtcTime.toDb(updatedAt))
                .param(attachmentId)
                .param(UploadState.STAGING.name())
                .update();
    }

    /** Marks one open upload row as COMPLETED on finish. */
    public boolean complete(String id, @PositiveOrZero long finalStoredBytes, Instant updatedAt) {
        int rows = jdbc.sql("UPDATE upload_staging SET state = ?, stored_bytes = ?, updated_at = ? "
                + "WHERE id = ? AND state = ?")
                .param(UploadState.COMPLETED.name())
                .param(finalStoredBytes)
                .param(UtcTime.toDb(updatedAt))
                .param(id)
                .param(UploadState.STAGING.name())
                .update();
        return rows == 1;
    }

    public Set<String> openKeyIds() {
        return new LinkedHashSet<>(jdbc.sql("SELECT DISTINCT key_id FROM upload_staging WHERE state = ?")
                .param(UploadState.STAGING.name()).query((rs, _) -> rs.getString(1)).list());
    }

    public boolean holdsStorageKey(StorageKey storageKey) {
        return jdbc.sql("SELECT COUNT(*) FROM upload_staging WHERE storage_key = ?")
                .param(storageKey.hex()).query(Long.class).single() > 0;
    }

    /** Subset of {@code storageKeys} referenced by any {@code upload_staging} row. */
    public Set<StorageKey> heldStorageKeys(@Nullable Collection<StorageKey> storageKeys) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return Set.of();
        }
        Set<StorageKey> found = new LinkedHashSet<>();
        for (List<String> chunk : InLists.chunks(storageKeys.stream().map(StorageKey::hex).toList())) {
            found.addAll(jdbc.sql("SELECT storage_key FROM upload_staging WHERE storage_key IN (:keys)")
                    .param("keys", chunk)
                    .query((rs, _) -> StorageKey.of(rs.getString("storage_key")))
                    .list());
        }
        return Set.copyOf(found);
    }

    public List<UploadStaging> expired(Instant now, int limit) {
        String statement = sql.applyLimit(
                "SELECT " + COLUMNS + " FROM upload_staging WHERE state = :staging AND expires_at <= :now ORDER BY expires_at, id",
                ":row_count");
        return jdbc.sql(statement).param("staging", UploadState.STAGING.name()).param("now", UtcTime.toDb(now))
                .param("row_count", limit).query(MAPPER).list();
    }

    public List<UploadStaging> completed(int limit) {
        String statement = sql.applyLimit(
                "SELECT " + COLUMNS + " FROM upload_staging WHERE state = :completed ORDER BY updated_at, id",
                ":row_count");
        return jdbc.sql(statement).param("completed", UploadState.COMPLETED.name()).param("row_count", limit)
                .query(MAPPER).list();
    }

    public boolean deleteExpired(String id, Instant now) {
        return jdbc.sql("DELETE FROM upload_staging WHERE id = ? AND state = ? AND expires_at <= ?")
                .param(id).param(UploadState.STAGING.name()).param(UtcTime.toDb(now)).update() == 1;
    }

    public boolean deleteCompleted(String id) {
        return jdbc.sql("DELETE FROM upload_staging WHERE id = ? AND state = ?")
                .param(id).param(UploadState.COMPLETED.name()).update() == 1;
    }
}
