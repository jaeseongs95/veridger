// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthPruneService.BatchPruneResult;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthTokenRepository;

/** When another cleanup batch is run: while a kind of row, dynamic clients included, filled the batch, up to the cap. */
@VeridgerKind("UNIT")
class OAuthPrunerBatchTest {

    private static final int BATCH = 3;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1136")
    @Test
    @DisplayName("OAS-26: a batch is full when pending consents, codes, token families or dynamic clients reach the batch size, not refresh tokens alone")
    void fullBatch() {
        assertThat(new BatchPruneResult(BATCH, 0, 0, 0, 0).full(BATCH)).isTrue();
        assertThat(new BatchPruneResult(0, BATCH, 0, 0, 0).full(BATCH)).isTrue();
        assertThat(new BatchPruneResult(0, 0, BATCH, 0, 0).full(BATCH)).isTrue();
        assertThat(new BatchPruneResult(0, 0, 0, 0, BATCH).full(BATCH)).isTrue();
        assertThat(new BatchPruneResult(0, 0, 0, BATCH * 10, 0).full(BATCH)).isFalse();
        assertThat(new BatchPruneResult(BATCH - 1, BATCH - 1, BATCH - 1, 0, BATCH - 1).full(BATCH)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1137")
    @Test
    @DisplayName("OAS-27: the cleanup runs another batch while dynamic clients fill it, stops at the first batch that is not full, and stops capped after the last allowed batch, summing every kind")
    void batchesFollowTheClients() {
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        Instant cutoff = Instant.parse("2025-12-31T23:45:00Z");
        OAuthPruneService service = mock(OAuthPruneService.class);
        when(service.pruneCodesAndFamilies(any(), eq(BATCH))).thenReturn(new BatchPruneResult(0, 1, 0, 2, 0),
                new BatchPruneResult(0, 0, 1, 0, 0));
        when(service.pruneUnusedClients(any(), eq(BATCH))).thenReturn(BATCH, 1);
        OAuthPruner.Run done = TestBeans.assemble(OAuthPruner.class, List.of(service, clock)).prune(OAuthPruneService.MIN_RETENTION, BATCH, 5);
        assertThat(done).isEqualTo(new OAuthPruner.Run(1, 1, 2, BATCH + 1, 2, false));
        // each batch: the codes and families first, then the clients, each call its own transaction
        InOrder order = inOrder(service);
        for (int batch = 0; batch < 2; batch++) {
            order.verify(service).pruneCodesAndFamilies(cutoff, BATCH);
            order.verify(service).pruneUnusedClients(cutoff, BATCH);
        }
        order.verifyNoMoreInteractions();

        OAuthPruneService busy = mock(OAuthPruneService.class);
        when(busy.pruneCodesAndFamilies(any(), eq(BATCH))).thenReturn(new BatchPruneResult(0, 0, 0, 0, 0));
        when(busy.pruneUnusedClients(any(), eq(BATCH))).thenReturn(BATCH);
        OAuthPruner.Run capped = TestBeans.assemble(OAuthPruner.class, List.of(busy, clock)).prune(OAuthPruneService.MIN_RETENTION, BATCH, 2);
        assertThat(capped).isEqualTo(new OAuthPruner.Run(0, 0, 0, BATCH * 2, 2, true));
        verify(busy, times(2)).pruneUnusedClients(cutoff, BATCH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8042")
    @Test
    @DisplayName("the cleanup runs another batch while the pending consents alone fill it, so that none of a backlog waits for the next run")
    void batchesFollowThePendingConsents() {
        OAuthAuthCodeRepository codes = mock(OAuthAuthCodeRepository.class);
        OAuthTokenRepository tokens = mock(OAuthTokenRepository.class);
        OAuthPendingConsentRepository consents = mock(OAuthPendingConsentRepository.class);
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        when(tokens.pruneExpiredAndRevoked(any(), eq(BATCH))).thenReturn(new OAuthTokenRepository.PruneResult(0, 0));
        when(consents.pruneExpiredOrConsumed(clock.instant(), BATCH)).thenReturn(BATCH, BATCH, 1);
        OAuthPruner.Run done = TestBeans.assemble(OAuthPruner.class, List.of(codes, tokens, mock(OAuthClientRepository.class),
                consents, clock)).prune(OAuthPruneService.MIN_RETENTION, BATCH, 5);

        assertThat(done).isEqualTo(new OAuthPruner.Run(0, 0, 0, 0, 3, false));
        verify(consents, times(3)).pruneExpiredOrConsumed(clock.instant(), BATCH);
    }
}
