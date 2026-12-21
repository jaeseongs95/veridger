// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Tokens;

/** Whether a project enforces its work rules, and the tokens of the work rule sets. */
class RulesEnforceTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.rulesEnforceAndEnumTokens()")
    @DisplayName("RulesEnforce and work-rule state/kind enums implement closed Token parsing and fail-closed lookup")
    void rulesEnforceAndEnumTokens() {
        assertThat(RulesEnforce.CHECK.requiresAck()).isTrue();
        assertThat(RulesEnforce.find(null)).isEmpty();
        assertThat(RulesEnforce.find("  ")).isEmpty();
        assertThat(RulesEnforce.find(" ACK ")).contains(RulesEnforce.ACK);
        assertThat(RulesEnforce.find("UNKNOWN")).isEmpty();
        assertThat(RulesEnforce.parseStored("   ")).isEqualTo(RulesEnforce.NONE);

        assertThat(Tokens.parse("enforce", "CHECK", RulesEnforce.values())).isEqualTo(RulesEnforce.CHECK);
        assertThat(Tokens.parse("state", "PENDING", WorkRuleProposalState.values()))
                .isEqualTo(WorkRuleProposalState.PENDING);
        assertThat(Tokens.parse("state", "RETIRED", WorkRuleSetState.values())).isEqualTo(WorkRuleSetState.RETIRED);
        assertThat(Tokens.parse("kind", "SHARED", WorkRuleSetKind.values())).isEqualTo(WorkRuleSetKind.SHARED);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainTest.rulesEnforceClosedSet()")
    @DisplayName("RulesEnforce is a closed set that fails closed on unknown stored values")
    void rulesEnforceClosedSet() {
        assertThat(RulesEnforce.parseStored(null)).isEqualTo(RulesEnforce.NONE);
        assertThat(RulesEnforce.parseStored("NONE").requiresAck()).isFalse();
        assertThat(RulesEnforce.parseStored("ACK").requiresAck()).isTrue();
        assertThat(RulesEnforce.parseStored("ACK").requiresCheck()).isFalse();
        assertThat(RulesEnforce.parseStored("CHECK").requiresCheck()).isTrue();
        assertThatThrownBy(() -> RulesEnforce.parseStored("STRICT"))
                .isInstanceOf(ValidationException.class);

        ProjectAttrDef def = ProjectAttrDef.of(ProjectAttrDef.RULES_ENFORCE, "규칙 집행", "Rules enforcement",
                AttributeFormat.CODE, CodeGroup.RULES_ENFORCEMENT, false, false, false, true, 1, "NONE", null, 40,
                CodeState.ACTIVE, 0L, AuthorId.OWNER, Instant.EPOCH);
        ProjectAttributes defaultAttrs = new ProjectAttributes("P1", List.of(def), List.of());
        assertThat(defaultAttrs.rulesEnforce()).isEqualTo(RulesEnforce.NONE);
        ProjectAttributes invalidAttrs = new ProjectAttributes("P1", List.of(def),
                List.of(ProjectAttrValue.ofCode(ProjectAttrDef.RULES_ENFORCE, CodeGroup.RULES_ENFORCEMENT,
                        CodeValue.of("UNKNOWN"), false)));
        assertThatThrownBy(invalidAttrs::rulesEnforce).isInstanceOf(ValidationException.class);
    }
}
