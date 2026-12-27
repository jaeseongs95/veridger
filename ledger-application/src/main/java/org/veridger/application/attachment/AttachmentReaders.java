// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;

/** Decides who may read an attachment. */
@Component
@RequiredArgsConstructor
public class AttachmentReaders {

    private final WriteGate gate;
    private final AttachmentRepository attachments;
    private final HistoryQueryRepository history;
    private final LedgerJson json;

    /** The attachment, when it is linked in a project that the reader may read, or not linked yet and the reader's own. */
    Attachment require(AuthorId reader, String attachmentId) {
        Attachment attachment = findAttachment(attachmentId);
        if (history.attachmentIsLinked(attachmentId)) {
            if (!linkedInProjects(attachmentId, gate.liveReadProjects(reader))) {
                throw UploadService.notFound(attachmentId);
            }
            return attachment;
        }
        if (!Objects.equals(reader, attachment.createdBy())) {
            throw UploadService.notFound(attachmentId);
        }
        return attachment;
    }

    private boolean linkedInProjects(String attachmentId, List<String> projects) {
        if (projects.isEmpty()) {
            return false;
        }
        if (history.attachmentInProjects(attachmentId, projects)) {
            return true;
        }
        for (var origin : history.deliverableAttachmentOrigins(attachmentId)) {
            if (origin.beforeData() != null) {
                var snapshot = json.read(origin.beforeData(), Snapshot.DeliverableRow.class);
                if (targetInProjects(snapshot.targetEntity(), snapshot.targetId(), projects)) {
                    return true;
                }
            } else {
                Map<String, Change> changes = json.read(origin.changes(), ChangeSet.class).entries();
                Change entity = changes.get("target_entity");
                Change id = changes.get("target_id");
                if (entity != null && id != null && targetInProjects(entity.after(), id.after(), projects)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean targetInProjects(@Nullable String kind, @Nullable String id, List<String> projects) {
        for (DeliverableTarget target : DeliverableTarget.values()) {
            if (id != null && (Objects.equals(target.token(), kind) || Objects.equals(target.name(), kind))) {
                return history.deliverableTargetInProjects(target, id, projects);
            }
        }
        return false;
    }

    private Attachment findAttachment(String attachmentId) {
        if (UploadService.isNoUuid(attachmentId)) {
            throw UploadService.notFound(attachmentId);
        }
        return attachments.findById(attachmentId).orElseThrow(() -> UploadService.notFound(attachmentId));
    }
}
