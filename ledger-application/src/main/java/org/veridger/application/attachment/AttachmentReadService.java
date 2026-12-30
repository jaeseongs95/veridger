// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only query service for kept attachment bundle metadata (requires no agent attestation or configured disk). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AttachmentReadService {

    private final AttachmentRepository attachments;
    private final AttachmentFileRepository files;
    private final AttachmentStorageRepository storages;

    public Optional<Attachment> find(String attachmentId) {
        return attachments.findById(attachmentId);
    }

    public List<AttachmentFile> filesOf(String attachmentId) {
        return files.ofAttachment(attachmentId);
    }

    public Map<String, List<AttachmentFile>> filesOfAll(Collection<String> attachmentIds) {
        return files.ofAttachments(attachmentIds);
    }

    public Map<String, Instant> createdTimes(Collection<String> attachmentIds) {
        return attachments.createdTimes(attachmentIds);
    }

    public Optional<AttachmentFile> fileAt(String attachmentId, int seq) {
        return files.at(attachmentId, seq);
    }

    public Optional<AttachmentStorage> currentStorage(String attachmentId, int seq) {
        return storages.current(attachmentId, seq);
    }

    public Map<Integer, AttachmentStorage> currentStoragesOf(String attachmentId) {
        return storages.currentsOfAttachment(attachmentId);
    }
}
