// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.veridger.apptest.Refusals.refusal;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.testing.TestOwners;

@VeridgerKind("UNIT")
class SessionAliasServiceTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7609")
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Session name"})
    @DisplayName("a grant without a session is refused on the author, with or without a name, and nothing is granted")
    void aGrantNeedsASession(@Nullable String name) {
        LedgerSessionRepository sessions = mock(LedgerSessionRepository.class);
        GrantService grants = mock(GrantService.class);
        SessionAliasService aliases = new SessionAliasService(sessions, grants, mock(OwnerAuditWriter.class));
        GrantCommand command = new GrantCommand(null, "P1", List.of("read"), null, null);

        assertThatThrownBy(() -> aliases.grant(command, name, null, TestOwners.OWNER))
                .satisfies(refusal("author", ValidationReason.REQUIRED));
        verifyNoInteractions(sessions, grants);
    }
}
