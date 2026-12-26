// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.AuthorId;

/** Seeds an attachment reference for tests of ledger state that do not read attachment file contents. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ArchivedAttachment {

    public static String seed(AttachmentRepository repository, String actor) {
        String id = UUID.randomUUID().toString();
        repository.insert(new Attachment(id, AuthorId.of(actor), Instant.EPOCH));
        return id;
    }
}
