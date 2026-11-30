// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyState;
import org.veridger.application.attachment.AttachmentMaintenanceService.KeyUse;
import org.veridger.application.attachment.AttachmentMaintenanceService.QuotaDrift;
import org.veridger.application.attachment.AttachmentMaintenanceService.StoredEntry;
import org.veridger.application.attachment.AttachmentStore.Content;
import org.veridger.application.attachment.AttachmentStore.StoredFile;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.OwnerIdentity;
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
            for (StoredFile file : target.listQuarantined()) {
                if (maintenance.keyUse(file.key()).state() == KeyState.IN_USE) {
                    if (move) {
                        target.restore(file.key());
                    }
                    restored++;
                }
            }
            for (StoredFile file : target.list()) {
                KeyUse use = maintenance.keyUse(file.key());
                switch (use.state()) {
                    case IN_USE -> {
                    }
                    case REPLACED -> {
                        if (!now.isBefore(use.replacedAt().plus(properties.orphanGrace()))) {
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
        Set<String> attachmentIds = new LinkedHashSet<>();
        Set<String> missing = new LinkedHashSet<>();
        Set<String> damaged = new LinkedHashSet<>();
        for (StoredEntry entry : maintenance.storedEntries()) {
            String attachmentId = entry.attachment().id();
            attachmentIds.add(attachmentId);
            if (entry.file() == null) {
                damaged.add(attachmentId);
                continue;
            }
            if (entry.current() == null) {
                missing.add(attachmentId);
                continue;
            }
            AttachmentStore target = store.at(entry.current().storageDirectory());
            if (!target.exists(entry.current().storageKey())) {
                missing.add(attachmentId);
                continue;
            }
            try {
                Content verified = target.verify(entry.current().storageKey(), entry.current().keyId());
                if (verified.sizeBytes() != entry.file().sizeBytes()
                        || !Objects.equals(verified.sha256(), entry.file().contentSha256())) {
                    damaged.add(attachmentId);
                }
            } catch (InfrastructureException failure) {
                if (failure.code() != InfrastructureCode.ARTIFACT_CORRUPTED) {
                    // a missing key or a disk that cannot be read says nothing about the file: it is not reported as a damaged
                    // file, the check stops and names the cause
                    throw failure;
                }
                damaged.add(attachmentId);
            }
        }
        damaged.removeAll(missing);
        List<String> unreferenced = maintenance.unreferencedAttachmentIds();
        QuotaDrift quota = maintenance.reconcileQuota(move);
        return new Report(
                attachmentIds.size(),
                orphansQuarantined,
                orphansWaiting,
                replacedQuarantined,
                restored,
                quarantined,
                List.copyOf(missing),
                List.copyOf(damaged),
                unreferenced,
                quota.stagingBytes(),
                quota.keptBytes());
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
