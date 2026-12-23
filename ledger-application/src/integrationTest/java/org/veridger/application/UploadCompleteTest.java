// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentStore;
import org.veridger.application.attachment.StorageKeys;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.attachment.UploadService.ClosedFile;
import org.veridger.application.attachment.UploadService.FinishPlan;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.Uploads;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.UploadState;

/**
 * the completion of a bundle is one transaction, and a row that cannot be completed (it is gone, for instance removed by the
 * reaper after the plan) ends it with an error and a rollback. The transaction must not take its own earlier writes (the first row of
 * the bundle, completed a moment before) for a finish that somebody else committed.
 */
@VeridgerKind("INT")
@AttachmentContext
class UploadCompleteTest {

    /** The repository of the staging rows that removes the second row of the bundle at the moment the second row is completed. */
    private static UploadStagingRepository reaperBeforeTheSecondRow(LedgerAppContext ctx) {
        AtomicInteger calls = new AtomicInteger();
        return new UploadStagingRepository(ctx.jdbc(), ctx.bean(SqlBuilder.class)) {
            @Override
            public boolean complete(String id, long finalStoredBytes, Instant updatedAt) {
                if (calls.incrementAndGet() == 2) {
                    ctx.jdbc().sql("DELETE FROM upload_staging WHERE id = ?").param(id).update();
                }
                return super.complete(id, finalStoredBytes, updatedAt);
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8785")
    @Test
    @DisplayName("a row of the bundle that is gone while the bundle is completed fails the completion and rolls it back: no Finished without files, no half completed bundle")
    void aGoneRowFailsTheCompletion(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        AttachmentStore store = s.bean(AttachmentStore.class);
        UploadService planner = s.bean(UploadService.class);
        byte[] first = Uploads.body(300, 72);
        byte[] second = Uploads.body(300, 73);
        Begun begun = flow.begin(actor, Uploads.beginBundle("op-r9d0072-" + Scenario.uuid(),
                List.of(Uploads.beginFile("a.md", "text/markdown", first), Uploads.beginFile("b.md", "text/markdown", second))));
        Uploads.send(flow, actor, begun.files().get(0).uploadId(), 0, first);
        Uploads.send(flow, actor, begun.files().get(1).uploadId(), 0, second);
        String attachmentId = begun.attachmentId();
        List<UploadStaging> rows = ((FinishPlan.Close) planner.planFinish(actor, attachmentId)).rows();
        List<ClosedFile> closed = new ArrayList<>();
        for (UploadStaging row : rows) {
            closed.add(new ClosedFile(row.id(), store.finish(row.storageKey(), row.keyId(), row.storedBytes(), row.nextSequence(),
                    row.declaredSize(), row.declaredSha256())));
        }
        UploadService completing = new UploadService(ctx.bean(WriteGate.class), reaperBeforeTheSecondRow(ctx),
                ctx.bean(AttachmentRepository.class), ctx.bean(AttachmentFileRepository.class),
                ctx.bean(AttachmentStorageRepository.class), ctx.bean(HistoryQueryRepository.class), ctx.bean(LedgerJson.class),
                ctx.bean(AttachmentProperties.class), ctx.bean(StorageKeys.class),
                ctx.bean(Clock.class));

        UploadStagingRepository.QuotaCounters counters = ctx.bean(UploadStagingRepository.class).quotaCounters();

        assertThatThrownBy(() -> ctx.tx(() -> completing.completeUpload(actor, attachmentId, List.copyOf(closed))))
                .as("the completion fails with an error; it never answers Finished with no files")
                .satisfies(failedWith(LookupCode.ARTIFACT_NOT_FOUND, attachmentId));

        assertThat(ctx.bean(AttachmentRepository.class).findById(attachmentId)).as("no attachment row").isEmpty();
        assertThat(ctx.bean(AttachmentFileRepository.class).ofAttachment(attachmentId)).isEmpty();
        assertThat(Uploads.row(ctx, begun.files().getFirst().uploadId()).state()).as("the first row was not completed for good")
                .isEqualTo(UploadState.STAGING);
        assertThat(ctx.bean(UploadStagingRepository.class).quotaCounters())
                .as("the rolled back completion moved no bytes from the open uploads to the kept files").isEqualTo(counters);
    }
}
