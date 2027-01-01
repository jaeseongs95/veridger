// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.BegunFile;
import org.veridger.application.attachment.UploadCommands.Chunk;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.KeptFile;
import org.veridger.application.attachment.UploadCommands.NewFile;
import org.veridger.application.attachment.UploadCommands.Page;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Started;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.Stored;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.application.attachment.UploadService.BeginPlan;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.attachment.UploadService.ClosedFile;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.application.attachment.UploadService.FinishPlan;
import org.veridger.attestation.Sha256Hex;
import org.veridger.database.repository.AttachmentLocationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * Orchestration entry for bundle uploads and reads: opens no transaction, coordinates {@link UploadService} and
 * {@link AttachmentStore} outside transactions (design 6).
 */
@Component
@ConditionalOnAttachments
@RequiredArgsConstructor
public class AttachmentFlow {

    private static final String STORED_ALREADY = "The file is stored already";

    private static final int MAX_BASE64_CHARS = (AttachmentProperties.CHUNK_BYTES + 2) / 3 * 4;

    private final UploadService service;
    private final AttachmentStore store;
    private final AttachmentLocationRepository locations;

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
     * Begins a bundle whose files are sent afterwards or come with the call as texts. The texts are stored at once, and a bundle of
     * texts alone is sealed. The same call again goes on where the first one stopped.
     */
    public Started start(@Nullable String actor, @Nullable String operationKey, @Nullable List<@Nullable NewFile> files,
            @Nullable String purpose) {
        // who may not upload learns nothing of what an upload has to be like
        service.requireUploader(actor);
        List<@Nullable NewFile> given = files == null ? List.of() : files;
        for (int seq = 0; seq < given.size(); seq++) {
            NewFile file = given.get(seq);
            if (file != null && file.text() != null && (file.sha256() != null || file.size() != null)) {
                throw ValidationException.invalid("files[" + seq + "].text", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "text",
                        ErrorPhrase.SIZE_AND_SHA256.text());
            }
            // a file that is sent afterwards is bound to the size it declares; none is no size of nothing
            if (file != null && file.text() == null && file.size() == null) {
                throw ValidationException.invalid("files[" + seq + "].size", ValidationReason.REQUIRED);
            }
        }
        List<@Nullable BeginFile> declared = new ArrayList<>(given.size());
        given.forEach(file -> declared.add(file == null ? null : file.declared()));
        Begun begun = begin(actor, new Begin(operationKey, declared, purpose));
        boolean textsAlone = true;
        for (BegunFile staged : begun.files()) {
            byte[] text = Objects.requireNonNull(given.get(staged.seq())).bytes();
            if (text == null) {
                textsAlone = false;
            } else {
                storeText(actor, staged.uploadId(), text);
            }
        }
        if (textsAlone) {
            finish(actor, begun.attachmentId());
        }
        // the same call again after the files were sent tells that the bundle is sealed, as the request that sealed it did
        return new Started(begun, textsAlone || service.sealed(begun.attachmentId()));
    }

    private void storeText(@Nullable String actor, String uploadId, byte[] text) {
        Status held = service.uploadStatus(actor, uploadId);
        long sequence = Objects.requireNonNull(held.sequence());
        int from = Math.toIntExact(Objects.requireNonNull(held.received()));
        while (from < text.length) {
            byte[] part = Arrays.copyOfRange(text, from, Math.min(text.length, from + AttachmentProperties.CHUNK_BYTES));
            chunkBytes(actor, uploadId, sequence++, part, Sha256.ofBytes(part).hex());
            from += part.length;
        }
        if (text.length == 0) {
            // an empty text has no chunk: the row keeps that it was sent, as it does for an empty file of a ticket
            service.takeEmptyFile(actor, uploadId);
        }
    }

