// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;

/** SVC-RCP-09 to SVC-RCP-11: concurrent duplicates on PostgreSQL with real threads. */
@VeridgerKind("INT")
@LedgerServiceTest
class ReceiptConcurrencyTest {

    private static SaveCommand create(Scenario s, String operationKey, String title) {
        return new SaveCommand(operationKey, "issue", null, 0L, Fields.of(s.issueFields(title)), Scenario.REASON);
    }

    private static Optional<ErrorCode> code(Outcome<?> outcome) {
        return Optional.ofNullable(outcome.failure()).map(e -> ((LedgerException) e).code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8626")
    @Test
    @DisplayName("SVC-RCP-09: 16 threads with the same operation key and payload commit once and every other one replays it (no DUPLICATE_KEY: the receipt is reserved by a keyed insert that waits for the first)")
    void rcp09_sameRequestSamePayload(Scenario s) {
        String id = Scenario.uuid();
        List<Callable<SaveResult>> calls = IntStream.range(0, 16)
                .<Callable<SaveResult>>mapToObj(_ -> () -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        create(s, id, "same")))
                .toList();
        List<Outcome<SaveResult>> outcomes = Parallel.all(calls);
        assertThat(outcomes).allSatisfy(o -> assertThat(code(o)).isEmpty());
        assertThat(outcomes.stream().filter(Outcome::succeeded).map(Outcome::value).distinct()).hasSize(1);
        assertThat(s.issueCountInProject()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE operation_key = ?").param(id).query(Long.class).single()).isEqualTo(1);
        assertThat(s.requestReceiptCountForKey(id)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8627")
    @Test
    @DisplayName("SVC-RCP-10: 16 threads with 4 payloads under one operation key: the payload of the winner replays, every other one is OPERATION_CONFLICT")
    void rcp10_sameRequestFourPayloads(Scenario s) {
        String id = Scenario.uuid();
        List<String> titles = IntStream.range(0, 16).mapToObj(i -> "payload " + (i % 4)).toList();
        List<Callable<SaveResult>> calls = new ArrayList<>();
        for (String title : titles) {
            calls.add(() -> s.bean(SaveService.class).save(Scenario.AUTHOR, create(s, id, title)));
        }
        List<Outcome<SaveResult>> outcomes = Parallel.all(calls);
        SaveResult winner = Objects.requireNonNull(outcomes.stream().filter(Outcome::succeeded).findFirst()
                .orElseThrow().value());
        String winningTitle = s.issue(winner.id()).title();
        assertThat(s.issueCountInProject()).isEqualTo(1);
        for (int i = 0; i < titles.size(); i++) {
            Optional<ErrorCode> code = code(outcomes.get(i));
            if (Objects.equals(titles.get(i), winningTitle)) {
                assertThat(code).isEmpty();
            } else {
                assertThat(code).contains(ConflictCode.OPERATION_CONFLICT);
            }
        }
        assertThat(outcomes.stream().filter(Outcome::succeeded).map(Outcome::value).distinct()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8628")
    @Test
    @DisplayName("SVC-RCP-11: of 8 saves with 4 bodies under one key the two of the winning body answer and the other six are OPERATION_CONFLICT, all of 200 mixed writes beside them succeed, and every receipt of the author is complete")
    void rcp11_everyReceiptIsComplete(Scenario s) {
        String actor = s.actorWith("issue", "task");
        List<Outcome<Object>> outcomes = Parallel.all(stressAndMixedWrites(s, actor), 12);
        List<Outcome<Object>> sharedKey = outcomes.subList(0, 8);
        assertThat(sharedKey.stream().filter(Outcome::succeeded).map(Outcome::value)).hasSize(2)
                .allSatisfy(answer -> assertThat(answer).isEqualTo(sharedKey.stream().filter(Outcome::succeeded).findFirst()
                        .orElseThrow().value()));
        assertThat(sharedKey.stream().filter(o -> !o.succeeded())).hasSize(6)
                .allSatisfy(o -> assertThat(code(o)).contains(ConflictCode.OPERATION_CONFLICT));
        assertThat(outcomes.subList(8, outcomes.size())).hasSize(200).allSatisfy(o -> assertThat(o.failure()).isNull());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE author_id = ?").param(actor)
                .query(Long.class).single()).as("one receipt for the shared key and one for each mixed write").isEqualTo(201);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE author_id = ? AND response IS NULL")
                .param(actor).query(Long.class).single()).isZero();
    }

    /** Eight saves that share one operation key (four different bodies), then 200 saves of issues and tasks, each its own. */
    private static List<Callable<Object>> stressAndMixedWrites(Scenario s, String actor) {
        String id = Scenario.uuid();
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int n = i % 4;
            calls.add(() -> s.bean(SaveService.class).save(actor, create(s, id, "stress " + n)));
        }
        for (int i = 0; i < 200; i++) {
            int n = i;
            calls.add(() -> n % 2 == 0
                    ? s.bean(SaveService.class).save(actor, create(s, Scenario.uuid(), "mixed " + n))
                    : s.bean(SaveService.class).save(actor, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                            Fields.of(s.taskFields("mixed " + n)), Scenario.REASON)));
        }
        return calls;
    }
}
