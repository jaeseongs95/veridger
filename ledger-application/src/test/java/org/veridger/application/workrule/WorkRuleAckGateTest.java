// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.WorkRuleReadRepository.HeadRow;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleText;

/** What an author who did not acknowledge the current work rules is told. */
@VeridgerKind("UNIT")
class WorkRuleAckGateTest {

    private static final String SHA = "ab".repeat(32);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7722")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("the refusal names the project, the revision, its digest and the oldest hook that can acknowledge it, and no "
            + "placeholder is left in the text")
    void theRefusalTellsWhatToAcknowledge(String language) {
        ProjectId project = ProjectId.of("P1");
        WorkRuleReadRepository read = mock(WorkRuleReadRepository.class);
        WorkRuleEnforcementPolicy policy = mock(WorkRuleEnforcementPolicy.class);
        when(policy.currentForGate("P1")).thenReturn(RulesEnforce.ACK);
        when(read.findHead("P1")).thenReturn(Optional.of(new HeadRow("P1", 7L, SHA, 1L)));
        when(read.countActiveRulesInProjectRev("P1", 7L)).thenReturn(2);
        WorkRuleAckGate gate = new WorkRuleAckGate(read, policy);
        String pattern = ResourceBundle.getBundle("messages/ledger-errors", Locale.of(language))
                .getString(TransitionCode.RULES_NOT_ACKNOWLEDGED.messageKey());

        assertThatThrownBy(() -> gate.requireAcknowledged(AuthorId.of("codex:author-a"), Channel.AUTHOR, false,
                List.of(project), null))
                .isInstanceOfSatisfying(TransitionException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(TransitionCode.RULES_NOT_ACKNOWLEDGED);
                    assertThat(refused.args()).containsExactly("P1", "7", SHA, WorkRuleText.MIN_HOOK_VERSION);
                    assertThat(new MessageFormat(pattern, Locale.of(language)).format(refused.args().toArray()))
                            .contains("P1", "7", SHA, WorkRuleText.MIN_HOOK_VERSION).doesNotContain("{", "}");
                });
    }
}