    /**
     * Stores the whole file of a verified upload ticket from one request body, and seals the bundle when this was its last file. The
     * body is the file from its first byte: a request that follows a broken one sends it again, and the bytes that are held already
     * are compared with it and not stored a second time. A body of another size or SHA-256 is refused before its last chunk is
     * stored, so that the upload stays incomplete, and the chunks that the request stored are given up with those held before. A
     * held part that differs from a body with the declared SHA-256 is given up too, and the file is to be sent again. A file that
     * is stored already is refused. The request that records the last chunk is the one that stored the file: of requests that
     * run at the same time exactly one records it, and the others are refused.
     *
     * @param contentLength the length that the request declares, or a negative number when it declares none
     */
    public Stored ticketFile(AuthorId owner, TicketBinding binding, String uploadId, long contentLength, InputStream body)
            throws IOException {
        UploadStaging held = service.ticketUpload(owner, binding, uploadId);
        long size = binding.size();
        long received = held.receivedBytes();
        if (held.state() != UploadState.STAGING || size > 0 && received == size) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(STORED_ALREADY));
        }
        if (contentLength >= 0 && contentLength != size) {
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of(ErrorPhrase.SIZE.text()));
        }
        if (size == 0) {
            return emptyFile(owner, binding, uploadId, body);
        }
        long first = held.nextSequence();
        WholeFile sent = new WholeFile();
        String sha256 = Sha256Hex.stream(sink -> {
            sent.heldDiffers = differsFromHeld(held, body, sink);
            long position = received;
            while (position < size) {
                int wanted = Math.toIntExact(Math.min(size - position, AttachmentProperties.CHUNK_BYTES));
                byte[] part = readPart(body, wanted, uploadId, sink);
                position += wanted;
                if (position == size) {
                    sent.last = part;
                } else if (!sent.heldDiffers) {
                    ticketChunk(owner, binding, uploadId, first + sent.stored, part, Sha256.ofBytes(part).hex());
                    sent.stored++;
                }
            }
        });
        if (body.read() >= 0 || !Objects.equals(sha256, binding.sha256())) {
            if (sent.stored > 0) {
                restart(held, owner, binding, first + sent.stored);
            }
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of("SHA-256"));
        }
        if (sent.heldDiffers) {
            restart(held, owner, binding, first);
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                    List.of("The stored part differed from the file and was discarded: send the file again"));
        }
        byte[] last = sent.last;
        if (last == null) {
            throw new IllegalStateException("a file of " + size + " bytes has no last chunk: " + uploadId);
        }
        lastTicketChunk(owner, binding, uploadId, first + sent.stored, last);
        return new Stored(binding.attachmentId(), uploadId, size, binding.sha256(), sealIfWhole(owner, binding));
    }

    /**
     * Takes the request of an empty file: a body that holds a byte is refused, and the file is taken once, as a file with bytes is
     * stored once, so a second request is refused although it changes nothing. The declared SHA-256 has to be that of no bytes.
     */
    private Stored emptyFile(AuthorId owner, TicketBinding binding, String uploadId, InputStream body) throws IOException {
        if (body.read() >= 0) {
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of(ErrorPhrase.SIZE.text()));
        }
        if (!Objects.equals(binding.sha256(), Sha256.ofBytes(new byte[0]).hex())) {
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH, List.of("SHA-256"));
        }
        if (!service.takeEmptyTicketFile(owner, binding, uploadId)) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(STORED_ALREADY));
        }
        return new Stored(binding.attachmentId(), uploadId, 0, binding.sha256(), sealIfWhole(owner, binding));
    }

    /** Seals the bundle of the ticket when no file of it has bytes missing, and answers whether it is sealed. */
    private boolean sealIfWhole(AuthorId owner, TicketBinding binding) {
        return service.planTicketFinish(owner, binding.attachmentId()).map(plan -> {
            if (plan instanceof FinishPlan.Close(List<UploadStaging> rows)) {
                service.completeTicketUpload(owner, binding.attachmentId(), close(rows));
            }
            return true;
        }).orElse(false);
    }

    /** What one request with a whole file has done so far. */
    private static final class WholeFile {

        private boolean heldDiffers;
        /** The chunks that the request stored. */
        private long stored;
        private byte @Nullable [] last;
    }

    /** Reads the bytes of the body that the upload holds already and answers whether any of them differs from what is held. */
    private boolean differsFromHeld(UploadStaging held, InputStream body, Sha256Hex.ChunkSink sink) throws IOException {
        AttachmentStore target = store.at(held.storageDirectory());
        boolean differs = false;
        long position = 0;
        for (long sequence = 0; sequence < held.nextSequence(); sequence++) {
            byte[] kept = target.recordedChunk(held.storageKey(), held.keyId(), position, held.storedBytes(), sequence);
            differs |= !Arrays.equals(kept, readPart(body, kept.length, held.id(), sink));
            position += (long) kept.length + SegmentCipher.OVERHEAD;
        }
        return differs;
    }

    private static byte[] readPart(InputStream body, int wanted, String uploadId, Sha256Hex.ChunkSink sink) throws IOException {
        byte[] part = body.readNBytes(wanted);
        if (part.length < wanted) {
            throw new ConflictException(ConflictCode.ARTIFACT_INCOMPLETE, List.of(uploadId));
        }
        sink.update(part, 0, wanted);
        return part;
    }

    /** Gives up every chunk of the upload and removes the file that held them. */
    private void restart(UploadStaging held, AuthorId owner, TicketBinding binding, long nextSequence) {
        StorageKey dropped = service.restartTicketUpload(owner, binding, held.id(), nextSequence);
        store.at(held.storageDirectory()).remove(dropped);
    }

    /**
     * Uploads one chunk. {@code actor} may be null when a standalone upload client presents {@code uploadId} as a
     * capability without a host session; when {@code actor} is present, ownership of the upload is enforced.
     */
    public Received chunk(@Nullable String actor, @Nullable Chunk command) {
        service.requireChunkSender(actor, command == null ? null : command.uploadId());
        if (command == null) {
            throw ValidationException.invalid("chunk", ValidationReason.REQUIRED);
        }
        return send(actor, command.uploadId(), command.sequence(), decodeChunk(command.data()), command.chunkSha256());
    }

    /**
     * Uploads one chunk from the fields of a tool call: {@code sequence} is required (a missing one is REQUIRED on
     * {@code sequence}, before the other fields are looked at), the rest is as in {@link #chunk(String, Chunk)}.
     */
    public Received chunk(@Nullable String actor, @Nullable String uploadId, @Nullable Long sequence,
            @Nullable String data, @Nullable String chunkSha256) {
        service.requireChunkSender(actor, uploadId);
        if (sequence == null) {
            throw ValidationException.invalid("sequence", ValidationReason.REQUIRED);
        }
        return chunk(actor, new Chunk(uploadId, sequence, data, chunkSha256));
    }

    /** Receives one decoded chunk for the MCP adapter; {@code actor} may be null (the upload id is the capability). */
    public Received chunkBytes(@Nullable String actor, @Nullable String uploadId, long sequence, byte @Nullable [] plain,
            @Nullable String chunkSha256) {
        service.requireChunkSender(actor, uploadId);
        return send(actor, uploadId, sequence, plain, chunkSha256);
    }

    /** The chunk of a sender who was let in. */
    private Received send(@Nullable String actor, @Nullable String uploadId, long sequence, byte @Nullable [] plain,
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

    /**
     * The chunk that completes the file of a ticket. Unlike {@link #ticketChunk}, a chunk that another request recorded
     * already is refused: recording it is what uses the ticket up.
     */
    private void lastTicketChunk(AuthorId owner, TicketBinding binding, String uploadId, long sequence, byte[] plain) {
        String sha256 = Sha256.ofBytes(plain).hex();
        receive(sequence, plain, sha256, new ChunkAuthority() {
            @Override
            public ChunkPlan plan(long next, int length, Sha256 sha) {
                if (service.planTicketChunk(owner, binding, uploadId, next, length, sha) instanceof ChunkPlan.Append append) {
                    return append;
                }
                throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of(STORED_ALREADY));
            }

            @Override
            public Received record(UploadStaging row, long stored, int length, Sha256 sha) {
                return service.claimLastChunk(row, stored, length, sha);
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
                    // a chunk conflict means that another request holds or has moved the upload: the file is that request's too
                    if (sequence == 0L && !(failed instanceof ConflictException conflict
                            && conflict.code() == ConflictCode.ARTIFACT_CHUNK_CONFLICT)) {
                        target.remove(row.storageKey());
                    }
                    throw failed;
                }
            }
        };
    }

    /** Closes and finishes every file of the bundle {@code attachmentId}, committing all bundle rows atomically. */
    public Finished finish(@Nullable String actor, String attachmentId) {
        return switch (service.planFinish(actor, attachmentId)) {
            case FinishPlan.Done done -> done.finished();
            case FinishPlan.Close plan -> service.completeUpload(actor, attachmentId, close(plan.rows()));
        };
    }

    /** Closes and verifies the stored files of a bundle. */
    private List<ClosedFile> close(List<UploadStaging> rows) {
        List<ClosedFile> closed = new ArrayList<>(rows.size());
        for (UploadStaging row : rows) {
            long storedBytes = store.at(row.storageDirectory()).finish(row.storageKey(), row.keyId(), row.storedBytes(),
                    row.nextSequence(), row.declaredSize(), row.declaredSha256());
            closed.add(new ClosedFile(row.id(), storedBytes));
        }
        return List.copyOf(closed);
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
        service.requireStatusCaller(actor);
        if ((uploadId == null) == (attachmentId == null)) {
            throw ValidationException.invalid("uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "uploadId",
                    "attachmentId");
        }
        boolean hasUpload = VisibleText.hasVisibleGlyph(uploadId);
        boolean hasAttachment = VisibleText.hasVisibleGlyph(attachmentId);
        if (hasUpload == hasAttachment) {
            throw ValidationException.invalid("uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "uploadId",
                    "attachmentId");
        }
        return hasUpload ? uploadStatus(actor, uploadId) : attachmentStatus(actor, attachmentId);
    }

    /** Authorizes a download request without opening the file body. */
    public DownloadMetadata downloadMetadata(@Nullable String actor, String attachmentId, int seq) {
        var authorized = service.authorizeFile(actor, attachmentId, seq);
        var file = authorized.view().file();
        return new DownloadMetadata(authorized.reader(), new KeptFile(file.seq(), file.fileName(), file.mediaType(),
                file.sizeBytes(), file.contentSha256().hex()));
    }

    /** As {@link #downloadMetadata(String, String, int)} for a tool call: a missing {@code seq} is the first file (0). */
    public DownloadMetadata requestDownload(@Nullable String actor, String attachmentId, @Nullable Integer seq) {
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
        FileView view = service.fileView(actor, attachmentId, seq);
        checkPage(offsetBytes, maxBytes);
        return page(view, offsetBytes, maxBytes);
    }

    /**
     * Read side of a download ticket: the reader is the author that the ticket names, already authenticated when the ticket
     * was issued (a signed attestation), so no attestation is asked for again; the grants are checked on every transfer.
     */
    public Page read(AuthorId reader, String attachmentId, int seq, long offsetBytes, int maxBytes) {
        FileView view = service.downloadView(reader, attachmentId, seq);
        checkPage(offsetBytes, maxBytes);
        return page(view, offsetBytes, maxBytes);
    }

    /** What a verified download ticket says: the author that asked, and the file of the attachment it was issued for. */
    public record TicketedRead(String author, String attachmentId, int seq) {
    }

    /**
     * One page of a file read with a download ticket, in the order a tool call checks it: {@code ticket} is asked for what the
     * ticket says (it fails when the ticket is not valid), then {@code offsetBytes} is required (REQUIRED on
     * {@code offsetBytes}), then the page is read as in {@link #read(AuthorId, String, int, long, int)}. A missing
     * {@code maxBytes} is a whole chunk ({@link AttachmentProperties#CHUNK_BYTES}).
     *
     * @param ticket verifies the ticket and answers its claims, or throws the failure of a ticket that is not valid
     */
    public Page readWithTicket(@Nullable Long offsetBytes, @Nullable Integer maxBytes, Supplier<TicketedRead> ticket) {
        TicketedRead claims = ticket.get();
        if (offsetBytes == null) {
            throw ValidationException.invalid("offsetBytes", ValidationReason.REQUIRED);
        }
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
