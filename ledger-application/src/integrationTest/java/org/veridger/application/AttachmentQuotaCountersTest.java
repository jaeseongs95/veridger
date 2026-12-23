// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentCheck;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentMaintenanceService;
import org.veridger.application.attachment.AttachmentMaintenanceService.QuotaDrift;
import org.veridger.application.attachment.AttachmentReaper;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.support.Uploads;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.UploadStagingRepository.QuotaCounters;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (V27): the two counters of the upload quota gate ({@code staging_bytes}, {@code kept_bytes}) follow the rows they count in the
 * transaction that changes the rows, and the attachment check finds and corrects a difference. The context has its own settings, so
 * every row of it comes from these tests and the counters must equal the sums at the end of each test.
 */
@VeridgerKind("INT")
@AttachmentContext
@TestPropertySource(properties = {"ledger.attachments.max-file-bytes=2KB", "ledger.attachments.staging-budget-bytes=40KB",
        "ledger.attachments.attachment-budget-bytes=1MB", "ledger.attachments.max-open-per-owner=64"})
class AttachmentQuotaCountersTest {

    private static final int KIB = 1024;
    private static final long STAGING_BUDGET = 40L * KIB;

    private static QuotaCounters counters(Scenario s) {
        return s.bean(UploadStagingRepository.class).quotaCounters();
    }

    private static void assertCountersEqualSums(Scenario s) {
        QuotaDrift drift = s.bean(AttachmentMaintenanceService.class).reconcileQuota(false);
        assertThat(drift.drifted()).as("the counters equal the sums: " + drift).isFalse();
    }

