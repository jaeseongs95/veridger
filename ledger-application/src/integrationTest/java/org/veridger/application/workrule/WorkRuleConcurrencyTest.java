// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * Concurrency & lock-order tests verifying zero deadlocks, monotonic revision numbers, no lost draft edits,
 * unified namespace mutual exclusion, and CHECK <-> verification_required race safety.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleConcurrencyTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8873")
    @Test
    @DisplayName("Concurrent project creation and shared-set creation with the same code: exactly one succeeds, one DUPLICATE_KEY")
    void concurrentNamespaceRace(Scenario s) {
        ProjectService projects = s.bean(ProjectService.class);
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);

        String raceCode = "RACE" + s.code();
        List<Outcome<String>> outcomes = Parallel.all(List.of(
                () -> {
                    projects.add(new ProjectCommand("p-race-" + s.code(), raceCode, "Race Project"), TestOwners.OWNER);
                    return "PROJECT";
                },
                () -> {
                    sets.addSharedSet(raceCode, "Race Set", TestOwners.OWNER);
                    return "SHARED";
                }));

        long successes = outcomes.stream().filter(Outcome::succeeded).count();
        long dupKeys = outcomes.stream()
                .filter(o -> !o.succeeded() && o.failure() instanceof ConflictException ce
                        && ce.code() == ConflictCode.DUPLICATE_KEY)
                .count();
        assertThat(successes).isEqualTo(1);
        assertThat(dupKeys).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8874")
    @Test
    @DisplayName("Concurrent shared-set publishes, draft edits, project creation, and rules_enforce toggles have zero deadlocks and monotonic head revs")
    void concurrentPublishDraftsAndProjectCreationNoDeadlock(Scenario s) {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRuleDraftService drafts = s.bean(WorkRuleDraftService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        ProjectService projects = s.bean(ProjectService.class);
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        WorkRuleReadRepository readRepo = s.bean(WorkRuleReadRepository.class);

        String sh1 = "CONA" + s.code();
        String sh2 = "CONB" + s.code();
        sets.addSharedSet(sh1, "Concurrent A", TestOwners.OWNER);
        sets.addSharedSet(sh2, "Concurrent B", TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), sh1, 10, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), sh2, 20, TestOwners.OWNER);

        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            final int n = i;
            tasks.add(() -> {
                drafts.saveDraftAsOwner(sh1, new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                        List.of("GENERAL"), "ALL", "PROCESS", null, null, null, n * 10, "A-" + n, "Body A-" + n),
                        TestOwners.OWNER);
                publish.publishAsOwner(sh1, "concurrent publish A " + n, null, TestOwners.OWNER);
                return "pubA-" + n;
            });
            tasks.add(() -> {
                drafts.saveDraftAsOwner(sh2, new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                        List.of("GENERAL"), "ALL", "PROCESS", null, null, null, n * 10, "B-" + n, "Body B-" + n),
                        TestOwners.OWNER);
                publish.publishAsOwner(sh2, "concurrent publish B " + n, null, TestOwners.OWNER);
                return "pubB-" + n;
            });
        }
        tasks.add(() -> {
            projects.add(new ProjectCommand("con-p-" + s.code(), "CONP" + s.code(), "Concurrent Proj"),
                    TestOwners.OWNER);
            return "newProj";
        });
        tasks.add(() -> {
            attrs.set(s.projectId(),
                    List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "ACK")),
                    null, TestOwners.OWNER);
            return "enforce";
        });

        List<Outcome<String>> outcomes = Parallel.all(tasks, 6);
        for (Outcome<String> o : outcomes) {
            if (!o.succeeded()) {
                // Only expected domain TransitionException(NO_CHANGE) if another thread already published our draft
                assertThat(o.failure()).isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.NO_CHANGE));
            }
        }
        // Verify that project_rules_rev runs from 1 to the head without a gap
        long headRev = readRepo.findHead(s.projectId()).orElseThrow().revNo();
        assertThat(headRev).isGreaterThanOrEqualTo(2L);
        for (long r = 1; r <= headRev; r++) {
            assertThat(readRepo.compositionOf(s.projectId(), r)).isNotEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8875")
    @Test
    @DisplayName("Concurrent rules_enforce=CHECK vs verification_required=false never leaves invalid (CHECK, false) state")
    void concurrentCheckAndVerificationRequiredSerialized(Scenario s) {
        s.requireVerification();
        ProjectAttributeService attrs = s.bean(ProjectAttributeService.class);
        ProjectService projects = s.bean(ProjectService.class);
        WorkRuleEnforcementPolicy policy = s.bean(WorkRuleEnforcementPolicy.class);
        VerificationRepository verRepo = s.bean(VerificationRepository.class);

        for (int round = 0; round < 5; round++) {
            // Reset to (NONE, verify_required=true)
            attrs.set(s.projectId(),
                    List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "NONE")),
                    null, TestOwners.OWNER);
            projects.setVerificationRequired(s.projectId(), true, TestOwners.OWNER);

            List<Outcome<String>> outcomes = Parallel.all(List.of(
                    () -> {
                        attrs.set(s.projectId(),
                                List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, "CHECK")),
                                null, TestOwners.OWNER);
                        return "CHECK";
                    },
                    () -> {
                        projects.setVerificationRequired(s.projectId(), false, TestOwners.OWNER);
                        return "DISABLE_VER";
                    }));

            long ok = outcomes.stream().filter(Outcome::succeeded).count();
            assertThat(ok).isEqualTo(1);
            RulesEnforce enforce = policy.currentForGate(s.projectId());
            boolean verifyReq = verRepo.verifyRequired(s.projectId());
            assertThat(enforce == RulesEnforce.CHECK && !verifyReq)
                    .as("invalid (CHECK, verify_required=false) combination must never commit")
                    .isFalse();
        }
    }
}
