// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.value.StorageKey;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/** Immutable stored copy rows in {@code attachment_storage}: rev 0 on finish, incremented on each rekey. */
@Repository
@Validated
public class AttachmentStorageRepository {

    private static final String CURRENT_FILTER = "NOT EXISTS (SELECT 1 FROM attachment_storage m "
            + "WHERE m.attachment_id = s.attachment_id AND m.seq = s.seq AND m.rev > s.rev)";

    private static final RowMapper<AttachmentStorage> MAPPER = (rs, _) -> new AttachmentStorage(
            rs.getString("attachment_id"),
            rs.getInt("seq"),
            rs.getInt("rev"),
            StorageKey.of(rs.getString("storage_key")),
            rs.getString("key_id"),
            Objects.requireNonNull(UtcTime.read(rs, "created_at")),
            rs.getString("storage_directory"));

    private final JdbcClient jdbc;

    public AttachmentStorageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(@Valid AttachmentStorage storage) {
        jdbc.sql("INSERT INTO attachment_storage (attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                .param(storage.attachmentId())
                .param(storage.seq())
                .param(storage.rev())
                .param(storage.storageKey().hex())
                .param(storage.keyId())
                .param(UtcTime.toDb(storage.createdAt()))
                .param(storage.storageDirectory())
                .update();
    }

    public Optional<AttachmentStorage> current(String attachmentId, int seq) {
        return jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory FROM attachment_storage s "
                + "WHERE s.attachment_id = ? AND s.seq = ? AND " + CURRENT_FILTER)
                .param(attachmentId).param(seq).query(MAPPER).optional();
    }

