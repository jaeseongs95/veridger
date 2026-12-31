// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.receipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService.Finished;
import org.veridger.application.receipt.ReceiptService.LoadedReceipt;
import org.veridger.application.receipt.ReceiptService.Reservation;
import org.veridger.database.repository.ReceiptCompletionRepository;
import org.veridger.database.repository.ReceiptRepository;
import org.veridger.database.repository.ReceiptReservationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exhaustive unit tests for {@link ReceiptService} covering reservation, case-sensitive filtering,
 * conflict detection, missing-response integrity checks, answered lookups, and batch completion.
 */
@VeridgerKind("UNIT")
@SpringJUnitConfig({LedgerJson.class, ReceiptService.class, ReceiptServiceBranchTest.Surroundings.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ReceiptServiceBranchTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final AuthorId AUTHOR = AuthorId.of("claude:rcp");
    private static final AuthorId OTHER_AUTHOR = AuthorId.of("claude:RCP");
    private static final OperationKey KEY = OperationKey.parse("op-key-alpha");
    private static final OperationKey OTHER_KEY = OperationKey.parse("OP-KEY-ALPHA");
    private static final Sha256 DIGEST_A = Sha256.ofText("payload-a");
    private static final Sha256 DIGEST_B = Sha256.ofText("payload-b");

    record Payload(String status) {
    }

    /**
     * The parts of the service that are no part of the ledger's own code. It has no annotation: the ledger scans the package of
     * this test for its services, and the contexts of the other tests would find it there.
     */
    static class Surroundings {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }

    @MockitoBean
    private ReceiptRepository receipts;
    @MockitoBean
    private ReceiptReservationRepository reservations;
    @MockitoBean
    private ReceiptCompletionRepository completion;

    private final LedgerJson json;
    private final ReceiptService service;

    ReceiptServiceBranchTest(LedgerJson json, ReceiptService service) {
        this.json = json;
        this.service = service;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1287")
    @Test
    @DisplayName("reserve and find enforce exact author and key equality")
    void reserveAndFindBranches() {
        JsonDocument body = json.write(new Payload("ok"));
        when(reservations.reserve(any(Receipt.class))).thenReturn(true);

        // find with invalid blank key returns Absent without hitting repository
        assertThat(service.find(AUTHOR, "   ")).isEqualTo(new LoadedReceipt.Absent());
        verifyNoInteractions(receipts);

        // find and reserve ignore rows whose authorId or operationKey differs in case
        Receipt wrongAuthorRow = new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, OTHER_AUTHOR,
                Channel.AUTHOR.login(), body, NOW);
        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(wrongAuthorRow));
        assertThat(service.find(AUTHOR, KEY.toString())).isEqualTo(new LoadedReceipt.Absent());
        assertThat(service.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, Payload.class))
                .isEqualTo(new Reservation.Reserved<>());

        Receipt wrongKeyRow = new Receipt(OTHER_KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR,
                Channel.AUTHOR.login(), body, NOW);
        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(wrongKeyRow));
        assertThat(service.find(AUTHOR, KEY.toString())).isEqualTo(new LoadedReceipt.Absent());
        assertThat(service.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, Payload.class))
                .isEqualTo(new Reservation.Reserved<>());

        // Exact match returns Found from find and Replayed from reserve
        Receipt exactRow = new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR,
                Channel.AUTHOR.login(), body, NOW);
        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(exactRow));
        assertThat(service.find(AUTHOR, KEY.toString())).isEqualTo(new LoadedReceipt.Found(exactRow));
        assertThat(service.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, Payload.class))
                .isEqualTo(new Reservation.Replayed<>(new Payload("ok")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7701")
    @Test
    @DisplayName("a reservation skipped because another call took the key at the same moment answers from the receipt of that call: a replay for the same request, OPERATION_CONFLICT for another payload, DUPLICATE_KEY when the key that won is not exactly this one")
    void aSkippedReservationAnswersFromTheReceiptThatWon() {
        JsonDocument body = json.write(new Payload("won"));
        Receipt winner = new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR.login(), body, NOW);
        when(reservations.reserve(any(Receipt.class))).thenReturn(false);
        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(winner));

        // the read before the insert saw nothing; the receipt is read again after the skipped insert
        assertThat(service.reserveWithLoaded(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR,
                Payload.class, new LoadedReceipt.Absent())).isEqualTo(new Reservation.Replayed<>(new Payload("won")));
        verify(reservations).reserve(Receipt.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, NOW));

        assertThatThrownBy(() -> service.reserveWithLoaded(KEY, ReceiptOperation.SAVE, DIGEST_B, AUTHOR,
                Channel.AUTHOR, Payload.class, new LoadedReceipt.Absent()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.OPERATION_CONFLICT));

        // a key of the author spelled otherwise (a lookup and a unique key that compare without case) holds the unique key
        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(
                new Receipt(OTHER_KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR.login(), body, NOW)));
        assertThatThrownBy(() -> service.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR,
                Payload.class))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1288")
    @Test
    @DisplayName("reserveWithLoaded rejects every mismatched receipt field and missing stored response")
    void storedResponseConflictAndIntegrityBranches() {
        JsonDocument body = json.write(new Payload("ok"));

        // Mismatched author, operationKey, operation, payloadSha256, and channel login each trigger OPERATION_CONFLICT
        List<Receipt> conflicts = List.of(
                new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, OTHER_AUTHOR, Channel.AUTHOR.login(), body, NOW),
                new Receipt(OTHER_KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR.login(), body, NOW),
                new Receipt(KEY, ReceiptOperation.TRANSITION, DIGEST_A, AUTHOR, Channel.AUTHOR.login(), body, NOW),
                new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_B, AUTHOR, Channel.AUTHOR.login(), body, NOW),
                new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.REVIEWER.login(), body, NOW));
        for (Receipt mismatch : conflicts) {
            assertThatThrownBy(() -> service.reserveWithLoaded(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR,
                    Channel.AUTHOR, Payload.class, new LoadedReceipt.Found(mismatch)))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.code()).isEqualTo(ConflictCode.OPERATION_CONFLICT));
        }

        // Committed receipt with null response triggers INTEGRITY_VIOLATION
        Receipt incomplete = Receipt.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, NOW);
        assertThatThrownBy(() -> service.reserveWithLoaded(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR,
                Channel.AUTHOR, Payload.class, new LoadedReceipt.Found(incomplete)))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1286")
    @Test
    @DisplayName("answered, finish, and finishAll cover absent, incomplete, mismatched, empty, and failure branches")
    void answeredAndFinishBranches() {
        JsonDocument body = json.write(new Payload("done"));
        Receipt complete = new Receipt(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR.login(), body, NOW);
        Receipt incomplete = Receipt.reserve(KEY, ReceiptOperation.SAVE, DIGEST_A, AUTHOR, Channel.AUTHOR, NOW);

        // answered returns empty for Absent, wrong operation, or null response; returns decoded payload on match
        assertThat(service.answered(new LoadedReceipt.Absent(), ReceiptOperation.SAVE, Payload.class)).isEmpty();
        assertThat(service.answered(new LoadedReceipt.Found(complete), ReceiptOperation.LINK, Payload.class)).isEmpty();
        assertThat(service.answered(new LoadedReceipt.Found(incomplete), ReceiptOperation.SAVE, Payload.class)).isEmpty();
        assertThat(service.answered(new LoadedReceipt.Found(complete), ReceiptOperation.SAVE, Payload.class))
                .contains(new Payload("done"));

        when(receipts.findByAuthorIdAndOperationKey(AUTHOR, KEY)).thenReturn(Optional.of(complete));
        assertThat(service.answered(AUTHOR, KEY.toString(), ReceiptOperation.SAVE, Payload.class))
                .contains(new Payload("done"));

        // finish succeeds when completion returns true, fails with INTEGRITY_VIOLATION when false
        when(completion.finish(eq(AUTHOR), eq(KEY), any(JsonDocument.class))).thenReturn(true, false);
        service.finish(KEY, AUTHOR, new Payload("done"));
        assertThatThrownBy(() -> service.finish(KEY, AUTHOR, new Payload("done")))
                .isInstanceOfSatisfying(InfrastructureException.class,
                        e -> assertThat(e.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION));

        // finishAll skips empty list, succeeds when null returned, throws INTEGRITY_VIOLATION when a key fails
        service.finishAll(List.of());
        verify(completion, org.mockito.Mockito.never()).finishAll(anyList());

        when(completion.finishAll(anyList())).thenReturn(null, KEY);
        List<Finished> batch = List.of(new Finished(KEY, AUTHOR, new Payload("done")));
        service.finishAll(batch);
        assertThatThrownBy(() -> service.finishAll(batch))
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(e.args().getFirst()).contains(KEY.toString());
                });
    }
}
