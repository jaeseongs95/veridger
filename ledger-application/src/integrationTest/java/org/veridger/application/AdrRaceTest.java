// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.value.AdrId;
import org.veridger.testing.database.LockWaits;

/**
 * ADR-22 .. ADR-24: two supersede writes on the same records in two transactions on two connections. Each race is made
 * deterministic by the lock of the database and not by the clock: the first write does its work and stays open
 * ({@link HeldTransaction}); the second is started, the test waits until the database shows it waiting for the first (or until
 * it ended without waiting), and the first commits. The second must see what the first committed: a record is superseded once,
 * and no two records supersede each other.
 */
@LedgerServiceTest
class AdrRaceTest {

    private static AdrSaveCommand acceptSuperseding(Scenario s, String title, String... old) {
        return new AdrSaveCommand(Scenario.uuid(), null, null, s.projectId(), title, null, null, null, null, null, null,
                "ACCEPTED", List.of(old), null, null, Scenario.REASON);
    }

    private static final long ACCEPTED_VERSION = 2L;

    private static AdrSaveCommand supersedeExisting(String id, String old) {
        return new AdrSaveCommand(Scenario.uuid(), id, ACCEPTED_VERSION, null, null, null, null, null, null, null, null, null,
                List.of(old), null, null, Scenario.REASON);
    }

    private static AdrSaveCommand supersededBy(String id, String successor) {
        return new AdrSaveCommand(Scenario.uuid(), id, ACCEPTED_VERSION, null, null, null, null, null, null, null, null,
                "SUPERSEDED", null, successor, null, Scenario.REASON);
    }

    private static AdrResult accepted(Scenario s, String title) {
        return s.bean(AdrService.class).save(Scenario.AUTHOR, acceptSuperseding(s, title));
    }

    private static Adr row(Scenario s, String id) {
        return s.bean(AdrRepository.class).findById(AdrId.of(id)).orElseThrow();
    }

    @Test
    @DisplayName("ADR-22: two new records that both supersede A: the second waits for the first and is refused with ADR_NOT_ACCEPTED; A is superseded once, by the first, and the second record is not written")
    void aRecordIsSupersededOnce(Scenario s) throws Exception {
        AdrResult a = accepted(s, "A");
        AdrService adrs = s.bean(AdrService.class);

        HeldTransaction<AdrResult> first = HeldTransaction.start(s.ctx(),
                () -> adrs.save(Scenario.AUTHOR, acceptSuperseding(s, "B", a.id())));
        Optional<ErrorCode> second = contend(s, first, () -> adrs.save(Scenario.AUTHOR,
                acceptSuperseding(s, "C", a.id())));

        assertThat(second).contains(TransitionCode.ADR_NOT_ACCEPTED);
        Adr stored = row(s, a.id());
        assertThat(stored.status()).isEqualTo(AdrStatus.SUPERSEDED);
        assertThat(stored.supersededBy()).isEqualTo(AdrId.of(s.code() + "-ADR-0002"));
        assertThat(s.bean(AdrRepository.class).findById(AdrId.of(s.code() + "-ADR-0003"))).isEmpty();
    }

    @Test
    @DisplayName("ADR-23: B supersedes A while A supersedes B, both accepted: the second waits for the first, sees that its own record changed (superseded) and is refused with VERSION_CONFLICT; the two never supersede each other")
    void twoRecordsNeverSupersedeEachOther(Scenario s) throws Exception {
        AdrResult a = accepted(s, "A");
        AdrResult b = accepted(s, "B");
        AdrService adrs = s.bean(AdrService.class);

        HeldTransaction<AdrResult> first = HeldTransaction.start(s.ctx(),
                () -> adrs.save(Scenario.AUTHOR, supersedeExisting(b.id(), a.id())));
        Optional<ErrorCode> second = contend(s, first, () -> adrs.save(Scenario.AUTHOR,
                supersedeExisting(a.id(), b.id())));

        assertThat(second).contains(ConflictCode.VERSION_CONFLICT);
        assertThat(row(s, a.id()).supersededBy()).isEqualTo(AdrId.of(b.id()));
        assertThat(row(s, b.id()).status()).isEqualTo(AdrStatus.ACCEPTED);
        assertThat(row(s, b.id()).supersededBy()).as("a cycle of two records").isNull();
    }

    @Test
    @DisplayName("ADR-24: A moves to SUPERSEDED by B while B moves to SUPERSEDED by A: the second waits for the first and is refused with ADR_NOT_ACCEPTED, as its successor is no longer accepted")
    void twoSupersededByMovesNeverCloseACycle(Scenario s) throws Exception {
        AdrResult a = accepted(s, "A");
        AdrResult b = accepted(s, "B");
        AdrService adrs = s.bean(AdrService.class);

        HeldTransaction<AdrResult> first = HeldTransaction.start(s.ctx(),
                () -> adrs.save(Scenario.AUTHOR, supersededBy(a.id(), b.id())));
        // another session, so the two writes share no grant row that would make the second wait anyway
        String other = s.actorWith("adr_update");
        Optional<ErrorCode> second = contend(s, first, () -> adrs.save(other, supersededBy(b.id(), a.id())));

        assertThat(second).contains(TransitionCode.ADR_NOT_ACCEPTED);
        assertThat(row(s, a.id()).status()).isEqualTo(AdrStatus.SUPERSEDED);
        assertThat(row(s, b.id()).status()).isEqualTo(AdrStatus.ACCEPTED);
    }

    /**
     * Starts {@code write} on its own connection once {@code held} has done its work, waits until the database shows the write
     * waiting for {@code held} (the test fails if it ended without waiting), lets {@code held} commit, and answers what the write
     * ended with: no value for a success, the error code of a business failure.
     */
    private static <T> Optional<ErrorCode> contend(Scenario s, HeldTransaction<T> held, Callable<?> write)
            throws Exception {
        int holder = held.awaitHeld();
        Future<?> contender = Parallel.start(write);
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> contender.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holder) > 0);
        boolean waited = !contender.isDone();
        held.release();
        try {
            contender.get(60, TimeUnit.SECONDS);
            assertThat(waited).as("the second write waited for the first").isTrue();
            return Optional.empty();
        } catch (ExecutionException e) {
            assertThat(e.getCause()).as("only business failures are expected").isInstanceOf(LedgerException.class);
            assertThat(waited).as("the second write waited for the first").isTrue();
            return Optional.of(((LedgerException) e.getCause()).code());
        }
    }
}
