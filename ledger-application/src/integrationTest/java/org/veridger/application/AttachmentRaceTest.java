// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentMaintenanceService;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.testing.database.LockWaits;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.testing.TestOwners;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ATA-009 (two requests for the same chunk of the same upload), ATA-033 (two rekeys of the same current file) and two begins that meet
 * at the quota gate, on the PostgreSQL of the test PC with real threads and two connections. The order is fixed by the database: one side
 * is a transaction on its own connection that stays open ({@link HeldTransaction}), the other side is started, and PostgreSQL shows its
 * statement waiting for a lock of the first connection ({@link LockWaits}) before the first commits. The begins call
 * {@link UploadService} and not {@link AttachmentFlow}, which would also answer for a duplicate key.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentRaceTest {

    private static final int CHUNK = 200;

    /** An upload of 400 bytes in two chunks of 200 whose first chunk is recorded; the second chunk is the one that is raced for. */
    private record Upload(String actor, String id, byte[] body, List<byte[]> parts) {
    }

    private static Upload started(Scenario s, long seed) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(2 * CHUNK, seed);
        List<byte[]> parts = Uploads.parts(body, CHUNK);
        String id = flow.begin(actor, Uploads.begin(body)).files().getFirst().uploadId();
        Uploads.send(flow, actor, id, 0, parts.getFirst());
        return new Upload(actor, id, body, parts);
    }

    /** Steps 1 to 3 of design 4.4 for chunk 1: the plan of the service and the append to the file; what the database is to record. */
    private static long appended(Scenario s, Upload u, byte[] part) {
        Sha256 sha = Sha256.ofBytes(part);
        UploadStaging row = ((ChunkPlan.Append) s.bean(UploadService.class).planChunk(u.actor(), u.id(), 1, part.length, sha)).row();
        return s.bean(AttachmentStore.class).append(row.storageKey(), row.keyId(), row.storedBytes(), 1, part, sha);
    }

    /** The request of the second chunk: its segment is in the file and its conditional UPDATE has moved the row, not committed yet. */
    private static HeldTransaction<Boolean> recording(Scenario s, Upload u) {
        byte[] part = u.parts().get(1);
        long stored = appended(s, u, part);
        Instant now = s.ctx().clock().instant();
        return HeldTransaction.start(s.ctx(), () -> s.bean(UploadStagingRepository.class).advance(u.id(), 1, stored,
                2 * CHUNK, Sha256.ofBytes(part), now.plus(Duration.ofMinutes(10)), now));
    }

    /** Finishes the upload, whose file has the SHA-256 that was declared for it. */
    private static Finished finishedAsDeclared(Scenario s, Upload u) {
        Finished finished = s.bean(AttachmentFlow.class).finish(u.actor(), Uploads.row(s.ctx(), u.id()).attachmentId());
        assertThat(finished.files().getFirst().sha256()).isEqualTo(Uploads.sha(u.body()));
        return finished;
    }

    private static void assertAppliedOnce(Scenario s, Upload u) throws IOException {
        UploadStaging row = Uploads.row(s.ctx(), u.id());
        assertThat(row.nextSequence()).as("chunk 1 is applied once").isEqualTo(2);
        assertThat(row.receivedBytes()).isEqualTo(2 * CHUNK);
        assertThat(Files.size(Uploads.fileOf(s.ctx(), row.storageKey()))).as("no segment was appended twice")
                .isEqualTo(row.storedBytes());
    }

    // ------------------------------------------------------------------------------------------------ ATA-009

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8037")
    @Test
    @DisplayName("ATA-009 (a): the same chunk twice, the first not committed yet: the second waits for it and answers idempotently with the current state; the chunk is applied once and the finish gives the declared SHA-256")
    void ata009_theSameChunkTwice(Scenario s) throws Exception {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        Upload u = started(s, 100L);
        byte[] part = u.parts().get(1);
        HeldTransaction<Boolean> first = recording(s, u);

        Received second = first.commitBefore(() -> Uploads.send(flow, u.actor(), u.id(), 1, part));
        assertThat(first.release()).as("the first request moved the row").isTrue();

        Received applied = new Received(1, 2 * CHUNK);
        assertThat(second).as("the loser answers with the state").isEqualTo(applied);
        assertAppliedOnce(s, u);
        Finished finished = finishedAsDeclared(s, u);
        assertThat(Uploads.readAll(flow, u.actor(), finished.attachmentId(), 150)).isEqualTo(u.body());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8038")
    @Test
    @DisplayName("ATA-009 (b): another content for the chunk that another request has appended and not recorded yet: ARTIFACT_CHUNK_CONFLICT, and the winner's chunk is applied and finishes with the declared SHA-256")
    void ata009_anotherContentForTheSameChunk(Scenario s) throws Exception {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        Upload u = started(s, 200L);
        byte[] other = Uploads.body(CHUNK, 300L);
        HeldTransaction<Boolean> first = recording(s, u);
        first.awaitHeld();
        Expect.fails(() -> Uploads.send(flow, u.actor(), u.id(), 1, other), ConflictCode.ARTIFACT_CHUNK_CONFLICT);
        assertThat(first.release()).isTrue();

        Expect.fails(() -> Uploads.send(flow, u.actor(), u.id(), 1, other), ConflictCode.ARTIFACT_CHUNK_CONFLICT);
        assertAppliedOnce(s, u);
        finishedAsDeclared(s, u);
    }

    // ------------------------------------------------------------------------------------------------ ATA-033

    private record Rekeyed(String attachmentId, AttachmentStorage first) {
    }

    private static Rekeyed attachment(Scenario s) {
        String actor = s.actorWith("issue");
        String id = Uploads.upload(s.bean(AttachmentFlow.class), actor, Uploads.body(250, 700L)).attachmentId();
        return new Rekeyed(id, Uploads.currentStorage(s.ctx(), id));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8041")
    @Test
    @DisplayName("ATA-033: two rekeys of the same current file, the first not committed yet: the second waits, then ends with the translated DuplicateKeyException, and one that starts after the commit answers false; the current file is the winner's and the audit row is one")
    void ata033_theLoserOfTwoRekeysEndsWithDuplicateKey(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        AttachmentMaintenanceService maintenance = s.bean(AttachmentMaintenanceService.class);
        String keyId = Objects.requireNonNull(s.bean(AttachmentProperties.class).activeKeyId());
        Rekeyed target = attachment(s);
        StorageKey winnerKey = s.bean(StorageKeys.class).next();
        StorageKey loserKey = s.bean(StorageKeys.class).next();

        HeldTransaction<Boolean> winner = HeldTransaction.start(ctx,
                () -> maintenance.addRekeyedFile(target.attachmentId(), 0, target.first().storageKey(), winnerKey,
                        keyId, TestOwners.OWNER));
        int holder = winner.awaitHeld();
        Future<Boolean> loser = Parallel.start(
                () -> maintenance.addRekeyedFile(target.attachmentId(), 0, target.first().storageKey(), loserKey,
                        keyId, TestOwners.OWNER));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        assertThat(winner.release()).isTrue();

        assertThatThrownBy(() -> loser.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(DuplicateKeyException.class);
        assertThat(maintenance.addRekeyedFile(target.attachmentId(), 0, target.first().storageKey(), loserKey, keyId,
                TestOwners.OWNER)).as("a rekey that finds the current file changed adds nothing").isFalse();
        AttachmentStorage current = Uploads.currentStorage(ctx, target.attachmentId());
        assertThat(current.rev()).isEqualTo(1);
        assertThat(current.storageKey()).as("the current file is the winner's").isEqualTo(winnerKey);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM attachment_storage WHERE attachment_id = ?").param(target.attachmentId()).query(Long.class).single()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'ATTACHMENT_REKEY' AND subject = ?").param(target.attachmentId()).query(Long.class).single()).as("the failed rekey left no audit row").isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8043")
    @Test
    @DisplayName("(a): an artifact_begin with the same (owner, operationKey) and identical files, while the first one is not committed yet, waits for it and answers with the same upload")
    void theSameBeginWaitsAndAnswersTheSameUpload(Scenario s) throws Exception {
        UploadService service = s.bean(UploadService.class);
        String actor = s.actorWith("issue");
        String opKey = "begin-idem-" + Scenario.uuid();
        Begin command = Uploads.begin(opKey, Uploads.body(256, 900L));

        HeldTransaction<Begun> first = HeldTransaction.start(s.ctx(), () -> service.begin(actor, command));
        Begun second = first.commitBefore(() -> service.begin(actor, command));

        Begun begun = first.release();
        assertThat(second.attachmentId()).isEqualTo(begun.attachmentId());
        assertThat(second.files()).isEqualTo(begun.files());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM upload_staging WHERE owner = ? AND operation_key = ?").param(actor).param(opKey).query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8044")
    @Test
    @DisplayName("(b): an artifact_begin with the same (owner, operationKey) and different files, while the first one is not committed yet, waits for it and fails ARTIFACT_OPERATION_CONFLICT; the first upload stays")
    void anotherBeginOfTheSameOperationKeyWaitsAndConflicts(Scenario s) throws Exception {
        UploadService service = s.bean(UploadService.class);
        String actor = s.actorWith("issue");
        String opKey = "begin-conf-" + Scenario.uuid();
        Begin command = Uploads.begin(opKey, Uploads.body(128, 1000L));
        Begin other = Uploads.begin(opKey, Uploads.body(192, 2000L));

        HeldTransaction<Begun> first = HeldTransaction.start(s.ctx(), () -> service.begin(actor, command));

        assertThat(first.commitBefore(() -> Expect.outcome(() -> service.begin(actor, other))))
                .contains(ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        assertThat(s.bean(UploadStagingRepository.class).findByOwnerAndOperationKey(actor, opKey))
                .extracting(UploadStaging::attachmentId).containsExactly(first.release().attachmentId());
    }

    /** The refusal of {@code second}, which waited for {@code first} to commit. */
    private static LedgerException refusedBehind(Scenario s, String firstActor, Begin first, String secondActor, Begin second)
            throws Exception {
        UploadService service = s.bean(UploadService.class);
        HeldTransaction<Begun> held = HeldTransaction.start(s.ctx(), () -> service.begin(firstActor, first));
        return held.commitBefore(() -> Expect.failure(() -> service.begin(secondActor, second), ConflictCode.ARTIFACT_LIMIT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8045")
    @Test
    @DisplayName("(c): an artifact_begin that comes while the one before it, which takes the last room, is not committed yet waits for it and is refused with ARTIFACT_LIMIT: the open uploads of one author, and the staging budget of all authors")
    void aBeginWaitsForTheOneThatTakesTheLastRoom(Scenario s) throws Exception {
        UploadService service = s.bean(UploadService.class);
        UploadStagingRepository uploads = s.bean(UploadStagingRepository.class);
        AttachmentProperties properties = s.bean(AttachmentProperties.class);

        // 1) one author, with room for one more open upload
        String actor = s.actorWith("issue");
        int maxOpen = properties.maxOpenPerOwner();
        for (int i = 1; i < maxOpen; i++) {
            service.begin(actor, Uploads.begin(Uploads.body(64, 3000L + i)));
        }
        LedgerException tooMany = refusedBehind(s, actor, Uploads.begin(Uploads.body(64, 3100L)), actor,
                Uploads.begin(Uploads.body(64, 3200L)));
        assertThat(tooMany.details().get("limit")).containsExactly("open-uploads");
        assertThat(uploads.countOpenBundles(actor)).isEqualTo(maxOpen);

        // 2) two authors, whose bundles each take more than half of what is left of the budget
        long remaining = properties.stagingBudgetBytes().toBytes() - uploads.quotaCounters().stagingBytes();
        List<BeginFile> overHalf = filesOf(remaining / 2L + 1L, properties.maxFileBytes().toBytes());
        String ownerA = s.actorWith("issue");
        String ownerB = s.actorWith("issue");
        try {
            LedgerException overBudget = refusedBehind(s, ownerA, Uploads.beginBundle("begin-stage-a-" + Scenario.uuid(), overHalf),
                    ownerB, Uploads.beginBundle("begin-stage-b-" + Scenario.uuid(), overHalf));
            assertThat(overBudget.details().get("limit")).containsExactly("staging-budget");
            assertThat(uploads.countOpenBundles(ownerA)).isEqualTo(1);
            assertThat(uploads.countOpenBundles(ownerB)).isZero();
        } finally {
            // the budget is shared by every test of the context
            s.ctx().jdbc().sql("DELETE FROM upload_staging WHERE owner IN (?, ?)").params(ownerA, ownerB).update();
            s.bean(AttachmentMaintenanceService.class).reconcileQuota(true);
        }
    }

    /** Files that declare {@code total} bytes together, none larger than {@code maxFile}. */
    private static List<BeginFile> filesOf(long total, long maxFile) {
        List<BeginFile> files = new java.util.ArrayList<>();
        String sha = "a".repeat(64);
        long left = total;
        int fileIdx = 0;
        while (left > 0) {
            long size = Math.min(maxFile, left);
            files.add(new BeginFile("part-" + fileIdx + ".bin", "application/octet-stream", size, sha));
            left -= size;
            fileIdx++;
        }
        return files;
    }
}
