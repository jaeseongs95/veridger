// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Chunk;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.KeptFile;
import org.veridger.application.attachment.UploadCommands.Page;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.application.attachment.UploadService.BeginPlan;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.attachment.UploadService.ClosedFile;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.application.attachment.UploadService.FinishPlan;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * Orchestration entry for bundle uploads and reads: opens no transaction, coordinates {@link UploadService} and
 * {@link AttachmentStore} outside transactions (design 6).
 */
@Component
@ConditionalOnAttachments
public class AttachmentFlow {

    private static final int MAX_BASE64_CHARS = (AttachmentProperties.CHUNK_BYTES + 2) / 3 * 4;

    private final UploadService service;
    private final AttachmentStore store;
    private final AttachmentLocationRepository locations;

    public AttachmentFlow(UploadService service, AttachmentStore store,
            AttachmentLocationRepository locations) {
        this.service = service;
        this.store = store;
        this.locations = locations;
    }

    public Begun begin(@Nullable String actor, @Nullable Begin command) {
        return switch (service.planBegin(actor, command)) {
            case BeginPlan.Replay replay -> replay.begun();
            case BeginPlan.Create create -> {
                int fileCount = command != null && command.files() != null ? command.files().size() : 1;
                String directory = locations.active();
                store.at(directory).requireDiskSpace(AttachmentStore.encryptedBytesUpperBound(create.totalDeclaredBytes(), fileCount));
                try {
                    yield service.begin(actor, command, directory);
                } catch (DuplicateKeyException race) {
                    yield service.resolveDuplicateBegin(actor, command);
                }
            }
        };
    }

    /**
     * Uploads one chunk. {@code actor} may be null when a standalone upload client presents {@code uploadId} as a
     * capability without a host session; when {@code actor} is present, ownership of the upload is enforced.
     */
    public Received chunk(@Nullable String actor, @Nullable Chunk command) {
        if (command == null) {
            throw ValidationException.invalid("chunk", ValidationReason.REQUIRED);
        }
        return chunkBytes(actor, command.uploadId(), command.sequence(), decodeChunk(command.data()), command.chunkSha256());
    }

    /**
     * Uploads one chunk from the fields of a tool call: {@code sequence} is required (a missing one is REQUIRED on
     * {@code sequence}, before anything else is looked at), the rest is as in {@link #chunk(String, Chunk)}.
     */
    public Received chunk(@Nullable String actor, @Nullable String uploadId, @Nullable Long sequence,
            @Nullable String data, @Nullable String chunkSha256) {
        if (sequence == null) {
            throw ValidationException.invalid("sequence", ValidationReason.REQUIRED);
        }
        return chunk(actor, new Chunk(uploadId, sequence, data, chunkSha256));
    }

    /** Receives one decoded chunk for the MCP adapter; {@code actor} may be null (the upload id is the capability). */
    public Received chunkBytes(@Nullable String actor, @Nullable String uploadId, long sequence, byte @Nullable [] plain,
            @Nullable String chunkSha256) {
        return receive(sequence, plain, chunkSha256, new ChunkAuthority() {
            @Override
            public ChunkPlan plan(long next, int length, Sha256 sha) {
                return service.planChunk(actor, Objects.requireNonNullElse(uploadId, ""), next, length, sha);
            }

            @Override
            public Received record(UploadStaging row, long stored, int length, Sha256 sha) {
                return service.recordChunk(actor, row, stored, length, sha);
            }
        });
    }

    /** Receives one decoded chunk of an upload that belongs to {@code owner}, the author of a verified upload ticket. */
    public Received ticketChunk(AuthorId owner, TicketBinding binding, String uploadId, long sequence, byte[] plain, String chunkSha256) {
        return receive(sequence, plain, chunkSha256, new ChunkAuthority() {
            @Override
            public ChunkPlan plan(long next, int length, Sha256 sha) {
                return service.planTicketChunk(owner, binding, uploadId, next, length, sha);
            }

            @Override
            public Received record(UploadStaging row, long stored, int length, Sha256 sha) {
                return service.recordTicketChunk(owner, row, stored, length, sha);
            }
        });
    }

