// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.Shown;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The manifest size policy shared by the uploader and the owner console. */
@Service
@ConditionalOnAttachments
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AttachmentUploadPolicy {

    public static final int MIN_MANIFEST_KIB = 16;
    public static final int MAX_MANIFEST_KIB = 10_240;

    private final UploadStagingRepository uploads;
    private final OwnerAuditWriter audit;

    public int manifestLimitKiB() {
        return uploads.manifestLimitKiB();
    }

    /** The {@link Shown} of the limit, for the form that changes it. */
    public String shown() {
        return Shown.of(manifestLimitKiB());
    }

    /**
     * Sets the limit; false when it is out of range.
     *
     * @throws org.veridger.domain.error.ConflictException CHANGED_SINCE_READ when the limit is no longer the one that the page
     *         showed ({@code shown}, see {@link #shown()})
     */
    @Transactional
    public boolean setManifestLimitKiB(@Nullable Integer limit, @Nullable String shown, OwnerIdentity owner) {
        if (limit == null || limit < MIN_MANIFEST_KIB || limit > MAX_MANIFEST_KIB) {
            return false;
        }
        uploads.lockQuotaGate();
        Shown.require(shown, shown(), "attachments", "upload-limit");
        if (limit != uploads.manifestLimitKiB()) {
            uploads.setManifestLimitKiB(limit);
            audit.record(owner, OwnerAction.ATTACHMENT_LIMIT, "attachments", limit.toString());
        }
        return true;
    }
}
