// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.model.UploadStaging;
import org.springframework.stereotype.Component;

/** Removes the uploads that expired before they were finished: the row and then the file. The row of a finished upload stays, because it holds the operation key. */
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
            if (maintenance.removeExpired(expired.id(), now)) {
                store.at(expired.storageDirectory()).remove(expired.storageKey());
                removed++;
            }
        }
        return removed;
    }
}