    /** Upload status for the author of a verified upload ticket: where the transfer of one file resumes. */
    public Status ticketUploadStatus(AuthorId owner, TicketBinding binding, String uploadId) {
        return service.ticketUploadStatus(owner, binding, uploadId);
    }

    private interface ChunkAuthority {

        ChunkPlan plan(long sequence, int chunkBytes, Sha256 chunkSha256);

        Received record(UploadStaging row, long storedBytes, int chunkBytes, Sha256 chunkSha256);
    }

    private Received receive(long sequence, byte @Nullable [] plain, @Nullable String chunkSha256,
            ChunkAuthority authority) {
        if (plain == null || plain.length < 1 || plain.length > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("data", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
        Sha256 declaredChunkSha = parseChunkSha(chunkSha256);
        if (!Objects.equals(Sha256.ofBytes(plain), declaredChunkSha)) {
            throw new ConflictException(ConflictCode.CHUNK_HASH_MISMATCH, List.of());
        }
        return switch (authority.plan(sequence, plain.length, declaredChunkSha)) {
            case ChunkPlan.AlreadyApplied applied -> applied.received();
            case ChunkPlan.Append append -> {
                UploadStaging row = append.row();
                AttachmentStore target = store.at(row.storageDirectory());
                long storedBytes = target.append(row.storageKey(), row.keyId(), row.storedBytes(),
                        sequence, plain, declaredChunkSha);
                try {
                    yield authority.record(row, storedBytes, plain.length, declaredChunkSha);
                } catch (LedgerException failed) {
                    if (sequence == 0L) {
                        target.remove(row.storageKey());
                    }
                    throw failed;
                }
            }
        };
    }

    /** Closes and finishes every file of the bundle {@code attachmentId}, committing all bundle rows atomically. */
    public Finished finish(String actor, String attachmentId) {
        return switch (service.planFinish(actor, attachmentId)) {
            case FinishPlan.Done done -> done.finished();
            case FinishPlan.Close close -> {
                List<ClosedFile> closed = new ArrayList<>(close.rows().size());
                for (UploadStaging row : close.rows()) {
                    long storedBytes = store.at(row.storageDirectory()).finish(row.storageKey(), row.keyId(), row.storedBytes(),
                            row.nextSequence(), row.declaredSize(), row.declaredSha256());
                    closed.add(new ClosedFile(row.id(), storedBytes));
                }
                yield service.completeUpload(actor, attachmentId, List.copyOf(closed));
            }
        };
    }

    /** Upload status by {@code uploadId} ({@code actor} may be null when called via uploadId capability). */
    public Status uploadStatus(@Nullable String actor, String uploadId) {
        return service.uploadStatus(actor, uploadId);
    }

    /** Attachment bundle status by {@code attachmentId} (requires a session actor). */
    public Status attachmentStatus(@Nullable String actor, String attachmentId) {
        return service.attachmentStatus(actor, attachmentId);
    }

    /** Dispatches {@code artifact-status} on {@code uploadId} XOR {@code attachmentId}. */
    public Status status(@Nullable String actor, @Nullable String uploadId, @Nullable String attachmentId) {
        if ((uploadId == null) == (attachmentId == null)) {
            throw ValidationException.invalid("uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "uploadId",
                    "attachmentId");
        }
        boolean hasUpload = uploadId != null && !uploadId.isBlank();
        boolean hasAttachment = attachmentId != null && !attachmentId.isBlank();
        if (hasUpload == hasAttachment) {
            throw ValidationException.invalid("uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "uploadId",
                    "attachmentId");
        }
        return hasUpload ? uploadStatus(actor, uploadId) : attachmentStatus(actor, attachmentId);
    }

    /** Authorizes a download request without opening the file body. */
    public DownloadMetadata downloadMetadata(String actor, String attachmentId, int seq) {
        var authorized = service.authorizeFile(actor, attachmentId, seq);
        var file = authorized.view().file();
        return new DownloadMetadata(authorized.reader(), new KeptFile(file.seq(), file.fileName(), file.mediaType(),
                file.sizeBytes(), file.contentSha256().hex()));
    }

    /** As {@link #downloadMetadata(String, String, int)} for a tool call: a missing {@code seq} is the first file (0). */
    public DownloadMetadata requestDownload(String actor, String attachmentId, @Nullable Integer seq) {
        return downloadMetadata(actor, attachmentId, seq == null ? 0 : seq);
    }

    public record DownloadMetadata(AuthorId reader, KeptFile file) {
    }

    public FileView authorizeDownload(AuthorId reader, String attachmentId, int seq) {
        return service.downloadView(reader, attachmentId, seq);
    }

    public void copyDownload(FileView view, OutputStream output) throws IOException {
        long written = store.at(view.current().storageDirectory())
                .stream(view.current().storageKey(), view.current().keyId(), output);
        if (written != view.file().sizeBytes()) {
            throw new IOException("Attachment length does not match the verified file");
        }
    }

    public Page read(String actor, String attachmentId, int seq, long offsetBytes, int maxBytes) {
        checkPage(offsetBytes, maxBytes);
        return page(service.fileView(actor, attachmentId, seq), offsetBytes, maxBytes);
    }

    /**
     * Read side of a download ticket: the reader is the author that the ticket names, already authenticated when the ticket
     * was issued (a signed attestation), so no attestation is asked for again; the grants are checked on every transfer.
     */
    public Page read(AuthorId reader, String attachmentId, int seq, long offsetBytes, int maxBytes) {
        checkPage(offsetBytes, maxBytes);
        return page(service.downloadView(reader, attachmentId, seq), offsetBytes, maxBytes);
    }

    /** What a verified download ticket says: the author that asked, and the file of the attachment it was issued for. */
    public record TicketedRead(String author, String attachmentId, int seq) {
    }

    /**
     * One page of a file read with a download ticket, in the order a tool call checks it: {@code offsetBytes} is required
     * (REQUIRED on {@code offsetBytes}), then {@code ticket} is asked for what the ticket says (it fails when the ticket is not
     * valid), then the page is read as in {@link #read(AuthorId, String, int, long, int)}. A missing {@code maxBytes} is a
     * whole chunk ({@link AttachmentProperties#CHUNK_BYTES}).
     *
     * @param ticket verifies the ticket and answers its claims, or throws the failure of a ticket that is not valid
     */
    public Page readWithTicket(@Nullable Long offsetBytes, @Nullable Integer maxBytes, Supplier<TicketedRead> ticket) {
        if (offsetBytes == null) {
            throw ValidationException.invalid("offsetBytes", ValidationReason.REQUIRED);
        }
        TicketedRead claims = ticket.get();
        int pageBytes = maxBytes == null ? AttachmentProperties.CHUNK_BYTES : maxBytes;
        return read(AuthorId.of(claims.author()), claims.attachmentId(), claims.seq(), offsetBytes, pageBytes);
    }

    private static void checkPage(long offsetBytes, int maxBytes) {
        if (offsetBytes < 0) {
            throw ValidationException.invalid("offsetBytes", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        if (maxBytes < 1 || maxBytes > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("maxBytes", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
    }

    private Page page(FileView view, long offsetBytes, int maxBytes) {
        AttachmentStore.Page page = store.at(view.current().storageDirectory())
                .read(view.current().storageKey(), view.current().keyId(), offsetBytes, maxBytes);
        return new Page(
                view.attachment().id(),
                view.file().seq(),
                offsetBytes,
                page.totalSize(),
                page.data().length,
                page.data(),
                view.file().mediaType(),
                view.file().fileName());
    }

    private static byte[] decodeChunk(@Nullable String data) {
        if (data == null || data.length() > MAX_BASE64_CHARS) {
            throw ValidationException.invalid("data", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(MAX_BASE64_CHARS));
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException invalidBase64) {
            throw ValidationException.invalid("data", ValidationReason.MUST_MATCH, invalidBase64, "base64");
        }
        return decoded;
    }

    private static Sha256 parseChunkSha(@Nullable String text) {
        try {
            return Sha256.of(text);
        } catch (ValidationException invalid) {
            throw ValidationException.invalid("chunkSha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, invalid, "64");
        }
    }
}
