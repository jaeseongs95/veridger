// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * A correction authorizes the records that the corrected row names, read from its key and owner_key by {@code HistoryKey},
 * and never the records of another reading of the key that happen to exist. Each case sets up two pairs whose free-text ids
 * hold the delimiter, so that both pairs share one key: the decoy pair lives in the caller's own project, the true pair has
 * an end in a second project. Choosing an endpoint by which rows exist would authorize the decoy and let a caller without a
 * grant on the second project correct the row.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CorrectCompositeKeyTest {

    private static final String[] SCOPES = {"issue", "spec", "task", "deliverable"};

    private record Actors(String ownProjectOnly, String bothProjects, String otherProject) {
    }

    private static Actors actors(Scenario s) {
        String other = s.otherProject();
        String ownOnly = s.actorWith(SCOPES);
        s.grant(ownOnly, other, "read");
        String both = s.actorWith(SCOPES);
        s.grant(both, other, SCOPES);
        return new Actors(ownOnly, both, other);
    }

    private static void saveTaskIn(Scenario s, String actor, String id, String project) {
        Map<String, String> fields = s.taskFields("task " + id);
        fields.put("project_id", project);
        s.bean(SaveService.class).save(actor, s.create("task", id, fields));
    }

    /** The true link of spec {@code <code>-P|X} and task {@code <code>-T}, beside the decoy {@code <code>-P} and {@code X|<code>-T}. */
    private static long specTaskLinksSharingAKey(Scenario s, Actors a) {
        String code = s.code();
        SaveService save = s.bean(SaveService.class);
        save.save(a.bothProjects(), s.create("spec", code + "-P", s.specFields("decoy spec")));
        saveTaskIn(s, a.bothProjects(), "X|" + code + "-T", s.projectId());
        save.save(a.bothProjects(), s.create("spec", code + "-P|X", s.specFields("true spec")));
        saveTaskIn(s, a.bothProjects(), code + "-T", a.otherProject());

        LinkService links = s.bean(LinkService.class);
        long trueLink = links.link(a.bothProjects(), new LinkCommand(Scenario.uuid(), "spec_task", code + "-P|X",
                code + "-T", Scenario.REASON, null)).historyId();
        long decoyLink = links.link(a.bothProjects(), new LinkCommand(Scenario.uuid(), "spec_task", code + "-P",
                "X|" + code + "-T", Scenario.REASON, null)).historyId();
        assertThat(s.historyRow(trueLink).entityId()).as("both links have one key")
                .isEqualTo(s.historyRow(decoyLink).entityId()).isEqualTo(code + "-P|X|" + code + "-T");
        return trueLink;
    }

    private static void assertOnlyTheOtherProjectGrantCorrects(Scenario s, Actors a, long historyId) {
        CorrectService correct = s.bean(CorrectService.class);
        LedgerException refusal = Expect.failure(() -> correct.correct(a.ownProjectOnly(),
                new CorrectCommand(Scenario.uuid(), historyId, Scenario.REASON)), TrustCode.SESSION_NOT_GRANTED);
        assertThat(refusal.details()).containsEntry("project", List.of(a.otherProject()));
        assertThat(correct.correct(a.bothProjects(), new CorrectCommand(Scenario.uuid(), historyId, Scenario.REASON))
                .corrects()).isEqualTo(historyId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10031")
    @Test
    @DisplayName("a spec_task row whose ids hold | names the spec of its owner_key, not the pair that splits it at the first |")
    void specTaskRowNamesTheEndsOfItsOwner(Scenario s) {
        Actors a = actors(s);
        long trueLink = specTaskLinksSharingAKey(s, a);
        String code = s.code();

        assertThat(s.bean(CorrectOperation.class).referencedEndpoints(trueLink)).containsExactly(
                new CorrectOperation.EndpointRef.SpecRef(SpecId.of(code + "-P|X"), Scope.SPEC_UPDATE),
                new CorrectOperation.EndpointRef.TaskRef(TaskId.of(code + "-T"), Scope.SPEC_UPDATE));
        assertOnlyTheOtherProjectGrantCorrects(s, a, trueLink);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10032")
    @Test
    @DisplayName("a spec_task row without owner_key whose key has two | is refused, not matched to the rows that exist")
    void specTaskRowWithoutOwnerAndTwoReadingsIsRefused(Scenario s) {
        Actors a = actors(s);
        long trueLink = specTaskLinksSharingAKey(s, a);
        // a row written before owner_key existed
        s.ctx().jdbc().sql("UPDATE history SET owner_key = NULL WHERE id = ?").param(trueLink).update();

        assertThat(s.bean(CorrectOperation.class).referencedEndpoints(trueLink)).isEmpty();
        for (String actor : List.of(a.ownProjectOnly(), a.bothProjects())) {
            LedgerException refusal = Expect.failure(() -> s.bean(CorrectService.class).correct(actor,
                    new CorrectCommand(Scenario.uuid(), trueLink, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refusal).reason()).isEqualTo(ValidationReason.HISTORY_KEY_UNREADABLE);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10033")
    @Test
    @DisplayName("a criterion_link row whose ids hold | names the criterion of its owner_key, not an active link of another split")
    void criterionLinkRowNamesTheEndsOfItsOwner(Scenario s) {
        Actors a = actors(s);
        String code = s.code();
        SaveService save = s.bean(SaveService.class);
        s.ensureMilestone("r1");
        save.save(a.bothProjects(), s.create("criterion", code + "-C", s.criterionFields("r1", "decoy")));
        saveTaskIn(s, a.bothProjects(), "X|" + code + "-T", s.projectId());
        save.save(a.bothProjects(), s.create("criterion", code + "-C|X", s.criterionFields("r1", "true")));
        saveTaskIn(s, a.bothProjects(), code + "-T", a.otherProject());

        LinkService links = s.bean(LinkService.class);
        long trueLink = links.link(a.bothProjects(), new LinkCommand(Scenario.uuid(), "criterion_task", code + "-C|X",
                code + "-T", Scenario.REASON, null)).historyId();
        links.link(a.bothProjects(), new LinkCommand(Scenario.uuid(), "criterion_task", code + "-C", "X|" + code + "-T",
                Scenario.REASON, null));

        assertThat(s.bean(CorrectOperation.class).referencedEndpoints(trueLink)).containsExactly(
                new CorrectOperation.EndpointRef.CriterionRef(CriterionId.of(code + "-C|X"), Scope.CRITERION_UPDATE),
                new CorrectOperation.EndpointRef.TaskRef(TaskId.of(code + "-T"), Scope.CRITERION_UPDATE));
        assertOnlyTheOtherProjectGrantCorrects(s, a, trueLink);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10034")
    @Test
    @DisplayName("a deliverable row of a task whose id holds @ names the task of its owner_key, not the id before the first @")
    void deliverableRowNamesTheTaskOfItsOwner(Scenario s) {
        Actors a = actors(s);
        String code = s.code();
        saveTaskIn(s, a.bothProjects(), code + "-W", s.projectId());
        saveTaskIn(s, a.bothProjects(), code + "-W@X", a.otherProject());

        // a row whose changes do not name its target (as an older write stored it): only its key and owner_key do
        String key = HistoryKey.deliverableEntityId("task", code + "-W@X", "code_change", "ref");
        long row = insertDeliverableRow(s, key, code + "-W@X");

        assertThat(s.bean(CorrectOperation.class).referencedEndpoints(row)).containsExactly(
                new CorrectOperation.EndpointRef.TaskRef(TaskId.of(code + "-W@X"), Scope.DELIVERABLE_EDIT));
        assertOnlyTheOtherProjectGrantCorrects(s, a, row);
    }

    private static long insertDeliverableRow(Scenario s, String entityId, String ownerKey) {
        long id = s.ctx().tx(() -> s.bean(IdAllocator.class).next(Counter.HISTORY));
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, owner_key, op,
                                     changes, reason, operation_key)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_author', 'DECLARED', 'DELIVERABLE', ?, ?, 'CREATE', '{}',
                        'deliverable row without its target in changes', ?)
                """)
                .param(id)
                .param(Scenario.AUTHOR)
                .param(entityId)
                .param(ownerKey)
                .param(Scenario.uuid())
                .update();
        return id;
    }
}
