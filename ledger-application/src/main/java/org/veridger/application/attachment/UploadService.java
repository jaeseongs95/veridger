// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.BegunFile;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.domain.error.ArtifactLimitKind;
import org.veridger.domain.error.ArtifactRetry;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database transactions of the bundle upload lifecycle (design 6): each public method is a single transaction and never
 * touches files on disk. File encryption/verification happens in {@link AttachmentFlow} outside transactions.
 */
@Service
@Transactional
@ConditionalOnAttachments
@RequiredArgsConstructor
public class UploadService {

    static final String PURPOSE_EVIDENCE = "evidence";

    private static final int MAX_OPERATION_KEY = 128;
    private static final int MAX_FILE_NAME = 512;
    private static final int MAX_MEDIA_TYPE = 255;
    private static final Pattern MEDIA_TYPE =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*(;[ -~]*)?");

    /** Decision for {@link AttachmentFlow#begin}: already begun idempotently, or validated within quotas and ready to create. */
    public sealed interface BeginPlan {
        record Replay(Begun begun) implements BeginPlan {
        }

        record Create(long totalDeclaredBytes) implements BeginPlan {
        }
    }

    /** Decision for {@link AttachmentFlow#chunk}: already applied idempotently, or ready to append to {@code row}. */
    public sealed interface ChunkPlan {
        record AlreadyApplied(UploadCommands.Received received) implements ChunkPlan {
        }

        record Append(UploadStaging row) implements ChunkPlan {
        }
    }

    /** Decision for {@link AttachmentFlow#finish}: already finished, or rows ordered by {@code seq} to verify and close. */
    public sealed interface FinishPlan {
        record Done(Finished finished) implements FinishPlan {
        }

        record Close(List<UploadStaging> rows) implements FinishPlan {
        }
    }

    /** One closed and verified file of a pending bundle, passed into {@link #completeUpload}. */
    public record ClosedFile(String uploadId, long storedBytes) {
    }

    /** Resolved file view for reading an attachment page. */
    public record FileView(Attachment attachment, AttachmentFile file, AttachmentStorage current) {
    }

    private final WriteGate gate;
    private final UploadStagingRepository uploads;
    private final KeptAttachments keptAttachments;
    private final AttachmentReaders readers;
    private final LedgerJson json;
    private final AttachmentProperties properties;
    private final StorageKeys storageKeys;
    private final Clock clock;

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private AuthorId requireWriter(@Nullable String actor) {
        return gate.openWithAnyWriteGrant(actor, Channel.AUTHOR).author();
    }

    private @Nullable AuthorId optionalWriter(@Nullable String actor) {
        return actor == null ? null : gate.openWithAnyWriteGrant(actor, Channel.AUTHOR).author();
    }

    private AuthorId requireReaderCaller(@Nullable String actor) {
        return gate.openWithAnyGrant(actor, Channel.AUTHOR).author();
    }

    /** Refuses an {@code actor} who may not upload, before a word is said about the input. */
    @Transactional(readOnly = true)
    public void requireUploader(@Nullable String actor) {
        requireWriter(actor);
    }

    /**
     * Refuses who may not send chunks, before a word is said about the input: an {@code actor} without a write grant, or,
     * without an actor, an {@code uploadId} that opens nothing.
     */
    @Transactional(readOnly = true)
    public void requireChunkSender(@Nullable String actor, @Nullable String uploadId) {
        if (actor == null) {
            findOwnedUpload(null, Objects.requireNonNullElse(uploadId, ""));
        } else {
            requireWriter(actor);
        }
    }

    /** Refuses an {@code actor} without a grant, before a word is said about the input; without an actor the id decides. */
    @Transactional(readOnly = true)
    public void requireStatusCaller(@Nullable String actor) {
        if (actor != null) {
            requireReaderCaller(actor);
        }
    }

