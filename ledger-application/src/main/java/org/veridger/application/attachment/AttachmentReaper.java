// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.UploadStaging;
import org.springframework.stereotype.Component;

/**
 * Removes the uploads that expired before they were finished: the row and its file. An upload whose file cannot be deleted is logged
 * and keeps its row, so that the next run finds it again, and the other uploads are removed without it. The row of a finished upload
 * stays, because it holds the operation key.
 */
@Slf4j
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class AttachmentReaper {

    private static final int BATCH_SIZE = 100;

    private final AttachmentMaintenanceService maintenance;
    private final AttachmentStore store;
    private final Clock clock;

    public int reap() {
        Instant now = clock.instant();
        int removed = 0;
        for (UploadStaging expired : maintenance.expiredUploads(now, BATCH_SIZE)) {
            try {
                if (maintenance.removeExpired(expired.id(), now,
                        () -> store.at(expired.storageDirectory()).remove(expired.storageKey()))) {
                    removed++;
                }
            } catch (InfrastructureException notRemoved) {
                LOG.warn("the file of the expired upload {} was not deleted; the next run tries again", expired.id(), notRemoved);
            }
        }
        return removed;
    }
}
