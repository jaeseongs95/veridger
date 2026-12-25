// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;

/**
 * Completing a record with a deliverable needs what completing it with a transition needs: the update permission of the
 * record, beside the permission for the deliverable. A deliverable that does not ask for the completion leaves the state and
 * the owner of the record as they are.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableCompletionScopeTest {

    private static String created(Scenario s, HistoryEntity kind) {
        return switch (kind) {
            case ISSUE -> s.newIssue("completion scope").id();
            case SPEC -> s.newSpec("completion scope").id();
            case TASK -> s.newTask("completion scope").id();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    private static String open(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "OPEN" : "PLANNED";
    }

    private static String completed(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "RESOLVED" : "COMPLETED";
    }

    private static String update(HistoryEntity kind) {
        return kind.token() + "_update";
    }

    private static RecordDeliverableCommand command(Scenario s, String actor, String key, HistoryEntity kind, String id,
            char ref, @Nullable Boolean markDone) {
        return s.withEvidence(actor, new RecordDeliverableCommand(key, kind.token(), id, "code_change", Scenario.ref(ref),
                Scenario.REASON, "repo/e2e", "Deliverable summary", null, null, null, markDone));
    }

    private static RecordDeliverableResult record(Scenario s, String actor, RecordDeliverableCommand command) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(actor, command);
    }

    private static BatchOpInput op(Scenario s, String actor, HistoryEntity kind, String id, @Nullable Boolean markDone) {
        return new BatchOpInput.RecordDeliverable(kind.token(), id, "code_change", Scenario.ref('a'), Scenario.REASON,
                "repo/e2e", "Deliverable summary", null, null, null, markDone, s.archivedAttachment(actor), null,
                Boolean.TRUE.equals(markDone) ? s.versionOf(kind.token(), id) : null);
    }

    /** The call is refused for the missing update permission; returns the details of the refusal. */
    private static Map<String, List<String>> refusedFor(HistoryEntity kind, ThrowingCallable call) {
        Map<String, List<String>> details = Expect.failure(call, TrustCode.SESSION_NOT_GRANTED).details();
        assertThat(details).containsEntry("scope", List.of(update(kind)));
        return details;
    }

    private static long deliverables(Scenario s, String id) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_id = ?").param(id).query(Long.class).single();
    }

    private static void revoke(Scenario s, String actor, String scope) {
        assertThat(s.bean(GrantService.class).revoke(new RevokeCommand(actor, s.projectId(), scope), TestOwners.OWNER))
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9604")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("mark_done with the permission for deliverables alone is refused for the missing update permission, and writes nothing")
    void completionNeedsTheUpdatePermission(HistoryEntity kind, Scenario s) {
        String id = created(s, kind);
        String actor = s.actorWith("deliverable_create", "deliverable_update");

        refusedFor(kind, () -> record(s, actor, s.justRead(command(s, actor, Scenario.uuid(), kind, id, 'a', true))));

        assertThat(s.stateOf(kind, id)).isEqualTo(open(kind));
        assertThat(deliverables(s, id)).isZero();
        s.grant(actor, s.projectId(), update(kind));
        assertThat(record(s, actor, s.justRead(command(s, actor, Scenario.uuid(), kind, id, 'a', true))).targetState())
                .isEqualTo(completed(kind));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9605")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("a batch refuses the same completion for the same missing permission, and makes it with both permissions")
    void aBatchFollowsTheSameRule(HistoryEntity kind, Scenario s) {
        String id = created(s, kind);
        String actor = s.actorWith("deliverable_create");
        BatchService batch = s.bean(BatchService.class);

        assertThat(refusedFor(kind, () -> batch.batch(actor, Scenario.uuid(), List.of(op(s, actor, kind, id, true)))))
                .containsEntry("op_index", List.of("1"));
        assertThat(s.stateOf(kind, id)).isEqualTo(open(kind));
        assertThat(deliverables(s, id)).isZero();

        s.grant(actor, s.projectId(), update(kind));
        batch.batch(actor, Scenario.uuid(), List.of(op(s, actor, kind, id, true)));
        assertThat(s.stateOf(kind, id)).isEqualTo(completed(kind));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9606")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("without mark_done a deliverable is recorded with its own permission, alone and in a batch, and neither the state nor the owner changes")
    void anOmittedMarkCompletesNothing(HistoryEntity kind, Scenario s) {
        String alone = created(s, kind);
        String batched = created(s, kind);
        String actor = s.actorWith("deliverable_create");

        RecordDeliverableResult result = record(s, actor, command(s, actor, Scenario.uuid(), kind, alone, 'a', null));
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(op(s, actor, kind, batched, null)));

        assertThat(result.targetState()).isEqualTo(open(kind));
        assertThat(result.version()).isEqualTo(2);
        for (String id : List.of(alone, batched)) {
            assertThat(s.stateOf(kind, id)).isEqualTo(open(kind));
            assertThat(owner(s, kind, id)).isNotEqualTo(actor);
            assertThat(deliverables(s, id)).isEqualTo(1);
        }
    }

    private static @Nullable String owner(Scenario s, HistoryEntity kind, String id) {
        var owner = switch (kind) {
            case ISSUE -> s.issue(id).ownerActorId();
            case SPEC -> s.spec(id).ownerActorId();
            default -> s.task(id).ownerActorId();
        };
        return owner == null ? null : owner.value();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9607")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("the stored answer of a completion is given again only while the session holds the update permission; that of a record alone does not need it")
    void aRepeatedCallNeedsWhatTheCallNeeded(HistoryEntity kind, Scenario s) {
        String id = created(s, kind);
        String actor = s.actorWith("deliverable_create", update(kind));
        RecordDeliverableCommand done = s.justRead(command(s, actor, Scenario.uuid(), kind, id, 'a', true));
        RecordDeliverableCommand recorded = command(s, actor, Scenario.uuid(), kind, id, 'b', false);
        RecordDeliverableResult first = record(s, actor, done);
        record(s, actor, recorded);
        assertThat(record(s, actor, done).deliverableId()).isEqualTo(first.deliverableId());

        revoke(s, actor, update(kind));

        refusedFor(kind, () -> record(s, actor, done));
        assertThat(record(s, actor, recorded).targetState()).isEqualTo(completed(kind));
        assertThat(deliverables(s, id)).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9608")
    @Test
    @DisplayName("a second deliverable on a completed issue leaves its owner, who completed it")
    void theOwnerStaysAfterTheCompletion(Scenario s) {
        String id = created(s, HistoryEntity.ISSUE);
        String first = s.actorWith("deliverable_create", "issue_update");
        String second = s.actorWith("deliverable_create", "issue_update");
        assertThat(record(s, first, s.justRead(command(s, first, Scenario.uuid(), HistoryEntity.ISSUE, id, 'a', true))).ownerActorId())
                .isEqualTo(first);

        record(s, second, s.justRead(command(s, second, Scenario.uuid(), HistoryEntity.ISSUE, id, 'b', true)));

        assertThat(Objects.requireNonNull(s.issue(id).ownerActorId()).value()).isEqualTo(first);
    }
}
