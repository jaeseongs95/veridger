// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/** DOM-045: the verification states, the review returns and the reversal of a return. */
@VeridgerKind("UNIT")
class LifecycleStateTest {

    private static final String REASON = "a reason of enough length";

    private static HistoryEntry create() {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.OWNER, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, REASON, null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null);
    }

    private static HistoryEntry transition(String from, String to, Channel channel) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.OWNER, channel.login(), ActorAssurance.DECLARED,
                HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.TRANSITION, from, to, JsonDocument.EMPTY_OBJECT,
                JsonDocument.EMPTY_OBJECT, REASON, null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2144")
    @DisplayName("DOM-045 verification state check across all entities")
    void verificationOfStoredStates() {
        assertThat(LifecycleState.isVerification(HistoryEntity.TASK, "VERIFIED")).isTrue();
        assertThat(LifecycleState.isVerification(HistoryEntity.SPEC, "VERIFIED")).isTrue();
        assertThat(LifecycleState.isVerification(HistoryEntity.ISSUE, "VERIFIED")).isTrue();
        assertThat(LifecycleState.isVerification(HistoryEntity.CRITERION, "MET")).as("a state of the history only").isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.SPEC, "COMPLETED")).isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.TASK, "ACTIVE")).isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.TASK, "MET")).isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.TASK, "not a state")).isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.TASK, null)).isFalse();
        assertThat(LifecycleState.isVerification(HistoryEntity.DELIVERABLE, "VERIFIED")).isFalse();

        assertThat(transition("RESOLVED", "VERIFIED", Channel.REVIEWER).involvesVerification()).isTrue();
        assertThat(transition("VERIFIED", "OPEN", Channel.AUTHOR).involvesVerification()).isTrue();
        assertThat(transition("OPEN", "DISPUTED", Channel.AUTHOR).involvesVerification()).isFalse();
        assertThat(create().involvesVerification()).isFalse();
        Expect.assertNotStorable(transition("RESOLVED", "VERIFIED", Channel.AUTHOR),
                "login", ValidationReason.VERIFICATION_NEEDS_REVIEWER_CHANNEL);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2137")
    @DisplayName("the undoing of a return is a review decision, whatever the entity; a return goes back from the reported state to the "
            + "working one; a verifying or reported move by the reviewer involves verification, the author may not verify")
    void reversalOfAReturnIsAReviewDecision() {
        assertThat(LifecycleState.isReviewReversal("OPEN", "RESOLVED")).isTrue();
        assertThat(LifecycleState.isReviewReversal("OPEN", "VERIFIED")).isTrue();
        assertThat(LifecycleState.isReviewReversal("ACTIVE", "COMPLETED")).isTrue();
        assertThat(LifecycleState.isReviewReversal("ACTIVE", "VERIFIED")).isTrue();
        assertThat(LifecycleState.isReviewReversal("OPEN", "DISPUTED")).isFalse();
        assertThat(LifecycleState.isReviewReversal("RESOLVED", "OPEN")).isFalse();
        assertThat(LifecycleState.isReviewReversal("PLANNED", "VERIFIED")).isFalse();
        assertThat(LifecycleState.isReviewReversal(null, "VERIFIED")).isFalse();
        assertThat(LifecycleState.reportedStateOf("OPEN")).isEqualTo("RESOLVED");
        assertThat(LifecycleState.reportedStateOf("ACTIVE")).isEqualTo("COMPLETED");
        for (String invalid : java.util.Arrays.asList(null, "", "BOGUS", "RESOLVED", "COMPLETED", "PLANNED")) {
            assertThatThrownBy(() -> LifecycleState.reportedStateOf(invalid))
                    .as("invalid returned state: %s", invalid)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("not a review-returned working state");
        }
        assertThat(LifecycleState.isReviewReturn("RESOLVED", "OPEN")).isTrue();
        assertThat(LifecycleState.isReviewReturn("COMPLETED", "ACTIVE")).isTrue();
        assertThat(LifecycleState.isReviewReturn("OPEN", "RESOLVED")).isFalse();
        assertThat(LifecycleState.isReviewReturn(null, "OPEN")).isFalse();

        assertThat(transition("OPEN", "RESOLVED", Channel.REVIEWER).involvesVerification()).isTrue();
        assertThat(transition("OPEN", "VERIFIED", Channel.REVIEWER).involvesVerification()).isTrue();
        assertThat(transition("OPEN", "RESOLVED", Channel.AUTHOR).involvesVerification()).isFalse();
        Expect.assertNotStorable(transition("OPEN", "VERIFIED", Channel.AUTHOR),
                "login", ValidationReason.VERIFICATION_NEEDS_REVIEWER_CHANNEL);
    }
}
