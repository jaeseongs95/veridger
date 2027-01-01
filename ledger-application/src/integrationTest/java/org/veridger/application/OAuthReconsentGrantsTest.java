// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.SessionGrant;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.StoredRows;

/** A consent for an author that holds permissions already adds the missing ones and leaves the live ones as they are. */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthReconsentGrantsTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final String EXPIRY = "2026-11-05T10:30:00Z";

    private static ApprovalHandoff consent(Scenario s, String author, String... scopes) {
        return s.bean(OAuthConsentService.class).approve(new ApproveCommand(
                OAuthFlows.query(OAuthFlows.publicClient(s.ctx(), REDIRECT), REDIRECT, null), author,
                List.of(new ProjectGrantSelection(s.projectId(), List.of(scopes))), null), OAuthFlows.OWNER);
    }

    private static Map<String, SessionGrant> live(Scenario s, String author) {
        return s.bean(GrantService.class).live(author).stream()
                .collect(Collectors.toMap(grant -> grant.scope().token(), Function.identity()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9886")
    @Test
    @DisplayName("a consent keeps the expiry of a live permission, chosen again or not, and adds only what is missing")
    void theLivePermissionsStay(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        String author = "oauth:reconsent-keep-" + s.code();
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("read", "issue_create"), EXPIRY,
                "for the day"), TestOwners.OWNER);
        Map<String, SessionGrant> before = live(s, author);

        ApprovalHandoff handoff = consent(s, author, "read", "task_create");

        Map<String, SessionGrant> after = live(s, author);
        assertThat(after).containsOnlyKeys("read", "issue_create", "task_create").containsAllEntriesOf(before);
        assertThat(after.get("read").expiresAt()).isEqualTo(Instant.parse(EXPIRY));
        assertThat(after.get("task_create").expiresAt()).isNull();
        assertThat(handoff.issuedGrants()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9887")
    @Test
    @DisplayName("an expired permission is missing: a consent gives it again")
    void anExpiredPermissionIsGivenAgain(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        String author = "oauth:reconsent-expired-" + s.code();
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("read"), EXPIRY, null),
                TestOwners.OWNER);
        s.ctx().clock().set(Instant.parse("2026-11-05T11:00:00Z"));

        assertThat(consent(s, author, "read").issuedGrants()).isEqualTo(1);

        assertThat(live(s, author)).containsOnlyKeys("read");
        assertThat(live(s, author).get("read").expiresAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9888")
    @Test
    @DisplayName("a consent for a scope that stood for several permissions is refused and gives nothing")
    void aRetiredScopeIsRefused(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s.ctx(), keys);
        for (String retired : List.of("issue", "spec", "task", "deliverable")) {
            Expect.refused(() -> consent(s, "oauth:reconsent-retired", "read", retired), "scopes",
                    ValidationReason.UNKNOWN_VALUE, retired);
        }
        assertThat(live(s, "oauth:reconsent-retired")).isEmpty();
    }
}
