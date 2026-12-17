// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/** DOM-008, DOM-041: the audit reason of a write. */
class ReasonTest {

    private static HistoryEntry create(String reason) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.OWNER, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, reason, null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null);
    }

    @DisplayName("DOM-008: reason length counts characters after trim")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom008_reasonLengthCountsCharactersAfterTrim()")
    void dom008_reasonLengthCountsCharactersAfterTrim() {
        assertThat(Reason.of("x".repeat(10)).text()).hasSize(10);
        assertThat(Reason.of("x".repeat(1000)).text()).hasSize(1000);
        assertThat(Reason.of("가".repeat(10)).text()).hasSize(10);
        assertThat(Reason.of("  " + "x".repeat(10) + "  ").text()).isEqualTo("x".repeat(10));
        for (String bad : List.of("x".repeat(9), "x".repeat(1001), "x".repeat(9) + "   ", "", "          ")) {
            Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.of(bad));
        }
        Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.of(null));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.reasonBoundsAreOnePlace()")
    @DisplayName("DOM-041 the reason rule lives in Reason")
    void reasonBoundsAreOnePlace() {
        assertThat(Reason.validated("  " + "x".repeat(Reason.MIN) + "  ")).isEqualTo("x".repeat(Reason.MIN));
        Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated("x".repeat(Reason.MIN - 1)));
        Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated("x".repeat(Reason.MAX + 1)));
        Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated(null));
        for (int length : new int[] {Reason.MIN - 1, Reason.MIN, Reason.MAX, Reason.MAX + 1}) {
            String reason = "x".repeat(length);
            if (length >= Reason.MIN && length <= Reason.MAX) {
                assertThat(create(reason).reason()).isEqualTo(reason);
            } else {
                Expect.failsWith(ValidationCode.REASON_INVALID, () -> create(reason));
            }
        }
    }
}
