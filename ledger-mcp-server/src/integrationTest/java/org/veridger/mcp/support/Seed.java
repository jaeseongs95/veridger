// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.util.List;
import java.util.stream.Stream;
import org.springframework.util.function.SingletonSupplier;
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
 * task, an UNKNOWN criterion of milestone M1, a RESOLVED issue (version 2), a VERIFIED issue (with its verification history row), a
 * PROPOSED architecture decision record, a PASS verification record on the seeded spec, two test cases with their tests, linked to
 * milestone M1 (test cases enabled, the test gate off: the seeded issues and tasks have no test scope, and the tests complete
 * them to see other things), a pending work-rule proposal, and an owner staged work-rule draft on the project set (unpublished so
 * head stays at rev 0). The authors are the {@link Actors} of the scenario.
 *
 * <p>{@link #create} makes all of them. {@link #onDemand} makes a record when the test first asks for it (with the records that it
 * needs itself), so a test pays for what it uses; such a test asks for its records before it counts what is written.
 */
public final class Seed {

    private static final String MILESTONE = "M1";

    private final McpSession session;
    private final Scenario scenario;
    private final SingletonSupplier<String> milestone = SingletonSupplier.of(this::addMilestone);
    private final SingletonSupplier<WriteOutputs.Saved> issue = SingletonSupplier.of(this::saveIssue);
    private final SingletonSupplier<String> spec = SingletonSupplier.of(this::saveSpec);
    private final SingletonSupplier<String> task = SingletonSupplier.of(this::saveTask);
    private final SingletonSupplier<String> criterion = SingletonSupplier.of(this::saveCriterion);
    private final SingletonSupplier<String> authorAttachment = SingletonSupplier
            .of(() -> attachmentOf(actors().author()));
    private final SingletonSupplier<String> reviewerAttachment = SingletonSupplier
            .of(() -> attachmentOf(actors().reviewer()));
    private final SingletonSupplier<String> resolved = SingletonSupplier
            .of(() -> resolvedIssue("resolved issue", "rev-seed-0001"));
    private final SingletonSupplier<WriteOutputs.Transitioned> verified = SingletonSupplier.of(this::verifyIssue);
    private final SingletonSupplier<String> adr = SingletonSupplier.of(this::saveAdr);
    private final SingletonSupplier<String> verification = SingletonSupplier.of(this::recordVerification);
    private final SingletonSupplier<String> testCaseProject = SingletonSupplier.of(this::enableTestCases);
    private final SingletonSupplier<List<String>> testCases = SingletonSupplier.of(this::saveTestCases);
    private final SingletonSupplier<String> ruleProposal = SingletonSupplier.of(this::proposeRule);
    private final SingletonSupplier<Long> draftRev = SingletonSupplier.of(this::stageRuleDraft);

    private Seed(McpSession session, Scenario scenario) {
        this.session = session;
        this.scenario = scenario;
    }

    /** The project with every record of the seed. */
    public static Seed create(McpSession session, Scenario scenario) {
        Seed seed = onDemand(session, scenario);
        seed.issue();
        seed.spec();
        seed.task();
        seed.criterion();
        seed.resolved();
        seed.verified();
        seed.adr();
        seed.verification();
        seed.testCases();
        seed.projectWithRuleDrafts();
        return seed;
    }

    /** The project with no record yet: each one is made when it is first asked for, over the session, which must be open then. */
    public static Seed onDemand(McpSession session, Scenario scenario) {
        return new Seed(session, scenario);
    }

    public String project() {
        return scenario.projectId();
    }

    public String setCode() {
        return scenario.code();
    }

    /** The authors of the records, with their grants on the project. */
    public Actors actors() {
        return scenario.actors();
    }

    /** The name of the milestone of the criterion and of the test cases. */
    public String milestone() {
        return milestone.obtain();
    }

    public String issue() {
        return issue.obtain().id();
    }

    public long issueHistoryId() {
        return issue.obtain().historyId();
    }

    public String spec() {
        return spec.obtain();
    }

    public String task() {
        return task.obtain();
    }

    public String criterion() {
        return criterion.obtain();
    }

    /** An attachment of the author that a record can name. It has no file: no test of the seed reads its content. */
    public String authorAttachment() {
        return authorAttachment.obtain();
    }

    /** The same of the reviewer. */
    public String reviewerAttachment() {
        return reviewerAttachment.obtain();
    }

    public String resolved() {
        return resolved.obtain();
    }

    public String verified() {
        return verified.obtain().id();
    }

