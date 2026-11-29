// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.io.IOException;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.domain.error.LedgerException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** A bearer-authenticated transfer for a file already staged by artifact_begin. */
@RestController
@ConditionalOnAttachments
public class AttachmentChunkController {

    private final AttachmentFlow attachments;

    public AttachmentChunkController(AttachmentFlow attachments) {
        this.attachments = attachments;
    }

    @PostMapping(path = "/attachments/upload-chunk", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Received upload(@RequestParam("uploadId") String uploadId, @RequestParam("sequence") long sequence,
            @RequestParam("chunkSha256") String chunkSha256, @RequestPart("file") MultipartFile file) throws IOException {
        return attachments.chunkBytes(null, uploadId, sequence, file.getBytes(), chunkSha256);
    }

    @ExceptionHandler(LedgerException.class)
    ResponseEntity<UploadError> ledgerError(LedgerException error) {
        HttpStatus status = switch (error.category()) {
            case TRUST -> HttpStatus.FORBIDDEN;
            case LOOKUP -> HttpStatus.NOT_FOUND;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case CONFLICT, TRANSITION -> HttpStatus.CONFLICT;
            case ADMIN, INFRASTRUCTURE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(new UploadError(error.code().token()));
    }

    record UploadError(String code) {
    }
}
