// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryKey.CaseKey;
import org.veridger.application.history.HistoryKey.DeliverableKey;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.WorkRuleId;

/**
 * The composite {@code entity_id} and {@code owner_key} of link, case and deliverable history rows are built and read back by
 * {@link HistoryKey} alone: every kind reads back what it built, a delimiter inside a free-text id is read from the owner, and
 * a key that is not in the form or that can be read two ways reads nothing.
 */
@VeridgerKind("UNIT")
class CompositeHistoryKeyTest {

    private static final IssueId I1 = IssueId.of("E2E-I-0001");
    private static final IssueId I2 = IssueId.of("E2E-I-0002");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7088")
    @Test
    @DisplayName("each link kind reads back the link it was built from, with and without the owner")
    void everyLinkKindReadsBackWhatItBuilt() {
        IssueTaskLink issueTask = new IssueTaskLink(I1, TaskId.of("E2E-T-0001"));
        assertThat(HistoryKey.entityId(issueTask)).isEqualTo("E2E-I-0001|E2E-T-0001");
        assertThat(HistoryKey.owner(issueTask)).isEqualTo("E2E-I-0001");
        assertThat(HistoryKey.issueTask(HistoryKey.entityId(issueTask), HistoryKey.owner(issueTask))).contains(issueTask);
        assertThat(HistoryKey.issueTask(HistoryKey.entityId(issueTask), null)).contains(issueTask);

        IssueSpecLink issueSpec = new IssueSpecLink(I1, SpecId.of("E2E-S-0001"));
        assertThat(HistoryKey.entityId(issueSpec)).isEqualTo("E2E-I-0001|E2E-S-0001");
        assertThat(HistoryKey.owner(issueSpec)).isEqualTo("E2E-I-0001");
        assertThat(HistoryKey.issueSpec(HistoryKey.entityId(issueSpec), HistoryKey.owner(issueSpec))).contains(issueSpec);
        assertThat(HistoryKey.issueSpec(HistoryKey.entityId(issueSpec), null)).contains(issueSpec);

        SpecTaskLink specTask = new SpecTaskLink(SpecId.of("E2E-S-0001"), TaskId.of("E2E-T-0001"));
        assertThat(HistoryKey.entityId(specTask)).isEqualTo("E2E-S-0001|E2E-T-0001");
        assertThat(HistoryKey.owner(specTask)).isEqualTo("E2E-S-0001");
        assertThat(HistoryKey.specTask(HistoryKey.entityId(specTask), HistoryKey.owner(specTask))).contains(specTask);
        assertThat(HistoryKey.specTask(HistoryKey.entityId(specTask), null)).contains(specTask);

        IssueRuleLink issueRule = new IssueRuleLink(I1, WorkRuleId.of("E2E-R-0001"));
        assertThat(HistoryKey.entityId(issueRule)).isEqualTo("E2E-I-0001|E2E-R-0001");
        assertThat(HistoryKey.owner(issueRule)).isEqualTo("E2E-I-0001");
        assertThat(HistoryKey.issueRule(HistoryKey.entityId(issueRule), HistoryKey.owner(issueRule))).contains(issueRule);

        // a directed relation keeps the order of the caller: the key and the owner start with its first end
        IssueRelation relation = IssueRelation.between(I2, I1, CodeValue.of("caused_by"), CodeDirection.GIVEN);
        assertThat(HistoryKey.entityId(relation)).isEqualTo("E2E-I-0002|E2E-I-0001|caused_by");
        assertThat(HistoryKey.owner(relation)).isEqualTo("E2E-I-0002");
        assertThat(HistoryKey.issueRelation(HistoryKey.entityId(relation), HistoryKey.owner(relation))).contains(relation);
        assertThat(HistoryKey.issueRelation(HistoryKey.entityId(relation), null)).contains(relation);

        CriterionLink toTask = CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("E2E-T-0001"));
        CriterionLink toIssue = CriterionLink.toIssue(CriterionId.of("C1"), I1);
        CriterionLink toSpec = CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("E2E-S-0001"));
        for (CriterionLink link : new CriterionLink[] {toTask, toIssue, toSpec}) {
            assertThat(HistoryKey.owner(link)).isEqualTo("C1");
            assertThat(HistoryKey.criterionLink(HistoryKey.entityId(link), "C1", link.kind())).contains(link);
            assertThat(HistoryKey.criterionLink(HistoryKey.entityId(link), null, link.kind())).contains(link);
        }
        assertThat(HistoryKey.entityId(toIssue)).isEqualTo("C1|E2E-I-0001");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7089")
    @Test
    @DisplayName("a case and a deliverable read back the issue and the target they were built from")
    void casesAndDeliverablesReadBackWhatTheyBuilt() {
        String caseKey = HistoryKey.caseEntityId(I1.value(), 7L);
        assertThat(caseKey).isEqualTo("E2E-I-0001|7");
        assertThat(HistoryKey.issueCase(caseKey, I1.value())).contains(new CaseKey(I1, "7"));
        assertThat(HistoryKey.issueCase(caseKey, null)).contains(new CaseKey(I1, "7"));

        String issueKey = HistoryKey.deliverableEntityId("issue", I1.value(), "code_change", "abc");
        assertThat(HistoryKey.deliverable(issueKey, I1.value())).contains(new DeliverableKey(DeliverableTarget.ISSUE, I1.value()));
        assertThat(HistoryKey.deliverable(issueKey, null)).contains(new DeliverableKey(DeliverableTarget.ISSUE, I1.value()));
        String specKey = HistoryKey.deliverableEntityId("spec", "E2E-S-0001", "document", "doc/a.md");
        assertThat(HistoryKey.deliverable(specKey, "E2E-S-0001"))
                .contains(new DeliverableKey(DeliverableTarget.SPEC, "E2E-S-0001"));
        assertThat(HistoryKey.deliverable(specKey, null)).contains(new DeliverableKey(DeliverableTarget.SPEC, "E2E-S-0001"));

        // a reference too long for the column keeps the prefix, so the target still reads back
        String longRef = "r@k:".repeat(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        String longKey = HistoryKey.deliverableEntityId("task", "T1", "code_change", longRef);
        assertThat(longKey).hasSize(HistoryEntry.MAX_ENTITY_ID_LENGTH);
        assertThat(HistoryKey.deliverable(longKey, "T1")).contains(new DeliverableKey(DeliverableTarget.TASK, "T1"));

        // the key of an older ledger, <issueId>@..., had no target prefix: its only target was an issue
        assertThat(HistoryKey.deliverable("E2E-I-0001@abc", null))
                .contains(new DeliverableKey(DeliverableTarget.ISSUE, "E2E-I-0001"));
        assertThat(HistoryKey.deliverable("E2E-I-0001@abc", "E2E-I-0001"))
                .contains(new DeliverableKey(DeliverableTarget.ISSUE, "E2E-I-0001"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7090")
    @Test
    @DisplayName("two links whose free-text ids hold | share one key, and the owner tells them apart")
    void theOwnerTellsApartTwoLinksThatShareAKey() {
        SpecTaskLink first = new SpecTaskLink(SpecId.of("P|X"), TaskId.of("T"));
        SpecTaskLink second = new SpecTaskLink(SpecId.of("P"), TaskId.of("X|T"));
        assertThat(HistoryKey.entityId(first)).isEqualTo(HistoryKey.entityId(second)).isEqualTo("P|X|T");

        assertThat(HistoryKey.specTask("P|X|T", HistoryKey.owner(first))).contains(first);
        assertThat(HistoryKey.specTask("P|X|T", HistoryKey.owner(second))).contains(second);
        assertThat(HistoryKey.specTask("P|X|T", null)).as("without the owner two readings remain").isEmpty();

        CriterionLink critFirst = CriterionLink.toTask(CriterionId.of("C|X"), TaskId.of("T"));
        CriterionLink critSecond = CriterionLink.toTask(CriterionId.of("C"), TaskId.of("X|T"));
        assertThat(HistoryKey.entityId(critFirst)).isEqualTo(HistoryKey.entityId(critSecond));
        assertThat(HistoryKey.criterionLink("C|X|T", "C|X", LinkKind.CRITERION_TASK)).contains(critFirst);
        assertThat(HistoryKey.criterionLink("C|X|T", "C", LinkKind.CRITERION_TASK)).contains(critSecond);
        assertThat(HistoryKey.criterionLink("C|X|T", null, LinkKind.CRITERION_TASK)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7091")
    @Test
    @DisplayName("delimiters inside ids read back from the owner, or from the fixed syntax of the other side")
    void delimitersInsideIdsReadBack() {
        SpecTaskLink allDelimiters = new SpecTaskLink(SpecId.of("S|1:@x"), TaskId.of("T|2@y:z"));
        assertThat(HistoryKey.specTask(HistoryKey.entityId(allDelimiters), HistoryKey.owner(allDelimiters)))
                .contains(allDelimiters);

        // an issue id holds no |, so the issue side ends the reading without the owner
        IssueTaskLink pipeTask = new IssueTaskLink(I1, TaskId.of("T|2"));
        assertThat(HistoryKey.issueTask(HistoryKey.entityId(pipeTask), null)).contains(pipeTask);
        CriterionLink pipeCriterionToIssue = CriterionLink.toIssue(CriterionId.of("C|1"), I1);
        assertThat(HistoryKey.criterionLink(HistoryKey.entityId(pipeCriterionToIssue), null, LinkKind.CRITERION_ISSUE))
                .contains(pipeCriterionToIssue);

        // a task id that holds @: the owner reads it whole, where the first @ would cut it to W
        String atKey = HistoryKey.deliverableEntityId("task", "W@X", "code_change", "r");
        assertThat(HistoryKey.deliverable(atKey, "W@X")).contains(new DeliverableKey(DeliverableTarget.TASK, "W@X"));
        assertThat(HistoryKey.deliverable(atKey, null)).as("only one @ is followed by a kind and :")
                .contains(new DeliverableKey(DeliverableTarget.TASK, "W@X"));

        // an id or a reference that holds @<kind>: leaves two readings without the owner
        String twoReadings = HistoryKey.deliverableEntityId("task", "W@code_change:x", "document", "r");
        assertThat(HistoryKey.deliverable(twoReadings, "W@code_change:x"))
                .contains(new DeliverableKey(DeliverableTarget.TASK, "W@code_change:x"));
        assertThat(HistoryKey.deliverable(twoReadings, null)).isEmpty();
        String sshRef = HistoryKey.deliverableEntityId("task", "T1", "code_change", "git@host:repo");
        assertThat(HistoryKey.deliverable(sshRef, "T1")).contains(new DeliverableKey(DeliverableTarget.TASK, "T1"));
        assertThat(HistoryKey.deliverable(sshRef, null)).isEmpty();
        // an issue id holds no @, so its key reads back without the owner whatever the reference holds
        String issueSshRef = HistoryKey.deliverableEntityId("issue", I1.value(), "code_change", "git@host:repo");
        assertThat(HistoryKey.deliverable(issueSshRef, null))
                .contains(new DeliverableKey(DeliverableTarget.ISSUE, I1.value()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7092")
    @Test
    @DisplayName("a key that is not in the form, or does not start with its owner, reads nothing")
    void malformedKeysReadNothing() {
        assertThat(HistoryKey.issueTask("no-pipe", null)).isEmpty();
        assertThat(HistoryKey.issueTask("|E2E-T-0001", null)).isEmpty();
        assertThat(HistoryKey.issueTask("E2E-I-0001|", null)).isEmpty();
        assertThat(HistoryKey.issueTask("bad-id|E2E-T-0001", null)).isEmpty();
        assertThat(HistoryKey.issueTask("E2E-I-0001|E2E-T-0001", "E2E-I-0002")).as("owner differs").isEmpty();
        assertThat(HistoryKey.issueSpec("E2E-I-0001|bad spec", null)).isEmpty();
        assertThat(HistoryKey.specTask("S|T", "Q")).as("owner is not a prefix").isEmpty();
        assertThat(HistoryKey.specTask("S|T", "S|T")).as("owner leaves no other end").isEmpty();
        assertThat(HistoryKey.issueRule("E2E-I-0001|not-a-rule", null)).isEmpty();
        assertThat(HistoryKey.issueCase("bad-id|1", null)).isEmpty();
        assertThat(HistoryKey.issueCase("2", null)).isEmpty();

        assertThat(HistoryKey.issueRelation("E2E-I-0001|E2E-I-0002", null)).as("no kind").isEmpty();
        assertThat(HistoryKey.issueRelation("E2E-I-0001|E2E-I-0001|caused_by", null)).as("one issue twice").isEmpty();
        assertThat(HistoryKey.issueRelation("E2E-I-0001|E2E-I-0002|not a code", null)).isEmpty();

        assertThat(HistoryKey.criterionLink("C1|E2E-T-0001", null, LinkKind.SPEC_TASK)).as("not a criterion kind").isEmpty();
        assertThat(HistoryKey.criterionLink("C1|not-an-issue", null, LinkKind.CRITERION_ISSUE)).isEmpty();

        assertThat(HistoryKey.deliverable("bogus:E2E-I-0001@code_change:r", null)).as("unknown target").isEmpty();
        assertThat(HistoryKey.deliverable(":E2E-I-0001@code_change:r", null)).isEmpty();
        assertThat(HistoryKey.deliverable("E2E-I-0001", null)).as("no @").isEmpty();
        assertThat(HistoryKey.deliverable("spec:S1", null)).isEmpty();
        assertThat(HistoryKey.deliverable("task:T1@ref", null)).as("no kind after the @").isEmpty();
        assertThat(HistoryKey.deliverable("task:T1@code_change:r", "T2")).as("owner differs").isEmpty();
        assertThat(HistoryKey.deliverable("E2E-I-0001@abc", "E2E-I-0002")).as("owner differs").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7093")
    @Test
    @DisplayName("an unreadable key is refused as a validation failure that names the kind of the row")
    void anUnreadableKeyIsAValidationFailure() {
        ValidationException failure = HistoryKey.unreadable(HistoryEntity.SPEC_TASK);
        ValidationIssue issue = failure.issues().getFirst();
        assertThat(issue.path()).isEqualTo("history_id");
        assertThat(issue.reason()).isEqualTo(ValidationReason.HISTORY_KEY_UNREADABLE);
        assertThat(issue.reasonArgs()).containsExactly(HistoryEntity.SPEC_TASK.token());
    }
}