    /**
     * Read-only pre-flight for {@link AttachmentFlow#begin}: verifies caller identity and grant, validates input,
     * resolves idempotent operation-key replay/conflict, and checks file-size and quota limits before disk space is
     * checked or directories are created.
     */
    @Transactional(readOnly = true)
    public BeginPlan planBegin(@Nullable String actor, @Nullable Begin command) {
        AuthorId owner = requireWriter(actor);
        List<ValidatedFile> checkedFiles = validateBegin(command);
        Begin req = Objects.requireNonNull(command);
        String operationKey = Objects.requireNonNull(req.operationKey());
        List<UploadStaging> existing = uploads.findByOwnerAndOperationKey(owner.value(), operationKey);
        if (!existing.isEmpty()) {
            return new BeginPlan.Replay(replayOrConflict(existing, checkedFiles, operationKey));
        }
        checkManifestLimit(requireNonNullFiles(Objects.requireNonNull(req.files())));
        long totalDeclared = totalDeclaredBytes(checkedFiles);
        checkQuotas(totalDeclared);
        return new BeginPlan.Create(totalDeclared);
    }

    public Begun begin(@Nullable String actor, @Nullable Begin command) {
        return begin(actor, command, null);
    }

    public Begun begin(@Nullable String actor, @Nullable Begin command, @Nullable String storageDirectory) {
        AuthorId owner = requireWriter(actor);
        List<ValidatedFile> checkedFiles = validateBegin(command);
        Begin req = Objects.requireNonNull(command);
        String operationKey = Objects.requireNonNull(req.operationKey());
        uploads.lockQuotaGate();
        List<UploadStaging> existing = uploads.findByOwnerAndOperationKey(owner.value(), operationKey);
        if (!existing.isEmpty()) {
            return replayOrConflict(existing, checkedFiles, operationKey);
        }
        checkManifestLimit(requireNonNullFiles(Objects.requireNonNull(req.files())));
        long totalDeclared = totalDeclaredBytes(checkedFiles);
        checkQuotas(totalDeclared);
        Instant now = now();
        Instant expiresAt = now.plus(properties.uploadTtl());
        String attachmentId = UUID.randomUUID().toString();
        String keyId = activeKeyId();
        List<BegunFile> begunFiles = new ArrayList<>(checkedFiles.size());
        for (int seq = 0; seq < checkedFiles.size(); seq++) {
            ValidatedFile file = checkedFiles.get(seq);
            String uploadId = UUID.randomUUID().toString();
            StorageKey storageKey = storageKeys.next();
            uploads.insert(new UploadStaging(
                    uploadId,
                    attachmentId,
                    seq,
                    owner,
                    operationKey,
                    file.fileName(),
                    file.mediaType(),
                    file.size(),
                    file.sha256(),
                    0L,
                    0L,
                    0L,
                    null,
                    storageKey,
                    keyId,
                    UploadState.STAGING,
                    expiresAt,
                    now,
                    now,
                    storageDirectory));
            begunFiles.add(new BegunFile(seq, uploadId, file.size(), file.sha256().hex()));
        }
        uploads.addStagingBytes(totalDeclared);
        return new Begun(attachmentId, List.copyOf(begunFiles), AttachmentProperties.CHUNK_BYTES, expiresAt,
                owner.value());
    }

