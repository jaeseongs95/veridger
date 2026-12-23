// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.StorageKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional database operations used by {@link AttachmentReaper}, {@link AttachmentCheck}, {@link AttachmentRekey},
 * and {@link AttachmentStartCheck} across the 4-table bundle schema.
 */
@Service
@Transactional
@ConditionalOnAttachments
public class AttachmentMaintenanceService {

    /** Whether a storage key on disk is active, replaced by a newer rev, or unreferenced by any row. */
    public enum KeyState {
        IN_USE,
        REPLACED,
        UNREFERENCED
    }

    /** Storage key status plus replacement timestamp (populated when {@link KeyState#REPLACED}). */
    public record KeyUse(KeyState state, @Nullable Instant replacedAt) {
    }

    /** Counter minus sum, in bytes, for the bytes of open uploads and for the bytes of kept files; both are 0 when they agree. */
    public record QuotaDrift(long stagingBytes, long keptBytes) {

        public boolean drifted() {
            return stagingBytes != 0L || keptBytes != 0L;
        }
    }

    /** One bundle file paired with its highest-rev storage copy; {@code file} or {@code current} is null if missing. */
    public record StoredEntry(Attachment attachment, @Nullable AttachmentFile file,
            @Nullable AttachmentStorage current) {
    }

    /** One page of {@link #storedEntriesAfter}: its entries, the number of bundles it holds and the id to continue after. */
    public record StoredPage(List<StoredEntry> entries, int attachments, String lastId) {
    }

    private final UploadStagingRepository uploads;
    private final AttachmentRepository attachments;
    private final AttachmentFileRepository files;
    private final AttachmentStorageRepository storages;
    private final OwnerAuditRepository audit;
    private final IdAllocator ids;
    private final Clock clock;

