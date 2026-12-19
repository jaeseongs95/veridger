// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.io.IOException;
import java.util.Objects;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.AuthorId;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * The transfer of the chunks of a file of test results that {@code ledger_test_results} staged. The only credential is the
 * signed ticket of that file (header {@code X-Veridger-Upload}); it names the author and the staged file. The controller checks
 * that the ticket is for the file of the request, and the application that the author owns the file, that the file is still
 * staged and that the grant {@code test_upload} of the author is live, on every call.
 */
@RestController
@ConditionalOnAttachments
public class TestIngestChunkController {

    static final String PATH = "/tests/ingest-chunk";

    private final TestIngestFlow flow;
    private final TestIngestTickets tickets;

    public TestIngestChunkController(TestIngestFlow flow, TestIngestTickets tickets) {
        this.flow = flow;
        this.tickets = tickets;
    }

    @PostMapping(path = PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Progress upload(
            @RequestHeader(value = TransferHeaders.UPLOAD, required = false) String ticket,
            @RequestHeader(value = TransferHeaders.CLIENT_VERSION, required = false) String clientVersion,
            @RequestParam("ingestId") String ingestId, @RequestParam("sequence") long sequence,
            @RequestParam("chunkSha256") String chunkSha256, @RequestPart("file") MultipartFile file)
            throws IOException {
        TestIngestTickets.Claims claims = authorize(ticket, ingestId);
        TransferClientVersion.require(clientVersion);
        return Progress.of(flow.receive(AuthorId.of(claims.author()), ingestId, sequence, file.getBytes(), chunkSha256,
                claims.ciCredentialId()));
    }

    /** Where the transfer of the file of the ticket resumes: the bytes and the chunks the server holds. */
    @GetMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    public Progress progress(
            @RequestHeader(value = TransferHeaders.UPLOAD, required = false) String ticket,
            @RequestHeader(value = TransferHeaders.CLIENT_VERSION, required = false) String clientVersion,
            @RequestParam("ingestId") String ingestId) {
        TestIngestTickets.Claims claims = authorize(ticket, ingestId);
        TransferClientVersion.require(clientVersion);
        return Progress.of(flow.progress(AuthorId.of(claims.author()), ingestId, claims.ciCredentialId()));
    }

    private TestIngestTickets.Claims authorize(String ticket, String ingestId) {
        return tickets.verify(ticket).filter(claims -> Objects.equals(claims.ingestId(), ingestId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    @ExceptionHandler(LedgerException.class)
    ResponseEntity<TransferError> ledgerError(LedgerException error) {
        HttpStatus status = switch (error.category()) {
            case TRUST -> HttpStatus.FORBIDDEN;
            case LOOKUP -> HttpStatus.NOT_FOUND;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case CONFLICT, TRANSITION -> HttpStatus.CONFLICT;
            case ADMIN, INFRASTRUCTURE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(new TransferError(error.code().token()));
    }

    record TransferError(String code) {
    }

    /** Where the transfer of one staged file stands, as the client needs it to resume. */
    public record Progress(String ingestId, String state, long size, String sha256, long received, int sequence) {

        static Progress of(TestIngestFlow.Progress p) {
            return new Progress(p.ingestId(), p.state(), p.size(), p.sha256(), p.received(), p.chunks());
        }
    }
}
