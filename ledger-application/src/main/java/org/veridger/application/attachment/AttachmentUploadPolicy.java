// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The manifest size policy shared by the uploader and the owner console. */
@Service
@ConditionalOnAttachments
@Transactional(readOnly = true)
public class AttachmentUploadPolicy {

    public static final int MIN_MANIFEST_KIB = 16;
    public static final int MAX_MANIFEST_KIB = 10_240;

    private final UploadStagingRepository uploads;
    private final OwnerAuditWriter audit;

    public AttachmentUploadPolicy(UploadStagingRepository uploads, OwnerAuditWriter audit) {
        this.uploads = uploads;
        this.audit = audit;
    }

    public int manifestLimitKiB() {
        return uploads.manifestLimitKiB();
    }

    @Transactional
    public boolean setManifestLimitKiB(@Nullable Integer limit, OwnerIdentity owner) {
        if (limit == null || limit < MIN_MANIFEST_KIB || limit > MAX_MANIFEST_KIB) {
            return false;
        }
        uploads.lockQuotaGate();
        if (limit != uploads.manifestLimitKiB()) {
            uploads.setManifestLimitKiB(limit);
            audit.record(owner, OwnerAction.ATTACHMENT_LIMIT, "attachments", limit.toString());
        }
        return true;
    }
}
