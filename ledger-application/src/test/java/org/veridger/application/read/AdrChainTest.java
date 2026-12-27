// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AdrReadService.AdrDetail;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.ProjectId;

/**
 * ADR-40: the supersede chain of a detail stops at {@link AdrReadService#CHAIN_LIMIT} records on each side and says so, and a
 * successor that cannot be read ends the chain without a record in force; read from a repository double, so the long chains
 * need no database.
 */
@VeridgerKind("UNIT")
class AdrChainTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static final ProjectId PROJECT = ProjectId.of("p");

    private static AdrId id(int number) {
        return AdrId.of(String.format("P-ADR-%04d", number));
    }

    private static Adr adr(int number, AdrStatus status, @Nullable Integer successor) {
        return new Adr(id(number), PROJECT, "R" + number, status, null, null, null, null,
                status == AdrStatus.PROPOSED ? null : T0, successor == null ? null : id(successor), null, null, 1, T0, T0,
                "claude:a");
    }

    private static AdrReadService reads(AdrRepository adrs) {
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        when(milestones.refsForItems(anyString(), any(HistoryEntity.class), any())).thenReturn(java.util.Map.of());
        HistoryQueryRepository history = mock(HistoryQueryRepository.class);
        when(history.newestSummariesOfEntity(any(HistoryEntity.class), anyString(), anyBoolean(), anyInt()))
                .thenReturn(List.of());
        return new AdrReadService(adrs, milestones, history, mock(Cursors.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1252")
    @Test
    @DisplayName("ADR-40: a chain of one record more than the limit on each side of the record read shows 50 "
            + "on each side and is truncated")
    void aLongChainIsCut() {
        AdrRepository adrs = mock(AdrRepository.class);
        int middle = 100;
        int side = AdrReadService.CHAIN_LIMIT + 1;
        for (int n = middle - side; n <= middle + side; n++) {
            AdrStatus status = n == middle + side ? AdrStatus.ACCEPTED : AdrStatus.SUPERSEDED;
            Adr row = adr(n, status, n == middle + side ? null : n + 1);
            when(adrs.findById(id(n))).thenReturn(Optional.of(row));
            when(adrs.supersededBy(id(n))).thenReturn(n == middle - side ? List.of() : List.of(adr(n - 1,
                    AdrStatus.SUPERSEDED, n)));
        }
        when(adrs.links(any())).thenReturn(List.of());

        AdrDetail detail = reads(adrs).detail(id(middle).value());

        assertThat(detail.chain().truncated()).isTrue();
        assertThat(detail.chain().entries()).hasSize(AdrReadService.CHAIN_LIMIT * 2 + 1);
        assertThat(detail.chain().entries().getFirst().depth()).isEqualTo(-AdrReadService.CHAIN_LIMIT);
        assertThat(detail.chain().entries().getLast().depth()).isEqualTo(AdrReadService.CHAIN_LIMIT);
        assertThat(detail.chain().current()).as("the end in force was not reached").isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8043")
    @Test
    @DisplayName("a chain that is cut within a level reads no more: neither the other records of that level nor a level below it")
    void aCutChainReadsNoMore() {
        AdrRepository adrs = mock(AdrRepository.class);
        int first = AdrReadService.CHAIN_LIMIT;
        when(adrs.findById(id(1))).thenReturn(Optional.of(adr(1, AdrStatus.ACCEPTED, null)));
        List<Adr> level = IntStream.rangeClosed(2, first).mapToObj(n -> adr(n, AdrStatus.SUPERSEDED, 1)).toList();
        when(adrs.supersededBy(id(1))).thenReturn(level);
        when(adrs.supersededBy(id(2))).thenReturn(List.of(adr(101, AdrStatus.SUPERSEDED, 2), adr(102, AdrStatus.SUPERSEDED, 2)));
        when(adrs.links(any())).thenReturn(List.of());

        AdrDetail detail = reads(adrs).detail(id(1).value());

        assertThat(detail.chain().truncated()).isTrue();
        assertThat(detail.chain().entries()).hasSize(AdrReadService.CHAIN_LIMIT + 1);
        // the record that is read is asked for twice: for its own list and for the chain
        verify(adrs, times(2)).supersededBy(id(1));
        verify(adrs).supersededBy(id(2));
        verify(adrs, times(3)).supersededBy(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1253")
    @Test
    @DisplayName("ADR-40: a successor that cannot be read ends the chain; a successor seen before is not followed again")
    void aMissingOrRepeatedSuccessorEndsTheChain() {
        AdrRepository adrs = mock(AdrRepository.class);
        when(adrs.findById(id(1))).thenReturn(Optional.of(adr(1, AdrStatus.SUPERSEDED, 2)));
        when(adrs.findById(id(2))).thenReturn(Optional.empty());
        when(adrs.supersededBy(any())).thenReturn(List.of());
        when(adrs.links(any())).thenReturn(List.of());
        AdrDetail missing = reads(adrs).detail(id(1).value());
        assertThat(missing.chain().entries()).extracting(AdrReadService.ChainEntry::id).containsExactly(id(1).value());
        assertThat(missing.chain().truncated()).isFalse();
        assertThat(missing.chain().current()).isNull();

        AdrRepository looping = mock(AdrRepository.class);
        when(looping.findById(id(1))).thenReturn(Optional.of(adr(1, AdrStatus.SUPERSEDED, 2)));
        when(looping.findById(id(2))).thenReturn(Optional.of(adr(2, AdrStatus.SUPERSEDED, 1)));
        when(looping.supersededBy(id(1))).thenReturn(List.of(adr(2, AdrStatus.SUPERSEDED, 1)));
        when(looping.supersededBy(id(2))).thenReturn(List.of(adr(1, AdrStatus.SUPERSEDED, 2)));
        when(looping.links(any())).thenReturn(List.of());
        AdrDetail loop = reads(looping).detail(id(1).value());
        assertThat(loop.chain().entries()).extracting(AdrReadService.ChainEntry::id)
                .containsExactly(id(2).value(), id(1).value());
        assertThat(loop.chain().truncated()).isFalse();
    }
}