    /** Removes the open uploads and finished rows of the context so that the next step starts from empty counters. */
    private static void drain(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        ctx.clock().set(TestClock.START.plus(Duration.ofDays(30)));
        try {
            AttachmentReaper reaper = s.bean(AttachmentReaper.class);
            int removed;
            do {
                removed = reaper.reap();
            } while (removed > 0);
        } finally {
            ctx.clock().set(TestClock.START);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8031")
    @Test
    @DisplayName("begin reserves the declared bytes of every file of the bundle, finish moves them to the kept bytes once, a second finish changes nothing")
    void beginReservesAndFinishMoves(Scenario s) {
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        QuotaCounters before = counters(s);
        byte[] first = Uploads.body(300, 1401);
        byte[] second = Uploads.body(200, 1402);

        Begun begun = flow.begin(actor, Uploads.beginBundle("op-t001401-" + Scenario.uuid(),
                List.of(Uploads.beginFile("a.md", "text/markdown", first), Uploads.beginFile("b.md", "text/markdown", second))));

        QuotaCounters begunCounters = counters(s);
        assertThat(begunCounters.stagingBytes() - before.stagingBytes()).as("both files are reserved").isEqualTo(500L);
        assertThat(begunCounters.keptBytes()).as("nothing is kept yet").isEqualTo(before.keptBytes());
        Uploads.send(flow, actor, begun.files().get(0).uploadId(), 0, first);
        Uploads.send(flow, actor, begun.files().get(1).uploadId(), 0, second);
        assertThat(counters(s)).as("a chunk does not change the counters").isEqualTo(begunCounters);

        flow.finish(actor, begun.attachmentId());
        QuotaCounters finished = counters(s);
        assertThat(finished.stagingBytes()).as("the reservation is released").isEqualTo(before.stagingBytes());
        assertThat(finished.keptBytes() - before.keptBytes()).as("and kept").isEqualTo(500L);

        flow.finish(actor, begun.attachmentId());
        assertThat(counters(s)).as("a second finish of the same bundle is a replay and is not counted again").isEqualTo(finished);
        assertCountersEqualSums(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8032")
    @Test
    @DisplayName("a replayed begin does not reserve again, a refused begin (budget) changes no counter")
    void replayAndRefusalChangeNothing(Scenario s) {
        drain(s);
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String key = "op-t001402-" + Scenario.uuid();
        byte[] body = Uploads.body(KIB, 1403);
        flow.begin(actor, Uploads.begin(key, body));
        QuotaCounters reserved = counters(s);

        assertThat(flow.begin(actor, Uploads.begin(key, body)).attachmentId()).isNotBlank();
        assertThat(counters(s)).as("the replay finds the bundle and adds nothing").isEqualTo(reserved);

        String filler = s.actorWith("issue");
        long free = STAGING_BUDGET - reserved.stagingBytes();
        for (int i = 0; (i + 1) * 2L * KIB <= free; i++) {
            flow.begin(filler, Uploads.begin(Uploads.body(2 * KIB, 1500L + i)));
        }
        QuotaCounters full = counters(s);
        LedgerException refused = Expect.failure(() -> flow.begin(actor, Uploads.begin(Uploads.body(2 * KIB, 1600))),
                ConflictCode.ARTIFACT_LIMIT);
        assertThat(refused.details().get("limit")).containsExactly("staging-budget");
        assertThat(counters(s)).as("a refused begin rolls back and reserves nothing").isEqualTo(full);
        assertCountersEqualSums(s);
        drain(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8033")
    @Test
    @DisplayName("the reaper releases the reserved bytes of an expired upload and leaves the kept bytes alone")
    void expiredUploadReleasesItsBytes(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        String actor = s.actorWith("issue");
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        QuotaCounters before = counters(s);
        Uploads.upload(flow, actor, Uploads.body(300, 1404), 100);
        flow.begin(actor, Uploads.begin(Uploads.body(700, 1405)));
        QuotaCounters open = counters(s);
        assertThat(open.stagingBytes() - before.stagingBytes()).isEqualTo(700L);
        assertThat(open.keptBytes() - before.keptBytes()).isEqualTo(300L);

        ctx.clock().set(TestClock.START.plus(Duration.ofDays(1)));
        try {
            assertThat(s.bean(AttachmentReaper.class).reap()).as("the expired upload and the finished row").isGreaterThanOrEqualTo(2);
        } finally {
            ctx.clock().set(TestClock.START);
        }

        QuotaCounters reaped = counters(s);
        assertThat(reaped.stagingBytes()).as("the 700 reserved bytes are released").isEqualTo(open.stagingBytes() - 700L);
        assertThat(reaped.keptBytes()).as("the kept bytes stay").isEqualTo(open.keptBytes());
        assertCountersEqualSums(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8034")
    @Test
    @DisplayName("concurrent begins (1, 8 and 32 at a time) never exceed the staging budget and the counter equals the sum afterwards")
    void concurrentBeginsKeepTheBudget(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        for (int concurrency : new int[] {1, 8, 32}) {
            drain(s);
            long fits = (STAGING_BUDGET - counters(s).stagingBytes()) / (2L * KIB);
            String actor = s.actorWith("issue");
            List<Callable<Begun>> calls = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                byte[] body = Uploads.body(2 * KIB, 1700L + concurrency * 100L + i);
                calls.add(() -> flow.begin(actor, Uploads.begin(body)));
            }
            QuotaCounters before = counters(s);

            List<Outcome<Begun>> outcomes = Parallel.all(calls, concurrency);

            long succeeded = outcomes.stream().filter(Outcome::succeeded).count();
            assertThat(succeeded).as("%d at a time: as many as the budget keeps", concurrency)
                    .isEqualTo(Math.min(concurrency, fits));
            assertThat(outcomes.stream().filter(o -> !o.succeeded())).allSatisfy(o -> assertThat(o.failure())
                    .isInstanceOfSatisfying(LedgerException.class, failure -> assertThat(failure.code())
                            .isEqualTo(ConflictCode.ARTIFACT_LIMIT)));
            assertThat(counters(s).stagingBytes() - before.stagingBytes()).isEqualTo(succeeded * 2L * KIB);
            assertThat(counters(s).stagingBytes()).isLessThanOrEqualTo(STAGING_BUDGET);
            assertCountersEqualSums(s);
        }
        drain(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8035")
    @Test
    @DisplayName("finishes and begins at the same time keep both counters equal to the sums")
    void finishesAndBeginsTogether(Scenario s) {
        drain(s);
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String actor = s.actorWith("issue");
        List<Begun> open = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            open.add(Uploads.sendAll(flow, actor, Uploads.body(KIB, 1800L + i), 512));
        }
        String other = s.actorWith("issue");
        List<Callable<Object>> calls = new ArrayList<>();
        for (Begun begun : open) {
            calls.add(() -> flow.finish(actor, begun.attachmentId()));
        }
        for (int i = 0; i < 6; i++) {
            byte[] body = Uploads.body(512, 1900L + i);
            calls.add(() -> flow.begin(other, Uploads.begin(body)));
        }

        List<Outcome<Object>> outcomes = Parallel.all(calls, calls.size());

        assertThat(outcomes).allSatisfy(o -> assertThat(o.failure()).isNull());
        assertThat(counters(s).stagingBytes()).as("six begins of 512 bytes are open").isEqualTo(6L * 512L);
        assertCountersEqualSums(s);
        drain(s);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8036")
    @Test
    @DisplayName("the attachment check reports a counter that differs from its sum and corrects it only when it moves files")
    void theCheckFindsAndCorrectsADrift(Scenario s) {
        LedgerAppContext ctx = s.ctx();
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String actor = s.actorWith("issue");
        Uploads.upload(flow, actor, Uploads.body(300, 1950), 100);
        flow.begin(actor, Uploads.begin(Uploads.body(400, 1951)));
        assertCountersEqualSums(s);
        ctx.jdbc().sql("UPDATE upload_quota_gate SET staging_bytes = staging_bytes + 7, kept_bytes = kept_bytes + 5 WHERE id = 1")
                .update();
        AttachmentCheck check = s.bean(AttachmentCheck.class);

        AttachmentCheck.Report preview = check.run(false);

        assertThat(preview.stagingBytesDrift()).isEqualTo(7L);
        assertThat(preview.keptBytesDrift()).isEqualTo(5L);
        assertThat(preview.quotaDrifted()).isTrue();
        assertThat(check.run(false).stagingBytesDrift()).as("still there after the preview").isEqualTo(7L);

        AttachmentCheck.Report corrected = check.run(true);
        assertThat(corrected.stagingBytesDrift()).as("the report names what was wrong").isEqualTo(7L);
        assertThat(corrected.keptBytesDrift()).isEqualTo(5L);
        AttachmentCheck.Report after = check.run(false);
        assertThat(after.quotaDrifted()).as("and the counters are right now").isFalse();
        assertThat(after.clean()).isTrue();
        // a counter below the sum is found and corrected the same way
        ctx.jdbc().sql("UPDATE upload_quota_gate SET staging_bytes = staging_bytes - 3 WHERE id = 1").update();
        assertThat(s.bean(AttachmentMaintenanceService.class).reconcileQuota(true).stagingBytes()).isEqualTo(-3L);
        assertCountersEqualSums(s);
    }
}
