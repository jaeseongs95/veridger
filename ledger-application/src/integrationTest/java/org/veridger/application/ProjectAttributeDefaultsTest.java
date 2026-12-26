// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.support.WorkRuleContext;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleEnforcementPolicy;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.testing.TestOwners;

/** A change of the default of an attribute, for the projects that follow the default and at the same moment as their own changes. */
@VeridgerKind("INT")
@WorkRuleContext
class ProjectAttributeDefaultsTest {

    private static final String MILESTONE = "defaults";
    private static final String CASE = "suite::one";

    private static ProjectAttrDef defaultOf(Scenario s, String attribute, String value) {
        ProjectAttributeService attributes = s.bean(ProjectAttributeService.class);
        long version = attributes.definitions().stream().filter(def -> attribute.equals(def.name())).findFirst().orElseThrow()
                .version();
        return attributes.define(new DefinitionCommand(attribute, null, null, null, null, null, null, null, null, value, null,
                null, null, version), TestOwners.OWNER);
    }

    private static void clear(Scenario s, String attribute) {
        s.bean(ProjectAttributeService.class).set(s.projectId(), List.of(new ProjectAttrInput(attribute, List.of(), null)), null,
                TestOwners.OWNER);
    }

    /** A milestone with one case, and a pipeline that may upload for it. */
    private record Pipeline(Scenario s, String milestoneId, CiCaller caller) {

        static Pipeline of(Scenario s) {
            TestRuns.enable(s, MILESTONE);
            TestRuns.sync(s, MILESTONE, CASE);
            String milestoneId = s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id();
            String token = s.bean(CiTokenService.class).issue(
                    new CiTokenService.IssueCommand(s.projectId(), milestoneId, "runner", 30), TestOwners.OWNER).rawToken();
            return new Pipeline(s, milestoneId, s.bean(CiAuthService.class).authenticateBearer(token).orElseThrow());
        }

        TestResultsResult pass() {
            return s.bean(TestSyncService.class).resultsAsCi(caller, new TestResultsCommand(Scenario.uuid(), s.projectId(),
                    milestoneId, null, null, "ci-env", List.of(TestRuns.result(s, CASE, "PASS")), Scenario.REASON));
        }

        /** The cases of the stored counts of the milestone that are met. */
        int met() {
            return s.bean(TestStandings.class).milestoneCounts(s.projectId(), milestoneId).met();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10260")
    @Test
    @DisplayName("a new default of test_ci_gate or test_cases counts the results of the milestones again in every project that "
            + "follows it, also those that a run published meanwhile, and in no project with a value of its own")
    void aNewDefaultMovesTheStandingsOfTheProjectsThatFollowIt(Scenario follows, Scenario own) throws Exception {
        Pipeline following = Pipeline.of(follows);
        Pipeline owning = Pipeline.of(own);
        TestRuns.attribute(own, ProjectAttrDef.TEST_CI_GATE, "N");
        owning.pass();
        try {
            HeldTransaction<TestResultsResult> publishing = HeldTransaction.start(follows.ctx(), following::pass);
            publishing.commitBefore(() -> defaultOf(follows, ProjectAttrDef.TEST_CI_GATE, "Y"));
            assertThat(following.met()).as("the run that was published with the old default").isEqualTo(1);
            assertThat(owning.met()).as("a project with its own value").isZero();

            clear(follows, ProjectAttrDef.TEST_CASES);
            assertThat(following.met()).as("the test cases are off, so the run of the pipeline does not count").isZero();
            defaultOf(follows, ProjectAttrDef.TEST_CASES, "Y");
            assertThat(following.met()).as("the test cases are on by default").isEqualTo(1);

            defaultOf(follows, ProjectAttrDef.TEST_CI_GATE, "N");
            assertThat(following.met()).as("the default back").isZero();
        } finally {
            defaultOf(follows, ProjectAttrDef.TEST_CASES, "N");
            defaultOf(follows, ProjectAttrDef.TEST_CI_GATE, "N");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10261")
    @Test
    @DisplayName("of CHECK as the default of rules_enforce and a project that ends its verification records, or its own value of "
            + "rules_enforce, at the same time, the one that comes second waits for the first and is refused")
    void checkAsTheDefaultAndAProjectWithoutVerificationExcludeEachOther(Scenario s) throws Exception {
        ProjectService projects = s.bean(ProjectService.class);
        WorkRuleEnforcementPolicy policy = s.bean(WorkRuleEnforcementPolicy.class);
        // the projects of the other tests keep no verification records
        projects.projectsWithoutVerification().forEach(id -> s.setVerificationRequired(id, true));
        try {
            HeldTransaction<Boolean> ending = HeldTransaction.start(s.ctx(), () -> {
                s.setVerificationRequired(s.projectId(), false);
                return Boolean.TRUE;
            });
            ending.commitBefore(() -> {
                Expect.refused(() -> defaultOf(s, ProjectAttrDef.RULES_ENFORCE, "CHECK"), "default_val",
                        ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
                return Boolean.TRUE;
            });
            assertThat(policy.currentForGate(s.projectId())).isEqualTo(RulesEnforce.NONE);

            // with a value of its own the project does not take the default, until it ends that value
            TestRuns.attribute(s, ProjectAttrDef.RULES_ENFORCE, "NONE");
            HeldTransaction<ProjectAttrDef> checking = HeldTransaction.start(s.ctx(),
                    () -> defaultOf(s, ProjectAttrDef.RULES_ENFORCE, "CHECK"));
            checking.commitBefore(() -> {
                Expect.refused(() -> clear(s, ProjectAttrDef.RULES_ENFORCE), "attributes." + ProjectAttrDef.RULES_ENFORCE,
                        ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
                return Boolean.TRUE;
            });
            assertThat(policy.currentForGate(s.projectId())).isEqualTo(RulesEnforce.NONE);

            s.setVerificationRequired(s.projectId(), true);
            clear(s, ProjectAttrDef.RULES_ENFORCE);
            defaultOf(s, ProjectAttrDef.RULES_ENFORCE, "NONE");
            HeldTransaction<ProjectAttrDef> checkingAgain = HeldTransaction.start(s.ctx(),
                    () -> defaultOf(s, ProjectAttrDef.RULES_ENFORCE, "CHECK"));
            checkingAgain.commitBefore(() -> {
                Expect.refused(() -> s.setVerificationRequired(s.projectId(), false),
                        "verification_required", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
                return Boolean.TRUE;
            });
            assertThat(policy.currentForGate(s.projectId())).isEqualTo(RulesEnforce.CHECK);
        } finally {
            defaultOf(s, ProjectAttrDef.RULES_ENFORCE, "NONE");
        }
    }
}
