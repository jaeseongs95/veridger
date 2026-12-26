// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.application.support.LockRow.lockedWhileWaitingFor;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LinkedSetOrder;
import org.veridger.application.support.LockRow;
import org.veridger.application.support.Scenario;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.testing.TestOwners;

/**
 * The order of the locks of the changes of the rules, and CHECK against verification_required, made deterministic by the lock of
 * the database: a second connection holds a row and the change under test is waited for ({@link LockRow}, {@link HeldTransaction}).
 */
@VeridgerKind("INT")
@LedgerServiceTest
class WorkRuleConcurrencyTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8874")
    @Test
    @DisplayName("A reorder of the linked sets and a publish lock their rows in the one order: the structure row, the sets by their code whatever order the caller names, then the head of the project")
    void changesOfTheRulesLockInTheOneOrder(Scenario s) throws Exception {
        WorkRuleSetService sets = s.bean(WorkRuleSetService.class);
        WorkRulePublishService publish = s.bean(WorkRulePublishService.class);
        String a = "CONA" + s.code();
        String b = "CONB" + s.code();
        sets.addSharedSet(a, "Concurrent A", TestOwners.OWNER);
        sets.addSharedSet(b, "Concurrent B", TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), a, 10, TestOwners.OWNER);
        sets.linkSharedSet(s.projectId(), b, 20, TestOwners.OWNER);
        LockRow structure = new LockRow("work_rule_lock", "lock_id", 1);
        LockRow setA = new LockRow("work_rule_set", "set_code", a);
        LockRow setB = new LockRow("work_rule_set", "set_code", b);
        List<LockRow> rows = List.of(structure, setA, setB, new LockRow("project_rules_head", "project_id", s.projectId()));

        assertThat(lockedWhileWaitingFor(s, rows, rows.indexOf(setB),
                () -> sets.reorderLinkedSets(s.projectId(), List.of(b, a), LinkedSetOrder.shown(s.bean(WorkRuleReadService.class), s.projectId()), TestOwners.OWNER)))
                .as("a reorder that names the later set first").containsExactly(structure, setA, setB);

        s.stageDraft(a, new DraftInput(null, WorkRuleDraftAction.ADD, "SHOULD",
                List.of("GENERAL"), "ALL", "PROCESS", null, null, null, 10, "A-1", "Body A-1"));
        assertThat(lockedWhileWaitingFor(s, rows, rows.indexOf(setA),
                () -> publish.publishAsOwner(a, Scenario.REASON, null, TestOwners.OWNER)))
                .as("a publish").containsExactly(structure, setA);
    }

    private static boolean enforce(Scenario s, RulesEnforce mode) {
        return s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(ProjectAttrInput.single(ProjectAttrDef.RULES_ENFORCE, mode.name())), null, TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8875")
    @Test
    @DisplayName("Of rules_enforce=CHECK and verification_required=false at the same time, the one that comes second waits for the first and is refused: the end of the verification with RULES_CHECK_NEEDS_VERIFICATION, CHECK because the project changed and, sent again, with that reason too, so the two are never in effect together")
    void checkAndVerificationOffExcludeEachOther(Scenario s) throws Exception {
        s.requireVerification();
        WorkRuleEnforcementPolicy policy = s.bean(WorkRuleEnforcementPolicy.class);
        VerificationRepository verRepo = s.bean(VerificationRepository.class);

        HeldTransaction<Boolean> checking = HeldTransaction.start(s.ctx(), () -> enforce(s, RulesEnforce.CHECK));
        checking.commitBefore(() -> {
            Expect.refused(() -> s.setVerificationRequired(s.projectId(), false),
                    "verification_required", ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
            return Boolean.TRUE;
        });
        assertThat(policy.currentForGate(s.projectId())).isEqualTo(RulesEnforce.CHECK);
        assertThat(verRepo.verifyRequired(s.projectId())).isTrue();

        enforce(s, RulesEnforce.NONE);
        HeldTransaction<Boolean> disabling = HeldTransaction.start(s.ctx(), () -> {
            s.setVerificationRequired(s.projectId(), false);
            return Boolean.TRUE;
        });
        disabling.commitBefore(() -> {
            Expect.fails(() -> enforce(s, RulesEnforce.CHECK), ConflictCode.CONCURRENT_MODIFICATION);
            return Boolean.TRUE;
        });
        Expect.refused(() -> enforce(s, RulesEnforce.CHECK), "attributes." + ProjectAttrDef.RULES_ENFORCE,
                ValidationReason.RULES_CHECK_NEEDS_VERIFICATION);
        assertThat(policy.currentForGate(s.projectId())).isEqualTo(RulesEnforce.NONE);
        assertThat(verRepo.verifyRequired(s.projectId())).isFalse();
    }
}
