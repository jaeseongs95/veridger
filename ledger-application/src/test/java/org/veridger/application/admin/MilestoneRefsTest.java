// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.MilestoneStatus;

/** The milestone a write names by its id, by its current name or by both. */
@VeridgerKind("UNIT")
class MilestoneRefsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0990")
    @Test
    @DisplayName("MSO-23: a milestone is found by its id or by its name (blank values name none); neither is REQUIRED on milestone; an unknown id or name is NOT_FOUND naming it; an id with another name is MUST_MATCH on milestone_id with the current name, with its current name it is found")
    void aMilestoneIsNamedByIdOrName() {
        MilestoneRepository repo = mock(MilestoneRepository.class);
        MilestoneRefs refs = new MilestoneRefs(repo);
        MilestoneRepository.Stored stored = new MilestoneRepository.Stored("m-1", "2.0", null, MilestoneStatus.ACTIVE, 3L, 0L);
        when(repo.findById("p", "m-1")).thenReturn(Optional.of(stored));
        when(repo.findById("p", "m-9")).thenReturn(Optional.empty());
        when(repo.find("p", "2.0")).thenReturn(Optional.of(stored));
        when(repo.find("p", "1.0")).thenReturn(Optional.empty());

        assertThat(refs.require("p", "m-1", null).sortOrder()).isEqualTo(3L);
        assertThat(refs.require("p", " ", "2.0").id()).isEqualTo("m-1");
        assertThat(refs.require("p", "m-1", "2.0").name()).isEqualTo("2.0");

        ValidationIssue none = catchThrowableOfType(ValidationException.class, () -> refs.require("p", null, " "))
                .issues().getFirst();
        assertThat(none.path()).isEqualTo("milestone");
        assertThat(none.reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(catchThrowableOfType(LookupException.class, () -> refs.require("p", "m-9", null)).args())
                .containsExactly("milestone", "m-9");
        assertThat(catchThrowableOfType(LookupException.class, () -> refs.require("p", null, "1.0")).args())
                .containsExactly("milestone", "1.0");
        ValidationIssue stale = catchThrowableOfType(ValidationException.class, () -> refs.require("p", "m-1", "1.0"))
                .issues().getFirst();
        assertThat(stale.path()).isEqualTo("milestone_id");
        assertThat(stale.reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(stale.reasonArgs()).containsExactly("2.0");
    }
}
