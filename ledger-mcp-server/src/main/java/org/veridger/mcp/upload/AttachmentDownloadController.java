// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.AuthorId;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Streams a single authorized original to the local attachment client. */
@RestController
@ConditionalOnAttachments
public class AttachmentDownloadController {

    private final AttachmentFlow flow;
    private final AttachmentDownloadTickets tickets;

    public AttachmentDownloadController(AttachmentFlow flow, AttachmentDownloadTickets tickets) {
        this.flow = flow;
        this.tickets = tickets;
    }

    @GetMapping("/attachments/download")
    public void download(@RequestHeader(value = TransferHeaders.DOWNLOAD, required = false) String ticket,
            @RequestHeader(value = TransferHeaders.CLIENT_VERSION, required = false) String clientVersion,
            HttpServletResponse response) throws IOException {
        var authorization = tickets.verify(ticket)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        TransferClientVersion.require(clientVersion);
        FileView view;
        try {
            view = flow.authorizeDownload(AuthorId.of(authorization.author()), authorization.attachmentId(),
                    authorization.seq());
        } catch (LedgerException denied) {
            HttpStatus status = switch (denied.category()) {
                case LOOKUP -> HttpStatus.NOT_FOUND;
                case TRUST, VALIDATION -> HttpStatus.FORBIDDEN;
                case CONFLICT, TRANSITION, ADMIN, INFRASTRUCTURE -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            throw new ResponseStatusException(status);
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment");
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(view.file().sizeBytes());
        flow.copyDownload(view, response.getOutputStream());
    }
}
