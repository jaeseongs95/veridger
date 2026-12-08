// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;

/** ADR-37 .. ADR-39: the id, the moves of the status and the record of an architecture decision record, without a database. */
class AdrRulesTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    @DisplayName("ADR-37: the id is <CODE>-ADR- and 4 to 18 digits; the server pads the number to four digits; parse answers empty and of refuses with ADR_ID_FORMAT for any other text")
    void theIdHasOneForm() {
        AdrId id = AdrId.of(ProjectCode.of("PG_1"), 7);
        assertThat(id.value()).isEqualTo("PG_1-ADR-0007");
        assertThat(id.projectCode().value()).isEqualTo("PG_1");
        assertThat(id.number()).isEqualTo(7);
        assertThat(AdrId.of(ProjectCode.of("P"), 123456).value()).isEqualTo("P-ADR-123456");
        assertThat(AdrId.parse("P-ADR-" + "9".repeat(18))).isPresent();
        assertThat(AdrId.parse("P-ADR-0001")).contains(AdrId.of("P-ADR-0001"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "P-ADR-001", "p-ADR-0001", "P-adr-0001", "P-ADR-0001 ", "P-I-0001", "1P-ADR-0001",
        "P-ADR-1234567890123456789", "P-ADR-00a1"})
    @DisplayName("ADR-37: a text that is not an ADR id")
    void aTextThatIsNoId(String text) {
        assertThat(AdrId.parse(text)).isEmpty();
        assertThatThrownBy(() -> AdrId.of(text)).isInstanceOfSatisfying(ValidationException.class,
                e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.ADR_ID_FORMAT));
    }

    @Test
    @DisplayName("ADR-37: no text at all is no id")
    void nullIsNoId() {
        assertThat(AdrId.parse(null)).isEmpty();
        assertThatThrownBy(() -> AdrId.of(null)).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("ADR-38: PROPOSED moves to ACCEPTED or REJECTED, ACCEPTED to SUPERSEDED or DEPRECATED, and nothing else moves; only PROPOSED is editable; the valid statuses are PROPOSED and ACCEPTED; a record is created under adr_create and changed under adr_update")
    void theStatusTable() {
        Map<AdrStatus, Set<AdrStatus>> moves = Map.of(
                AdrStatus.PROPOSED, EnumSet.of(AdrStatus.ACCEPTED, AdrStatus.REJECTED),
                AdrStatus.ACCEPTED, EnumSet.of(AdrStatus.SUPERSEDED, AdrStatus.DEPRECATED),
                AdrStatus.REJECTED, EnumSet.noneOf(AdrStatus.class),
                AdrStatus.SUPERSEDED, EnumSet.noneOf(AdrStatus.class),
                AdrStatus.DEPRECATED, EnumSet.noneOf(AdrStatus.class));
        for (AdrStatus from : AdrStatus.values()) {
            assertThat(from.next()).as(from.name()).isEqualTo(moves.get(from));
            for (AdrStatus to : AdrStatus.values()) {
                assertThat(from.allows(to)).as(from + " -> " + to).isEqualTo(moves.get(from).contains(to));
            }
            assertThat(from.editable()).as(from.name()).isEqualTo(from == AdrStatus.PROPOSED);
            assertThat(from.token()).isEqualTo(from.name());
        }
        assertThat(AdrStatus.VALID).containsExactlyInAnyOrder(AdrStatus.PROPOSED, AdrStatus.ACCEPTED);
        assertThatThrownBy(() -> AdrStatus.VALID.remove(AdrStatus.PROPOSED))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> AdrStatus.VALID.add(AdrStatus.REJECTED))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(AdrStatus.VALID::clear)
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(AdrStatus.VALID).containsExactly(AdrStatus.PROPOSED, AdrStatus.ACCEPTED);
        // a record is created under adr_create; it and its links change under adr_update
        assertThat(HistoryEntity.ADR.createScope()).isEqualTo(Scope.ADR_CREATE);
        assertThat(HistoryEntity.ADR_LINK.createScope()).isEqualTo(Scope.ADR_UPDATE);
        assertThat(HistoryEntity.ADR.updateScope()).isEqualTo(Scope.ADR_UPDATE);
        assertThat(HistoryEntity.ADR_LINK.updateScope()).isEqualTo(Scope.ADR_UPDATE);
    }

    @Test
    @DisplayName("ADR-39: a decision records its time once (a later move keeps it), names the successor it is given, empty texts are no text, and a decided record refuses a change of its text with ADR_DECIDED")
    void theRecordKeepsItsDecision() {
        Adr proposed = new Adr(AdrId.of("P-ADR-0001"), ProjectId.of("p"), "t", AdrStatus.PROPOSED, "", "d", " ", null,
                null, null, null, "", 1, T0, T0, "claude:a");
        assertThat(proposed.context()).isNull();
        assertThat(proposed.originRef()).isNull();
        proposed.requireEditable();
        Adr accepted = proposed.moved(AdrStatus.ACCEPTED, null, T0.plusSeconds(10));
        assertThat(accepted.decidedAt()).isEqualTo(T0.plusSeconds(10));
        assertThat(accepted.updatedAt()).isEqualTo(T0.plusSeconds(10));
        Adr superseded = accepted.moved(AdrStatus.SUPERSEDED, AdrId.of("P-ADR-0002"), T0.plusSeconds(20));
        assertThat(superseded.decidedAt()).isEqualTo(T0.plusSeconds(10));
        assertThat(superseded.supersededBy()).isEqualTo(AdrId.of("P-ADR-0002"));
        assertThat(superseded.supersededByText()).isEqualTo("P-ADR-0002");
        assertThat(accepted.supersededByText()).isNull();
        assertThat(superseded.withVersion(5).version()).isEqualTo(5);
        assertThatThrownBy(accepted::requireEditable).isInstanceOfSatisfying(TransitionException.class,
                e -> assertThat(e.code()).isEqualTo(TransitionCode.ADR_DECIDED));
        Adr edited = proposed.edited("t2", "c", "d2", "a", "k", "claude:b", "ref", T0.plusSeconds(1));
        assertThat(edited.title()).isEqualTo("t2");
        assertThat(edited.alternatives()).isEqualTo("a");
        assertThat(edited.ownerActorId()).isEqualTo("claude:b");
        assertThat(edited.decidedAt()).isNull();
    }
}
