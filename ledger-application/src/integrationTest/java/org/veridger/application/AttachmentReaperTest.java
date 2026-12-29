// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentMaintenanceService;
import org.veridger.application.attachment.AttachmentReaper;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Finished;
import org.veridger.application.attachment.UploadCommands.Received;
import org.veridger.application.attachment.UploadCommands.Status;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.attachment.UploadService.ChunkPlan;
import org.veridger.application.attachment.UploadService.ClosedFile;
import org.veridger.application.attachment.UploadService.FinishPlan;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.testing.database.LockWaits;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.support.Uploads;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ATA-007 (the expiry is counted from the last chunk; the reaper removes the row and the file) and ATA-011 (the reaper's conditional
 * DELETE against a chunk and against a finish, two connections of the test PostgreSQL). The reaper removes every
 * expired upload of the context, so each test starts with none: what an earlier class left is removed first ({@link #drain}).
 *
 * <p>ATA-011 is made deterministic by the database: one side is a transaction on its own connection that does its statement and stays
 * open ({@link HeldTransaction}), the other side is started and the test waits until PostgreSQL shows its statement waiting for the lock
 * of the first ({@link LockWaits}, the lock wait query), then lets the first commit. Both orders are run, for the chunk and for the
 * finish. The file work of the flow ({@code AttachmentFlow}) is done by the same components in the same order, written out step by step
 * so that the service steps can be held; the invariant is asserted by the effect: no row without its file, no attachment without its
 * file, and no upload that completed is gone.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentReaperTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    @BeforeEach
    void noOpenUploads(LedgerAppContext ctx) {
        drain(ctx);
    }

    /** Removes every open upload of the context (the clock is moved far ahead for the reaper and then back). */
    private static void drain(LedgerAppContext ctx) {
        ctx.clock().set(TestClock.START.plus(Duration.ofDays(30)));
        AttachmentReaper reaper = ctx.bean(AttachmentReaper.class);
        int removed;
        do {
            removed = reaper.reap();
        } while (removed > 0);
        ctx.clock().set(TestClock.START);
    }

    // ------------------------------------------------------------------------------------------------ ATA-007

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8046")
    @Test
    @DisplayName("ATA-007: the expiry is counted from the last chunk; before it the reaper leaves the row and the file, after it one conditional DELETE removes the row and then the file")
    void ata007_theExpiryIsCountedFromTheLastChunk(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        AttachmentReaper reaper = s.bean(AttachmentReaper.class);
        UploadStagingRepository uploads = s.bean(UploadStagingRepository.class);
        Instant begin = TestClock.START;
        byte[] body = Uploads.body(400, 1);
        List<byte[]> parts = Uploads.parts(body, 200);

        Begun begun = flow.begin(actor, Uploads.begin(body));
        String uploadId = begun.files().getFirst().uploadId();
        assertThat(begun.expiresAt()).isEqualTo(begin.plus(TTL));
        ctx.clock().set(begin.plus(Duration.ofMinutes(5)));
        Uploads.send(flow, actor, uploadId, 0, parts.getFirst());

        UploadStaging row = Uploads.row(ctx, uploadId);
        assertThat(row.expiresAt()).as("counted again from the last chunk, not from the begin").isEqualTo(begin.plus(Duration.ofMinutes(15)));
        assertThat(Uploads.fileOf(ctx, row.storageKey())).exists();

        ctx.clock().set(begin.plus(Duration.ofMinutes(11)));
        assertThat(reaper.reap()).as("past the TTL of the begin, before the TTL of the last chunk").isZero();
        assertThat(uploads.findById(uploadId)).isPresent();
        assertThat(Uploads.fileOf(ctx, row.storageKey())).exists();

        ctx.clock().set(begin.plus(Duration.ofMinutes(16)));
        assertThat(reaper.reap()).isEqualTo(1);
        assertThat(uploads.findById(uploadId)).as("the row is removed").isEmpty();
        assertThat(Uploads.fileOf(ctx, row.storageKey())).as("and then its file").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8047")
    @Test
    @DisplayName("ATA-007: the reaper leaves a finished upload alone, however old it is: its row, which holds the operation key, and its file, which belongs to the attachment")
    void ata007_aFinishedUploadStays(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(300, 2);
        Begun begun = Uploads.sendAll(flow, actor, body, 100);
        String uploadId = begun.files().getFirst().uploadId();
        Finished finished = flow.finish(actor, begun.attachmentId());
        StorageKey storageKey = Uploads.currentStorage(ctx, finished.attachmentId()).storageKey();
        assertThat(Uploads.row(ctx, uploadId).state()).isEqualTo(UploadState.COMPLETED);

        ctx.clock().set(TestClock.START.plus(Duration.ofDays(3)));
        s.bean(AttachmentReaper.class).reap();

        assertThat(s.bean(UploadStagingRepository.class).findById(uploadId)).isPresent();
        assertThat(s.bean(AttachmentRepository.class).findById(finished.attachmentId())).isPresent();
        assertThat(Uploads.fileOf(ctx, storageKey)).exists();
        assertThat(Uploads.readAll(flow, actor, finished.attachmentId(), 64)).isEqualTo(body);
        Status status = flow.attachmentStatus(actor, finished.attachmentId());
        assertThat(status.state()).isEqualTo("COMPLETED");
        assertThat(status.expiresAt()).as("an attachment has no expiry").isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10243")
    @Test
    @DisplayName("the begin of a finished upload that is made again days later answers the same attachment, with a time from which its tickets are of use, and other files with the key are refused")
    void theKeyOfAFinishedUploadIsKept(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(300, 3);
        String key = "the-answer-was-lost";
        Begun begun = flow.begin(actor, Uploads.begin(key, body));
        Uploads.send(flow, actor, begun.files().getFirst().uploadId(), 0, body);
        Finished finished = flow.finish(actor, begun.attachmentId());
        Instant later = TestClock.START.plus(Duration.ofDays(3));
        ctx.clock().set(later);
        s.bean(AttachmentReaper.class).reap();

        Begun again = flow.begin(actor, Uploads.begin(key, body));

        assertThat(again.attachmentId()).isEqualTo(finished.attachmentId());
        assertThat(again.files()).isEqualTo(begun.files());
        assertThat(again.expiresAt()).isEqualTo(later.plus(TTL));
        assertThat(flow.finish(actor, again.attachmentId())).isEqualTo(finished);
        Expect.fails(() -> flow.begin(actor, Uploads.begin(key, Uploads.body(300, 4))), ConflictCode.ARTIFACT_OPERATION_CONFLICT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10283")
    @Test
    @DisplayName("an expired upload whose file cannot be deleted keeps its row and its bytes in the quota for the next run, and the other expired uploads are removed in the same run")
    void theReaperGoesOnPastAFileThatCannotBeDeleted(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        AttachmentReaper reaper = s.bean(AttachmentReaper.class);
        UploadStagingRepository uploads = s.bean(UploadStagingRepository.class);
        Prepared held = prepared(s, 1);
        Prepared free = prepared(s, 1);
        // a folder that is not empty stands where the file was: no system deletes it as a file
        Path stuck = Uploads.fileOf(ctx, held.row().storageKey());
        Files.move(stuck, stuck.resolveSibling(stuck.getFileName() + ".aside"));
        Path inside = Files.createFile(Files.createDirectory(stuck).resolve("inside"));
        ctx.clock().set(TestClock.START.plus(Duration.ofDays(1)));

        assertThat(reaper.reap()).isEqualTo(1);

        assertThat(uploads.findById(held.id())).isPresent();
        assertThat(uploads.findById(free.id())).isEmpty();
        assertThat(Uploads.fileOf(ctx, free.row().storageKey())).doesNotExist();
        assertThat(uploads.quotaCounters().stagingBytes()).isEqualTo(uploads.declaredOpenBytes());

        // the attempt has taken the folder for a file and let it be written only: its owner needs the way in again
        assertThat(stuck.toFile().setExecutable(true)).isTrue();
        Files.delete(inside);
        assertThat(reaper.reap()).as("the next run").isEqualTo(1);
        assertThat(uploads.findById(held.id())).isEmpty();
        assertThat(stuck).doesNotExist();
    }

    // ------------------------------------------------------------------------------------------------ ATA-011

    /** An upload of 400 bytes in two chunks of 200 whose first chunk is recorded. */
    private record Prepared(String actor, String id, List<byte[]> parts, UploadStaging row) {
    }

    private Prepared prepared(Scenario s, int chunksSent) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        byte[] body = Uploads.body(400, 1000L);
        List<byte[]> parts = Uploads.parts(body, 200);
        String id = flow.begin(actor, Uploads.begin(body)).files().getFirst().uploadId();
        for (int sequence = 0; sequence < chunksSent; sequence++) {
            Uploads.send(flow, actor, id, sequence, parts.get(sequence));
        }
        return new Prepared(actor, id, parts, Uploads.row(s.ctx(), id));
    }

    /** What the second chunk does before its service step: the plan of the service and the append to the file (step 1 to 3 of design 4.4). */
    private long appendedSecondChunk(Scenario s, Prepared p) {
        byte[] part = p.parts().get(1);
        Sha256 sha = Sha256.ofBytes(part);
        UploadService.ChunkPlan plan = s.bean(UploadService.class).planChunk(p.actor(), p.id(), 1, part.length, sha);
        UploadStaging row = ((ChunkPlan.Append) plan).row();
        return s.bean(AttachmentStore.class).append(row.storageKey(), row.keyId(), row.storedBytes(), 1, part, sha);
    }

    /** For the uploads of the author: no row of an open upload without its file, no attachment without a file, no file without storage, no finished upload without its attachment. */
    private static void assertConsistent(LedgerAppContext ctx, String actor) {
        List<Map<String, @Nullable Object>> open = ctx.jdbc().sql("SELECT id, storage_key FROM upload_staging WHERE state = 'STAGING' "
                + "AND owner = ?").param(actor).query().listOfRows();
        for (Map<String, @Nullable Object> row : open) {
            assertThat(Uploads.fileOf(ctx, StorageKey.of((String) row.get("storage_key")))).as("the file of the open upload %s", row.get("id"))
                    .exists();
        }
        List<Map<String, @Nullable Object>> storages = ctx.jdbc().sql("SELECT attachment_id, storage_key FROM attachment_storage "
                + "WHERE attachment_id IN (SELECT id FROM attachment WHERE created_by = ?)").param(actor).query().listOfRows();
        for (Map<String, @Nullable Object> row : storages) {
            assertThat(Uploads.fileOf(ctx, StorageKey.of((String) row.get("storage_key")))).as("the file of the attachment %s", row.get("attachment_id"))
                    .exists();
        }
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM attachment a WHERE a.created_by = ? AND NOT EXISTS (SELECT 1 "
                + "FROM attachment_file f WHERE f.attachment_id = a.id)").param(actor).query(Long.class).single())
                .as("attachments without a file row").isZero();
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM attachment a JOIN attachment_file f ON f.attachment_id = a.id "
                + "WHERE a.created_by = ? AND NOT EXISTS (SELECT 1 FROM attachment_storage s "
                + "WHERE s.attachment_id = f.attachment_id AND s.seq = f.seq)").param(actor).query(Long.class).single())
                .as("files without a storage row").isZero();
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM upload_staging u WHERE u.owner = ? AND u.state = 'COMPLETED' AND NOT EXISTS "
                + "(SELECT 1 FROM attachment a WHERE a.id = u.attachment_id)").param(actor).query(Long.class).single())
                .as("completed uploads without their attachment").isZero();
    }

    private static <T> T value(Future<T> future) throws Exception {
        return future.get(60, TimeUnit.SECONDS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8048")
    @Test
    @DisplayName("ATA-011 (a): the reaper's DELETE is first and a chunk second: the chunk waits for the delete, the row is gone, then the file is gone, and the chunk answers that the upload does not exist")
    void ata011_theReaperDeletesBeforeTheChunk(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        UploadService service = s.bean(UploadService.class);
        AttachmentMaintenanceService maintenance = s.bean(AttachmentMaintenanceService.class);
        Prepared p = prepared(s, 1);
        long stored = appendedSecondChunk(s, p);
        Instant expiry = p.row().expiresAt();
        // the chunk is still in time; the delete takes its cutoff from the argument
        ctx.clock().set(expiry.minusMillis(1));
        Sha256 sha = Sha256.ofBytes(p.parts().get(1));

        HeldTransaction<Boolean> reaping = HeldTransaction.start(ctx, () -> maintenance.removeExpired(p.id(), expiry,
                () -> s.bean(AttachmentStore.class).remove(p.row().storageKey())));
        int holder = reaping.awaitHeld();
        Future<Received> chunk = Parallel.start(() -> service.recordChunk(p.actor(), p.row(), stored, 200, sha));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        assertThat(reaping.release()).as("one row deleted").isTrue();

        assertThat(failureOf(chunk)).isInstanceOfSatisfying(LookupException.class,
                lost -> assertThat(lost.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        assertThat(s.bean(UploadStagingRepository.class).findById(p.id())).isEmpty();
        assertThat(Uploads.fileOf(ctx, p.row().storageKey())).doesNotExist();
        assertConsistent(ctx, p.actor());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8049")
    @Test
    @DisplayName("ATA-011 (b): a chunk is first and the reaper's DELETE second: the delete waits for the chunk, sees the moved expiry and affects no row; the row and the file stay")
    void ata011_theChunkRecordsBeforeTheReaper(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        UploadService service = s.bean(UploadService.class);
        AttachmentReaper reaper = s.bean(AttachmentReaper.class);
        Prepared p = prepared(s, 1);
        long stored = appendedSecondChunk(s, p);
        Instant expiry = p.row().expiresAt();
        ctx.clock().set(expiry.minusMillis(1));
        Sha256 sha = Sha256.ofBytes(p.parts().get(1));

        HeldTransaction<Received> chunk = HeldTransaction.start(ctx,
                () -> service.recordChunk(p.actor(), p.row(), stored, 200, sha));
        int holder = chunk.awaitHeld();
        // the chunk was in time; for the reaper the upload has expired
        ctx.clock().set(expiry);
        Future<Integer> reaping = Parallel.start(reaper::reap);
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        assertThat(chunk.release()).isEqualTo(new Received(1, 400));

        assertThat(value(reaping)).as("the expiry moved: the delete affected no row").isZero();
        UploadStaging row = Uploads.row(ctx, p.id());
        assertThat(row.nextSequence()).isEqualTo(2);
        assertThat(row.state()).isEqualTo(UploadState.STAGING);
        assertThat(Files.size(Uploads.fileOf(ctx, row.storageKey()))).as("the file is what the row says").isEqualTo(row.storedBytes());
        assertConsistent(ctx, p.actor());
    }

    /** An upload whose file is closed, so that only the transaction that completes it is left. */
    private record ClosedUpload(String actor, String attachmentId, UploadStaging row, long length) {

        static ClosedUpload close(Scenario s, Prepared p) {
            String attachmentId = p.row().attachmentId();
            FinishPlan.Close close = (FinishPlan.Close) s.bean(UploadService.class).planFinish(p.actor(), attachmentId);
            UploadStaging row = close.rows().getFirst();
            long length = s.bean(AttachmentStore.class).finish(row.storageKey(), row.keyId(), row.storedBytes(),
                    row.nextSequence(), row.declaredSize(), row.declaredSha256());
            return new ClosedUpload(p.actor(), attachmentId, row, length);
        }

        Finished complete(Scenario s) {
            return s.bean(UploadService.class).completeUpload(actor, attachmentId, List.of(new ClosedFile(row.id(), length)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8050")
    @Test
    @DisplayName("ATA-011 (c): a finish is first and the reaper's DELETE second: the delete waits, sees the upload completed and affects no row; the attachment exists with its file and reads")
    void ata011_theFinishCompletesBeforeTheReaper(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        AttachmentReaper reaper = s.bean(AttachmentReaper.class);
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        Prepared p = prepared(s, 2);
        ClosedUpload closed = ClosedUpload.close(s, p);
        String attachmentId = closed.attachmentId();
        ctx.clock().set(Uploads.row(ctx, p.id()).expiresAt());

        HeldTransaction<Finished> finish = HeldTransaction.start(ctx, () -> closed.complete(s));
        int reaped = finish.commitBefore(reaper::reap);
        Finished finished = finish.release();

        assertThat(reaped).as("no expired upload was removed").isZero();
        assertThat(finished.attachmentId()).isEqualTo(attachmentId);
        assertThat(s.bean(AttachmentRepository.class).findById(attachmentId)).as("a completed upload is not gone").isPresent();
        assertThat(Uploads.fileOf(ctx, closed.row().storageKey())).exists();
        assertThat(Uploads.readAll(flow, p.actor(), attachmentId, 150)).hasSize(400);
        assertConsistent(ctx, p.actor());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8051")
    @Test
    @DisplayName("ATA-011 (d): the reaper's DELETE is first and a finish second: the finish waits, finds the row gone and answers that the upload does not exist; no attachment, no row, no file")
    void ata011_theReaperDeletesBeforeTheFinish(Scenario s) throws Exception {
        LedgerAppContext ctx = s.ctx();
        AttachmentMaintenanceService maintenance = s.bean(AttachmentMaintenanceService.class);
        Prepared p = prepared(s, 2);
        ClosedUpload closed = ClosedUpload.close(s, p);
        Instant expiry = Uploads.row(ctx, p.id()).expiresAt();
        ctx.clock().set(expiry);

        HeldTransaction<Boolean> reaping = HeldTransaction.start(ctx, () -> maintenance.removeExpired(p.id(), expiry,
                () -> s.bean(AttachmentStore.class).remove(closed.row().storageKey())));
        int holder = reaping.awaitHeld();
        Future<Finished> finish = Parallel.start(() -> closed.complete(s));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        assertThat(reaping.release()).isTrue();

        assertThat(failureOf(finish)).isInstanceOfSatisfying(LookupException.class,
                lost -> assertThat(lost.code()).isEqualTo(LookupCode.ARTIFACT_NOT_FOUND));
        assertThat(s.bean(AttachmentRepository.class).findById(closed.attachmentId())).isEmpty();
        assertThat(s.bean(UploadStagingRepository.class).findById(p.id())).isEmpty();
        assertThat(Uploads.fileOf(ctx, closed.row().storageKey())).doesNotExist();
        assertConsistent(ctx, p.actor());
    }

    /** The failure a future ended with (the cause of the execution failure); the future is expected to fail. */
    private static Throwable failureOf(Future<?> future) throws InterruptedException {
        try {
            future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            return failure.getCause();
        } catch (TimeoutException timeout) {
            throw new IllegalStateException("the future did not end", timeout);
        }
        throw new IllegalStateException("the future was expected to fail");
    }
}