    private List<ValidatedFile> validateBegin(@Nullable Begin command) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (command == null) {
            throw ValidationException.invalid("request", ValidationReason.REQUIRED);
        }
        String operationKey = command.operationKey();
        if (!VisibleText.hasVisibleGlyph(operationKey)) {
            issues.add(new ValidationIssue("operationKey", ValidationReason.REQUIRED, List.of()));
        } else if (operationKey.length() > MAX_OPERATION_KEY) {
            issues.add(new ValidationIssue("operationKey", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    List.of(Integer.toString(MAX_OPERATION_KEY))));
        }
        List<@Nullable BeginFile> declared = command.files();
        if (declared == null || declared.isEmpty()) {
            issues.add(new ValidationIssue("files", ValidationReason.REQUIRED, List.of()));
        } else {
            for (int seq = 0; seq < declared.size(); seq++) {
                validateFile("files[" + seq + "]", declared.get(seq), issues);
            }
        }
        if (!issues.isEmpty()) {
            throw validation(issues);
        }
        String purpose = command.purpose();
        if (purpose != null && !PURPOSE_EVIDENCE.equals(purpose)) {
            throw new ValidationException(ValidationCode.ARTIFACT_UNSUPPORTED_PURPOSE, List.of(purpose),
                    List.of(new ValidationIssue("purpose", ValidationReason.UNKNOWN_VALUE, List.of(purpose),
                            List.of(PURPOSE_EVIDENCE))),
                    Map.of(), null);
        }
        return requireNonNullFiles(Objects.requireNonNull(declared)).stream()
                .map(UploadService::toValidated).toList();
    }

    private static List<BeginFile> requireNonNullFiles(List<@Nullable BeginFile> declared) {
        List<BeginFile> out = new ArrayList<>(declared.size());
        for (BeginFile file : declared) {
            out.add(Objects.requireNonNull(file));
        }
        return out;
    }

    private void checkManifestLimit(List<BeginFile> declared) {
        int limit = uploads.manifestLimitKiB();
        long bytes = json.write(declared).text().getBytes(StandardCharsets.UTF_8).length;
        if (bytes > (long) limit * 1024L) {
            throw limitConflict(ArtifactLimitKind.MANIFEST_SIZE,
                    ErrorPhrase.FILE_LIST_TOO_LARGE.text(limit, bytes));
        }
    }

    private void checkQuotas(long totalDeclared) {
        // two counters of the gate row instead of a sum over every open upload and every kept file (V27); the application changes them
        // in the transaction that changes the rows, the attachment check compares them with the sums
        QuotaCounters counters = uploads.quotaCounters();
        long declaredOpen = counters.stagingBytes();
        long stagingBudget = properties.stagingBudgetBytes().toBytes();
        if (addSaturating(declaredOpen, totalDeclared) > stagingBudget) {
            throw limitConflict(ArtifactLimitKind.STAGING_BUDGET,
                    ErrorPhrase.STAGING_BUDGET.text(addSaturating(declaredOpen, totalDeclared), stagingBudget));
        }
        long keptBytes = counters.keptBytes();
        long attachmentBudget = properties.attachmentBudgetBytes().toBytes();
        if (addSaturating(keptBytes, addSaturating(declaredOpen, totalDeclared)) > attachmentBudget) {
            throw limitConflict(ArtifactLimitKind.ATTACHMENT_BUDGET,
                    ErrorPhrase.ATTACHMENT_BUDGET.text());
        }
    }

    /**
     * Resolves a concurrent duplicate {@code artifact_begin} after a rolled-back {@code DuplicateKeyException} by
     * re-reading the committed staging bundle in a fresh transaction and returning an idempotent replay or
     * {@code ARTIFACT_OPERATION_CONFLICT}.
     */
    @Transactional(readOnly = true)
    public Begun resolveDuplicateBegin(@Nullable String actor, @Nullable Begin command) {
        AuthorId owner = requireWriter(actor);
        if (command == null || command.operationKey() == null || command.files() == null) {
            throw new ConflictException(ConflictCode.ARTIFACT_OPERATION_CONFLICT,
                    List.of(command == null || command.operationKey() == null ? "" : command.operationKey()));
        }
        String operationKey = command.operationKey();
        List<ValidatedFile> checkedFiles = requireNonNullFiles(command.files()).stream()
                .map(UploadService::toValidated).toList();
        List<UploadStaging> existing = uploads.findByOwnerAndOperationKey(owner.value(), operationKey);
        if (existing.isEmpty()) {
            throw new ConflictException(ConflictCode.ARTIFACT_OPERATION_CONFLICT, List.of(operationKey));
        }
        return replayOrConflict(existing, checkedFiles, operationKey);
    }

    @Transactional(readOnly = true)
    public ChunkPlan planChunk(@Nullable String actor, String uploadId, long sequence, int chunkBytes,
            Sha256 chunkSha256) {
        return planFor(optionalWriter(actor), null, uploadId, sequence, chunkBytes, chunkSha256);
    }

    /**
     * As {@link #planChunk}, for a transfer whose signed upload ticket names {@code owner}: the upload must belong to
     * that author, who must still hold a live write grant.
     */
    @Transactional(readOnly = true)
    public ChunkPlan planTicketChunk(AuthorId owner, TicketBinding binding, String uploadId, long sequence,
            int chunkBytes, Sha256 chunkSha256) {
        gate.requireAnyLiveWriteGrant(owner);
        return planFor(owner, binding, uploadId, sequence, chunkBytes, chunkSha256);
    }

    private ChunkPlan planFor(@Nullable AuthorId caller, @Nullable TicketBinding binding, String uploadId,
            long sequence, int chunkBytes, Sha256 chunkSha256) {
        if (sequence < 0) {
            throw ValidationException.invalid("sequence", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        if (chunkBytes < 1 || chunkBytes > AttachmentProperties.CHUNK_BYTES) {
            throw ValidationException.invalid("data", ValidationReason.OUT_OF_RANGE, "1",
                    Integer.toString(AttachmentProperties.CHUNK_BYTES));
        }
        UploadStaging row = findOwnedUpload(caller, binding, uploadId);
        if (row.state() != UploadState.STAGING) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                    List.of("Upload is already completed"));
        }
        Instant now = now();
        if (!now.isBefore(row.expiresAt())) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(uploadId));
        }
        if (row.nextSequence() > 0 && sequence == row.nextSequence() - 1) {
            if (Objects.equals(row.lastChunkSha256(), chunkSha256)) {
                return new ChunkPlan.AlreadyApplied(new UploadCommands.Received(sequence, row.receivedBytes()));
            }
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                    List.of("Different chunk content for already applied sequence " + sequence));
        }
        if (sequence != row.nextSequence()) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                    List.of("Expected sequence " + row.nextSequence() + " but got " + sequence));
        }
        if (addSaturating(row.receivedBytes(), chunkBytes) > row.declaredSize()) {
            throw new ConflictException(ConflictCode.ARTIFACT_HASH_MISMATCH,
                    List.of(ErrorPhrase.CHUNK_PAST_DECLARED_SIZE.text(row.declaredSize())));
        }
        long maxSegments = maxSegmentsFor(row.declaredSize());
        if (row.nextSequence() >= maxSegments) {
            throw limitConflict(ArtifactLimitKind.CHUNK_COUNT,
                    ErrorPhrase.CHUNK_COUNT.text(maxSegments, row.declaredSize()));
        }
        return new ChunkPlan.Append(row);
    }

    static long maxSegmentsFor(long declaredSize) {
        if (declaredSize <= 0) {
            return 0L;
        }
        long byFloor = (declaredSize + 4095L) / 4096L;
        return Math.max(16L, byFloor);
    }

    @Transactional
    public UploadCommands.Received recordChunk(@Nullable String actor, UploadStaging row, long storedBytes,
            int chunkBytes, Sha256 chunkSha256) {
        return recordFor(optionalWriter(actor), row, storedBytes, chunkBytes, chunkSha256);
    }

    /** As {@link #recordChunk}, for the author named by a signed upload ticket. */
    @Transactional
    public UploadCommands.Received recordTicketChunk(AuthorId owner, UploadStaging row, long storedBytes,
            int chunkBytes, Sha256 chunkSha256) {
        return recordFor(owner, row, storedBytes, chunkBytes, chunkSha256);
    }

    /**
     * Records the last chunk of a file that is sent whole: one conditional update of the row, which moves it only while it is
     * open, not expired and without this chunk, so of requests that run at the same time exactly one succeeds.
     */
    @Transactional
    public UploadCommands.Received claimLastChunk(UploadStaging row, long storedBytes, int chunkBytes, Sha256 chunkSha256) {
        Instant now = now();
        Instant expiresAt = now.plus(properties.uploadTtl());
        long received = row.receivedBytes() + chunkBytes;
        if (!uploads.advance(row.id(), row.nextSequence(), storedBytes, received, chunkSha256, expiresAt, now)) {
            throw refusedMove(row.id(), now);
        }
        uploads.extendBundle(row.attachmentId(), expiresAt, now);
        return new UploadCommands.Received(row.nextSequence(), received);
    }

    /** Why a conditional update moved no row: the upload expired, or another request moved it. */
    private ConflictException refusedMove(String uploadId, Instant now) {
        UploadStaging current = uploads.findById(uploadId).orElseThrow(() -> notFound(uploadId));
        if (current.state() == UploadState.STAGING && !now.isBefore(current.expiresAt())) {
            return new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(uploadId));
        }
        return new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT, List.of("Upload state changed concurrently"));
    }

    private UploadCommands.Received recordFor(@Nullable AuthorId caller, UploadStaging row, long storedBytes,
            int chunkBytes, Sha256 chunkSha256) {
        Instant now = now();
        Instant expiresAt = now.plus(properties.uploadTtl());
        if (uploads.advance(row.id(), row.nextSequence(), storedBytes, row.receivedBytes() + chunkBytes,
                chunkSha256, expiresAt, now)) {
            uploads.extendBundle(row.attachmentId(), expiresAt, now);
            return new UploadCommands.Received(row.nextSequence(), row.receivedBytes() + chunkBytes);
        }
        UploadStaging current = findOwnedUpload(caller, row.id());
        if (current.state() == UploadState.STAGING
                && current.nextSequence() == row.nextSequence() + 1
                && Objects.equals(current.lastChunkSha256(), chunkSha256)) {
            return new UploadCommands.Received(row.nextSequence(), current.receivedBytes());
        }
        if (!now.isBefore(current.expiresAt())) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(row.id()));
        }
        throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                List.of("Upload state changed concurrently"));
    }

    @Transactional(readOnly = true)
    public FinishPlan planFinish(@Nullable String actor, String attachmentId) {
        return planFinishFor(requireWriter(actor), attachmentId);
    }

    /**
     * As {@link #planFinish}, for the author of a verified upload ticket whose file is stored: empty while another file of the
     * bundle has bytes missing.
     */
    @Transactional(readOnly = true)
    public Optional<FinishPlan> planTicketFinish(AuthorId owner, String attachmentId) {
        gate.requireAnyLiveWriteGrant(owner);
        // an empty file has no byte to miss: it counts once it was sent
        boolean missing = uploads.findByAttachmentId(attachmentId).stream()
                .anyMatch(row -> row.receivedBytes() < row.declaredSize() || row.state() == UploadState.STAGING
                        && row.declaredSize() == 0 && row.lastChunkSha256() == null);
        return missing ? Optional.empty() : Optional.of(planFinishFor(owner, attachmentId));
    }

    private FinishPlan planFinishFor(AuthorId caller, String attachmentId) {
        if (isNoUuid(attachmentId)) {
            throw notFound(attachmentId);
        }
        List<UploadStaging> rows = uploads.findByAttachmentId(attachmentId);
        if (rows.isEmpty()) {
            Attachment kept = keptAttachments.find(attachmentId).orElseThrow(() -> notFound(attachmentId));
            if (!Objects.equals(kept.createdBy(), caller)) {
                throw notFound(attachmentId);
            }
            return new FinishPlan.Done(finishedOf(kept.id()));
        }
        if (!Objects.equals(rows.getFirst().owner(), caller)) {
            throw notFound(attachmentId);
        }
        if (rows.getFirst().state() == UploadState.COMPLETED) {
            return new FinishPlan.Done(finishedOf(attachmentId));
        }
        Instant now = now();
        for (int seq = 0; seq < rows.size(); seq++) {
            UploadStaging row = rows.get(seq);
            if (row.seq() != seq || row.state() != UploadState.STAGING || !now.isBefore(row.expiresAt())) {
                throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(attachmentId));
            }
        }
        return new FinishPlan.Close(rows);
    }

    @Transactional
    public Finished completeUpload(@Nullable String actor, String attachmentId, @Nullable List<ClosedFile> closed) {
        return completeFor(requireWriter(actor), attachmentId, closed);
    }

    /** As {@link #completeUpload}, for the author of a verified upload ticket. */
    @Transactional
    public void completeTicketUpload(AuthorId owner, String attachmentId, List<ClosedFile> closed) {
        gate.requireAnyLiveWriteGrant(owner);
        completeFor(owner, attachmentId, closed);
    }

    private Finished completeFor(AuthorId caller, String attachmentId, @Nullable List<ClosedFile> closed) {
        List<UploadStaging> rows = uploads.findByAttachmentId(attachmentId);
        if (rows.isEmpty()) {
            return keptAttachments.find(attachmentId)
                    .filter(kept -> Objects.equals(kept.createdBy(), caller))
                    .map(kept -> finishedOf(kept.id()))
                    .orElseThrow(() -> notFound(attachmentId));
        }
        if (!Objects.equals(rows.getFirst().owner(), caller)) {
            throw notFound(attachmentId);
        }
        if (rows.getFirst().state() == UploadState.COMPLETED) {
            return finishedOf(attachmentId);
        }
        if (closed == null || closed.size() != rows.size()) {
            throw notFound(attachmentId);
        }
        Instant now = now();
        for (int seq = 0; seq < rows.size(); seq++) {
            UploadStaging row = rows.get(seq);
            ClosedFile closedFile = closed.get(seq);
            if (!Objects.equals(row.id(), closedFile.uploadId()) || !uploads.complete(row.id(), closedFile.storedBytes(), now)) {
                // A finish that another request committed first is the attachment row that it inserted in the same transaction. The
                // rows of this transaction (the ones completed above) are no evidence of it: a row that is gone ends this transaction
                // with an error and rolls the completed rows back.
                return keptAttachments.find(attachmentId)
                        .filter(kept -> Objects.equals(kept.createdBy(), caller))
                        .map(kept -> finishedOf(kept.id()))
                        .orElseThrow(() -> notFound(attachmentId));
            }
        }
        AuthorId owner = rows.getFirst().owner();
        keptAttachments.keep(attachmentId, owner, rows, now);
        // last statement: the gate row stays locked only until the commit that follows
        uploads.moveStagingToKept(rows.stream().mapToLong(UploadStaging::declaredSize).sum());
        return finishedOf(attachmentId);
    }

    @Transactional(readOnly = true)
    public Status uploadStatus(@Nullable String actor, String uploadId) {
        return uploadStatusFor(optionalWriter(actor), null, uploadId);
    }

    /** As {@link #uploadStatus}, for the author named by a signed upload ticket, who must still hold a live write grant. */
    @Transactional(readOnly = true)
    public Status ticketUploadStatus(AuthorId owner, TicketBinding binding, String uploadId) {
        gate.requireAnyLiveWriteGrant(owner);
        return uploadStatusFor(owner, binding, uploadId);
    }

    /**
     * The row of an upload of the author named by a signed upload ticket, who must still hold a live write grant. An open upload
     * that expired is refused before its body is read.
     */
    @Transactional(readOnly = true)
    public UploadStaging ticketUpload(AuthorId owner, TicketBinding binding, String uploadId) {
        gate.requireAnyLiveWriteGrant(owner);
        UploadStaging row = findOwnedUpload(owner, binding, uploadId);
        if (row.state() == UploadState.STAGING && !now().isBefore(row.expiresAt())) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(uploadId));
        }
        return row;
    }

    /**
     * Takes the empty file of an upload ticket: it holds no chunk, so the row keeps that it was sent in its last chunk SHA-256, the
     * SHA-256 of nothing. Answers false when it was taken before; one that expired is refused by the same update that takes it.
     */
    @Transactional
    public boolean takeEmptyTicketFile(AuthorId owner, TicketBinding binding, String uploadId) {
        gate.requireAnyLiveWriteGrant(owner);
        UploadStaging row = findOwnedUpload(owner, binding, uploadId);
        Instant now = now();
        if (uploads.takeEmpty(row.id(), row.declaredSha256(), now)) {
            return true;
        }
        ConflictException refused = refusedMove(row.id(), now);
        if (refused.code() == ConflictCode.ARTIFACT_EXPIRED) {
            throw refused;
        }
        return false;
    }

    /** Keeps that the empty text of a call was sent; nothing when the upload has it already or is complete. */
    @Transactional
    public void takeEmptyFile(@Nullable String actor, String uploadId) {
        UploadStaging row = findOwnedUpload(optionalWriter(actor), uploadId);
        uploads.takeEmpty(row.id(), row.declaredSha256(), now());
    }

    /** Whether the bundle is sealed: its files are kept as an attachment. */
    @Transactional(readOnly = true)
    public boolean sealed(String attachmentId) {
        List<UploadStaging> rows = uploads.findByAttachmentId(attachmentId);
        return rows.isEmpty() ? keptAttachments.find(attachmentId).isPresent() : rows.getFirst().state() == UploadState.COMPLETED;
    }

    /**
     * Gives up the chunks that are recorded for an upload of the author of a signed upload ticket: the upload begins again at its
     * first byte, in a new file. The row changes in one statement, so a stop at any point leaves either the old chunks or none.
     *
     * @param nextSequence the number of chunks that the caller saw; another number means that another request changed the upload
     * @return the key of the file that the upload no longer names, for the caller to remove after the commit
     */
    @Transactional
    public StorageKey restartTicketUpload(AuthorId owner, TicketBinding binding, String uploadId, long nextSequence) {
        gate.requireAnyLiveWriteGrant(owner);
        UploadStaging row = findOwnedUpload(owner, binding, uploadId);
        if (!uploads.restart(uploadId, nextSequence, storageKeys.next(), now())) {
            throw new ConflictException(ConflictCode.ARTIFACT_CHUNK_CONFLICT,
                    List.of("The upload changed while the file was sent"));
        }
        return row.storageKey();
    }

    private Status uploadStatusFor(@Nullable AuthorId caller, @Nullable TicketBinding binding, String uploadId) {
        UploadStaging row = findOwnedUpload(caller, binding, uploadId);
        return new Status(
                "upload",
                row.id(),
                row.attachmentId(),
                row.seq(),
                row.state().name(),
                row.fileName(),
                row.mediaType(),
                row.declaredSize(),
                row.declaredSha256().hex(),
                row.expiresAt(),
                row.receivedBytes(),
                row.nextSequence(),
                null);
    }

    @Transactional(readOnly = true)
    public Status attachmentStatus(@Nullable String actor, String attachmentId) {
        return status(requireReader(actor, attachmentId));
    }

    private Status status(Attachment attachment) {
        return new Status(
                "attachment",
                null,
                attachment.id(),
                null,
                UploadState.COMPLETED.name(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                keptAttachments.files(attachment.id()));
    }

    @Transactional(readOnly = true)
    public FileView fileView(String actor, String attachmentId, int seq) {
        return keptAttachments.fileView(requireReader(actor, attachmentId), seq);
    }

    @Transactional(readOnly = true)
    public AuthorizedFile authorizeFile(@Nullable String actor, String attachmentId, int seq) {
        AuthorId reader = requireReaderCaller(actor);
        return new AuthorizedFile(reader, keptAttachments.fileView(readers.require(reader, attachmentId), seq));
    }

    public record AuthorizedFile(AuthorId reader, FileView view) {
    }

    /** Read side of an authenticated download ticket. Recheck the grants on every transfer. */
    @Transactional(readOnly = true)
    public FileView downloadView(AuthorId reader, String attachmentId, int seq) {
        gate.requireAnyLiveGrant(reader);
        return keptAttachments.fileView(readers.require(reader, attachmentId), seq);
    }

    private Attachment requireReader(@Nullable String actor, String attachmentId) {
        return readers.require(requireReaderCaller(actor), attachmentId);
    }

    private UploadStaging findOwnedUpload(@Nullable AuthorId caller, String uploadId) {
        return findOwnedUpload(caller, null, uploadId);
    }

    /** As above; a ticket binding, when given, has to be what the upload row declares, or the upload is not found. */
    private UploadStaging findOwnedUpload(@Nullable AuthorId caller, @Nullable TicketBinding binding,
            String uploadId) {
        if (isNoUuid(uploadId)) {
            throw notFound(uploadId);
        }
        UploadStaging row = uploads.findById(uploadId).orElseThrow(() -> notFound(uploadId));
        if (caller == null) {
            gate.requireAnyLiveWriteGrant(row.owner());
        } else if (!Objects.equals(row.owner(), caller)) {
            throw notFound(uploadId);
        }
        if (binding != null && !(Objects.equals(row.attachmentId(), binding.attachmentId())
                && row.declaredSize() == binding.size() && Objects.equals(row.declaredSha256().hex(), binding.sha256()))) {
            throw notFound(uploadId);
        }
        return row;
    }

    private Finished finishedOf(String attachmentId) {
        return new Finished(attachmentId, keptAttachments.files(attachmentId));
    }

    private String activeKeyId() {
        String keyId = properties.activeKeyId();
        if (!VisibleText.hasVisibleGlyph(keyId)) {
            throw new IllegalStateException("ledger.attachments.active-key-id is not set");
        }
        return keyId;
    }

    private Begun replayOrConflict(List<UploadStaging> existing, List<ValidatedFile> declared, String operationKey) {
        if (existing.size() != declared.size()) {
            throw new ConflictException(ConflictCode.ARTIFACT_OPERATION_CONFLICT, List.of(operationKey));
        }
        for (int seq = 0; seq < declared.size(); seq++) {
            UploadStaging row = existing.get(seq);
            ValidatedFile file = declared.get(seq);
            if (row.seq() != seq
                    || !Objects.equals(row.fileName(), file.fileName())
                    || !Objects.equals(row.mediaType(), file.mediaType())
                    || row.declaredSize() != file.size()
                    || !Objects.equals(row.declaredSha256(), file.sha256())) {
                throw new ConflictException(ConflictCode.ARTIFACT_OPERATION_CONFLICT, List.of(operationKey));
            }
        }
        List<BegunFile> begunFiles = existing.stream()
                .map(r -> new BegunFile(r.seq(), r.id(), r.declaredSize(), r.declaredSha256().hex())).toList();
        UploadStaging first = existing.getFirst();
        // a finished upload never expires, and the tickets, which are counted from this time, have to be of use
        Instant expiresAt = first.state() == UploadState.COMPLETED ? now().plus(properties.uploadTtl()) : first.expiresAt();
        return new Begun(first.attachmentId(), begunFiles, AttachmentProperties.CHUNK_BYTES, expiresAt, first.owner().value());
    }

    private long totalDeclaredBytes(List<ValidatedFile> files) {
        long maxFile = properties.maxFileBytes().toBytes();
        long total = 0L;
        for (ValidatedFile file : files) {
            if (file.size() > maxFile) {
                throw limitConflict(ArtifactLimitKind.FILE_SIZE,
                        ErrorPhrase.FILE_TOO_LARGE.text(file.size(), maxFile));
            }
            total = addSaturating(total, file.size());
        }
        return total;
    }

    private static long addSaturating(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    private record ValidatedFile(String fileName, String mediaType, long size, Sha256 sha256) {
    }

    private static ValidatedFile toValidated(BeginFile file) {
        return new ValidatedFile(Objects.requireNonNull(file.fileName()), Objects.requireNonNull(file.mediaType()),
                file.size(), Sha256.of(Objects.requireNonNull(file.sha256())));
    }

    private static void validateFile(String prefix, @Nullable BeginFile file, List<ValidationIssue> issues) {
        if (file == null) {
            issues.add(new ValidationIssue(prefix, ValidationReason.REQUIRED, List.of()));
            return;
        }
        if (file.fileName() == null || !VisibleText.hasVisibleGlyph(file.fileName())) {
            issues.add(new ValidationIssue(prefix + ".fileName", ValidationReason.REQUIRED, List.of()));
        } else {
            requireFileName(prefix + ".fileName", file.fileName(), issues);
        }
        if (file.mediaType() == null || file.mediaType().length() > MAX_MEDIA_TYPE
                || !MEDIA_TYPE.matcher(file.mediaType()).matches()) {
            issues.add(new ValidationIssue(prefix + ".mediaType", ValidationReason.MUST_MATCH,
                    List.of("type/subtype")));
        }
        if (file.size() < 0) {
            issues.add(new ValidationIssue(prefix + ".size", ValidationReason.MUST_NOT_BE_NEGATIVE, List.of()));
        }
        try {
            Sha256.of(file.sha256());
        } catch (ValidationException invalid) {
            issues.add(new ValidationIssue(prefix + ".sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, List.of("64")));
        }
    }

    /** Adds the one thing that is wrong with a file name: its length, a control character in it or a backslash. */
    private static void requireFileName(String path, String name, List<ValidationIssue> issues) {
        OptionalInt control = name.chars().filter(c -> c < 0x20 || c == 0x7F).findFirst();
        if (name.length() > MAX_FILE_NAME) {
            issues.add(new ValidationIssue(path, ValidationReason.MUST_BE_AT_MOST_CHARS,
                    List.of(Integer.toString(MAX_FILE_NAME))));
        } else if (control.isPresent()) {
            issues.add(new ValidationIssue(path, ValidationReason.CONTAINS_CONTROL_CHAR,
                    List.of(VisibleText.codePointName(control.getAsInt()))));
        } else if (name.indexOf('\\') >= 0) {
            issues.add(new ValidationIssue(path, ValidationReason.MUST_NOT_CONTAIN, List.of("\\")));
        }
    }

    static boolean isNoUuid(@Nullable String id) {
        if (id == null) {
            return true;
        }
        try {
            UUID.fromString(id);
            return false;
        } catch (IllegalArgumentException notUuid) {
            return true;
        }
    }

    private static LedgerException limitConflict(ArtifactLimitKind limitKind, String message) {
        return new ConflictException(ConflictCode.ARTIFACT_LIMIT, List.of(message))
                .withDetails(Map.of(ArtifactRetry.LIMIT_KEY, List.of(limitKind.wireValue())));
    }

    static LookupException notFound(@Nullable String id) {
        return new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of(id == null ? "" : id));
    }

    private static ValidationException validation(List<ValidationIssue> issues) {
        return new ValidationException(ValidationCode.VALIDATION_FAILED,
                List.of(issues.getFirst().path()), issues, Map.of(), null);
    }
}
