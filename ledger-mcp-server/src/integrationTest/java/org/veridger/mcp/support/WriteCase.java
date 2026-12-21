// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.List;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;
import org.veridger.mcp.support.Calls.Fields;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.WorkRuleOutputs;
import org.veridger.mcp.tool.WriteOutputs;

/**
 * One write (or signed-read) tool with a valid call against {@link Seed} rows when attested.
 */
public record WriteCase(String tool, Class<?> output, String actor,
        BiFunction<Seed, @Nullable String, Object> arguments) {

    @Override
    public String toString() {
        return tool;
    }

    public boolean hasOperationKey() {
        return !"ledger_whoami".equals(tool) && !"ledger_rule_drafts".equals(tool);
    }

    public Args call(McpSession session, Seed seed) {
        Args args = Args.from(session.mapper(), arguments.apply(seed, actor));
        if ("ledger_transition".equals(tool) || "ledger_record_deliverable".equals(tool)) {
            return args.with("attachment_id", seed.authorAttachment());
        }
        return "ledger_review".equals(tool) ? args.with("attachment_id", seed.reviewerAttachment()) : args;
    }

    public Object callWithout(Seed seed) {
        return arguments.apply(seed, null);
    }

    /** The twenty-three write and signed-read tools of the contract. */
    public static List<WriteCase> all() {
        return List.of(
                new WriteCase("ledger_issue_save", WriteOutputs.Saved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.IssueSave.create(seed.project(), "another issue", actor)),
                new WriteCase("ledger_spec_save", WriteOutputs.Saved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.SpecSave.create(seed.project(), "another spec", actor)),
                new WriteCase("ledger_task_save", WriteOutputs.Saved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.TaskSave.create(seed.project(), "another task", actor)),
                new WriteCase("ledger_criterion_save", WriteOutputs.Saved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.CriterionSave.create(seed.project(), seed.project() + "-CRIT-CASE",
                                "M1", "CODE-CASE", actor)),
                new WriteCase("ledger_transition", WriteOutputs.Transitioned.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.Transition.of("issue", seed.issue(), 1, "DISPUTED", actor)
                                .withEvidence(Scenario.EVIDENCE)),
                new WriteCase("ledger_record_deliverable", WriteOutputs.DeliverableRecorded.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.RecordDeliverable.ofIssue(seed.issue(), "rev-case-1", actor)),
                new WriteCase("ledger_record_case", WriteOutputs.CaseRecorded.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.RecordCase.of(seed.issue(), "seen again", actor)),
                new WriteCase("ledger_record_verification", WriteOutputs.VerificationRecorded.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.RecordVerification.of(seed.project(), "issue", seed.issue(), actor)),
                new WriteCase("ledger_link", WriteOutputs.Linked.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.Link.of("issue_task", seed.issue(), seed.task(), actor)),
                new WriteCase("ledger_correct", WriteOutputs.Corrected.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.Correct.of(seed.issueHistoryId(), actor)),
                new WriteCase("ledger_batch", BatchResults.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.Batch.of(actor,
                                Calls.Op.save("issue", Fields.issue(seed.project(), "batched issue")))),
                new WriteCase("ledger_review", WriteOutputs.Transitioned.class, Scenario.REVIEWER,
                        (seed, actor) -> Calls.Review.of("issue", seed.resolved(), 2, "VERIFIED", actor)),
                new WriteCase("ledger_review_correct", WriteOutputs.Corrected.class, Scenario.REVIEWER,
                        (seed, actor) -> Calls.Correct.of(seed.verificationRow(), actor)),
                new WriteCase("ledger_whoami", WriteOutputs.Whoami.class, Scenario.AUTHOR,
                        (seed, actor) -> new Calls.Whoami(actor)),
                new WriteCase("ledger_adr_save", AdrOutputs.AdrSaved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.AdrSave.create(seed.project(), "another decision", actor)),
                new WriteCase("ledger_test_case_save", WriteOutputs.TestCaseSaved.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.TestCaseSave.create(seed.project(), "UNIT", "another test case",
                                "Verify contract write call for test cases", actor)),
                new WriteCase("ledger_test_sync", WriteOutputs.TestSynced.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.TestSync.of(seed.project(), Seed.TEST_MILESTONE, Seed.TEST_CASES, actor)),
                new WriteCase("ledger_test_results", WriteOutputs.TestResultsRecorded.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.TestResults.pass(seed.project(), Seed.TEST_MILESTONE,
                                Seed.TEST_CASES.getFirst(), actor)),
                new WriteCase("ledger_rule_propose", WorkRuleOutputs.RuleProposed.class, Scenario.RULE_PROPOSER,
                        (seed, actor) -> Calls.RulePropose.add(seed.project(), seed.setCode(), "proposed rule", actor)),
                new WriteCase("ledger_rules_ack", WorkRuleOutputs.RulesAcked.class, Scenario.AUTHOR,
                        (seed, actor) -> Calls.RulesAck.of(seed.project(), 0L, null, actor)),
                new WriteCase("ledger_rule_drafts", WorkRuleOutputs.RuleDrafts.class, Scenario.RULE_PUBLISHER,
                        (seed, actor) -> Calls.RuleDrafts.of(seed.project(), actor)),
                new WriteCase("ledger_rule_decide", WorkRuleOutputs.RuleDecided.class, Scenario.RULE_PUBLISHER,
                        (seed, actor) -> Calls.RuleDecide.reject(seed.project(), seed.ruleProposalId(), 0L, actor)),
                new WriteCase("ledger_rules_publish", WorkRuleOutputs.RulesPublished.class, Scenario.RULE_PUBLISHER,
                        (seed, actor) -> Calls.RulesPublish.of(seed.project(), seed.draftRev(), actor)));
    }

    /** The twenty-one write tools that carry a required {@code operationKey} (all except {@code ledger_whoami} and {@code ledger_rule_drafts}). */
    public static List<WriteCase> keyed() {
        return all().stream().filter(WriteCase::hasOperationKey).toList();
    }
}