    /** Batch-loads the highest-revision storage row per file sequence within {@code attachmentId}. */
    public Map<Integer, AttachmentStorage> currentsOfAttachment(String attachmentId) {
        List<AttachmentStorage> rows = jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory "
                + "FROM attachment_storage s WHERE s.attachment_id = ? AND " + CURRENT_FILTER + " ORDER BY s.seq")
                .param(attachmentId).query(MAPPER).list();
        Map<Integer, AttachmentStorage> bySeq = new LinkedHashMap<>(rows.size());
        for (AttachmentStorage row : rows) {
            bySeq.put(row.seq(), row);
        }
        return Map.copyOf(bySeq);
    }

    public int highestRev(String attachmentId, int seq) {
        return jdbc.sql("SELECT COALESCE(MAX(rev), -1) FROM attachment_storage WHERE attachment_id = ? AND seq = ?")
                .param(attachmentId).param(seq).query(Integer.class).single();
    }

    /**
     * The current (highest revision) copy of every file of the bundles with {@code afterId < attachment_id <= uptoId}, in key order.
     * One range of the primary key is read and the last copy of each file is kept, so the rows are not looked up one by one.
     */
    public List<AttachmentStorage> currentsInRange(String afterId, String uptoId) {
        List<AttachmentStorage> copies = jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory "
                + "FROM attachment_storage WHERE attachment_id > ? AND attachment_id <= ? ORDER BY attachment_id, seq, rev")
                .param(afterId).param(uptoId).query(MAPPER).list();
        List<AttachmentStorage> currents = new ArrayList<>(copies.size());
        for (AttachmentStorage copy : copies) {
            AttachmentStorage last = currents.isEmpty() ? null : currents.getLast();
            if (last != null && last.seq() == copy.seq() && Objects.equals(last.attachmentId(), copy.attachmentId())) {
                currents.set(currents.size() - 1, copy);
            } else {
                currents.add(copy);
            }
        }
        return List.copyOf(currents);
    }

    public List<AttachmentStorage> currentsOfKey(String keyId) {
        return jdbc.sql("SELECT s.attachment_id, s.seq, s.rev, s.storage_key, s.key_id, s.created_at, s.storage_directory "
                + "FROM attachment_storage s WHERE " + CURRENT_FILTER + " AND s.key_id = ? "
                + "ORDER BY s.attachment_id, s.seq")
                .param(keyId).query(MAPPER).list();
    }

    public long currentFilesOfKey(String keyId) {
        return jdbc.sql("SELECT COUNT(*) FROM attachment_storage s WHERE " + CURRENT_FILTER + " AND s.key_id = ?")
                .param(keyId).query(Long.class).single();
    }

    public Set<String> currentKeyIds() {
        return new LinkedHashSet<>(jdbc.sql("SELECT DISTINCT s.key_id FROM attachment_storage s WHERE " + CURRENT_FILTER)
                .query((rs, _) -> rs.getString(1)).list());
    }

    public Optional<AttachmentStorage> byStorageKey(StorageKey storageKey) {
        return jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory FROM attachment_storage "
                + "WHERE storage_key = ?")
                .param(storageKey.hex()).query(MAPPER).optional();
    }

    public Optional<AttachmentStorage> at(String attachmentId, int seq, int rev) {
        return jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory FROM attachment_storage "
                + "WHERE attachment_id = ? AND seq = ? AND rev = ?")
                .param(attachmentId).param(seq).param(rev).query(MAPPER).optional();
    }

    public boolean holdsStorageKey(StorageKey storageKey) {
        return jdbc.sql("SELECT COUNT(*) FROM attachment_storage WHERE storage_key = ?")
                .param(storageKey.hex()).query(Long.class).single() > 0;
    }

    public boolean isReplaced(StorageKey storageKey) {
        return jdbc.sql("SELECT COUNT(*) FROM attachment_storage old WHERE old.storage_key = ? AND EXISTS ("
                + "SELECT 1 FROM attachment_storage cur WHERE cur.attachment_id = old.attachment_id "
                + "AND cur.seq = old.seq AND cur.rev > old.rev)")
                .param(storageKey.hex()).query(Long.class).single() > 0;
    }

    /** Instant when the next revision replaced {@code storageKey}, if it has been replaced. */
    public Optional<Instant> replacedAt(StorageKey storageKey) {
        return jdbc.sql("SELECT next_copy.created_at FROM attachment_storage old "
                + "JOIN attachment_storage next_copy ON next_copy.attachment_id = old.attachment_id "
                + "AND next_copy.seq = old.seq AND next_copy.rev = old.rev + 1 "
                + "WHERE old.storage_key = ?")
                .param(storageKey.hex())
                .query((rs, _) -> Objects.requireNonNull(UtcTime.read(rs, "created_at")))
                .optional();
    }

    /** Whether a storage key is the current revision or replaced (with its replacement time). */
    public record StoredKeyStatus(boolean current, @Nullable Instant replacedAt) {
    }

    /** Subset of {@code storageKeys} referenced by any {@code attachment_storage} row. */
    public Set<StorageKey> heldStorageKeys(@Nullable Collection<StorageKey> storageKeys) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return Set.of();
        }
        Set<StorageKey> found = new LinkedHashSet<>();
        for (List<String> chunk : hexChunks(storageKeys)) {
            found.addAll(jdbc.sql("SELECT storage_key FROM attachment_storage WHERE storage_key IN (:keys)")
                    .param("keys", chunk)
                    .query((rs, _) -> StorageKey.of(rs.getString("storage_key")))
                    .list());
        }
        return Set.copyOf(found);
    }

    /** Batch lookup of {@link AttachmentStorage} rows keyed by {@code storage_key}. */
    public Map<StorageKey, AttachmentStorage> byStorageKeys(@Nullable Collection<StorageKey> storageKeys) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return Map.of();
        }
        Map<StorageKey, AttachmentStorage> out = new HashMap<>();
        for (List<String> chunk : hexChunks(storageKeys)) {
            jdbc.sql("SELECT attachment_id, seq, rev, storage_key, key_id, created_at, storage_directory "
                    + "FROM attachment_storage WHERE storage_key IN (:keys)")
                    .param("keys", chunk)
                    .query(MAPPER)
                    .list().forEach(row -> out.put(row.storageKey(), row));
        }
        return Map.copyOf(out);
    }

    /**
     * Batch resolution of whether each {@code storageKey} present in {@code attachment_storage} is the highest
     * revision or has been replaced (including the next revision's timestamp, or the row's own timestamp as fallback).
     */
    public Map<StorageKey, StoredKeyStatus> keyStatuses(@Nullable Collection<StorageKey> storageKeys) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return Map.of();
        }
        Map<StorageKey, StoredKeyStatus> out = new HashMap<>();
        for (List<String> chunk : hexChunks(storageKeys)) {
            jdbc.sql("SELECT s.storage_key, "
                    + "CASE WHEN " + CURRENT_FILTER + " THEN 1 ELSE 0 END AS is_current, "
                    + "next_copy.created_at AS replaced_at, "
                    + "s.created_at AS copy_created_at "
                    + "FROM attachment_storage s "
                    + "LEFT JOIN attachment_storage next_copy "
                    + "  ON next_copy.attachment_id = s.attachment_id "
                    + " AND next_copy.seq = s.seq "
                    + " AND next_copy.rev = s.rev + 1 "
                    + "WHERE s.storage_key IN (:keys)")
                    .param("keys", chunk)
                    .query((rs, _) -> {
                        StorageKey key = StorageKey.of(rs.getString("storage_key"));
                        boolean current = rs.getInt("is_current") == 1;
                        Instant replacedAt = null;
                        if (!current) {
                            Instant nextCreatedAt = UtcTime.read(rs, "replaced_at");
                            replacedAt = nextCreatedAt != null ? nextCreatedAt : UtcTime.read(rs, "copy_created_at");
                        }
                        return Map.entry(key, new StoredKeyStatus(current, replacedAt));
                    })
                    .list().forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(out);
    }

    private static List<List<String>> hexChunks(Collection<StorageKey> storageKeys) {
        return InLists.chunks(storageKeys.stream().map(StorageKey::hex).toList());
    }
}
