// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/** A grant of a scope of a project to a session. */
@VeridgerKind("UNIT")
class SessionGrantTest {

    private static final Instant NOW = DomainFixtures.NOW;

    private static final AuthorId SESSION = AuthorId.of("claude:1234abcd");

    private static final ProjectId PROJECT = ProjectId.of("p1");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5895")
    @Test
    @DisplayName("a new grant is live under the key of its author, project and scope, of session 1 unless another is given, with its "
            + "note normalised")
    void aNewGrantIsLive() {
        SessionGrant first = SessionGrant.issue(7, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, NOW.plusSeconds(60), "  note  ");
        SessionGrant third = SessionGrant.issue(8, SESSION, PROJECT, Scope.TASK_CREATE, AuthorId.OWNER, NOW, null, null, 3);

        assertThat(first.activeKey()).isEqualTo("claude:1234abcd|p1|" + Scope.ISSUE_CREATE.token())
                .isEqualTo(SessionGrant.liveKey(SESSION, PROJECT, Scope.ISSUE_CREATE));
        assertThat(first.sessionNo()).isEqualTo(1);
        assertThat(first.note()).isEqualTo(TextRule.GRANT_NOTE.optional("  note  "));
        assertThat(first.grantedBy()).isEqualTo(AuthorId.OWNER);
        assertThat(first.grantedAt()).isEqualTo(NOW);
        assertThat(first.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(first.revokedAt()).isNull();
        assertThat(first.lastUsedAt()).isNull();
        assertThat(third.sessionNo()).isEqualTo(3);
        assertThat(third.note()).isNull();
        assertThat(third.expiresAt()).isNull();
        assertThat(SessionGrant.revokedKey(7)).isEqualTo("revoked:7");
        assertThat(new SessionGrant(7L, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, null, null, null, null, "k").sessionNo())
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5896")
    @Test
    @DisplayName("a grant ends after it was given: at the same time or before is refused, a second later is kept")
    void aGrantEndsAfterItWasGiven() {
        for (Instant end : new Instant[] {NOW, NOW.minusSeconds(1)}) {
            assertThat(Expect.brokenRules(SessionGrant.issue(7, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, end, null)))
                    .extracting(ValidationIssue::reason).containsExactly(ValidationReason.MUST_BE_AFTER_GRANT_TIME);
        }
        assertThat(SessionGrant.issue(7, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, NOW.plusSeconds(1), null).expiresAt())
                .isEqualTo(NOW.plusSeconds(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7768")
    @Test
    @DisplayName("a grant and a token are not revoked before they were given; at the same time is kept")
    void nothingIsRevokedBeforeItWasGiven() {
        for (Instant revoked : new Instant[] {NOW.minusSeconds(1), NOW}) {
            SessionGrant grant = new SessionGrant(7L, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, null, revoked, null, null,
                    "revoked:7");
            SessionToken token = new SessionToken(7L, SESSION, "hash", "prefix", AuthorId.OWNER, NOW, null, revoked, null, null);
            ValidationReason[] expected = revoked.equals(NOW) ? new ValidationReason[0]
                    : new ValidationReason[] {ValidationReason.MUST_NOT_BE_BEFORE};

            assertThat(grant.inconsistencies()).extracting(ValidationIssue::reason).containsExactly(expected);
            assertThat(token.inconsistencies()).extracting(ValidationIssue::reason).containsExactly(expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5897")
    @Test
    @DisplayName("a note longer than a grant note is refused")
    void aLongNoteIsRefused() {
        String longest = "n".repeat(TextRule.GRANT_NOTE.max());
        assertThat(SessionGrant.issue(7, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, null, longest).note()).isEqualTo(longest);
        assertThatThrownBy(() -> SessionGrant.issue(7, SESSION, PROJECT, Scope.ISSUE_CREATE, AuthorId.OWNER, NOW, null, longest + "n"))
                .satisfies(refusal("grant_note", ValidationReason.MUST_BE_AT_MOST_CHARS, "500"));
    }
}
