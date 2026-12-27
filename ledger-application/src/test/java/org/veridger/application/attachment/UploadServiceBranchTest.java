// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadService.BeginPlan;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.attachment.UploadService.ClosedFile;
import org.veridger.application.attachment.UploadService.FileView;
import org.veridger.application.attachment.UploadService.FinishPlan;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryQueryRepository.DeliverableAttachmentOrigin;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Branch and boundary tests for {@link UploadService} covering validation, quotas, replay conflicts,
 * chunk races, completion fallbacks, capability paths, and deliverable-origin reader authorization.
 */
@VeridgerKind("UNIT")
class UploadServiceBranchTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final Instant FUTURE = NOW.plus(Duration.ofMinutes(10));
    private static final AuthorId OWNER = AuthorId.of("claude:owner");
    private static final AuthorId OTHER = AuthorId.of("codex:other");
    private static final Sha256 SHA_A = Sha256.ofBytes("alpha".getBytes(StandardCharsets.UTF_8));
    private static final Sha256 SHA_B = Sha256.ofBytes("bravo".getBytes(StandardCharsets.UTF_8));
    private static final StorageKey STORAGE_KEY = new StorageKeys(new SecureRandom()).next();

    private WriteGate gate;
    private UploadStagingRepository uploads;
    private AttachmentRepository attachments;
    private AttachmentFileRepository files;
    private AttachmentStorageRepository storages;
    private HistoryQueryRepository history;
    private LedgerJson json;
    private StorageKeys storageKeys;
    private Clock clock;
    private UploadService service;

    @BeforeEach
    void setUp() {
        gate = mock(WriteGate.class);
        uploads = mock(UploadStagingRepository.class);
        attachments = mock(AttachmentRepository.class);
        files = mock(AttachmentFileRepository.class);
        storages = mock(AttachmentStorageRepository.class);
        history = mock(HistoryQueryRepository.class);
        json = new LedgerJson(JsonMapper.builder().build());
        AttachmentProperties properties = propertiesWith("key-active", DataSize.ofKilobytes(100),
                DataSize.ofKilobytes(200), DataSize.ofKilobytes(300));
        storageKeys = new StorageKeys(new SecureRandom());
        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new UploadService(gate, uploads, new KeptAttachments(attachments, files, storages),
                new AttachmentReaders(gate, attachments, history, json), json, properties, storageKeys, clock);

        when(gate.openWithAnyGrant(OWNER.value(), Channel.AUTHOR)).thenReturn(new GateSession(OWNER, Channel.AUTHOR));
        when(gate.openWithAnyGrant(OTHER.value(), Channel.AUTHOR)).thenReturn(new GateSession(OTHER, Channel.AUTHOR));
        when(gate.openWithAnyWriteGrant(OWNER.value(), Channel.AUTHOR)).thenReturn(new GateSession(OWNER, Channel.AUTHOR));
        when(gate.openWithAnyWriteGrant(OTHER.value(), Channel.AUTHOR)).thenReturn(new GateSession(OTHER, Channel.AUTHOR));
        when(uploads.manifestLimitKiB()).thenReturn(64);
        when(uploads.quotaCounters()).thenReturn(new QuotaCounters(0L, 0L));
    }

    private static AttachmentProperties propertiesWith(@Nullable String activeKeyId, DataSize maxFile,
            DataSize stagingBudget, DataSize attachmentBudget) {
        return new AttachmentProperties(Path.of("/tmp/att-branch"), Path.of("/tmp/key-branch"), activeKeyId,
                maxFile, stagingBudget, attachmentBudget, 2, DataSize.ofBytes(0), Duration.ofMinutes(10),
                Duration.ofHours(24), Duration.ofMinutes(1));
    }

    private static UploadStaging staging(String uploadId, String attachmentId, int seq,
            long declaredSize, long receivedBytes, long storedBytes, long nextSeq, @Nullable Sha256 lastSha,
            UploadState state, Instant expiresAt) {
        return new UploadStaging(uploadId, attachmentId, seq, OWNER, "op-1", "doc.txt", "text/plain",
                declaredSize, SHA_A, receivedBytes, storedBytes, nextSeq, lastSha, STORAGE_KEY, "key-active",
                state, expiresAt, NOW, NOW, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0490")
    @Test
    @DisplayName("planBegin validates null fields, long names, delete characters, null purpose, and quotas")
    void planBeginValidationAndQuotaBoundaries() {
        BeginFile good = new BeginFile("ok.txt", "text/plain; charset=utf-8", 10L, SHA_A.hex());

        // Null operationKey and null files list
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin(null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues()).containsExactly(
                            new ValidationIssue("operationKey", ValidationReason.REQUIRED, List.of()),
                            new ValidationIssue("files", ValidationReason.REQUIRED, List.of()));
                });

        // Null fileName, over-length fileName, DEL character in fileName, null mediaType, over-length mediaType
        BeginFile nullNameAndType = new BeginFile(null, null, 0L, SHA_A.hex());
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-v1", List.of(nullNameAndType), null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues()).hasSize(2));

        BeginFile tooLongNameAndType = new BeginFile("a".repeat(513), "text/" + "b".repeat(255), 0L, SHA_A.hex());
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-v2", List.of(tooLongNameAndType), null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues()).hasSize(2));

        BeginFile delName = new BeginFile("bad\u007fname", "text/plain", 0L, SHA_A.hex());
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-v3", List.of(delName), null)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues()).singleElement().satisfies(
                                issue -> assertThat(issue.path()).isEqualTo("files[0].fileName")));

        // Null purpose is accepted and returns Create plan
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-null-purpose")).thenReturn(List.of());
        BeginPlan plan = service.planBegin(OWNER.value(), new Begin("op-null-purpose", List.of(good), null));
        assertThat(plan).isEqualTo(new BeginPlan.Create(10L));

        // File larger than maxFileBytes -> file-size limit conflict
        BeginFile tooBig = new BeginFile("big.bin", "application/octet-stream", 200_000L, SHA_A.hex());
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-big")).thenReturn(List.of());
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-big", List.of(tooBig), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT));

        // Open bundles at max -> open-uploads limit conflict
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-open")).thenReturn(List.of());
        when(uploads.countOpenBundles(OWNER.value())).thenReturn(2L);
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-open", List.of(good), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT));

        // Staging budget exceeded (including Long.MAX_VALUE saturation)
        when(uploads.countOpenBundles(OWNER.value())).thenReturn(0L);
        when(uploads.quotaCounters()).thenReturn(new QuotaCounters(Long.MAX_VALUE - 2L, 0L));
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-staging", List.of(good), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT));

        // Attachment budget exceeded while staging budget passes
        when(uploads.quotaCounters()).thenReturn(new QuotaCounters(10L, 307_190L));
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-attach", List.of(good), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_LIMIT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0491")
    @Test
    @DisplayName("begin rejects missing active key id and detects seq or sha256 replay conflicts")
    void beginActiveKeyAndReplayConflicts() {
        BeginFile file = new BeginFile("doc.txt", "text/plain", 5L, SHA_A.hex());

        // Missing or blank active key id throws IllegalStateException
        for (@Nullable String badKey : new @Nullable String[] {null, "   "}) {
            AttachmentProperties noKeyProps = propertiesWith(badKey, DataSize.ofKilobytes(100), DataSize.ofKilobytes(200),
                    DataSize.ofKilobytes(300));
            UploadService noKeyService = new UploadService(gate, uploads,
                    new KeptAttachments(attachments, files, storages),
                    new AttachmentReaders(gate, attachments, history, json), json, noKeyProps, storageKeys, clock);
            when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-nokey")).thenReturn(List.of());
            assertThatThrownBy(() -> noKeyService.begin(OWNER.value(), new Begin("op-nokey", List.of(file), "evidence")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("active-key-id");
        }

        // Replay inside begin() when lockQuotaGate observes existing rows
        String attId = UUID.randomUUID().toString();
        String upId = UUID.randomUUID().toString();
        UploadStaging existing = staging(upId, attId, 0, 5L, 0L, 0L, 0L, null, UploadState.STAGING, FUTURE);
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-replay")).thenReturn(List.of(existing));
        Begun replayed = service.begin(OWNER.value(), new Begin("op-replay", List.of(file), "evidence"));
        assertThat(replayed.attachmentId()).isEqualTo(attId);
        assertThat(replayed.files()).singleElement().satisfies(f -> assertThat(f.uploadId()).isEqualTo(upId));

        // Wrong seq in existing row -> ARTIFACT_OPERATION_CONFLICT
        UploadStaging wrongSeq = staging(upId, attId, 1, 5L, 0L, 0L, 0L, null, UploadState.STAGING, FUTURE);
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-bad-seq")).thenReturn(List.of(wrongSeq));
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-bad-seq", List.of(file), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_OPERATION_CONFLICT));

        // Mismatched sha256 in replay -> ARTIFACT_OPERATION_CONFLICT
        BeginFile diffSha = new BeginFile("doc.txt", "text/plain", 5L, SHA_B.hex());
        when(uploads.findByOwnerAndOperationKey(OWNER.value(), "op-diff-sha")).thenReturn(List.of(existing));
        assertThatThrownBy(() -> service.planBegin(OWNER.value(), new Begin("op-diff-sha", List.of(diffSha), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_OPERATION_CONFLICT));

        // resolveDuplicateBegin with null operationKey or null files
        assertThatThrownBy(() -> service.resolveDuplicateBegin(OWNER.value(), new Begin(null, List.of(file), "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_OPERATION_CONFLICT));
        assertThatThrownBy(() -> service.resolveDuplicateBegin(OWNER.value(), new Begin("op-null-files", null, "evidence")))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_OPERATION_CONFLICT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0489")
    @Test
    @DisplayName("planChunk and recordChunk cover capability path, expiry, duplicate retries, and concurrent races")
    void planAndRecordChunkBranches() {
        String attId = UUID.randomUUID().toString();
        String upId = UUID.randomUUID().toString();

        // chunkBytes > CHUNK_BYTES -> VALIDATION_FAILED
        assertThatThrownBy(() -> service.planChunk(OWNER.value(), upId, 0L, AttachmentProperties.CHUNK_BYTES + 1, SHA_A))
                .satisfies(refusal("data", ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES)));

        // Empty uploadId (what the transfer gives for a missing one) -> ARTIFACT_NOT_FOUND with empty arg
        assertThatThrownBy(() -> service.planChunk(OWNER.value(), "", 0L, 5, SHA_A))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND);
                    assertThat(e.args()).containsExactly("");
                });

        // Completed upload -> ARTIFACT_CHUNK_CONFLICT
        UploadStaging completed = staging(upId, attId, 0, 10L, 10L, 42L, 1L, SHA_A, UploadState.COMPLETED, FUTURE);
        when(uploads.findById(upId)).thenReturn(Optional.of(completed));
        assertThatThrownBy(() -> service.planChunk(OWNER.value(), upId, 1L, 5, SHA_A))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));

        // Expired upload (expiresAt == now) -> ARTIFACT_EXPIRED
        UploadStaging expired = staging(upId, attId, 0, 10L, 0L, 0L, 0L, null, UploadState.STAGING, NOW);
        when(uploads.findById(upId)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.planChunk(OWNER.value(), upId, 0L, 5, SHA_A))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // Retry previous sequence with different sha256 -> ARTIFACT_CHUNK_CONFLICT
        UploadStaging seq1 = staging(upId, attId, 0, 10L, 5L, 37L, 1L, SHA_A, UploadState.STAGING, FUTURE);
        when(uploads.findById(upId)).thenReturn(Optional.of(seq1));
        assertThatThrownBy(() -> service.planChunk(OWNER.value(), upId, 0L, 5, SHA_B))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));

        // Retry previous sequence with matching sha256 via null actor (capability path) -> AlreadyApplied
        ChunkPlan applied = service.planChunk(null, upId, 0L, 5, SHA_A);
        assertThat(applied).isEqualTo(new ChunkPlan.AlreadyApplied(new Received(0L, 5L)));
        verify(gate).requireAnyLiveWriteGrant(OWNER);

        // Capability uploadStatus with null actor
        Status status = service.uploadStatus(null, upId);
        assertThat(status.kind()).isEqualTo("upload");
        assertThat(status.uploadId()).isEqualTo(upId);

        // recordChunk happy path
        UploadStaging seq0 = staging(upId, attId, 0, 10L, 0L, 0L, 0L, null, UploadState.STAGING, FUTURE);
        when(uploads.advance(eq(upId), eq(0L), eq(37L), eq(5L), eq(SHA_A), any(), eq(NOW))).thenReturn(true);
        Received recorded = service.recordChunk(null, seq0, 37L, 5, SHA_A);
        assertThat(recorded).isEqualTo(new Received(0L, 5L));
        verify(uploads).extendBundle(eq(attId), any(), eq(NOW));

        // recordTicketChunk when advance returns false and concurrent same chunk succeeded
        when(uploads.advance(eq(upId), eq(0L), eq(37L), eq(5L), eq(SHA_A), any(), eq(NOW))).thenReturn(false);
        when(uploads.findById(upId)).thenReturn(Optional.of(seq1));
        Received concurrentSame = service.recordTicketChunk(OWNER, seq0, 37L, 5, SHA_A);
        assertThat(concurrentSame).isEqualTo(new Received(0L, 5L));

        // advance returns false, concurrent chunk had different sha256 -> ARTIFACT_CHUNK_CONFLICT
        UploadStaging seq1DiffSha = staging(upId, attId, 0, 10L, 5L, 37L, 1L, SHA_B, UploadState.STAGING, FUTURE);
        when(uploads.findById(upId)).thenReturn(Optional.of(seq1DiffSha));
        assertThatThrownBy(() -> service.recordChunk(OWNER.value(), seq0, 37L, 5, SHA_A))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));

        // advance returns false, row is now expired -> ARTIFACT_EXPIRED
        when(uploads.findById(upId)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.recordChunk(OWNER.value(), seq0, 37L, 5, SHA_A))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // advance returns false, row is now COMPLETED (not expired) -> ARTIFACT_CHUNK_CONFLICT
        when(uploads.findById(upId)).thenReturn(Optional.of(completed));
        assertThatThrownBy(() -> service.recordChunk(OWNER.value(), seq0, 37L, 5, SHA_A))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_CHUNK_CONFLICT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0488")
    @Test
    @DisplayName("planFinish and completeUpload cover empty rows, ownership checks, corrupt sequences, and race fallbacks")
    void planFinishAndCompleteUploadBranches() {
        String attId = UUID.randomUUID().toString();
        String upId = UUID.randomUUID().toString();
        Attachment kept = new Attachment(attId, OWNER, NOW);
        AttachmentFile keptFile = new AttachmentFile(attId, 0, "doc.txt", "text/plain", 5L, SHA_A);

        // planFinish when staging rows are gone: missing attachment, wrong owner, right owner
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of());
        when(attachments.findById(attId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.planFinish(OWNER.value(), attId))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        when(attachments.findById(attId)).thenReturn(Optional.of(kept));
        assertThatThrownBy(() -> service.planFinish(OTHER.value(), attId))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        when(files.ofAttachment(attId)).thenReturn(List.of(keptFile));
        FinishPlan doneFromAttachment = service.planFinish(OWNER.value(), attId);
        assertThat(doneFromAttachment).isInstanceOf(FinishPlan.Done.class);

        // planFinish when staging rows exist: wrong owner, already COMPLETED, wrong seq, expired, mixed state
        UploadStaging row0 = staging(upId, attId, 0, 5L, 5L, 37L, 1L, SHA_A, UploadState.STAGING, FUTURE);
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(row0));
        assertThatThrownBy(() -> service.planFinish(OTHER.value(), attId))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        UploadStaging doneRow = staging(upId, attId, 0, 5L, 5L, 37L, 1L, SHA_A, UploadState.COMPLETED, FUTURE);
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(doneRow));
        assertThat(service.planFinish(OWNER.value(), attId)).isInstanceOf(FinishPlan.Done.class);

        UploadStaging badSeq = staging(upId, attId, 2, 5L, 5L, 37L, 1L, SHA_A, UploadState.STAGING, FUTURE);
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(badSeq));
        assertThatThrownBy(() -> service.planFinish(OWNER.value(), attId))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        UploadStaging expiredRow = staging(upId, attId, 0, 5L, 5L, 37L, 1L, SHA_A, UploadState.STAGING, NOW);
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(expiredRow));
        assertThatThrownBy(() -> service.planFinish(OWNER.value(), attId))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        UploadStaging secondCompleted = staging(UUID.randomUUID().toString(), attId, 1, 5L, 5L, 37L, 1L,
                SHA_A, UploadState.COMPLETED, FUTURE);
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(row0, secondCompleted));
        assertThatThrownBy(() -> service.planFinish(OWNER.value(), attId))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // completeUpload when rows are empty: owned attachment returns Finished, unowned throws NOT_FOUND
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of());
        when(attachments.findById(attId)).thenReturn(Optional.of(kept));
        Finished fromKept = service.completeUpload(OWNER.value(), attId, List.of());
        assertThat(fromKept.attachmentId()).isEqualTo(attId);
        assertThatThrownBy(() -> service.completeUpload(OTHER.value(), attId, List.of()))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // completeUpload: wrong owner, already COMPLETED, null closed, size mismatch
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(row0));
        assertThatThrownBy(() -> service.completeUpload(OTHER.value(), attId, List.of(new ClosedFile(upId, 37L))))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        assertThatThrownBy(() -> service.completeUpload(OWNER.value(), attId, null))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        assertThatThrownBy(() -> service.completeUpload(OWNER.value(), attId, List.of()))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(doneRow));
        assertThat(service.completeUpload(OWNER.value(), attId, List.of(new ClosedFile(upId, 37L))).attachmentId())
                .isEqualTo(attId);

        // completeUpload: mismatched uploadId falls back to attachments.findById -> owned returns Finished
        when(uploads.findByAttachmentId(attId)).thenReturn(List.of(row0));
        when(attachments.findById(attId)).thenReturn(Optional.of(kept));
        assertThat(service.completeUpload(OWNER.value(), attId, List.of(new ClosedFile("wrong-id", 37L)))
                .attachmentId()).isEqualTo(attId);

        // completeUpload: uploads.complete returns false and attachment not found -> NOT_FOUND
        when(uploads.complete(eq(upId), eq(37L), eq(NOW))).thenReturn(false);
        when(attachments.findById(attId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.completeUpload(OWNER.value(), attId, List.of(new ClosedFile(upId, 37L))))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0487")
    @Test
    @DisplayName("linkedInProjects resolves deliverable beforeData snapshots, changes maps, and missing file views")
    void readerAuthorizationAndFileViewBranches() {
        String attId = UUID.randomUUID().toString();
        Attachment attachment = new Attachment(attId, OWNER, NOW);
        AttachmentFile file = new AttachmentFile(attId, 0, "proof.txt", "text/plain", 5L, SHA_A);
        AttachmentStorage storage = new AttachmentStorage(attId, 0, 0, STORAGE_KEY, "key-active", NOW, null);

        when(attachments.findById(attId)).thenReturn(Optional.of(attachment));
        when(files.at(attId, 0)).thenReturn(Optional.of(file));
        when(storages.current(attId, 0)).thenReturn(Optional.of(storage));

        // Unlinked attachment: uploader may read, non-uploader gets NOT_FOUND
        when(history.attachmentIsLinked(attId)).thenReturn(false);
        assertThat(service.fileView(OWNER.value(), attId, 0).attachment().id()).isEqualTo(attId);
        assertThatThrownBy(() -> service.fileView(OTHER.value(), attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // Linked attachment: even uploader without READ on the linked project gets NOT_FOUND
        when(history.attachmentIsLinked(attId)).thenReturn(true);
        when(gate.liveReadProjects(OWNER)).thenReturn(List.of());
        assertThatThrownBy(() -> service.fileView(OWNER.value(), attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // Reader with empty live read projects -> NOT_FOUND
        when(gate.liveReadProjects(OTHER)).thenReturn(List.of());
        assertThatThrownBy(() -> service.fileView(OTHER.value(), attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // Deliverable origin with beforeData snapshot matching target enum name ("ISSUE")
        when(gate.liveReadProjects(OTHER)).thenReturn(List.of("p1"));
        when(history.attachmentInProjects(attId, List.of("p1"))).thenReturn(false);
        String snapshotJson = json.write(new Snapshot.DeliverableRow(1L, "ISSUE", "PRJ-I-0001", "code_change",
                "ref-1", "loc", "sum", null, null, null, attId, OWNER.value(), NOW, "DIRECT")).text();
        when(history.deliverableAttachmentOrigins(attId))
                .thenReturn(List.of(new DeliverableAttachmentOrigin("{}", snapshotJson)));
        when(history.deliverableTargetInProjects(DeliverableTarget.ISSUE, "PRJ-I-0001", List.of("p1")))
                .thenReturn(true);

        FileView viaSnapshot = service.fileView(OTHER.value(), attId, 0);
        assertThat(viaSnapshot.attachment().id()).isEqualTo(attId);

        // Deliverable origin with beforeData snapshot having unknown target entity and another without a target id
        String unknownTarget = json.write(new Snapshot.DeliverableRow(2L, "UNKNOWN_KIND", "X-1", "code_change",
                "ref-2", "loc", "sum", null, null, null, attId, OWNER.value(), NOW, "DIRECT")).text();
        String noTargetId = json.write(Map.of("target_entity", "issue", "attachment_id", attId)).text();
        // Origin with null beforeData and incomplete changes map (missing target_id)
        String partialChanges = json.write(new ChangeSet(Map.of("target_entity", new Change(null, "spec")))).text();
        String emptyChanges = json.write(new ChangeSet(Map.of())).text();
        when(history.deliverableAttachmentOrigins(attId)).thenReturn(List.of(
                new DeliverableAttachmentOrigin("{}", unknownTarget),
                new DeliverableAttachmentOrigin("{}", noTargetId),
                new DeliverableAttachmentOrigin(emptyChanges, null),
                new DeliverableAttachmentOrigin(partialChanges, null)));
        assertThatThrownBy(() -> service.fileView(OTHER.value(), attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        // Origin with null beforeData and full changes matching target token ("spec")
        String matchingChanges = json.write(new ChangeSet(Map.of(
                "target_entity", new Change(null, "spec"),
                "target_id", new Change(null, "PRJ-S-0001")))).text();
        when(history.deliverableAttachmentOrigins(attId))
                .thenReturn(List.of(new DeliverableAttachmentOrigin(matchingChanges, null)));
        when(history.deliverableTargetInProjects(DeliverableTarget.SPEC, "PRJ-S-0001", List.of("p1")))
                .thenReturn(true);
        assertThat(service.downloadView(OTHER, attId, 0).file()).isEqualTo(file);

        // Missing file row or missing storage row -> ARTIFACT_NOT_FOUND
        when(files.at(attId, 2)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.downloadView(OTHER, attId, 2))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));

        when(storages.current(attId, 0)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.downloadView(OTHER, attId, 0))
                .isInstanceOfSatisfying(LookupException.class,
                        e -> assertThat(e.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
    }
}
