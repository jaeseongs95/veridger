// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.Snapshot;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/**
 * An amendment of the check facts of a deliverable works on the row as it is when the target entity is locked, not on the row that was
 * read before the lock. The two amendments meet deterministically: a held transaction locks the target, both amendments wait for it in
 * a known order ({@code pg_stat_activity}), and it lets them go on.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableStaleReadTest {

    private static RecordDeliverableCommand amend(Scenario s, String entity, String id, String ref, @Nullable String checkRef,
            @Nullable String result, @Nullable Long version) {
        return new RecordDeliverableCommand(Scenario.uuid(), entity, id, "code_change", ref, Scenario.REASON,
                "repo/e2e", "Deliverable summary", checkRef, result, null, Boolean.FALSE, s.archivedAttachment(Scenario.AUTHOR), null,
                version);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8204")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    @DisplayName("of two amendments that were decided on the same version of the target, the second, which waited for the first, is refused and leaves the check facts of the first; decided on the version that the first left, it starts from those facts")
    void theSecondAmendmentUsesTheRowOfTheFirst(String entity, Scenario s) throws Exception {
        String id = "spec".equals(entity) ? s.newSpec("s").id() : s.newTask("t").id();
        String ref = Scenario.ref('r');
        var service = s.bean(RecordDeliverableService.class);
        service.recordDeliverable(Scenario.AUTHOR, amend(s, entity, id, ref, null, null, null));
        Long read = s.versionOf(entity, id);

        HeldTransaction<String> target = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("spec".equals(entity) ? "SELECT id FROM spec WHERE id = :id FOR UPDATE"
                        : "SELECT id FROM task WHERE id = :id FOR UPDATE").param("id", id).query(String.class).single());
        HeldTransaction.Met<Optional<ErrorCode>, Optional<ErrorCode>> met = target.commitBeforeBoth(
                () -> Expect.outcome(() -> service.recordDeliverable(Scenario.AUTHOR, amend(s, entity, id, ref, "ci/1", "failed", read))),
                () -> Expect.outcome(() -> service.recordDeliverable(Scenario.AUTHOR, amend(s, entity, id, ref, "ci/2", "passed", read))));

        String key = HistoryKey.deliverableEntityId(entity, id, "code_change", ref);
        assertThat(met.first()).as("the first amendment").isEmpty();
        assertThat(met.second()).as("the second amendment").contains(ConflictCode.VERSION_CONFLICT);
        assertThat(s.history(HistoryEntity.DELIVERABLE, key)).extracting(HistoryEntry::op)
                .containsExactly(HistoryOp.CREATE, HistoryOp.EDIT);

        service.recordDeliverable(Scenario.AUTHOR, amend(s, entity, id, ref, "ci/2", "passed", s.versionOf(entity, id)));

        List<HistoryEntry> rows = s.history(HistoryEntity.DELIVERABLE, key);
        assertThat(rows).extracting(HistoryEntry::op).containsExactly(HistoryOp.CREATE, HistoryOp.EDIT,
                HistoryOp.EDIT);
        HistoryEntry last = rows.getLast();
        long lastId = Objects.requireNonNull(last.id());
        assertThat(s.changes(lastId).entries().get("check_ref"))
                .as("the change of the second amendment starts from the check_ref the first one wrote")
                .satisfies(change -> {
                    assertThat(change.before()).isEqualTo("ci/1");
                    assertThat(change.after()).isEqualTo("ci/2");
                });
        assertThat(s.before(lastId, Snapshot.DeliverableRow.class).checkRef())
                .as("the snapshot before the second amendment is the row the first one wrote").isEqualTo("ci/1");
        assertThat(s.before(lastId, Snapshot.DeliverableRow.class).checkResult()).isEqualTo("FAILED");
    }
}
