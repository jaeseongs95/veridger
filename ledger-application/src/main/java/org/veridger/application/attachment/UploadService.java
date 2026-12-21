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
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.BegunFile;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.KeptFile;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadCommands.TicketBinding;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.domain.error.ArtifactLimitKind;
import org.veridger.domain.error.ArtifactRetry;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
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
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database transactions of the bundle upload lifecycle (design 6): each public method is a single transaction and never
 * touches files on disk. File encryption/verification happens in {@link AttachmentFlow} outside transactions.
 */
@Service
@Transactional
@ConditionalOnAttachments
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
    private final AttachmentRepository attachments;
    private final AttachmentFileRepository files;
    private final AttachmentStorageRepository storages;
    private final HistoryQueryRepository history;
    private final LedgerJson json;
    private final AttachmentProperties properties;
    private final StorageKeys storageKeys;
    private final Clock clock;

    public UploadService(
            WriteGate gate,
            UploadStagingRepository uploads,
            AttachmentRepository attachments,
            AttachmentFileRepository files,
            AttachmentStorageRepository storages,
            HistoryQueryRepository history,
            LedgerJson json,
            AttachmentProperties properties,
            StorageKeys storageKeys,
            Clock clock) {
        this.gate = gate;
        this.uploads = uploads;
        this.attachments = attachments;
        this.files = files;
        this.storages = storages;
        this.history = history;
        this.json = json;
        this.properties = properties;
        this.storageKeys = storageKeys;
        this.clock = clock;
    }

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
        checkQuotas(owner, totalDeclared);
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
        checkQuotas(owner, totalDeclared);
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
        if (operationKey == null || operationKey.isBlank()) {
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
                    Map.of());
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
                    "Normalized file list exceeds the configured " + limit + " KiB limit (" + bytes + " bytes)");
        }
    }

    private void checkQuotas(AuthorId owner, long totalDeclared) {
        long openBundles = uploads.countOpenBundles(owner.value());
        if (openBundles >= properties.maxOpenPerOwner()) {
            throw limitConflict(ArtifactLimitKind.OPEN_UPLOADS,
                    "Author has too many open upload bundles (" + openBundles + ", max " + properties.maxOpenPerOwner() + ")");
        }
        // two counters of the gate row instead of a sum over every open upload and every kept file (V27); the application changes them
        // in the transaction that changes the rows, the attachment check compares them with the sums
        QuotaCounters counters = uploads.quotaCounters();
        long declaredOpen = counters.stagingBytes();
        long stagingBudget = properties.stagingBudgetBytes().toBytes();
        if (addSaturating(declaredOpen, totalDeclared) > stagingBudget) {
            throw limitConflict(ArtifactLimitKind.STAGING_BUDGET,
                    "Staging upload budget exceeded (" + addSaturating(declaredOpen, totalDeclared) + " > " + stagingBudget + ")");
        }
        long keptBytes = counters.keptBytes();
        long attachmentBudget = properties.attachmentBudgetBytes().toBytes();
        if (addSaturating(keptBytes, addSaturating(declaredOpen, totalDeclared)) > attachmentBudget) {
            throw limitConflict(ArtifactLimitKind.ATTACHMENT_BUDGET,
                    "Total kept attachments plus open uploads budget exceeded");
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
                    List.of("Chunk bytes exceed declared size " + row.declaredSize()));
        }
        long maxSegments = maxSegmentsFor(row.declaredSize());
        if (row.nextSequence() >= maxSegments) {
            throw limitConflict(ArtifactLimitKind.CHUNK_COUNT,
                    "Upload exceeds maximum chunk count (" + maxSegments + ") for declared size " + row.declaredSize());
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
    public FinishPlan planFinish(String actor, String attachmentId) {
        AuthorId caller = requireWriter(actor);
        if (!isUuid(attachmentId)) {
            throw notFound(attachmentId);
        }
        List<UploadStaging> rows = uploads.findByAttachmentId(attachmentId);
        if (rows.isEmpty()) {
            Attachment kept = attachments.findById(attachmentId).orElseThrow(() -> notFound(attachmentId));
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
    public Finished completeUpload(String actor, String attachmentId, @Nullable List<ClosedFile> closed) {
        AuthorId caller = requireWriter(actor);
        List<UploadStaging> rows = uploads.findByAttachmentId(attachmentId);
        if (rows.isEmpty()) {
            return attachments.findById(attachmentId)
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
                return attachments.findById(attachmentId)
                        .filter(kept -> Objects.equals(kept.createdBy(), caller))
                        .map(kept -> finishedOf(kept.id()))
                        .orElseThrow(() -> notFound(attachmentId));
            }
        }
        AuthorId owner = rows.getFirst().owner();
        attachments.insert(new Attachment(attachmentId, owner, now));
        for (UploadStaging row : rows) {
            files.insert(new AttachmentFile(attachmentId, row.seq(), row.fileName(), row.mediaType(),
                    row.declaredSize(), row.declaredSha256()));
            storages.insert(new AttachmentStorage(attachmentId, row.seq(), 0, row.storageKey(), row.keyId(), now,
                    row.storageDirectory()));
        }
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

    @Transactional(readOnly = true)
    public Status readAttachmentStatus(String attachmentId) {
        return status(findAttachment(attachmentId));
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
                keptFiles(attachment.id()));
    }

    @Transactional(readOnly = true)
    public FileView fileView(String actor, String attachmentId, int seq) {
        return fileView(requireReader(actor, attachmentId), seq);
    }

    @Transactional(readOnly = true)
    public AuthorizedFile authorizeFile(String actor, String attachmentId, int seq) {
        AuthorId reader = requireReaderCaller(actor);
        return new AuthorizedFile(reader, fileView(requireReader(reader, attachmentId), seq));
    }

    public record AuthorizedFile(AuthorId reader, FileView view) {
    }

    /** Read side of an authenticated download ticket. Recheck the grants on every transfer. */
    @Transactional(readOnly = true)
    public FileView downloadView(AuthorId reader, String attachmentId, int seq) {
        gate.requireAnyLiveGrant(reader);
        return fileView(requireReader(reader, attachmentId), seq);
    }

    private Attachment requireReader(@Nullable String actor, String attachmentId) {
        return requireReader(requireReaderCaller(actor), attachmentId);
    }

    private Attachment requireReader(AuthorId reader, String attachmentId) {
        Attachment attachment = findAttachment(attachmentId);
        if (history.attachmentIsLinked(attachmentId)) {
            if (!linkedInProjects(attachmentId, gate.liveReadProjects(reader))) {
                throw notFound(attachmentId);
            }
            return attachment;
        }
        if (!Objects.equals(reader, attachment.createdBy())) {
            throw notFound(attachmentId);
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
        if (!isUuid(attachmentId)) {
            throw notFound(attachmentId);
        }
        return attachments.findById(attachmentId).orElseThrow(() -> notFound(attachmentId));
    }

    @Transactional(readOnly = true)
    public FileView readFileView(String attachmentId, int seq) {
        return fileView(findAttachment(attachmentId), seq);
    }

    private FileView fileView(Attachment attachment, int seq) {
        String attachmentId = attachment.id();
        if (seq < 0) {
            throw notFound(attachmentId);
        }
        AttachmentFile file = files.at(attachmentId, seq).orElseThrow(() -> notFound(attachmentId));
        AttachmentStorage current = storages.current(attachmentId, seq).orElseThrow(() -> notFound(attachmentId));
        return new FileView(attachment, file, current);
    }

    private UploadStaging findOwnedUpload(@Nullable AuthorId caller, String uploadId) {
        return findOwnedUpload(caller, null, uploadId);
    }

    /** As above; a ticket binding, when given, has to be what the upload row declares, or the upload is not found. */
    private UploadStaging findOwnedUpload(@Nullable AuthorId caller, @Nullable TicketBinding binding,
            String uploadId) {
        if (!isUuid(uploadId)) {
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
        return new Finished(attachmentId, keptFiles(attachmentId));
    }

    private List<KeptFile> keptFiles(String attachmentId) {
        return files.ofAttachment(attachmentId).stream()
                .map(f -> new KeptFile(f.seq(), f.fileName(), f.mediaType(), f.sizeBytes(), f.contentSha256().hex()))
                .toList();
    }

    private String activeKeyId() {
        String keyId = properties.activeKeyId();
        if (keyId == null || keyId.isBlank()) {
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
        return new Begun(existing.getFirst().attachmentId(), begunFiles, AttachmentProperties.CHUNK_BYTES,
                existing.getFirst().expiresAt(), existing.getFirst().owner().value());
    }

    private long totalDeclaredBytes(List<ValidatedFile> files) {
        long maxFile = properties.maxFileBytes().toBytes();
        long total = 0L;
        for (ValidatedFile file : files) {
            if (file.size() > maxFile) {
                throw limitConflict(ArtifactLimitKind.FILE_SIZE,
                        "File is larger than the limit (" + file.size() + " > " + maxFile + ")");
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
        if (file.fileName() == null || file.fileName().isBlank()) {
            issues.add(new ValidationIssue(prefix + ".fileName", ValidationReason.REQUIRED, List.of()));
        } else if (file.fileName().length() > MAX_FILE_NAME || hasControlOrBackslash(file.fileName())) {
            issues.add(new ValidationIssue(prefix + ".fileName", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    List.of(Integer.toString(MAX_FILE_NAME))));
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

    private static boolean hasControlOrBackslash(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\\') {
                return true;
            }
        }
        return false;
    }

    private static boolean isUuid(@Nullable String id) {
        if (id == null) {
            return false;
        }
        try {
            UUID.fromString(id);
            return true;
        } catch (IllegalArgumentException notUuid) {
            return false;
        }
    }

    private static LedgerException limitConflict(ArtifactLimitKind limitKind, String message) {
        return new ConflictException(ConflictCode.ARTIFACT_LIMIT, List.of(message))
                .withDetails(Map.of(ArtifactRetry.LIMIT_KEY, List.of(limitKind.wireValue())));
    }

    private static LookupException notFound(@Nullable String id) {
        return new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of(id == null ? "" : id));
    }

    private static ValidationException validation(List<ValidationIssue> issues) {
        return new ValidationException(ValidationCode.VALIDATION_FAILED,
                List.of(issues.getFirst().path()), issues, Map.of());
    }
}
