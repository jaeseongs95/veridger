// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;

/**
 * A release criterion is decided by a session that neither chose what it is decided on nor did that work: not by one that
 * linked or unlinked its items, and not by one that took part in an item linked to it. A session that only reviewed those
 * items may decide it, and so may the owner at the console.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CriterionIndependenceTest {

    private static final String[] WORKER = {"issue_create", "issue_update", "spec_create", "spec_update", "task_create",
        "task_update", "criterion_update", "deliverable_create", "verify"};

    private static String criterion(Scenario s) {
        return s.newCriterion("1", "m", "c").id();
    }

    private static void link(Scenario s, String actor, String criterion, HistoryEntity kind, String item, boolean remove) {
        s.bean(LinkService.class).link(actor, new LinkCommand(Scenario.uuid(), "criterion_" + kind.token(), criterion, item,
                Scenario.REASON, remove));
    }

    private static String created(Scenario s, HistoryEntity kind) {
        return switch (kind) {
            case ISSUE -> s.newIssue("linked item").id();
            case SPEC -> s.newSpec("linked item").id();
            case TASK -> s.newTask("linked item").id();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    private static TransitionResult decide(Scenario s, String actor, String criterion, String verdict) {
        return s.bean(ReviewService.class).review(actor, s.withEvidence(actor, s.move("criterion", criterion,
                s.criterion(criterion).version(), verdict, Scenario.EVIDENCE)));
    }

    private static void refused(Scenario s, String actor, String criterion) {
        CriterionState before = s.criterion(criterion).state();
        for (String verdict : List.of("MET", "NOT_MET")) {
            Expect.fails(() -> decide(s, actor, criterion, verdict), TransitionCode.SAME_SESSION);
        }
        assertThat(s.criterion(criterion).state()).isEqualTo(before);
    }

    private static void deliver(Scenario s, String actor, HistoryEntity kind, String id) {
        s.bean(RecordDeliverableService.class).recordDeliverable(actor, s.withEvidence(actor, new RecordDeliverableCommand(
                Scenario.uuid(), kind.token(), id, "code_change", Scenario.ref('a'), Scenario.REASON, "repo/e2e", "work",
                null, null, null, false)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9597")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("the session that linked an item to the criterion cannot decide it, and a session apart from the work can")
    void theLinkingSessionCannotDecide(HistoryEntity kind, Scenario s) {
        String criterion = criterion(s);
        String linker = s.actorWith("criterion_update", "verify");
        link(s, linker, criterion, kind, created(s, kind), false);

        refused(s, linker, criterion);

        assertThat(decide(s, s.actorWith("verify"), criterion, "MET").to()).isEqualTo("MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9598")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("the session that unlinked an item from the criterion cannot decide it, alone and in a batch")
    void theUnlinkingSessionCannotDecide(HistoryEntity kind, Scenario s) {
        String criterion = criterion(s);
        String item = created(s, kind);
        String other = created(s, kind);
        link(s, Scenario.AUTHOR, criterion, kind, item, false);
        link(s, Scenario.AUTHOR, criterion, kind, other, false);
        String alone = s.actorWith("criterion_update", "verify");
        String batched = s.actorWith("criterion_update", "verify");

        link(s, alone, criterion, kind, item, true);
        s.bean(BatchService.class).batch(batched, Scenario.uuid(), List.of(new BatchOpInput.Link(
                "criterion_" + kind.token(), criterion, other, Scenario.REASON, true)));

        refused(s, alone, criterion);
        refused(s, batched, criterion);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9599")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("a session that recorded a deliverable of a linked item cannot decide the criterion, and can once the item is unlinked")
    void aWorkerOfALinkedItemCannotDecide(HistoryEntity kind, Scenario s) {
        String criterion = criterion(s);
        String item = created(s, kind);
        String worker = s.actorWith(WORKER);
        deliver(s, worker, kind, item);
        assertThat(decide(s, worker, criterion, "NOT_MET").to()).isEqualTo("NOT_MET");
        link(s, Scenario.AUTHOR, criterion, kind, item, false);

        Expect.fails(() -> decide(s, worker, criterion, "MET"), TransitionCode.SAME_SESSION);

        link(s, Scenario.AUTHOR, criterion, kind, item, true);
        assertThat(decide(s, worker, criterion, "MET").to()).isEqualTo("MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9600")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("a session that edited a linked item cannot decide the criterion")
    void anEditorOfALinkedItemCannotDecide(HistoryEntity kind, Scenario s) {
        String criterion = criterion(s);
        String item = created(s, kind);
        String editor = s.actorWith(WORKER);
        s.bean(SaveService.class).save(editor, s.edit(kind.token(), item, 1, Map.of("title", "edited by the worker")));
        link(s, Scenario.AUTHOR, criterion, kind, item, false);

        refused(s, editor, criterion);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9601")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK"})
    @DisplayName("a session that only verified the linked item decides the criterion")
    void aReviewerOfTheItemDecides(HistoryEntity kind, Scenario s) {
        String criterion = criterion(s);
        String item = s.reported(kind).id();
        link(s, Scenario.AUTHOR, criterion, kind, item, false);
        String reviewer = s.actorWith("verify");
        s.bean(ReviewService.class).review(reviewer,
                s.withEvidence(reviewer, s.move(kind.token(), item, 2, "VERIFIED", Scenario.EVIDENCE)));

        assertThat(decide(s, reviewer, criterion, "MET").to()).isEqualTo("MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9602")
    @Test
    @DisplayName("a session that only opened a linked issue did no work on it and decides the criterion")
    void theReporterOfALinkedIssueDecides(Scenario s) {
        String criterion = criterion(s);
        String reporter = s.actorWith("issue_create", "verify");
        String issue = s.bean(SaveService.class).save(reporter, s.create("issue", null, s.issueFields("found it"))).id();
        link(s, Scenario.AUTHOR, criterion, HistoryEntity.ISSUE, issue, false);

        assertThat(decide(s, reporter, criterion, "MET").to()).isEqualTo("MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9603")
    @ParameterizedTest
    @ValueSource(strings = {"MET", "NOT_MET"})
    @DisplayName("the owner at the console decides a criterion whatever is linked to it")
    void theOwnerDecides(String verdict, Scenario s) {
        String criterion = criterion(s);
        link(s, Scenario.AUTHOR, criterion, HistoryEntity.TASK, s.reported(HistoryEntity.TASK).id(), false);

        assertThat(s.bean(ConsoleTransitionService.class).change(OwnerIdentity.of("passkey:owner"), Scenario.uuid(),
                "criterion", criterion, s.criterion(criterion).version(), verdict, Scenario.REASON).to()).isEqualTo(verdict);
    }
}
