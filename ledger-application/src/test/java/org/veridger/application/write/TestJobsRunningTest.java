// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.TestJobRepository.Job;
import org.veridger.database.repository.TestJobRepository.Key;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.TestJobState;

@VeridgerKind("UNIT")
class TestJobsRunningTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8378")
    @Test
    @DisplayName("a call that is being carried out is noted as running each time the calls that were left are looked for, "
            + "and no longer once it is over")
    void aCallThatRunsIsNotedAsRunning() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestManifestService manifests = mock(TestManifestService.class);
        LedgerJson json = mock(LedgerJson.class, RETURNS_DEEP_STUBS);
        when(json.readStored(any(), eq(TestSyncCommand.class), any())).thenReturn(mock(TestSyncCommand.class));
        TestJobs jobs = new TestJobs(steps, manifests, mock(TestIngestService.class), json);
        Key key = new Key("claude:a", "op-1");
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        when(steps.begin(key)).thenReturn(Optional.of(new Job(key, ReceiptOperation.TEST_SYNC, "p1", "ingest-1", "{}",
                TestJobState.RUNNING, 1, null, now, now)));
        when(manifests.syncAccepted(any(), any())).thenAnswer(_ -> {
            jobs.left();
            return mock(TestSyncResult.class);
        });

        jobs.carryOut(key);
        jobs.left();

        verify(steps, times(1)).stillRunning(key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8399")
    @Test
    @DisplayName("a failure of the work that is no refusal of the ledger ends the call as an internal error instead of leaving it "
            + "running and goes on to the thread, and the call can be handed again")
    void aFailureEndsTheCall() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestManifestService manifests = mock(TestManifestService.class);
        LedgerJson json = mock(LedgerJson.class, RETURNS_DEEP_STUBS);
        when(json.readStored(any(), eq(TestSyncCommand.class), any())).thenReturn(mock(TestSyncCommand.class));
        TestJobs jobs = new TestJobs(steps, manifests, mock(TestIngestService.class), json);
        Key key = new Key("claude:a", "op-2");
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        when(steps.begin(key)).thenReturn(Optional.of(new Job(key, ReceiptOperation.TEST_SYNC, "p1", "ingest-1", "{}",
                TestJobState.RUNNING, 1, null, now, now)));
        when(manifests.syncAccepted(any(), any())).thenThrow(new IllegalStateException("the disk went away"));

        assertThatThrownBy(() -> jobs.handTo(Runnable::run, key)).isInstanceOf(IllegalStateException.class)
                .hasMessage("the disk went away");

        verify(steps).end(eq(key), eq(TestJobState.REFUSED), any());
        List<Runnable> threads = new ArrayList<>();
        jobs.handTo(threads::add, key);
        assertThat(threads).as("the call is no longer held by a thread").hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8400")
    @Test
    @DisplayName("a call that waits for a thread is handed once: handing it again gives it to no thread and the look for the calls "
            + "that were left does not give it, until a thread has ended it; a call that no thread takes is given back")
    void aWaitingCallIsHandedOnce() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestJobs jobs = new TestJobs(steps, mock(TestManifestService.class), mock(TestIngestService.class),
                mock(LedgerJson.class));
        Key key = new Key("claude:a", "op-3");
        when(steps.left(anyInt())).thenReturn(List.of(key));

        List<Runnable> threads = new ArrayList<>();
        jobs.handTo(threads::add, key);
        jobs.handTo(threads::add, key);
        assertThat(threads).hasSize(1);
        assertThat(jobs.left()).isEmpty();
        threads.getFirst().run();
        assertThat(jobs.left()).as("ended by its thread").containsExactly(key);

        Executor full = _ -> {
            throw new RejectedExecutionException("full");
        };
        assertThatThrownBy(() -> jobs.handTo(full, key)).isInstanceOf(RejectedExecutionException.class);
        assertThat(jobs.left()).as("given back").containsExactly(key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8424")
    @Test
    @DisplayName("the calls that the server holds already are asked for on top of the number that is read, so that they do not "
            + "keep later calls from being found")
    void heldCallsDoNotKeepLaterOnesOut() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestJobs jobs = new TestJobs(steps, mock(TestManifestService.class), mock(TestIngestService.class),
                mock(LedgerJson.class));
        Key held = new Key("claude:a", "op-4");
        Key later = new Key("claude:a", "op-5");
        when(steps.left(0)).thenReturn(List.of(held));
        when(steps.left(1)).thenReturn(List.of(held, later));

        jobs.handTo(_ -> {
        }, held);

        assertThat(jobs.left()).containsExactly(later);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8439")
    @Test
    @DisplayName("an Error of the Java machine in the work ends the call as an internal error instead of leaving it running")
    void anErrorEndsTheCall() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestManifestService manifests = mock(TestManifestService.class);
        LedgerJson json = mock(LedgerJson.class, RETURNS_DEEP_STUBS);
        when(json.readStored(any(), eq(TestSyncCommand.class), any())).thenReturn(mock(TestSyncCommand.class));
        TestJobs jobs = new TestJobs(steps, manifests, mock(TestIngestService.class), json);
        Key key = new Key("claude:a", "op-4");
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        when(steps.begin(key)).thenReturn(Optional.of(new Job(key, ReceiptOperation.TEST_SYNC, "p1", "ingest-1", "{}",
                TestJobState.RUNNING, 1, null, now, now)));
        when(manifests.syncAccepted(any(), any())).thenThrow(new StackOverflowError("too deep"));

        assertThatThrownBy(() -> jobs.carryOut(key)).isInstanceOf(StackOverflowError.class);

        verify(steps).end(eq(key), eq(TestJobState.REFUSED), any());
    }
}
