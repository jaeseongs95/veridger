// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.SessionAccessView.ProjectGrantRow;
import org.veridger.admin.console.SessionAccessView.SessionCard;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;

/** What the card of a session says of the grants the session holds. */
@VeridgerKind("UNIT")
class SessionAccessViewTest {

    private static final String AUTHOR = "claude:table";
    private static final String PROJECT = "p1";
    private static final Instant NOW = Instant.parse("2026-07-01T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7314")
    @Test
    @DisplayName("a session card answers the grants of a project it holds some on, and nothing for another project")
    void theCardAnswersTheRowOfAProject() {
        SessionCard card = SessionAccessView.build(List.of(grant(Scope.READ)), List.of(PROJECT), List.of(AUTHOR)).getFirst();

        assertThat(card.on(PROJECT)).isEqualTo(rowOf(Scope.READ));
        assertThat(card.on("p2")).isNull();
    }

    private static ProjectGrantRow rowOf(Scope... scopes) {
        List<SessionGrant> grants = Arrays.stream(scopes).map(SessionAccessViewTest::grant).toList();
        return SessionAccessView.build(grants, List.of(PROJECT), List.of(AUTHOR)).getFirst().projects().getFirst();
    }

    private static SessionGrant grant(Scope scope) {
        AuthorId author = AuthorId.of(AUTHOR);
        ProjectId project = ProjectId.of(PROJECT);
        return new SessionGrant((long) scope.ordinal(), author, project, scope, author, NOW, null, null, null,
                null, SessionGrant.liveKey(author, project, scope));
    }
}
