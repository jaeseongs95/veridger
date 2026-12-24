// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;
import org.veridger.testing.TestOwners;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.WhoamiService.GrantView;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;

/** SVC-GRT-01 to SVC-GRT-05 and SVC-GRT-11 to SVC-GRT-15 (SVC-GRT-06 needs both databases and is in the race test). */
@VeridgerKind("INT")
@LedgerServiceTest
class GrantProjectTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8275")
    @Test
    @DisplayName("SVC-GRT-01: one row per scope, an earlier live grant of the same key is closed, nothing is deleted")
    void grt01_grant(Scenario s) {
        String author = "claude:grt01";
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("issue_create"), null, "first"),
                TestOwners.OWNER);
        List<Long> ids = s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(),
                List.of("issue_create", "task_create"), "2030-01-01T00:00:00Z", "second"), TestOwners.OWNER);
        assertThat(ids).hasSize(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ? AND grant_scope = 'ISSUE_CREATE'")
                .param(author).query(Long.class).single()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ? AND grant_scope = 'ISSUE_CREATE' "
                + "AND revoked_at IS NULL").param(author).query(Long.class).single()).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ? AND granted_by = 'user:owner'")
                .param(author).query(Long.class).single()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8276")
    @Test
    @DisplayName("direct grant works for any valid <vendor>:<session_id> without session key or session token prerequisites")
    void directGrantWorksWithoutKeyOrToken(Scenario s) {
        String author = "codex:direct-session-1";
        List<Long> ids = s.bean(GrantService.class).grant(
                new GrantCommand(author, s.projectId(), List.of("issue_create", "task_create"), null, null), TestOwners.OWNER);
        assertThat(ids).hasSize(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ?")
                .param(author).query(Long.class).single()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'GRANT_ISSUED' "
                + "AND subject LIKE ? || '|%'").param(author).query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8277")
    @Test
    @DisplayName("SVC-GRT-13: an unknown project and an empty scope list keep their codes")
    void grt13_earlierRefusalsKeepTheirCodes(Scenario s) {
        String author = "claude:grt13";
        GrantService grants = s.bean(GrantService.class);
        Expect.fails(() -> grants.grant(new GrantCommand(author, "nowhere", List.of("issue_create"), null, null),
                TestOwners.OWNER), LookupCode.NOT_FOUND);
        Expect.refused(() -> grants.grant(new GrantCommand(author, s.projectId(), List.of(), null, null),
                TestOwners.OWNER), "scopes", ValidationReason.MUST_NAME_A_SCOPE);
    }

    /** A grant request that must be refused, and why. */
    record Bad(String name, GrantCommand command, Consumer<Throwable> expected) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Bad> badGrants() {
        List<String> issue = List.of("issue_create");
        return Stream.of(
                new Bad("author without a vendor", new GrantCommand("someone", "P", issue, null, null),
                        failedWith(TrustCode.AUTHOR_ID_FORMAT, "someone")),
                new Bad("no scope", new GrantCommand("claude:x", "P", List.of(), null, null),
                        refusal("scopes", ValidationReason.MUST_NAME_A_SCOPE)),
                new Bad("unknown scope", new GrantCommand("claude:x", "P", List.of("write"), null, null),
                        refusal("scopes", ValidationReason.UNKNOWN_VALUE, "write")),
                new Bad("a retired scope that stood for several", new GrantCommand("claude:x", "P", List.of("issue"), null,
                        null), refusal("scopes", ValidationReason.UNKNOWN_VALUE, "issue")),
                new Bad("unknown project", new GrantCommand("claude:x", "nowhere", issue, null, null),
                        failedWith(LookupCode.NOT_FOUND, "project", "nowhere")),
                new Bad("note of 501 characters", new GrantCommand("claude:x", "P", issue, null, "n".repeat(501)),
                        refusal("grant_note", ValidationReason.MUST_BE_AT_MOST_CHARS, "500")),
                new Bad("an expiry in the past", new GrantCommand("claude:x", "P", issue, "2020-01-01T00:00:00Z",
                        null), refusal("expires_at", ValidationReason.MUST_BE_AFTER_GRANT_TIME)),
                new Bad("an expiry without a zone", new GrantCommand("claude:x", "P", issue, "2030-01-01T00:00:00",
                        null), refusal("expires_at", ValidationReason.MUST_BE_ISO_8601_INSTANT)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8278")
    @ParameterizedTest
    @MethodSource("badGrants")
    @DisplayName("SVC-GRT-02: invalid grants are refused")
    void grt02_validation(Bad bad, Scenario s) {
        GrantCommand c = bad.command();
        GrantCommand onProject = new GrantCommand(c.author(), "P".equals(c.project()) ? s.projectId() : c.project(),
                c.scopes(), c.expiresAt(), c.note());
        Expect.ends(() -> s.bean(GrantService.class).grant(onProject, TestOwners.OWNER), bad.expected());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8279")
    @Test
    @DisplayName("SVC-GRT-03: a revoke closes exactly the matching live grants and counts them")
    void grt03_revoke(Scenario s) {
        String author = "claude:grt03";
        String other = s.otherProject();
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("issue_create", "task_create"), null,
                null), TestOwners.OWNER);
        s.bean(GrantService.class).grant(new GrantCommand(author, other, List.of("issue_create"), null, null), TestOwners.OWNER);
        assertThat(s.bean(GrantService.class).revoke(new RevokeCommand(author, s.projectId(), "issue_create"), TestOwners.OWNER))
                .isEqualTo(1);
        assertThat(s.bean(GrantService.class).revoke(new RevokeCommand(author, s.projectId(), null), TestOwners.OWNER)).isEqualTo(1);
        assertThat(s.bean(GrantService.class).revoke(new RevokeCommand(author, null, null), TestOwners.OWNER)).isEqualTo(1);
        assertThat(s.bean(GrantService.class).revoke(new RevokeCommand(author, null, null), TestOwners.OWNER)).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ?")
                .param(author).query(Long.class).single()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8280")
    @Test
    @DisplayName("SVC-GRT-03: a scope without a project is refused")
    void grt03_scopeNeedsAProject(Scenario s) {
        Expect.refused(() -> s.bean(GrantService.class).revoke(new RevokeCommand("claude:x", null, "issue_create"), TestOwners.OWNER),
                "project", ValidationReason.REQUIRED_WITH_SCOPE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8281")
    @Test
    @DisplayName("SVC-GRT-04: whoami lists the live grants only, by project and scope")
    void grt04_whoami(Scenario s) {
        String author = "claude:grt04";
        String other = s.otherProject();
        s.bean(GrantService.class).grant(new GrantCommand(author, other, List.of("task_create"), null, null), TestOwners.OWNER);
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("task_create", "issue_create"),
                "2030-01-01T00:00:00Z", null), TestOwners.OWNER);
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("deliverable_create"),
                "2026-11-05T10:30:00Z", null), TestOwners.OWNER);
        s.bean(GrantService.class).revoke(new RevokeCommand(author, other, "task_create"), TestOwners.OWNER);
        s.ctx().clock().set(Instant.parse("2026-11-05T11:00:00Z"));
        var whoami = s.bean(WhoamiService.class).whoami(author, Channel.AUTHOR);
        assertThat(whoami.grants()).containsExactly(new GrantView(s.projectId(), "issue_create",
                Instant.parse("2030-01-01T00:00:00Z")), new GrantView(s.projectId(), "task_create",
                Instant.parse("2030-01-01T00:00:00Z")));
        assertThat(whoami.authorFormatOk()).isTrue();
        assertThat(whoami.canVerifyLogin()).isFalse();
        assertThat(whoami.login()).isEqualTo("ledger_author");
        assertThat(s.bean(WhoamiService.class).whoami(author, Channel.REVIEWER).canVerifyLogin()).isTrue();

        // Live verify grant activates canVerifyLogin and reviewer login label; expiry or revoke reverts to false/ledger_author
        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("verify"),
                "2026-11-05T11:30:00Z", null), TestOwners.OWNER);
        var withLiveVerify = s.bean(WhoamiService.class).whoami(author, Channel.AUTHOR);
        assertThat(withLiveVerify.canVerifyLogin()).isTrue();
        assertThat(withLiveVerify.login()).isEqualTo("ledger_reviewer");

        s.ctx().clock().set(Instant.parse("2026-11-05T12:00:00Z"));
        var withExpiredVerify = s.bean(WhoamiService.class).whoami(author, Channel.AUTHOR);
        assertThat(withExpiredVerify.canVerifyLogin()).isFalse();
        assertThat(withExpiredVerify.login()).isEqualTo("ledger_author");

        s.bean(GrantService.class).grant(new GrantCommand(author, s.projectId(), List.of("verify"),
                "2030-01-01T00:00:00Z", null), TestOwners.OWNER);
        assertThat(s.bean(WhoamiService.class).whoami(author, Channel.AUTHOR).canVerifyLogin()).isTrue();

        s.bean(GrantService.class).revoke(new RevokeCommand(author, s.projectId(), "verify"), TestOwners.OWNER);
        var afterRevoke = s.bean(WhoamiService.class).whoami(author, Channel.AUTHOR);
        assertThat(afterRevoke.canVerifyLogin()).isFalse();
        assertThat(afterRevoke.login()).isEqualTo("ledger_author");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8282")
    @Test
    @DisplayName("SVC-GRT-04: a malformed author gets format-not-ok and no grants")
    void grt04_malformed(Scenario s) {
        var whoami = s.bean(WhoamiService.class).whoami("claude", Channel.AUTHOR);
        assertThat(whoami.authorFormatOk()).isFalse();
        assertThat(whoami.grants()).isEmpty();
    }

    /** A project to add, and the verdict. */
    record NewProject(String name, ProjectCommand command, @Nullable Consumer<Throwable> expected) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<NewProject> newProjects() {
        Consumer<Throwable> badId = refusal("project_id", ValidationReason.MUST_MATCH, ProjectId.FORMAT.pattern());
        Consumer<Throwable> badCode = refusal("project_code", ValidationReason.MUST_MATCH, ProjectCode.FORMAT.pattern());
        return Stream.of(
                new NewProject("valid", new ProjectCommand("prj-ok", "PRJOK", "A project"), null),
                new NewProject("id with a space", new ProjectCommand("a b", "PRJA", "t"), badId),
                new NewProject("id of 65 characters", new ProjectCommand("p".repeat(65), "PRJB", "t"), badId),
                new NewProject("lower-case code", new ProjectCommand("prj-c", "prjc", "t"), badCode),
                new NewProject("code with a leading digit", new ProjectCommand("prj-d", "1PRJ", "t"), badCode),
                new NewProject("empty title", new ProjectCommand("prj-e", "PRJE", " "),
                        refusal("project_title", ValidationReason.REQUIRED)),
                new NewProject("title of 201 characters", new ProjectCommand("prj-f", "PRJF", "t".repeat(201)),
                        refusal("project_title", ValidationReason.MUST_BE_AT_MOST_CHARS, "200")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8283")
    @ParameterizedTest
    @MethodSource("newProjects")
    @DisplayName("SVC-GRT-05: a project needs a valid id, code and title")
    void grt05_validation(NewProject project, Scenario s) {
        Expect.ends(() -> s.bean(ProjectService.class).add(project.command(), TestOwners.OWNER), project.expected());
        if (project.expected() == null) {
            LedgerException noId = Expect.failure(() -> s.bean(ProjectService.class).add(
                    new ProjectCommand(null, "PRJN", "t"), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
            assertThat(noId.args()).containsExactly("id");
            assertThat(Expect.firstIssue(noId).reason()).isEqualTo(ValidationReason.REQUIRED);
            LedgerException noCode = Expect.failure(() -> s.bean(ProjectService.class).add(
                    new ProjectCommand("prj-n", null, "t"), TestOwners.OWNER), ValidationCode.VALIDATION_FAILED);
            assertThat(noCode.args()).containsExactly("code");
            assertThat(Expect.firstIssue(noCode).reason()).isEqualTo(ValidationReason.REQUIRED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8284")
    @Test
    @DisplayName("SVC-GRT-05: a new project starts at zero and is stamped user:owner")
    void grt05_counters(Scenario s) {
        assertThat(s.ctx().jdbc().sql("SELECT next_issue_no FROM project WHERE id = ?")
                .param(s.projectId()).query(Long.class).single()).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT next_spec_no FROM project WHERE id = ?")
                .param(s.projectId()).query(Long.class).single()).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT next_task_no FROM project WHERE id = ?")
                .param(s.projectId()).query(Long.class).single()).isZero();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM project WHERE id = ? AND created_by = 'user:owner'")
                .param(s.projectId()).query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8285")
    @Test
    @DisplayName("SVC-GRT-05: a duplicate id or code")
    void grt05_duplicates(Scenario s) {
        Expect.fails(() -> s.bean(ProjectService.class).add(new ProjectCommand(s.projectId(), "OTHERCODE", "t"), TestOwners.OWNER),
                ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> s.bean(ProjectService.class).add(new ProjectCommand("another-id", s.code(), "t"), TestOwners.OWNER),
                ConflictCode.DUPLICATE_KEY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8286")
    @Test
    @DisplayName("SVC-GRT-14: syncProjectScopes reconciles added, kept, and revoked scopes atomically and live/liveAll reflect state")
    void grt14_syncProjectScopesAndLiveQueries(Scenario s) {
        String author = "claude:grt14-sync";
        GrantService grants = s.bean(GrantService.class);
        String otherProject = s.otherProject();
        grants.grant(new GrantCommand(author, otherProject, List.of("spec_create"), null, "other-proj"), TestOwners.OWNER);

        GrantService.SyncResult initial = grants.syncProjectScopes(
                new GrantService.SyncCommand(author, s.projectId(), List.of("issue_create", "task_create"), "2030-01-01T00:00:00Z",
                        "initial", null),
                TestOwners.OWNER);
        assertThat(initial.added()).isEqualTo(2);
        assertThat(initial.revoked()).isZero();
        assertThat(grants.live(author)).hasSize(3);
        assertThat(grants.liveAll()).extracting(g -> g.authorId().value()).contains(author);

        // Keep 'task', revoke 'issue', add 'spec'
        GrantService.SyncResult diff = grants.syncProjectScopes(
                new GrantService.SyncCommand(author, s.projectId(), List.of("task_create", "spec_create"), "", "reconcile",
                        s.shownGrants(author)),
                TestOwners.OWNER);
        assertThat(diff.added()).isEqualTo(1);
        assertThat(diff.revoked()).isEqualTo(1);
        assertThat(grants.live(author)).filteredOn(g -> s.projectId().equals(g.projectId().value()))
                .extracting(g -> g.scope().token()).containsExactlyInAnyOrder("task_create", "spec_create");

        // No-op sync with identical scopes issues 0 and revokes 0
        GrantService.SyncResult noOp = grants.syncProjectScopes(
                new GrantService.SyncCommand(author, s.projectId(), List.of("task_create", "spec_create"), null, null,
                        s.shownGrants(author)),
                TestOwners.OWNER);
        assertThat(noOp.added()).isZero();
        assertThat(noOp.revoked()).isZero();

        // Syncing null/empty scopes revokes all scopes on this project without touching otherProject
        GrantService.SyncResult cleared = grants.syncProjectScopes(
                new GrantService.SyncCommand(author, s.projectId(), null, null, null, s.shownGrants(author)),
                TestOwners.OWNER);
        assertThat(cleared.added()).isZero();
        assertThat(cleared.revoked()).isEqualTo(2);
        assertThat(grants.live(author)).hasSize(1);

        // Unknown project is NOT_FOUND
        Expect.fails(() -> grants.syncProjectScopes(
                new GrantService.SyncCommand(author, "no-such-project", List.of("issue_create"), null, null, null),
                TestOwners.OWNER), LookupCode.NOT_FOUND);
    }
}
