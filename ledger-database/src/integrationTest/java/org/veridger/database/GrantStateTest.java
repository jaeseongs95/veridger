// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.time.UtcTime;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** REPO-015, REPO-016 and REPO-020, and the projects that a live READ grant opens. */
@VeridgerKind("INT")
@DatabaseTest
class GrantStateTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final Instant GRANTED = Instant.parse("2026-11-01T00:00:00Z");

    private LedgerTestContext ctx;
    private Seed seed;
    private GrantStateRepository grants;
    private SessionGrantRepository store;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        grants = ctx.bean(GrantStateRepository.class);
        store = ctx.bean(SessionGrantRepository.class);
        ids = ctx.bean(IdAllocator.class);
    }

    private SessionGrant grant(Project project, AuthorId author, Scope scope, @Nullable Instant expiresAt) {
        return ctx.tx(() -> store.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), author, project.id(),
                scope, AuthorId.OWNER, GRANTED, expiresAt, null)));
    }

    /** One grant, one question: does the check admit the asker. */
    private record Admission(String name, @Nullable Instant expiresAt, Scope asked, AuthorId asker,
            boolean otherProject, boolean admitted) {
        /** The last-use stamp the grant must carry after the check: the clock value when admitted, otherwise none. */
        @Nullable Instant stamp() {
            return admitted ? NOW : null;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Admission> admissions() {
        return Stream.of(
                new Admission("live", NOW.plusSeconds(3600), Scope.ISSUE_CREATE, Seed.ALICE, false, true),
                new Admission("never expires", null, Scope.ISSUE_CREATE, Seed.ALICE, false, true),
                new Admission("expired", NOW.minusSeconds(1), Scope.ISSUE_CREATE, Seed.ALICE, false, false),
                new Admission("expires exactly now", NOW, Scope.ISSUE_CREATE, Seed.ALICE, false, false),
                new Admission("other scope", null, Scope.VERIFY, Seed.ALICE, false, false),
                new Admission("other project", null, Scope.ISSUE_CREATE, Seed.ALICE, true, false),
                new Admission("other author", null, Scope.ISSUE_CREATE, Seed.BOB, false, false),
                new Admission("author ids are case sensitive", null, Scope.ISSUE_CREATE, AuthorId.of("claude:ALICE"),
                        false, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1104")
    @DisplayName("REPO-015: the conditional update admits only live grants")
    @ParameterizedTest
    @MethodSource("admissions")
    void repo015_theConditionalUpdateAdmitsOnlyLiveGrants(Admission admission) {
        Project project = seed.project();
        Project other = seed.project();
        SessionGrant granted = grant(project, Seed.ALICE, Scope.ISSUE_CREATE, admission.expiresAt());
        Project asked = admission.otherProject() ? other : project;
        assertThat(ctx.tx(() -> grants.hasLive(admission.asker(), asked.id(), admission.asked(), NOW)))
                .isEqualTo(admission.admitted());
        assertThat(store.findById(granted.id()).orElseThrow().lastUsedAt())
                .as("hasLive is read-only and does not stamp last_used_at").isNull();
        assertThat(ctx.tx(() -> grants.markUsed(admission.asker(), asked.id(), admission.asked(), NOW)))
                .isEqualTo(admission.admitted());
        assertThat(store.findById(granted.id()).orElseThrow().lastUsedAt())
                .isEqualTo(admission.stamp());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0097")
    @Test
    void repo015_liveGrantsOfAnAuthorAreListedByProjectAndScope() {
        Project project = seed.project();
        grant(project, Seed.ALICE, Scope.TASK_CREATE, null);
        grant(project, Seed.ALICE, Scope.ISSUE_CREATE, NOW.plusSeconds(60));
        grant(project, Seed.ALICE, Scope.DELIVERABLE_ADD, NOW);
        assertThat(grants.findLive(Seed.ALICE, NOW)).filteredOn(g -> g.projectId().equals(project.id()))
                .extracting(SessionGrant::scope).containsExactly(Scope.ISSUE_CREATE, Scope.TASK_CREATE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9539")
    @Test
    @DisplayName("a scope is live on a project while any author holds a live grant of it there: not one of another scope or project, nor an expired or revoked one")
    void aScopeIsLiveOnAProjectWhileAnyAuthorHoldsIt() {
        Project project = seed.project();
        Project other = seed.project();
        assertThat(grants.hasLiveScopeOnProject(project.id(), Scope.VERIFY, NOW)).isFalse();

        grant(project, Seed.ALICE, Scope.VERIFY, NOW);
        grant(project, Seed.ALICE, Scope.ISSUE_CREATE, null);
        grant(other, Seed.ALICE, Scope.VERIFY, null);
        assertThat(grants.hasLiveScopeOnProject(project.id(), Scope.VERIFY, NOW)).as("it expires exactly now").isFalse();

        SessionGrant live = grant(project, Seed.BOB, Scope.VERIFY, NOW.plusSeconds(1));
        SessionGrant second = grant(project, AuthorId.of("claude:carol"), Scope.VERIFY, null);
        assertThat(grants.hasLiveScopeOnProject(project.id(), Scope.VERIFY, NOW)).as("two authors hold it").isTrue();

        ctx.txVoid(() -> {
            grants.revoke(live.id(), NOW);
            grants.revoke(second.id(), NOW);
        });
        assertThat(grants.hasLiveScopeOnProject(project.id(), Scope.VERIFY, NOW)).isFalse();
        assertThat(grants.hasLiveScopeOnProject(other.id(), Scope.VERIFY, NOW)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9540")
    @Test
    @DisplayName("a grant that is revoked after the clock was set back is revoked, at the time it was given, by its id and by its author")
    void aGrantIsRevokedAlthoughTheClockWentBack() {
        Project project = seed.project();
        SessionGrant one = grant(project, Seed.ALICE, Scope.VERIFY, null);
        SessionGrant ofAuthor = grant(project, Seed.BOB, Scope.VERIFY, null);
        Instant before = GRANTED.minusSeconds(1);

        assertThat(ctx.tx(() -> grants.revoke(one.id(), before))).isTrue();
        assertThat(ctx.tx(() -> grants.revokeLive(Seed.BOB, project.id(), null, before))).isEqualTo(1);

        assertThat(grants.hasLiveScopeOnProject(project.id(), Scope.VERIFY, NOW)).isFalse();
        assertThat(JdbcClient.create(ctx.pool()).sql("SELECT revoked_at FROM session_grant WHERE id IN (:ids)")
                .param("ids", List.of(one.id(), ofAuthor.id())).query((rs, _) -> UtcTime.read(rs, "revoked_at")).list())
                .containsExactly(GRANTED, GRANTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0096")
    @Test
    void aProjectScopedReadReturnsOnlyLiveGrantsForTheExactAuthorAndProject() {
        Project project = seed.project();
        Project other = seed.project();
        SessionGrant active = grant(project, Seed.ALICE, Scope.ISSUE_CREATE, null);
        SessionGrant revoked = grant(project, Seed.ALICE, Scope.SPEC_CREATE, null);
        ctx.tx(() -> grants.revoke(revoked.id(), NOW));
        grant(project, Seed.ALICE, Scope.TASK_CREATE, NOW);
        grant(other, Seed.ALICE, Scope.ISSUE_CREATE, null);
        grant(project, Seed.BOB, Scope.VERIFY, null);

        assertThat(grants.findLive(Seed.ALICE, project.id(), NOW)).extracting(SessionGrant::id)
                .containsExactly(active.id());
        assertThat(grants.findLive(AuthorId.of("claude:ALICE"), project.id(), NOW)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9479")
    @Test
    @DisplayName("the projects that an author may read are those with a live READ grant of exactly that author: not one that is "
            + "expired or revoked, nor one of another scope")
    void theReadableProjectsOfAnAuthor() {
        Project permanent = seed.project();
        Project expiring = seed.project();
        Project expired = seed.project();
        Project revoked = seed.project();
        Project otherScope = seed.project();
        AuthorId reader = AuthorId.of("claude:reader" + permanent.id().value());
        grant(permanent, reader, Scope.READ, null);
        grant(expiring, reader, Scope.READ, NOW.plusSeconds(1));
        grant(expired, reader, Scope.READ, NOW);
        SessionGrant taken = grant(revoked, reader, Scope.READ, null);
        assertThat(ctx.tx(() -> grants.revoke(taken.id(), NOW))).isTrue();
        grant(otherScope, reader, Scope.ISSUE_CREATE, null);

        assertThat(grants.liveReadProjectIds(reader, NOW)).containsExactlyInAnyOrder(permanent.id(), expiring.id());
        assertThat(grants.liveReadProjectIds(reader, NOW.plusSeconds(1))).containsExactly(permanent.id());
        assertThat(grants.liveReadProjectIds(AuthorId.of(reader.value().toUpperCase(Locale.ROOT).replace("CLAUDE", "claude")),
                NOW)).as("another case of the name").isEmpty();
        assertThat(grants.hasLive(reader, permanent.id(), Scope.READ, NOW)).isTrue();
        assertThat(grants.hasLive(reader, revoked.id(), Scope.READ, NOW)).as("revoked").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0091")
    @DisplayName("REPO-016: a committed revocation makes the check fail")
    @Test
    void repo016_aCommittedRevocationMakesTheCheckFail() {
        Project project = seed.project();
        SessionGrant grant = grant(project, Seed.ALICE, Scope.ISSUE_CREATE, null);
        assertThat(ctx.tx(() -> grants.revoke(grant.id(), NOW))).isTrue();
        assertThat(ctx.tx(() -> grants.revoke(grant.id(), NOW))).as("already revoked").isFalse();
        assertThat(ctx.tx(() -> grants.markUsed(Seed.ALICE, project.id(), Scope.ISSUE_CREATE, NOW))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0094")
    @DisplayName("REPO-020: a live grant exists once per key and revoked ones pile up")
    @Test
    void repo020_aLiveGrantExistsOncePerKeyAndRevokedOnesPileUp() {
        Project project = seed.project();
        AuthorId me = AuthorId.of("claude:own" + project.id().value());
        SessionGrant first = grant(project, me, Scope.ISSUE_CREATE, null);
        assertThatThrownBy(() -> grant(project, me, Scope.ISSUE_CREATE, null)).isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.tx(() -> grants.revoke(first.id(), NOW))).isTrue();
        assertThat(store.findById(first.id()).orElseThrow().activeKey()).isEqualTo("revoked:" + first.id());
        SessionGrant second = grant(project, me, Scope.ISSUE_CREATE, null);
        assertThat(ctx.tx(() -> grants.revoke(second.id(), NOW))).isTrue();
        grant(project, me, Scope.ISSUE_CREATE, null);
        assertThat(JdbcClient.create(ctx.pool()).sql("SELECT COUNT(*) FROM session_grant WHERE project_id = :p AND "
                + "revoked_at IS NOT NULL").param("p", project.id().value()).query(Integer.class).single())
                .isEqualTo(2);
        grant(project, me, Scope.TASK_CREATE, null);
        assertThat(ctx.tx(() -> grants.revokeLive(me, project.id(), Scope.TASK_CREATE, NOW))).isEqualTo(1);
        assertThat(ctx.tx(() -> grants.revokeLive(me, project.id(), null, NOW))).isEqualTo(1);
        assertThat(ctx.tx(() -> grants.revokeLive(me, null, null, NOW))).isZero();
    }
}
