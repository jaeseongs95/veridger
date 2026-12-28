// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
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
        TestJobs jobs = new TestJobs(steps, manifests, mock(TestIngestService.class), json, mock(ApplicationEventPublisher.class));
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
            + "running, and the call can be handed again")
    void aFailureEndsTheCall() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestManifestService manifests = mock(TestManifestService.class);
        LedgerJson json = mock(LedgerJson.class, RETURNS_DEEP_STUBS);
        when(json.readStored(any(), eq(TestSyncCommand.class), any())).thenReturn(mock(TestSyncCommand.class));
        TestJobs jobs = new TestJobs(steps, manifests, mock(TestIngestService.class), json, mock(ApplicationEventPublisher.class));
        Key key = new Key("claude:a", "op-2");
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        when(steps.begin(key)).thenReturn(Optional.of(new Job(key, ReceiptOperation.TEST_SYNC, "p1", "ingest-1", "{}",
                TestJobState.RUNNING, 1, null, now, now)));
        when(manifests.syncAccepted(any(), any())).thenThrow(new IllegalStateException("the disk went away"));

        assertThat(jobs.hand(key)).isTrue();
        jobs.carryOut(key);

        verify(steps).end(eq(key), eq(TestJobState.REFUSED), any());
        assertThat(jobs.hand(key)).as("the call is no longer held by a thread").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8400")
    @Test
    @DisplayName("a call that waits for a thread is handed once: handing it again is refused and the look for the calls that were "
            + "left does not give it, until a thread has ended it or it was given back")
    void aWaitingCallIsHandedOnce() {
        TestJobSteps steps = mock(TestJobSteps.class);
        TestJobs jobs = new TestJobs(steps, mock(TestManifestService.class), mock(TestIngestService.class),
                mock(LedgerJson.class), mock(ApplicationEventPublisher.class));
        Key key = new Key("claude:a", "op-3");
        when(steps.left()).thenReturn(List.of(key));

        assertThat(jobs.hand(key)).isTrue();
        assertThat(jobs.hand(key)).isFalse();
        assertThat(jobs.left()).isEmpty();
        jobs.handBack(key);
        assertThat(jobs.left()).containsExactly(key);
    }
}
