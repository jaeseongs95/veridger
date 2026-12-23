// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;

/**
 * Boundary tests for {@link InLists} multi-occurrence chunking and repository IN-list chunking / empty-list guards.
 */
@VeridgerKind("INT")
@DatabaseTest
class InListsAndParamLimitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0319")
    @Test
    @DisplayName("InLists.chunks accounts for repeated bindings per query so total bound parameters stay within portable limits")
    void chunksAccountsForRepeatedBindingsAndGuardsEmptyOrInvalidInput() {
        assertThat(InLists.chunks(null)).isEmpty();
        assertThat(InLists.chunks(List.of())).isEmpty();
        assertThat(InLists.chunks(List.of("a"), 5)).containsExactly(List.of("a"));
        assertThatThrownBy(() -> InLists.chunks(List.of("a"), 0)).isInstanceOf(IllegalArgumentException.class);

        List<String> items = IntStream.range(0, 1200).mapToObj(i -> "p-" + i).toList();
        List<List<String>> fiveBindings = InLists.chunks(items, 5);
        assertThat(fiveBindings).hasSize(3);
        assertThat(fiveBindings).allSatisfy(chunk -> assertThat(chunk.size() * 5).isLessThanOrEqualTo(2000));
        assertThat(fiveBindings.stream().mapToInt(List::size).sum()).isEqualTo(1200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0317")
    @Test
    @DisplayName("repositories handle empty and large (>500) IN-list inputs via portable chunking without exceeding parameter limits")
    void repositoriesChunkLargeListsAndGuardEmptyLists(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project project = seed.project();
        Issue issue = seed.issue(project, 1L, "Chunk test issue", LedgerTestContext.START);
        HistoryQueryRepository historyQueries = ctx.bean(HistoryQueryRepository.class);
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        OAuthClientRepository oauthClients = ctx.bean(OAuthClientRepository.class);
        OAuthTokenRepository oauthTokens = ctx.bean(OAuthTokenRepository.class);
        LedgerSessionRepository sessions = ctx.bean(LedgerSessionRepository.class);
        org.springframework.jdbc.core.simple.JdbcClient jdbc = ctx.bean(org.springframework.jdbc.core.simple.JdbcClient.class);

        // Empty list guards
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.ISSUE, issue.id().value(), List.of()))
                .isFalse();
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.ISSUE, issue.id().value(), null))
                .isFalse();
        assertThat(oauthClients.findByClientIds(List.of())).isEmpty();
        assertThat(oauthClients.findByClientIds(null)).isEmpty();
        assertThat(oauthTokens.countLiveFamiliesByClient(List.of(), Instant.now())).isEmpty();
        assertThat(oauthTokens.countLiveFamiliesByClient(null, Instant.now())).isEmpty();

        // > 500 project IDs: deliverableTargetInProjects, MilestoneRepository.readinessForProjects, LedgerSessionRepository
        List<String> manyProjects = new ArrayList<>();
        for (int i = 0; i < 550; i++) {
            manyProjects.add("nonexistent-proj-" + i);
        }
        manyProjects.add(project.id().value());
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.ISSUE, issue.id().value(), manyProjects))
                .isTrue();

        ctx.txVoid(() -> milestones.insert(project.id().value(), "ms-" + UUID.randomUUID(), "M1", "desc"));
        ctx.spy().clear();
        Map<String, List<MilestoneRepository.Readiness>> readiness = milestones.readinessForProjects(manyProjects, true);
        assertThat(readiness).containsKey(project.id().value());
        // With 551 projects and 5 occurrences per query, chunk size <= 400 -> at least 2 statements.
        long readinessStatements = ctx.spy().statements().stream()
                .filter(sql -> sql.contains("FROM milestone m")).count();
        assertThat(readinessStatements).isEqualTo(2L);

        // OAuth clients & tokens with > 500 client IDs
        String clientId = "oc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        ctx.txVoid(() -> {
            oauthClients.insert(new OAuthClientRepository.ClientRow(clientId, null, "Batch Client",
                    JsonDocument.of("[\"https://client.example/cb\"]"), OAuthRegistrationKind.MANUAL,
                    OAuthClientAuthMethod.NONE, now, "passkey:owner", null, null));
            oauthTokens.insertFamily(new OAuthTokenFamily(UUID.randomUUID().toString(), clientId,
                    AuthorId.of("oauth:chunk-test"), "https://mcp.example/mcp", "mcp:tools",
                    "passkey:owner", now, now, now.plusSeconds(3600), null, null, null));
        });
        List<String> manyClients = new ArrayList<>();
        for (int i = 0; i < 550; i++) {
            manyClients.add("oc_missing_" + i);
        }
        manyClients.add(clientId);
        assertThat(oauthClients.findByClientIds(manyClients)).extracting(OAuthClientRepository.ClientRow::clientId)
                .containsExactly(clientId);
        assertThat(oauthTokens.countLiveFamiliesByClient(manyClients, now)).containsEntry(clientId, 1L);

        // LedgerSessionRepository listedPage and countListed with > 500 project IDs
        String author = "claude:chunk-sess-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.txVoid(() -> {
            sessions.insert(AuthorId.of(author), 1L, "Chunk Session", true, now);
            jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                    + "active_key, session_no) VALUES (:id, :author, :project, 'ISSUE', 'passkey:owner', :at, "
                    + ":activeKey, 1)")
                    .param("id", ctx.bean(IdAllocator.class).next(Counter.SESSION_GRANT))
                    .param("author", author)
                    .param("project", project.id().value())
                    .param("at", org.veridger.database.time.UtcTime.toDb(now))
                    .param("activeKey", author + "|" + project.id().value() + "|ISSUE")
                    .update();
        });
        SessionFilter wideFilter = new SessionFilter(null, null, manyProjects, List.of("ISSUE"));
        assertThat(sessions.countListed(wideFilter, now)).isGreaterThanOrEqualTo(1);
        assertThat(sessions.listedPage(wideFilter, now, SessionSort.ALIAS, null, 50))
                .extracting(row -> row.session().author())
                .contains(author);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0318")
    @Test
    @DisplayName("listedPage and countListed guard empty filters and non-positive limits, deduplicate across chunks, and sort by ALIAS, RECENT, and EXPIRY")
    void listedPageMultiChunkSortsDeduplicatesAndTruncates(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project p1 = seed.project();
        Project p2 = seed.project();
        Project p3 = seed.project();
        LedgerSessionRepository sessions = ctx.bean(LedgerSessionRepository.class);
        org.springframework.jdbc.core.simple.JdbcClient jdbc = ctx.bean(org.springframework.jdbc.core.simple.JdbcClient.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        Instant now = Instant.parse("2026-12-08T12:00:00Z");

        // Empty filter lists and non-positive limits short-circuit immediately
        assertThat(sessions.listedPage(new SessionFilter(null, null, List.of(), null), now, SessionSort.ALIAS, null, 10))
                .isEmpty();
        assertThat(sessions.listedPage(new SessionFilter(null, null, null, List.of()), now, SessionSort.ALIAS, null, 10))
                .isEmpty();
        assertThat(sessions.listedPage(SessionFilter.ALL, now, SessionSort.ALIAS, null, 0)).isEmpty();
        assertThat(sessions.listedPage(SessionFilter.ALL, now, SessionSort.ALIAS, null, -5)).isEmpty();
        assertThat(sessions.countListed(new SessionFilter(null, null, List.of(), null), now)).isZero();

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sA = "claude:mc-a-" + suffix;
        String sB = "claude:mc-b-" + suffix;
        String sC = "claude:mc-c-" + suffix;
        String sD = "claude:mc-d-" + suffix;

        ctx.txVoid(() -> {
            sessions.insert(AuthorId.of(sA), 1L, "Beta", true, now);
            sessions.insert(AuthorId.of(sB), 1L, "Alpha", true, now);
            sessions.insert(AuthorId.of(sC), 1L, "Alpha", true, now);
            sessions.insert(AuthorId.of(sD), 1L, "Gamma", true, now);

            // sA spans p1 (chunk 0) and p2 (chunk 2) so multi-chunk merge must deduplicate it
            insertGrant(jdbc, ids, sA, p1.id().value(), now, now.minusSeconds(60), now.plusSeconds(300));
            insertGrant(jdbc, ids, sA, p2.id().value(), now, null, now.plusSeconds(600));
            // sB and sD tie on last_used_at and earliest expiry to verify author tie-breaking
            insertGrant(jdbc, ids, sB, p2.id().value(), now, now.minusSeconds(10), now.plusSeconds(100));
            insertGrant(jdbc, ids, sD, p3.id().value(), now, now.minusSeconds(10), now.plusSeconds(100));
            // sC has null last_used_at and null expires_at (nulls-last ordering for both RECENT and EXPIRY)
            insertGrant(jdbc, ids, sC, p1.id().value(), now, null, null);
        });

        // Build 3 chunks: chunk 0 contains p1, chunk 1 matches nothing, chunk 2 contains p2 and p3
        List<String> chunkedProjects = new ArrayList<>();
        chunkedProjects.add(p1.id().value());
        for (int i = 0; i < 1050; i++) {
            chunkedProjects.add("empty-chunk-proj-" + i);
        }
        chunkedProjects.add(p2.id().value());
        chunkedProjects.add(p3.id().value());

        SessionFilter multiProjectFilter = new SessionFilter(null, null, chunkedProjects, null);
        assertThat(sessions.countListed(multiProjectFilter, now)).isEqualTo(4);

        // Full multi-chunk merge in all 3 sort orders (sorted.size() <= limit)
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.ALIAS, null, 10))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sC, sA, sD);
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.RECENT, null, 10))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sD, sA, sC);
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.EXPIRY, null, 10))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sD, sA, sC);

        // Truncation across chunks (sorted.size() > limit)
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.ALIAS, null, 2))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sC);
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.RECENT, null, 2))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sD);
        assertThat(sessions.listedPage(multiProjectFilter, now, SessionSort.EXPIRY, null, 2))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sD);

        // Multi-chunk grantScopes alone (empty projectChunks branch in filterChunks)
        List<String> chunkedScopes = new ArrayList<>();
        for (int i = 0; i < 550; i++) {
            chunkedScopes.add("SCOPE_MISSING_" + i);
        }
        chunkedScopes.add("ISSUE");
        SessionFilter scopeOnlyMultiChunk = new SessionFilter(suffix, null, null, chunkedScopes);
        assertThat(sessions.listedPage(scopeOnlyMultiChunk, now, SessionSort.RECENT, null, 10))
                .extracting(row -> row.session().author())
                .containsExactly(sB, sD, sA, sC);
    }

    private static void insertGrant(org.springframework.jdbc.core.simple.JdbcClient jdbc, IdAllocator ids,
            String author, String projectId, Instant grantedAt, @Nullable Instant lastUsedAt,
            @Nullable Instant expiresAt) {
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                + "last_used_at, expires_at, active_key, session_no) VALUES (:id, :author, :project, 'ISSUE', "
                + "'passkey:owner', :grantedAt, :lastUsedAt, :expiresAt, :activeKey, 1)")
                .param("id", ids.next(Counter.SESSION_GRANT))
                .param("author", author)
                .param("project", projectId)
                .param("grantedAt", org.veridger.database.time.UtcTime.toDb(grantedAt))
                .param("lastUsedAt", lastUsedAt == null ? null : org.veridger.database.time.UtcTime.toDb(lastUsedAt))
                .param("expiresAt", expiresAt == null ? null : org.veridger.database.time.UtcTime.toDb(expiresAt))
                .param("activeKey", author + "|" + projectId + "|ISSUE")
                .update();
    }
}
