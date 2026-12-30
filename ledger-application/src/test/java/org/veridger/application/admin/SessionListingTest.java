// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionSort;
import org.veridger.database.repository.SessionStatus;
import org.veridger.domain.model.LedgerSession;

/** The grants list types of the application and the session repository types the service turns them into. */
@VeridgerKind("UNIT")
class SessionListingTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1238")
    @ParameterizedTest
    @EnumSource(SessionListStatus.class)
    @DisplayName("FUP-24: a narrowing reaches the repository with the same text, host, projects, scopes and status, for any "
            + "author")
    void fup24_filterIsTheSameNarrowing(SessionListStatus status) {
        SessionListFilter filter = new SessionListFilter("rev", List.of("claude"), List.of("p1"), List.of("ISSUE"), null)
                .withStatus(status);

        assertThat(SessionListing.filter(filter)).isEqualTo(new SessionFilter("rev", List.of("claude"), List.of("p1"),
                List.of("ISSUE"), SessionStatus.valueOf(status.name()), null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1235")
    @Test
    @DisplayName("FUP-24: no narrowing is the repository's no narrowing, and the enums name the same values")
    void fup24_allIsAll() {
        assertThat(SessionListing.filter(SessionListFilter.ALL)).isEqualTo(SessionFilter.ALL);
        assertThat(SessionListFilter.ALL.withStatus(SessionListStatus.GRANTED).status()).isEqualTo(SessionListStatus.GRANTED);
        assertThat(Arrays.stream(SessionListStatus.values()).map(Enum::name))
                .containsExactlyElementsOf(Arrays.stream(SessionStatus.values()).map(Enum::name).toList());
        assertThat(Arrays.stream(SessionListSort.values()).map(Enum::name))
                .containsExactlyElementsOf(Arrays.stream(SessionSort.values()).map(Enum::name).toList());
        for (SessionListSort sort : SessionListSort.values()) {
            assertThat(SessionListing.sort(sort)).isEqualTo(SessionSort.valueOf(sort.name()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1236")
    @Test
    @DisplayName("FUP-24: a place in the list goes to the repository and back unchanged; no place (the first page) stays none")
    void fup24_keyRoundTrip() {
        SessionListKey byAlias = new SessionListKey("review", null, "claude:a");
        SessionListKey byTime = new SessionListKey(null, AT, "codex:b");

        assertThat(SessionListing.key(byAlias)).isEqualTo(new LedgerSessionRepository.SessionKey("review", null, "claude:a"));
        assertThat(SessionListing.key(SessionListing.key(byTime))).isEqualTo(byTime);
        assertThat(SessionListing.key((SessionListKey) null)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1237")
    @Test
    @DisplayName("FUP-24: a listed session row comes back with the same session, last use, earliest end and alias key")
    void fup24_rowIsTheSameSession() {
        LedgerSession session = new LedgerSession("claude:a", 2L, "Review", LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0L,
                AT);

        assertThat(SessionListing.row(new LedgerSessionRepository.ListedSession(session, AT, AT.plusSeconds(60), "review")))
                .isEqualTo(new ListedSession(session, AT, AT.plusSeconds(60), "review"));
    }
}
