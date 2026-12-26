// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/**
 * A release criterion keeps its milestone by the milestone id, and a caller may name the milestone by its id, by its current
 * name or by both: the id reaches the same milestone after it was renamed, the old name no longer does, and an id with a
 * name that is not its current name is refused.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CriterionMilestoneIdTest {

    private static String milestoneId(Scenario s, String name) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
    }

    private static Map<String, String> byId(Scenario s, String milestoneId, String code) {
        Map<String, String> fields = s.criterionFields(null, code);
        fields.remove("milestone");
        fields.put("milestone_id", milestoneId);
        return fields;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8902")
    @Test
    @DisplayName("MSO-07: a criterion is created by the milestone id alone, keeps that id and reads the current name of the milestone; its history names the milestone by name and by id")
    void aCriterionIsCreatedByTheMilestoneId(Scenario s) {
        s.ensureMilestone("1.0");
        String id = milestoneId(s, "1.0");

        SaveResult created = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("criterion", s.criterionId("by-id"), byId(s, id, "G-1")));

        assertThat(s.criterion(created.id()).milestoneId()).isEqualTo(id);
        assertThat(s.criterionMilestone(created.id())).isEqualTo("1.0");
        var changes = s.changes(created.historyId()).entries();
        assertThat(changes.get("milestone").after()).isEqualTo("1.0");
        assertThat(changes.get("milestone_id").after()).isEqualTo(id);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8903")
    @Test
    @DisplayName("MSO-08: after another caller renamed the milestone, a create and a move by its id still reach it, the old name is NOT_FOUND, and an id with a name that is not its current name is VALIDATION_FAILED on milestone_id naming the current name; without either the milestone is REQUIRED; the milestone_id of the call must match the fields (MUST_MATCH) and is EXISTS_ONLY_FOR create")
    void theIdOutlivesARenameAndAStaleNameIsRefused(Scenario s) {
        s.ensureMilestone("1.0");
        s.ensureMilestone("2.0");
        String first = milestoneId(s, "1.0");
        String second = milestoneId(s, "2.0");
        SaveResult gate = s.newCriterion("move", "1.0", "G-1");
        s.bean(MilestoneService.class).update(s.projectId(), s.readMilestone(second), "2.0-renamed", null);
        SaveService save = s.bean(SaveService.class);

        SaveResult byId = save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("after"), byId(s, second, "G-2")));
        assertThat(s.criterionMilestone(byId.id())).isEqualTo("2.0-renamed");

        var stale = Expect.failure(() -> save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("stale"),
                s.criterionFields("2.0", "G-3"))), LookupCode.NOT_FOUND);
        assertThat(stale.args()).containsExactly("milestone", "2.0");

        Map<String, String> mismatched = byId(s, second, "G-4");
        mismatched.put("milestone", "2.0");
        var refused = Expect.failure(() -> save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("both"),
                mismatched)), ValidationCode.VALIDATION_FAILED);
        ValidationIssue issue = Expect.firstIssue(refused);
        assertThat(issue.path()).isEqualTo("milestone_id");
        assertThat(issue.reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(issue.reasonArgs()).containsExactly("2.0-renamed");

        Map<String, String> matched = byId(s, second, "G-5");
        matched.put("milestone", "2.0-renamed");
        assertThat(s.criterion(save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("match"), matched)).id())
                .milestoneId()).isEqualTo(second);

        var unknown = Expect.failure(() -> save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("unknown"),
                byId(s, "no-such-milestone", "G-6"))), LookupCode.NOT_FOUND);
        assertThat(unknown.args()).containsExactly("milestone", "no-such-milestone");

        Map<String, String> none = s.criterionFields(null, "G-7");
        none.remove("milestone");
        var required = Expect.failure(() -> save.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("none"),
                none)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(required).reason()).isEqualTo(ValidationReason.REQUIRED);

        // the milestone_id of the call (beside the fields) names the same milestone as the fields, and only on a creation
        SaveCommand mismatchedCall = new SaveCommand(Scenario.uuid(), "criterion", s.criterionId("call"), 0L,
                Fields.of(byId(s, second, "G-8")), Scenario.REASON, null, first);
        ValidationIssue call = Expect.firstIssue(Expect.failure(() -> save.save(Scenario.AUTHOR, mismatchedCall),
                ValidationCode.VALIDATION_FAILED));
        assertThat(call.path()).isEqualTo("milestone_id");
        assertThat(call.reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(call.reasonArgs()).containsExactly(second);
        SaveCommand onEdit = new SaveCommand(Scenario.uuid(), "criterion", gate.id(), s.criterion(gate.id()).version(),
                Fields.of(Map.of("criterion_text", "edited")), Scenario.REASON, null, second);
        ValidationIssue edit = Expect.firstIssue(Expect.failure(() -> save.save(Scenario.AUTHOR, onEdit),
                ValidationCode.VALIDATION_FAILED));
        assertThat(edit.path()).isEqualTo("milestone_id");
        assertThat(edit.reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        // a move to another milestone by its id: the criterion now refers to that id
        long version = s.criterion(gate.id()).version();
        save.save(Scenario.AUTHOR, s.edit("criterion", gate.id(), version, Map.of("milestone_id", second)));
        assertThat(s.criterion(gate.id()).milestoneId()).isEqualTo(second);
        assertThat(s.criterionMilestone(gate.id())).isEqualTo("2.0-renamed");
        assertThat(first).isNotEqualTo(second);
    }
}