    public AttachmentMaintenanceService(
            UploadStagingRepository uploads,
            AttachmentRepository attachments,
            AttachmentFileRepository files,
            AttachmentStorageRepository storages,
            OwnerAuditRepository audit,
            IdAllocator ids,
            Clock clock) {
        this.uploads = uploads;
        this.attachments = attachments;
        this.files = files;
        this.storages = storages;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    @Transactional(readOnly = true)
    public List<UploadStaging> expiredUploads(Instant now, int limit) {
        return uploads.expired(now, limit);
    }

    @Transactional(readOnly = true)
    public List<UploadStaging> completedUploads(int limit) {
        return uploads.completed(limit);
    }

    /** Removes an expired open upload and releases the bytes that it held in the quota gate, in one transaction. */
    @Transactional
    public boolean removeExpired(String uploadId, Instant now) {
        Optional<UploadStaging> row = uploads.findById(uploadId);
        if (row.isEmpty() || !uploads.deleteExpired(uploadId, now)) {
            return false;
        }
        uploads.addStagingBytes(-row.orElseThrow().declaredSize());
        return true;
    }

    /**
     * The counters of the quota gate against the sums of the rows they count. The gate is locked first, so every transaction that
     * changed rows and counters has committed both or neither when the sums are read. With {@code correct} a difference is written
     * back, otherwise it is only reported.
     */
    @Transactional
    public QuotaDrift reconcileQuota(boolean correct) {
        uploads.lockQuotaGate();
        QuotaCounters counters = uploads.quotaCounters();
        QuotaCounters actual = new QuotaCounters(uploads.declaredOpenBytes(), files.totalBytes());
        QuotaDrift drift = new QuotaDrift(counters.stagingBytes() - actual.stagingBytes(),
                counters.keptBytes() - actual.keptBytes());
        if (correct && drift.drifted()) {
            uploads.setQuotaCounters(actual);
        }
        return drift;
    }

    @Transactional
    public boolean removeCompleted(String uploadId) {
        return uploads.deleteCompleted(uploadId);
    }

    @Transactional(readOnly = true)
    public Set<String> keyIdsInUse() {
        Set<String> ids = new LinkedHashSet<>(uploads.openKeyIds());
        ids.addAll(storages.currentKeyIds());
        return Set.copyOf(ids);
    }

    @Transactional(readOnly = true)
    public List<AttachmentStorage> currentCopiesOfKey(String keyId) {
        return storages.currentsOfKey(keyId);
    }

    /**
     * The next page of {@code limit} bundles after {@code afterId} (an empty id starts at the first) with their files and current
     * copies, in id order. The bundle records are read first and the files and copies after them, so a bundle that a concurrent
     * finish added is seen with all its rows or not at all. The next page starts after {@link StoredPage#lastId()}; an empty
     * page ends the walk.
     */
    @Transactional(readOnly = true)
    public StoredPage storedEntriesAfter(String afterId, int limit) {
        List<Attachment> page = attachments.pageAfter(afterId, limit);
        if (page.isEmpty()) {
            return new StoredPage(List.of(), 0, afterId);
        }
        String lastId = page.getLast().id();
        Map<FileRef, AttachmentStorage> currents = new HashMap<>();
        for (AttachmentStorage copy : storages.currentsInRange(afterId, lastId)) {
            currents.put(new FileRef(copy.attachmentId(), copy.seq()), copy);
        }
        Map<String, List<AttachmentFile>> byAttachment = new HashMap<>();
        for (AttachmentFile file : files.inRange(afterId, lastId)) {
            byAttachment.computeIfAbsent(file.attachmentId(), ignored -> new ArrayList<>()).add(file);
        }
        List<StoredEntry> entries = new ArrayList<>();
        for (Attachment attachment : page) {
            List<AttachmentFile> bundleFiles = byAttachment.getOrDefault(attachment.id(), List.of());
            if (bundleFiles.isEmpty()) {
                entries.add(new StoredEntry(attachment, null, null));
                continue;
            }
            for (AttachmentFile file : bundleFiles) {
                entries.add(new StoredEntry(attachment, file, currents.get(new FileRef(file.attachmentId(), file.seq()))));
            }
        }
        return new StoredPage(List.copyOf(entries), page.size(), lastId);
    }

    @Transactional(readOnly = true)
    public List<String> unreferencedAttachmentIds() {
        return attachments.unreferencedIds();
    }

    @Transactional(readOnly = true)
    public boolean holdsStorageKey(StorageKey storageKey) {
        return storages.holdsStorageKey(storageKey) || uploads.holdsStorageKey(storageKey);
    }

    @Transactional(readOnly = true)
    public KeyUse keyUse(StorageKey storageKey) {
        Optional<AttachmentStorage> copy = storages.byStorageKey(storageKey);
        if (copy.isEmpty()) {
            return uploads.holdsStorageKey(storageKey)
                    ? new KeyUse(KeyState.IN_USE, null)
                    : new KeyUse(KeyState.UNREFERENCED, null);
        }
        AttachmentStorage row = copy.orElseThrow();
        Optional<AttachmentStorage> current = storages.current(row.attachmentId(), row.seq());
        if (current.map(c -> Objects.equals(c.storageKey(), storageKey)).orElse(false)) {
            return new KeyUse(KeyState.IN_USE, null);
        }
        Instant replacedAt = storages.at(row.attachmentId(), row.seq(), row.rev() + 1)
                .map(AttachmentStorage::createdAt)
                .orElse(row.createdAt());
        return new KeyUse(KeyState.REPLACED, replacedAt);
    }

    /**
     * Resolves {@link KeyUse} for a batch of disk storage keys in bulk ({@code attachment_storage} and
     * {@code upload_staging}) instead of querying one key at a time.
     */
    @Transactional(readOnly = true)
    public Map<StorageKey, KeyUse> keyUses(@Nullable Collection<StorageKey> storageKeys) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return Map.of();
        }
        List<StorageKey> unique = storageKeys.stream().distinct().toList();
        Map<StorageKey, AttachmentStorageRepository.StoredKeyStatus> statuses = storages.keyStatuses(unique);
        List<StorageKey> missing = new ArrayList<>();
        Map<StorageKey, KeyUse> result = new HashMap<>(unique.size());
        for (StorageKey key : unique) {
            AttachmentStorageRepository.StoredKeyStatus status = statuses.get(key);
            if (status == null) {
                missing.add(key);
            } else if (status.current()) {
                result.put(key, new KeyUse(KeyState.IN_USE, null));
            } else {
                result.put(key, new KeyUse(KeyState.REPLACED, status.replacedAt()));
            }
        }
        if (!missing.isEmpty()) {
            Set<StorageKey> held = uploads.heldStorageKeys(missing);
            for (StorageKey key : missing) {
                result.put(key, new KeyUse(held.contains(key) ? KeyState.IN_USE : KeyState.UNREFERENCED, null));
            }
        }
        return Map.copyOf(result);
    }

    /**
     * Inserts the next revision of a re-encrypted file copy ({@code rev = current.rev() + 1}) when the current copy is still
     * {@code expectedCurrent}. If another rekey already replaced it before our lookup, returns {@code false}; two concurrent
     * rekeys reading the same current copy collide on {@code (attachment_id, seq, rev)} and the loser fails with duplicate key.
     */
    @Transactional
    public boolean addRekeyedFile(String attachmentId, int seq, StorageKey expectedCurrent, StorageKey storageKey,
            String keyId, OwnerIdentity actor) {
        attachments.findById(attachmentId).orElseThrow(() -> new LookupException(LookupCode.ARTIFACT_NOT_FOUND,
                List.of(attachmentId)));
        return storages.current(attachmentId, seq)
                .filter(current -> Objects.equals(current.storageKey(), expectedCurrent))
                .map(current -> {
                    Instant now = now();
                    storages.insert(new AttachmentStorage(attachmentId, seq, current.rev() + 1, storageKey, keyId, now,
                            current.storageDirectory()));
                    audit.insert(new OwnerAuditEntry(ids.next(Counter.OWNER_AUDIT), now, actor.value(),
                            OwnerAction.ATTACHMENT_REKEY, attachmentId, "key " + keyId));
                    return true;
                })
                .orElse(false);
    }

    @Transactional
    public void auditOrphansPurged(OwnerIdentity actor, int count) {
        audit.insert(new OwnerAuditEntry(ids.next(Counter.OWNER_AUDIT), now(), actor.value(),
                OwnerAction.ORPHANS_PURGED, "orphans", count + " files"));
    }

    private record FileRef(String attachmentId, int seq) {
    }
}
