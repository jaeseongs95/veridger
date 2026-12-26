// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** What the attachment pages ask of the text of a request before it reaches the service: the form of the identifier. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class AttachmentRequests {

    /**
     * @return the identifier as it came
     * @throws ResponseStatusException 404 when the text is no attachment identifier (such a page does not exist)
     */
    static String attachmentId(String id) {
        try {
            UUID.fromString(id);
        } catch (IllegalArgumentException invalidId) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found", invalidId);
        }
        return id;
    }
}
