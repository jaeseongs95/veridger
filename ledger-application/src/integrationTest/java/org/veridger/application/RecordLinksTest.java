// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsolePurposeService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.PurposeResult;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * One way to link a test case to what it checks ({@code ledger_batch op=test_link}): an issue, a task, a specification, an observed
 * case of an issue, a decision record, a work rule in effect or a purpose. Only an issue or a task, whose completion needs its cases,
 * reads a milestone and takes rules that pick cases; the others name one case.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class RecordLinksTest {

    private static final String MILESTONE = "18.8.0";

    /** A decision record of the project of the scenario. */
    static String adr(Scenario s) {
        return s.bean(AdrService.class).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null, s.projectId(),
                "Keep one link table", "the context", "the decision", null, null, null, null, null, null, null, null,
                Scenario.REASON)).id();
    }

    /** A work rule that the owner published for the project of the scenario, whose code is the code of its rule set. */
    static String publishedRule(Scenario s) {
        s.stageDraft(s.code(), new DraftInput(null, WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "PROCESS", null,
                null, null, 10, "Linked rule", "Body"));
        s.bean(WorkRulePublishService.class).publishAsOwner(s.code(), Scenario.REASON, null, TestOwners.OWNER);
        return s.code() + "-R-0001";
    }

    /** A purpose that an agent proposed and the owner confirmed. */
    static String purpose(Scenario s, String text) {
        PurposeResult proposed = (PurposeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Purpose(s.projectId(), "propose", null, text, null, Scenario.REASON))).results().getFirst();
        ownerDecides(s, proposed.id(), "confirm");
        return proposed.id();
    }

    /** The owner takes {@code action} on the purpose at the admin console. */
    static PurposeResult ownerDecides(Scenario s, String purpose, String action) {
        long version = s.bean(PurposeRepository.class).find(purpose).orElseThrow().version();
        return s.bean(ConsolePurposeService.class).decide(TestOwners.OWNER, s.projectId(), purpose,
                PurposeAction.valueOf(action.toUpperCase(Locale.ROOT)), version, Scenario.uuid());
    }

    /** The number of an observed case of a new issue of the project. */
    static String observedCase(Scenario s) {
        String issue = s.newIssue("seen in the field").id();
        return Long.toString(s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), issue, "seen", Scenario.REASON, null, null, null, null))).caseId());
    }

    private static String inMilestone(Scenario s, String entity, Map<String, String> fields) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), entity, null, 0L,
                Fields.of(fields), Scenario.REASON, MILESTONE)).id();
    }

    private static TestLinkResult change(Scenario s, String entity, String id, String action, @Nullable String milestone,
            @Nullable String mode, @Nullable String kind, @Nullable String pattern, @Nullable Integer item,
            @Nullable Integer linkNo) {
        return (TestLinkResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), entity, id, action, null, milestone, mode, kind, pattern, item, linkNo, Scenario.REASON)))
                .results().getFirst();
    }

    private static TestReadService.View read(Scenario s, String view, String id) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null, view, id, null, null, null,
                null), Set.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10376")
    @Test
    @DisplayName("a case is linked to each of the seven kinds of record and taken away by the number of its link: the record "
            + "reads the link, the case reads the record it checks, and only an issue or a task reads a milestone")
    void aCaseIsLinkedToEveryKindOfRecord(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "k::one", MILESTONE).id();
        Map<String, String> records = new LinkedHashMap<>();
        records.put("issue", inMilestone(s, "issue", s.issueFields("checked issue")));
        records.put("task", inMilestone(s, "task", s.taskFields("checked task")));
        records.put("spec", s.newSpec("checked specification").id());
        records.put("issue_case", observedCase(s));
        records.put("adr", adr(s));
        records.put("rule", publishedRule(s));
        records.put("purpose", purpose(s, "Buyers see what they pay"));
        String milestoneId = s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id();

        records.forEach((entity, id) -> {
            TestLinkResult linked = change(s, entity, id, "add", null, null, "CASE", caseId, null, null);
            assertThat(linked.linkNo()).as(entity).isEqualTo(1);
            assertThat(linked.milestoneId()).as(entity)
                    .isEqualTo("issue".equals(entity) || "task".equals(entity) ? milestoneId : null);
            TestReadService.LinksRow row = Objects.requireNonNull(read(s, "links", id).links());
            assertThat(row.entity()).isEqualTo(entity);
            assertThat(row.links()).extracting(TestReadService.LinkRow::pattern).containsExactly(caseId);
        });
        assertThat(Objects.requireNonNull(read(s, "case", caseId).testCase()).checks())
                .containsExactlyInAnyOrderElementsOf(records.entrySet().stream()
                        .map(e -> new TestReadService.CheckRef(e.getKey(), e.getValue())).toList());

        records.forEach((entity, id) -> change(s, entity, id, "remove", null, null, null, null, null, 1));
        assertThat(Objects.requireNonNull(read(s, "case", caseId).testCase()).checks()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10377")
    @Test
    @DisplayName("a record other than an issue or a task takes no rule by tag or kind, no excluding link and no milestone, an item "
            + "only on a specification or a task, and a work rule only while it is in effect in the project")
    void onlyAnIssueOrATaskTakesRules(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String caseId = TestRuns.newCase(s, "k::two", MILESTONE).id();
        String adr = adr(s);
        String tag = TestRuns.tag(s, "k");

        assertThatThrownBy(() -> change(s, "adr", adr, "add", null, null, "TAG", tag, null, null))
                .satisfies(refusal("ops[0].kind", ValidationReason.EXISTS_ONLY_FOR, "issue, task"));
        assertThatThrownBy(() -> change(s, "adr", adr, "add", null, "EXCLUDE", "CASE", caseId, null, null))
                .satisfies(refusal("ops[0].mode", ValidationReason.EXISTS_ONLY_FOR, "issue, task"));
        assertThatThrownBy(() -> change(s, "adr", adr, "add", MILESTONE, null, "CASE", caseId, null, null))
                .satisfies(refusal("ops[0].milestone_id", ValidationReason.EXISTS_ONLY_FOR, "issue, task"));
        assertThatThrownBy(() -> change(s, "adr", adr, "add", null, null, "CASE", caseId, 1, null))
                .satisfies(refusal("ops[0].item", ValidationReason.EXISTS_ONLY_FOR, "spec, task"));
        String unpublished = s.code() + "-R-0099";
        assertThatThrownBy(() -> change(s, "rule", unpublished, "add", null, null, "CASE", caseId, null, null))
                .satisfies(refusal("ops[0].id", ValidationReason.WORK_RULE_NOT_APPLICABLE, unpublished));
        assertThat(Objects.requireNonNull(read(s, "case", caseId).testCase()).checks()).isEmpty();
    }
}
