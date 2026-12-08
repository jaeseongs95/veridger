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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
@DatabaseTest
class InListsAndParamLimitTest {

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

        ctx.tx(() -> {
            milestones.insert(project.id().value(), "ms-" + UUID.randomUUID(), "M1", "desc");
            return null;
        });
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
        ctx.tx(() -> {
            oauthClients.insert(new OAuthClientRepository.ClientRow(clientId, null, "Batch Client",
                    JsonDocument.of("[\"https://client.example/cb\"]"), OAuthRegistrationKind.MANUAL,
                    OAuthClientAuthMethod.NONE, now, "passkey:owner", null, null));
            oauthTokens.insertFamily(new OAuthTokenFamily(UUID.randomUUID().toString(), clientId,
                    AuthorId.of("oauth:chunk-test"), "https://mcp.example/mcp", "mcp:tools",
                    "passkey:owner", now, now, now.plusSeconds(3600), null, null, null));
            return null;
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
        ctx.tx(() -> {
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
            return null;
        });
        SessionFilter wideFilter = new SessionFilter(null, null, manyProjects, List.of("ISSUE"));
        assertThat(sessions.countListed(wideFilter, now)).isGreaterThanOrEqualTo(1);
        assertThat(sessions.listedPage(wideFilter, now, SessionSort.ALIAS, null, 50))
                .extracting(row -> row.session().author())
                .contains(author);
    }
}