    /** The history row of the verification of {@link #verified()}. */
    public long verificationRow() {
        return verified.obtain().historyId();
    }

    public String adr() {
        return adr.obtain();
    }

    public String verification() {
        return verification.obtain();
    }

    /** The project, with its test cases turned on. */
    public String projectWithTestCases() {
        return testCaseProject.obtain();
    }

    /** The numbers of the seeded test cases. */
    public List<String> testCases() {
        return testCases.obtain();
    }

    public String ruleProposalId() {
        return ruleProposal.obtain();
    }

    /** The draft revision of the project set once the owner staged a draft. */
    public long draftRev() {
        return draftRev.obtain();
    }

    /** The project, with the pending proposal and the staged draft that {@code ledger_rule_drafts} lists. */
    public String projectWithRuleDrafts() {
        ruleProposalId();
        draftRev();
        return project();
    }

    private String addMilestone() {
        scenario.bean(MilestoneService.class).add(project(), MILESTONE, null);
        return MILESTONE;
    }

    private WriteOutputs.Saved saveIssue() {
        return session.ok("ledger_issue_save", Calls.IssueSave.create(project(), "open issue", actors().author()),
                WriteOutputs.Saved.class);
    }

    private String saveSpec() {
        return session.ok("ledger_spec_save", Calls.SpecSave.create(project(), "seed spec", actors().author()),
                WriteOutputs.Saved.class).id();
    }

    private String saveTask() {
        return session.ok("ledger_task_save", Calls.TaskSave.create(project(), "seed task", actors().author()),
                WriteOutputs.Saved.class).id();
    }

    private String saveCriterion() {
        return session.ok("ledger_criterion_save", Calls.CriterionSave.create(project(), scenario.criterionId("SEED-01"),
                milestone(), "C01", actors().author()), WriteOutputs.Saved.class).id();
    }

    private String attachmentOf(String author) {
        return Ledger.attachmentOf(scenario, author);
    }

    private String resolvedIssue(String title, String deliverableRef) {
        WriteOutputs.Saved created = session.ok("ledger_issue_save",
                Calls.IssueSave.create(project(), title, actors().author()), WriteOutputs.Saved.class);
        session.ok("ledger_record_deliverable", Ledger.withAttachment(session,
                Calls.RecordDeliverable.ofIssue(created.id(), deliverableRef, actors().author()), authorAttachment()),
                WriteOutputs.DeliverableRecorded.class);
        return created.id();
    }

    private WriteOutputs.Transitioned verifyIssue() {
        String issueId = resolvedIssue("verified issue", "rev-seed-0002");
        return session.ok("ledger_review", Ledger.withAttachment(session,
                Calls.Review.of("issue", issueId, 2, "VERIFIED", actors().reviewer()), reviewerAttachment()),
                WriteOutputs.Transitioned.class);
    }

    private String saveAdr() {
        return session.ok("ledger_adr_save", Calls.AdrSave.create(project(), "seed decision", actors().author()),
                AdrOutputs.AdrSaved.class).id();
    }

    private String recordVerification() {
        return session.ok("ledger_record_verification",
                Calls.RecordVerification.of(project(), "spec", spec(), actors().author()),
                WriteOutputs.VerificationRecorded.class).id();
    }

    private String enableTestCases() {
        scenario.bean(ProjectAttributeService.class).set(project(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null),
                        new ProjectAttrInput("test_gate", List.of("N"), null)), null,
                TestOwners.OWNER);
        return project();
    }

    private List<String> saveTestCases() {
        List<String> numbers = Stream.of("first seeded case", "second seeded case")
                .map(title -> session.ok("ledger_test_case_save", Calls.TestCaseSave.create(projectWithTestCases(), "UNIT",
                        title, "purpose of the " + title, actors().author()), WriteOutputs.TestCaseSaved.class).id())
                .toList();
        session.ok("ledger_test_sync", Calls.TestSync.of(project(), milestone(), numbers, actors().author()),
                WriteOutputs.TestSynced.class);
        return numbers;
    }

    private String proposeRule() {
        return session.ok("ledger_rule_propose",
                Calls.RulePropose.add(project(), setCode(), "seed proposed rule", actors().ruleProposer()),
                WorkRuleOutputs.RuleProposed.class).proposalId();
    }

    private Long stageRuleDraft() {
        scenario.bean(WorkRuleDraftService.class).saveDraftAsOwner(setCode(),
                new WorkRuleModels.DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                        List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10,
                        "Seed staged draft rule", "Follow the seeded convention in this project."),
                TestOwners.OWNER);
        return 1L;
    }
}
