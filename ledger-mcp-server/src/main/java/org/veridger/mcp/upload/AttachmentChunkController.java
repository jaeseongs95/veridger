// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PutMapping;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.Stored;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.domain.value.AuthorId;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * The transfer of the chunks of one file that {@code artifact_begin} staged. The only credential is the signed upload
 * ticket of that file (header {@code X-Veridger-Upload}); it names the author, the attachment, the upload and the declared size
 * and SHA-256. The controller checks that the ticket is for the upload of the request, and the application that the author owns
 * the upload and that the attachment, the size and the SHA-256 are the ones the upload row declares; the grants of the author
 * are checked again on every call. A refusal of the application is answered by
 * {@link org.veridger.mcp.security.McpHttpExceptionAdvice}, as on every HTTP endpoint of the server.
 */
@RestController
@ConditionalOnAttachments
@RequiredArgsConstructor
public class AttachmentChunkController {

    private final AttachmentFlow attachments;
    private final AttachmentUploadTickets tickets;

    @PostMapping(path = "/attachments/upload-chunk", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Received upload(
            @RequestHeader(value = TransferHeaders.UPLOAD, required = false) String ticket,
            @RequestHeader(value = TransferHeaders.CLIENT_VERSION, required = false) String clientVersion,
            @RequestParam("uploadId") String uploadId, @RequestParam("sequence") long sequence,
            @RequestParam("chunkSha256") String chunkSha256, @RequestPart("file") MultipartFile file)
            throws IOException {
        AttachmentUploadTickets.Claims claims = authorize(ticket, uploadId);
        TransferClientVersion.require(clientVersion);
        return attachments.ticketChunk(AuthorId.of(claims.author()), binding(claims), uploadId, sequence,
                file.getBytes(), chunkSha256);
    }

    /**
     * The whole file of the ticket as the body of one plain request, for a client without {@code ledger-cli}: it names no version,
     * because it speaks nothing of the server but this address.
     */
    @PutMapping(path = "/attachments/upload-chunk", produces = MediaType.APPLICATION_JSON_VALUE)
    public Stored uploadFile(@RequestHeader(value = TransferHeaders.UPLOAD, required = false) String ticket,
            HttpServletRequest request) throws IOException {
        AttachmentUploadTickets.Claims claims = tickets.verify(ticket)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return attachments.ticketFile(AuthorId.of(claims.author()), binding(claims), claims.uploadId(),
                request.getContentLengthLong(), request.getInputStream());
    }

    /** Where the transfer of the file of the ticket resumes: the bytes and the next chunk the server holds. */
    @GetMapping(path = "/attachments/upload-chunk", produces = MediaType.APPLICATION_JSON_VALUE)
    public Progress progress(
            @RequestHeader(value = TransferHeaders.UPLOAD, required = false) String ticket,
            @RequestHeader(value = TransferHeaders.CLIENT_VERSION, required = false) String clientVersion,
            @RequestParam("uploadId") String uploadId) {
        AttachmentUploadTickets.Claims claims = authorize(ticket, uploadId);
        TransferClientVersion.require(clientVersion);
        Status status = attachments.ticketUploadStatus(AuthorId.of(claims.author()), binding(claims), uploadId);
        return new Progress(status.attachmentId(), status.seq(), status.fileName(), status.state(), status.size(),
                status.sha256(), status.received(), status.sequence());
    }

    /** What the ticket binds besides the author and the upload; the application checks it against the upload row. */
    private static TicketBinding binding(AttachmentUploadTickets.Claims claims) {
        return new TicketBinding(claims.attachmentId(), claims.size(), claims.sha256());
    }

    private AttachmentUploadTickets.Claims authorize(@Nullable String ticket, String uploadId) {
        return tickets.verify(ticket).filter(claims -> Objects.equals(claims.uploadId(), uploadId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    /** The state of one staged upload as the client needs it to resume. */
    public record Progress(String attachmentId, @Nullable Integer seq, @Nullable String fileName, String state,
            @Nullable Long size, @Nullable String sha256, @Nullable Long received, @Nullable Long sequence) {
    }
}
