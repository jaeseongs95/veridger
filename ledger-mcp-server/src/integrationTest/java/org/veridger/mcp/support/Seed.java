// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.WorkRuleOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;

/**
 * Seeded baseline entities for parameterized read and write contract tests: an OPEN issue, a PLANNED spec, a PLANNED
 * task, an UNKNOWN criterion, a RESOLVED issue (version 2), a VERIFIED issue (with its verification history row), a
 * PROPOSED architecture decision record, a PASS verification record on the seeded spec, two test cases with their tests, linked to
 * milestone M1 (test cases enabled, the test gate off: the seeded issues and tasks have no test scope, and the tests complete
 * them to see other things), a pending work-rule proposal by {@link Scenario#RULE_PROPOSER}, and an owner
 * staged work-rule draft on the project set (unpublished so head stays at rev 0).
 */
public record Seed(String project, String setCode, String issue, long issueHistoryId, String spec, String task,
        String criterion, String resolved, String verified, long verificationRow, String authorAttachment,
        String reviewerAttachment, String adr, String verification, String ruleProposalId, long draftRev) {

    public static final String DELIVERABLE_REF = "rev-seed-0001";

    /** The milestone of the seeded test cases. */
    public static final String TEST_MILESTONE = "M1";

    /** The numbers of the seeded test cases. */
    public java.util.List<String> testCases() {
        return testCases(setCode);
    }

    private static java.util.List<String> testCases(String code) {
        return java.util.List.of(code + "-TC-UNIT-0001", code + "-TC-UNIT-0002");
    }

    public static Seed create(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        String setCode = scenario.code();
        WriteOutputs.Saved issue = session.ok("ledger_issue_save",
                Calls.IssueSave.create(project, "open issue", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        WriteOutputs.Saved spec = session.ok("ledger_spec_save",
                Calls.SpecSave.create(project, "seed spec", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        WriteOutputs.Saved task = session.ok("ledger_task_save",
                Calls.TaskSave.create(project, "seed task", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        scenario.bean(MilestoneService.class).add(project, "M1", null);
        String criterionId = scenario.criterionId("SEED-01");
        WriteOutputs.Saved criterion = session.ok("ledger_criterion_save",
                Calls.CriterionSave.create(project, criterionId, "M1", "C01", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        String authorAttachment = Ledger.uploadEvidence(session, Scenario.AUTHOR);
        String reviewerAttachment = Ledger.uploadEvidence(session, Scenario.REVIEWER);
        String resolved = resolvedIssue(session, project, "resolved issue", DELIVERABLE_REF, authorAttachment);
        String verified = resolvedIssue(session, project, "verified issue", "rev-seed-0002", authorAttachment);
        WriteOutputs.Transitioned verification = session.ok("ledger_review",
                Args.from(session.mapper(), Calls.Review.of("issue", verified, 2, "VERIFIED", Scenario.REVIEWER))
                        .with("attachment_id", reviewerAttachment),
                WriteOutputs.Transitioned.class);
        AdrOutputs.AdrSaved adr = session.ok("ledger_adr_save", Calls.AdrSave.create(project, "seed decision",
                Scenario.AUTHOR), AdrOutputs.AdrSaved.class);
        WriteOutputs.VerificationRecorded recordedVerification = session.ok("ledger_record_verification",
                Calls.RecordVerification.of(project, "spec", spec.id(), Scenario.AUTHOR),
                WriteOutputs.VerificationRecorded.class);
        scenario.bean(ProjectAttributeService.class).set(project,
                java.util.List.of(new ProjectAttrInput("test_cases", java.util.List.of("Y"), null),
                        new ProjectAttrInput("test_gate", java.util.List.of("N"), null)), null,
                TestOwners.OWNER);
        for (String title : java.util.List.of("first seeded case", "second seeded case")) {
            session.ok("ledger_test_case_save", Calls.TestCaseSave.create(project, "UNIT", title, "purpose of the " + title,
                    Scenario.AUTHOR), WriteOutputs.TestCaseSaved.class);
        }
        session.ok("ledger_test_sync", Calls.TestSync.of(project, TEST_MILESTONE, testCases(setCode), Scenario.AUTHOR),
                WriteOutputs.TestSynced.class);
        WorkRuleOutputs.RuleProposed proposal = session.ok("ledger_rule_propose",
                Calls.RulePropose.add(project, setCode, "seed proposed rule", Scenario.RULE_PROPOSER),
                WorkRuleOutputs.RuleProposed.class);
        scenario.bean(WorkRuleDraftService.class).saveDraftAsOwner(setCode,
                new WorkRuleModels.DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                        java.util.List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10,
                        "Seed staged draft rule", "Follow the seeded convention in this project."),
                TestOwners.OWNER);
        return new Seed(project, setCode, issue.id(), issue.historyId(), spec.id(), task.id(), criterion.id(),
                resolved, verified, verification.historyId(), authorAttachment, reviewerAttachment, adr.id(),
                recordedVerification.id(), proposal.proposalId(), 1L);
    }

    private static String resolvedIssue(McpSession session, String project, String title, String deliverableRef,
            String attachment) {
        WriteOutputs.Saved created = session.ok("ledger_issue_save",
                Calls.IssueSave.create(project, title, Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        session.ok("ledger_record_deliverable",
                Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(created.id(), deliverableRef, Scenario.AUTHOR))
                        .with("attachment_id", attachment),
                WriteOutputs.DeliverableRecorded.class);
        return created.id();
    }
}
