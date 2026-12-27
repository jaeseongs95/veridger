// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.ProjectCode;

/** The ids of a work rule, a rule set and a proposal. */
@VeridgerKind("UNIT")
class WorkRuleIdTest {

    private static void assertSingleReason(ValidationException e, String field, ValidationReason reason) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo(field);
        assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2209")
    @DisplayName("WorkRuleId, WorkRuleProposalId, WorkRuleSetCode handle null inputs and custom field names")
    void identifierNullAndFieldValidation() {
        assertThatThrownBy(() -> WorkRuleId.of(null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "rule_id", ValidationReason.WORK_RULE_ID_FORMAT));
        for (String noId : new @Nullable String[] {null, "INVALID"}) {
            assertThatThrownBy(() -> WorkRuleId.of("overrides_rule_id", noId)).as("%s", noId)
                    .isInstanceOfSatisfying(ValidationException.class,
                            e -> assertSingleReason(e, "overrides_rule_id", ValidationReason.WORK_RULE_ID_FORMAT));
        }
        assertThat(WorkRuleId.of("overrides_rule_id", "DEMO-R-0001").value()).isEqualTo("DEMO-R-0001");
        assertThat(WorkRuleId.parse(null)).isEmpty();

        assertThatThrownBy(() -> WorkRuleProposalId.of(null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "proposal_id", ValidationReason.WORK_RULE_PROPOSAL_ID_FORMAT));
        assertThat(WorkRuleProposalId.of("DEMO-P-0001").value()).isEqualTo("DEMO-P-0001");
        assertThat(WorkRuleProposalId.parse(null)).isEmpty();
        assertThat(WorkRuleProposalId.parse("DEMO-R-0001")).isEmpty();

        assertThatThrownBy(() -> WorkRuleSetCode.of((String) null))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "set_code", ValidationReason.MUST_MATCH));
        assertThat(WorkRuleSetCode.parse(null)).isEmpty();
        assertThat(WorkRuleSetCode.parse("VALID_1")).contains(WorkRuleSetCode.of("VALID_1"));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2195")
    @DisplayName("Set code rejects hyphens, rule/proposal IDs format cleanly")
    void idsAndSetCodes() {
        assertThat(WorkRuleSetCode.of("DEMO").value()).isEqualTo("DEMO");
        assertThat(WorkRuleSetCode.of(ProjectCode.of("ALPHA_1")).value()).isEqualTo("ALPHA_1");
        assertThat(WorkRuleSetCode.parse("BAD-CODE")).isEmpty();
        assertThatThrownBy(() -> WorkRuleSetCode.of("BAD-CODE"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "set_code", ValidationReason.MUST_MATCH));

        WorkRuleId ruleId = WorkRuleId.of(WorkRuleSetCode.of("DEMO"), 1L);
        assertThat(ruleId.value()).isEqualTo("DEMO-R-0001");
        assertThat(ruleId.setCode().value()).isEqualTo("DEMO");
        assertThat(ruleId.number()).isEqualTo(1L);
        assertThat(WorkRuleId.parse("DEMO-R-0001")).contains(ruleId);
        assertThat(WorkRuleId.parse("bad")).isEmpty();
        assertThatThrownBy(() -> WorkRuleId.of("bad"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "rule_id", ValidationReason.WORK_RULE_ID_FORMAT));

        WorkRuleProposalId propId = WorkRuleProposalId.of(WorkRuleSetCode.of("DEMO"), 12L);
        assertThat(propId.value()).isEqualTo("DEMO-P-0012");
        assertThat(propId.setCode().value()).isEqualTo("DEMO");
        assertThat(propId.number()).isEqualTo(12L);
        assertThat(WorkRuleProposalId.parse("DEMO-P-0012")).contains(propId);
        assertThatThrownBy(() -> WorkRuleProposalId.of("DEMO-R-0012"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "proposal_id", ValidationReason.WORK_RULE_PROPOSAL_ID_FORMAT));
    }
}
