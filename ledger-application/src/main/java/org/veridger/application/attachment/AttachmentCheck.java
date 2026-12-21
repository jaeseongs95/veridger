// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyState;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyUse;
import org.veridger.application.attachment.AttachmentMaintenanceService.QuotaDrift;
import org.veridger.application.attachment.AttachmentMaintenanceService.StoredEntry;
import org.veridger.application.attachment.AttachmentMaintenanceService.StoredPage;
import org.veridger.application.attachment.AttachmentStore.Content;
import org.veridger.application.attachment.AttachmentStore.StoredFile;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.StorageKey;
import org.springframework.stereotype.Component;

/**
 * Reconciles the attachment directory, quarantine folder, keys, and bundle metadata rows (ATA-008). Moves nothing when
 * {@code move = false}; never deletes automatically except on explicit {@link #purgeQuarantine(OwnerIdentity)}.
 */
@Component
@ConditionalOnAttachments
public class AttachmentCheck {

    public record Report(
            int attachments,
            int orphansQuarantined,
            int orphansWaiting,
            int replacedQuarantined,
            int restored,
            int quarantined,
            List<String> missing,
            List<String> damaged,
            List<String> unreferenced,
            long stagingBytesDrift,
            long keptBytesDrift) {

        public Report {
            missing = List.copyOf(missing);
            damaged = List.copyOf(damaged);
            unreferenced = List.copyOf(unreferenced);
        }

        /** Whether a counter of the upload quota differed from the sum it counts (it is corrected unless the check only previews). */
        public boolean quotaDrifted() {
            return stagingBytesDrift != 0L || keptBytesDrift != 0L;
        }

        public boolean clean() {
            return missing.isEmpty() && damaged.isEmpty();
        }
    }

    /** The bundles that one page of the check reads (its files and copies with them). */
    private static final int STORED_PAGE = 1000;

    private final AttachmentMaintenanceService maintenance;
    private final AttachmentStore store;
    private final AttachmentProperties properties;
    private final Clock clock;
    private final AttachmentLocations locations;

    public AttachmentCheck(
            AttachmentMaintenanceService maintenance,
            AttachmentStore store,
            AttachmentProperties properties,
            Clock clock, AttachmentLocations locations) {
        this.maintenance = maintenance;
        this.store = store;
        this.properties = properties;
        this.clock = clock;
        this.locations = locations;
    }

    public Report run(boolean move) {
        Instant now = clock.instant();
        int restored = 0;
        int orphansQuarantined = 0;
        int orphansWaiting = 0;
        int replacedQuarantined = 0;
        int quarantined = 0;
        for (AttachmentStore target : locations.stores(store)) {
            target.prepare();
            List<StoredFile> quarantinedFiles = target.listQuarantined();
            Map<StorageKey, KeyUse> quarantinedUses = maintenance.keyUses(
                    quarantinedFiles.stream().map(StoredFile::key).toList());
            for (StoredFile file : quarantinedFiles) {
                KeyUse use = quarantinedUses.getOrDefault(file.key(), new KeyUse(KeyState.UNREFERENCED, null));
                if (use.state() == KeyState.IN_USE) {
                    if (move) {
                        target.restore(file.key());
                    }
                    restored++;
                }
            }
            List<StoredFile> activeFiles = target.list();
            Map<StorageKey, KeyUse> activeUses = maintenance.keyUses(
                    activeFiles.stream().map(StoredFile::key).toList());
            for (StoredFile file : activeFiles) {
                KeyUse use = activeUses.getOrDefault(file.key(), new KeyUse(KeyState.UNREFERENCED, null));
                switch (use.state()) {
                    case IN_USE -> {
                    }
                    case REPLACED -> {
                        if (!now.isBefore(Objects.requireNonNull(use.replacedAt()).plus(properties.orphanGrace()))) {
                            if (move) {
                                target.quarantine(file.key());
                            }
                            replacedQuarantined++;
                        }
                    }
                    case UNREFERENCED -> {
                        if (!now.isBefore(file.lastModified().plus(properties.orphanGrace()))) {
                            if (move) {
                                target.quarantine(file.key());
                            }
                            orphansQuarantined++;
                        } else {
                            orphansWaiting++;
                        }
                    }
                }
            }
            quarantined += target.listQuarantined().size();
        }
        int attachmentCount = 0;
        Map<String, Attachment> missing = new HashMap<>();
        Map<String, Attachment> damaged = new HashMap<>();
        String after = "";
        // the bundles are read in pages by id: the check holds one page, not every row of three tables
        for (StoredPage page = maintenance.storedEntriesAfter(after, STORED_PAGE); !page.entries().isEmpty();
                page = maintenance.storedEntriesAfter(after, STORED_PAGE)) {
            after = page.lastId();
            attachmentCount += page.attachments();
            for (StoredEntry entry : page.entries()) {
                Attachment attachment = entry.attachment();
                if (entry.file() == null) {
                    damaged.put(attachment.id(), attachment);
                    continue;
                }
                if (entry.current() == null) {
                    missing.put(attachment.id(), attachment);
                    continue;
                }
                AttachmentStore target = store.at(entry.current().storageDirectory());
                if (!target.exists(entry.current().storageKey())) {
                    missing.put(attachment.id(), attachment);
                    continue;
                }
                try {
                    Content verified = target.verify(entry.current().storageKey(), entry.current().keyId());
                    if (verified.sizeBytes() != entry.file().sizeBytes()
                            || !Objects.equals(verified.sha256(), entry.file().contentSha256())) {
                        damaged.put(attachment.id(), attachment);
                    }
                } catch (InfrastructureException failure) {
                    if (failure.code() != InfrastructureCode.ARTIFACT_CORRUPTED) {
                        // a missing key or a disk that cannot be read says nothing about the file: it is not reported as a damaged
                        // file, the check stops and names the cause
                        throw failure;
                    }
                    damaged.put(attachment.id(), attachment);
                }
            }
        }
        damaged.keySet().removeAll(missing.keySet());
        List<String> unreferenced = maintenance.unreferencedAttachmentIds();
        QuotaDrift quota = maintenance.reconcileQuota(move);
        return new Report(
                attachmentCount,
                orphansQuarantined,
                orphansWaiting,
                replacedQuarantined,
                restored,
                quarantined,
                inCreationOrder(missing),
                inCreationOrder(damaged),
                unreferenced,
                quota.stagingBytes(),
                quota.keptBytes());
    }

    /** The ids in the order the report always listed them: by creation time of the bundle, then by id. */
    private static List<String> inCreationOrder(Map<String, Attachment> found) {
        return found.values().stream()
                .sorted(Comparator.comparing(Attachment::createdAt).thenComparing(Attachment::id))
                .map(Attachment::id)
                .toList();
    }

    /**
     * Deletes the files in the quarantine that no row names. A file whose row exists again (a restore) is not deleted: a following
     * {@link #run(boolean) run} moves it back.
     */
    public int purgeQuarantine(OwnerIdentity actor) {
        int deleted = 0;
        for (AttachmentStore target : locations.stores(store)) {
            deleted += target.purgeQuarantine(key -> maintenance.keyUse(key).state() != KeyState.IN_USE);
        }
        if (deleted > 0) {
            maintenance.auditOrphansPurged(actor, deleted);
        }
        return deleted;
    }
}
