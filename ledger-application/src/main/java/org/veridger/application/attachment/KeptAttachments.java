// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.attachment.UploadCommands.KeptFile;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.value.AuthorId;

/** The attachments whose upload has finished: their files and where the content of each is stored. */
@Component
@RequiredArgsConstructor
public class KeptAttachments {

    private final AttachmentRepository attachments;
    private final AttachmentFileRepository files;
    private final AttachmentStorageRepository storages;

    Optional<Attachment> find(String attachmentId) {
        return attachments.findById(attachmentId);
    }

    /** Makes the attachment of the completed files of an upload. */
    void keep(String attachmentId, AuthorId owner, List<UploadStaging> rows, Instant now) {
        attachments.insert(new Attachment(attachmentId, owner, now));
        for (UploadStaging row : rows) {
            files.insert(new AttachmentFile(attachmentId, row.seq(), row.fileName(), row.mediaType(),
                    row.declaredSize(), row.declaredSha256()));
            storages.insert(new AttachmentStorage(attachmentId, row.seq(), 0, row.storageKey(), row.keyId(), now,
                    row.storageDirectory()));
        }
    }

    List<KeptFile> files(String attachmentId) {
        return files.ofAttachment(attachmentId).stream()
                .map(f -> new KeptFile(f.seq(), f.fileName(), f.mediaType(), f.sizeBytes(), f.contentSha256().hex()))
                .toList();
    }

    /** A file of the attachment with the place of its current content. */
    FileView fileView(Attachment attachment, int seq) {
        String attachmentId = attachment.id();
        if (seq < 0) {
            throw UploadService.notFound(attachmentId);
        }
        AttachmentFile file = files.at(attachmentId, seq).orElseThrow(() -> UploadService.notFound(attachmentId));
        AttachmentStorage current = storages.current(attachmentId, seq).orElseThrow(() -> UploadService.notFound(attachmentId));
        return new FileView(attachment, file, current);
    }
}
