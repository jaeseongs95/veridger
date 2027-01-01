// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.SyncCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.SessionGrant;
import org.veridger.testing.TestOwners;

/**
 * The expiry and the note of the edit form of the permissions of a session on a project: what the owner changes in them is
 * stored for the permissions that stay as well, and what the owner leaves as the form showed it changes nothing.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class GrantSyncTermsTest {

    private static final String EARLY = "2030-01-01T00:00:00Z";
    private static final String MIDDLE = "2030-06-01T00:00:00Z";
    private static final String LATE = "2031-01-01T00:00:00Z";
    private static final List<String> SCOPES = List.of("read", "issue_create");

    private static void grant(Scenario s, String author, List<String> scopes, @Nullable String expiresAt,
            @Nullable String note) {
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), scopes, expiresAt, note), TestOwners.OWNER);
    }

    private static GrantService.SyncResult sync(Scenario s, String author, List<String> scopes, @Nullable String expiresAt,
            @Nullable String note) {
        return s.bean(GrantService.class).syncProjectScopes(new SyncCommand(author, s.projectId(), scopes, expiresAt, note,
                s.shownGrants(author)), TestOwners.OWNER);
    }

    private static Map<String, SessionGrant> live(Scenario s, String author) {
        return s.bean(GrantService.class).live(author).stream()
                .collect(Collectors.toMap(grant -> grant.scope().token(), Function.identity()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9613")
    @ParameterizedTest(name = "{0} to {1}")
    @CsvSource({MIDDLE + "," + LATE, MIDDLE + "," + EARLY, MIDDLE + ",''", "''," + MIDDLE})
    @DisplayName("a new expiry alone is stored for every permission that stays: later, earlier, removed and set")
    void theExpiryAloneIsStored(String before, String after, Scenario s) {
        String author = "claude:terms-" + Scenario.uuid();
        grant(s, author, SCOPES, before.isEmpty() ? null : before, "kept note");

        GrantService.SyncResult result = sync(s, author, SCOPES, after, "kept note");

        Instant expected = after.isEmpty() ? null : Instant.parse(after);
        assertThat(result).isEqualTo(new GrantService.SyncResult(0, 0, 2));
        assertThat(live(s, author)).hasSize(2).allSatisfy((_, grant) -> {
            assertThat(grant.expiresAt()).isEqualTo(expected);
            assertThat(grant.note()).isEqualTo("kept note");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9614")
    @Test
    @DisplayName("a new note alone is stored, and the expiry stays")
    void theNoteAloneIsStored(Scenario s) {
        String author = s.actorWithoutGrants();
        grant(s, author, SCOPES, MIDDLE, "first");

        sync(s, author, SCOPES, MIDDLE, "second");

        assertThat(live(s, author)).hasSize(2).allSatisfy((_, grant) -> {
            assertThat(grant.note()).isEqualTo("second");
            assertThat(grant.expiresAt()).isEqualTo(Instant.parse(MIDDLE));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9615")
    @Test
    @DisplayName("a form sent back as it was shown, or with nothing given, leaves every row as it is")
    void unchangedTermsKeepTheRows(Scenario s) {
        String author = s.actorWithoutGrants();
        grant(s, author, SCOPES, MIDDLE, "same");
        Map<String, SessionGrant> before = live(s, author);

        assertThat(sync(s, author, SCOPES, MIDDLE, "same")).isEqualTo(new GrantService.SyncResult(0, 0, 0));
        assertThat(sync(s, author, SCOPES, null, null)).isEqualTo(new GrantService.SyncResult(0, 0, 0));

        assertThat(live(s, author)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9616")
    @Test
    @DisplayName("a permission added to grants of different expiries leaves those expiries alone while the owner keeps the shown one")
    void addingAScopeKeepsMixedExpiries(Scenario s) {
        String author = s.actorWithoutGrants();
        grant(s, author, List.of("read"), null, null);
        grant(s, author, List.of("issue_create"), EARLY, null);
        grant(s, author, List.of("issue_update"), LATE, null);
        Map<String, SessionGrant> before = live(s, author);

        // the form shows the earliest expiry of the project
        sync(s, author, List.of("read", "issue_create", "issue_update", "task_create"), EARLY, "");

        Map<String, SessionGrant> after = live(s, author);
        assertThat(after.get("task_create").expiresAt()).isEqualTo(Instant.parse(EARLY));
        assertThat(after).containsAllEntriesOf(before);

        sync(s, author, List.of("read", "issue_create", "issue_update", "task_create"), MIDDLE, "");
        assertThat(live(s, author).values()).hasSize(4)
                .allSatisfy(grant -> assertThat(grant.expiresAt()).isEqualTo(Instant.parse(MIDDLE)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9617")
    @Test
    @DisplayName("one save revokes, adds and gives the rest the new expiry; the closed rows stay as history")
    void changesOfScopesAndTermsGoTogether(Scenario s) {
        String author = s.actorWithoutGrants();
        grant(s, author, List.of("read", "issue_create"), MIDDLE, "n");

        assertThat(sync(s, author, List.of("read", "task_create"), LATE, "n"))
                .isEqualTo(new GrantService.SyncResult(1, 1, 1));

        assertThat(live(s, author)).containsOnlyKeys("read", "task_create")
                .allSatisfy((_, grant) -> assertThat(grant.expiresAt()).isEqualTo(Instant.parse(LATE)));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ? AND revoked_at IS NOT NULL")
                .param(author).query(Long.class).single()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10284")
    @ParameterizedTest(name = "{1}")
    @CsvSource({"'\t',U+0009", "'\u000B',U+000B", "'\u001F',U+001F", "'\u202E',U+202E"})
    @DisplayName("an expiry of a character that does not show is refused and does not remove the expiry")
    void anInvisibleExpiryIsNotNoExpiry(String expiresAt, String named, Scenario s) {
        String author = "claude:terms-invisible-" + Scenario.uuid();
        grant(s, author, SCOPES, MIDDLE, null);
        Map<String, SessionGrant> before = live(s, author);

        Expect.refused(() -> sync(s, author, SCOPES, expiresAt, null), "expires_at",
                ValidationReason.CONTAINS_CONTROL_CHAR, named);

        assertThat(live(s, author)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9618")
    @Test
    @DisplayName("an expiry in the past is refused and changes nothing")
    void aPastExpiryIsRefused(Scenario s) {
        String author = s.actorWithoutGrants();
        grant(s, author, SCOPES, MIDDLE, null);
        Map<String, SessionGrant> before = live(s, author);

        Expect.refused(() -> sync(s, author, SCOPES, "2020-01-01T00:00:00Z", null), "expires_at",
                ValidationReason.MUST_BE_AFTER_GRANT_TIME);

        assertThat(live(s, author)).isEqualTo(before);
    }
}
