// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.LedgerSessionRepository.ListedSession;
import org.veridger.database.repository.LedgerSessionRepository.SessionKey;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionSort;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/**
 * the reads behind the paged grants list: a keyset page of the latest generation of
 * each session, the narrowing by search, host, project and scope, the counts of the whole list, and the aggregates of the live
 * grants. Each test gives its sessions a host and its grants authors of its own, so that what other tests left does not matter.
 */
@VeridgerKind("INT")
@DatabaseTest
class SessionListQueryTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final Instant GRANTED = Instant.parse("2026-11-01T00:00:00Z");
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private LedgerTestContext ctx;
    private Seed seed;
    private LedgerSessionRepository sessions;
    private GrantStateRepository state;
    private SessionGrantRepository store;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        sessions = ctx.bean(LedgerSessionRepository.class);
        state = ctx.bean(GrantStateRepository.class);
        store = ctx.bean(SessionGrantRepository.class);
        ids = ctx.bean(IdAllocator.class);
    }

    private static String newHost() {
        return "lst" + SEQUENCE.incrementAndGet();
    }

    private void session(String author, long number, @Nullable String alias, boolean deleted) {
        ctx.txVoid(() -> {
            sessions.insert(AuthorId.of(author), number, alias, true, null);
            if (deleted) {
                sessions.end(new LedgerSession(author, number, alias, LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0,
                        null), true);
            }
        });
    }

    private SessionGrant grant(Project project, String author, Scope scope, @Nullable Instant expiresAt) {
        return ctx.tx(() -> store.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(author),
                project.id(), scope, AuthorId.OWNER, GRANTED, expiresAt, null)));
    }

    private List<String> authors(SessionFilter filter, Instant now) {
        List<String> found = sessions.listedPage(filter, now, SessionSort.ALIAS, null, 100).stream()
                .map(row -> row.session().author()).toList();
        assertThat(sessions.countListed(filter, now)).as("the count of the same narrowing").isEqualTo(found.size());
        return found;
    }

    private List<String> page(SessionFilter filter, @Nullable SessionKey after, int limit) {
        return sessions.listedPage(filter, NOW, SessionSort.ALIAS, after, limit).stream()
                .map(row -> row.session().author()).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0148")
    @Test
    @DisplayName("a page is a keyset page of the latest generation of each session in alias order (the author where there is no alias); a "
            + "deleted session is not listed")
    void keysetPageOfTheLatestGenerations() {
        String host = newHost();
        String first = host + ":a1";
        String deleted = host + ":a2";
        String regranted = host + ":a3";
        String closedLast = host + ":a4";
        String last = host + ":a5";
        session(first, 1, "One", false);
        session(deleted, 1, "Two", true);
        session(regranted, 1, "Three, first", true);
        session(regranted, 2, "Three", false);
        session(closedLast, 1, "Four", false);
        session(closedLast, 2, "Four", true);
        session(last, 1, null, false);
        SessionFilter byHost = new SessionFilter(null, List.of(host), null, null);

        List<ListedSession> all = sessions.listedPage(byHost, NOW, SessionSort.ALIAS, null, 10);
        assertThat(all).extracting(row -> row.session().author()).as("the alias, or the author without one, A to Z")
                .containsExactly(last, first, regranted);
        assertThat(all).extracting(row -> row.session().number()).as("the latest generation of each")
                .containsExactly(1L, 1L, 2L);
        assertThat(all).extracting(row -> row.session().alias()).containsExactly(null, "One", "Three");
        assertThat(all).extracting(ListedSession::aliasKey).containsExactly(last, "one", "three");

        assertThat(page(byHost, null, 2)).containsExactly(last, first);
        assertThat(page(byHost, all.get(1).keyIn(SessionSort.ALIAS), 2)).containsExactly(regranted);
        assertThat(page(byHost, all.get(0).keyIn(SessionSort.ALIAS), 1)).containsExactly(first);
        assertThat(page(byHost, all.get(2).keyIn(SessionSort.ALIAS), 2)).as("past the last session").isEmpty();
        assertThat(page(byHost, new SessionKey("p", null, deleted), 5))
                .as("a place that is not listed (deleted) still starts after it").containsExactly(regranted);

        assertThat(sessions.countListed(byHost, NOW)).isEqualTo(3);
        assertThat(sessions.countListed(SessionFilter.ALL, NOW)).isGreaterThanOrEqualTo(3);
        assertThat(sessions.countListedByHost()).containsEntry(host, 3);
        assertThat(sessions.listedPage(SessionFilter.ALL, NOW, SessionSort.ALIAS, null, 1000))
                .extracting(row -> row.session().author()).contains(first, regranted, last)
                .doesNotContain(deleted, closedLast);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0147")
    @Test
    @DisplayName("the narrowing: search in any case with % and _ literal, the exact host, a live grant on a project, a live grant of a "
            + "scope, both in one grant, an empty list passes none")
    void narrowing() {
        Project p1 = seed.project();
        Project p2 = seed.project();
        String host = newHost();
        String other = host + "x";
        String one = host + ":one";
        String two = host + ":two";
        String three = host + ":three";
        session(one, 1, "Nightly Review", false);
        session(two, 1, "weekly", false);
        session(three, 1, null, false);
        session(other + ":one", 1, "Nightly Review", false);
        grant(p1, one, Scope.ISSUE_CREATE, null);
        grant(p2, one, Scope.VERIFY, null);
        grant(p1, two, Scope.TASK_CREATE, NOW.plusSeconds(60));
        grant(p2, two, Scope.SPEC_CREATE, NOW);
        SessionGrant revoked = grant(p1, three, Scope.ISSUE_CREATE, null);
        ctx.tx(() -> state.revoke(revoked.id(), NOW));

        assertThat(authors(new SessionFilter(null, List.of(host), null, null), NOW)).containsExactly(three, one, two);
        assertThat(authors(new SessionFilter(null, List.of(other), null, null), NOW)).containsExactly(other + ":one");
        assertThat(authors(new SessionFilter(null, List.of(host, other), null, null), NOW))
                .containsExactlyInAnyOrder(one, two, three, other + ":one");
        assertThat(authors(new SessionFilter("nightly", List.of(host), null, null), NOW)).containsExactly(one);
        assertThat(authors(new SessionFilter("WEEK", List.of(host), null, null), NOW)).containsExactly(two);
        assertThat(authors(new SessionFilter(":T", List.of(host), null, null), NOW)).containsExactly(three, two);
        assertThat(authors(new SessionFilter("_", List.of(host), null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter("%", List.of(host), null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter("\\", List.of(host), null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter(host + ":one", List.of(), null, null), NOW))
                .containsExactly(one);

        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p1.id().value()), null), NOW))
                .as("a live grant on the first project; the revoked one does not count").containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p2.id().value()), null), NOW))
                .as("the grant that expires at now is not live at now").containsExactly(one);
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p2.id().value()), null), NOW.minusSeconds(1)))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p1.id().value(), p2.id().value()), null), NOW))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, List.of(host), null, List.of("ISSUE_CREATE")), NOW)).containsExactly(one);
        assertThat(authors(new SessionFilter(null, List.of(host), null, List.of("VERIFY", "TASK_CREATE")), NOW))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p2.id().value()), List.of("ISSUE_CREATE")), NOW))
                .as("one grant must fit the project and the scope").isEmpty();
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p1.id().value()), List.of("ISSUE_CREATE")), NOW))
                .containsExactly(one);
        assertThat(authors(new SessionFilter("nightly", List.of(host), List.of(p2.id().value()), List.of("VERIFY")), NOW))
                .as("every narrowing together").containsExactly(one);

        assertThat(sessions.listedPage(new SessionFilter(null, List.of(host), List.of(), null), NOW, SessionSort.ALIAS, null, 10))
                .isEmpty();
        assertThat(sessions.countListed(new SessionFilter(null, List.of(host), List.of(), null), NOW)).isZero();
        assertThat(sessions.listedPage(new SessionFilter(null, List.of(host), null, List.of()), NOW, SessionSort.ALIAS, null, 10))
                .isEmpty();
        assertThat(sessions.countListed(new SessionFilter(null, List.of(host), null, List.of()), NOW)).isZero();
        assertThat(sessions.countListedByHost()).containsEntry(host, 3).containsEntry(other, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0146")
    @Test
    @DisplayName("the live grants of the sessions of a page by key, as of a moment")
    void grantAggregates() {
        Project p = seed.project();
        Project q = seed.project();
        int number = SEQUENCE.incrementAndGet();
        String a = "claude:agg" + number + "a";
        String b = "claude:agg" + number + "b";
        grant(p, a, Scope.ISSUE_CREATE, null);
        grant(p, a, Scope.ISSUE_UPDATE, null);
        grant(p, a, Scope.TASK_CREATE, null);
        grant(p, a, Scope.TASK_UPDATE, null);
        grant(p, a, Scope.VERIFY, null);
        grant(q, a, Scope.ISSUE_CREATE, null);
        grant(p, b, Scope.ISSUE_CREATE, NOW.plusSeconds(1));
        SessionGrant closed = grant(p, a, Scope.SPEC_CREATE, null);
        ctx.tx(() -> state.revoke(closed.id(), NOW));
        grant(p, a, Scope.DELIVERABLE_ADD, NOW);

        List<String> asked = new ArrayList<>();
        asked.add(a);
        IntStream.range(0, 1200).mapToObj(i -> "claude:agg" + number + "none" + i).forEach(asked::add);
        asked.add(b);
        List<SessionGrant> found = state.findLiveOf(asked, NOW);
        assertThat(found).extracting(grant -> grant.authorId().value()).containsOnly(a, b);
        assertThat(found).filteredOn(grant -> Objects.equals(a, grant.authorId().value())).hasSize(6);
        assertThat(found).filteredOn(grant -> Objects.equals(a, grant.authorId().value()) && Objects.equals(p.id(), grant.projectId()))
                .extracting(SessionGrant::scope).containsExactly(Scope.ISSUE_CREATE, Scope.ISSUE_UPDATE, Scope.TASK_CREATE,
                        Scope.TASK_UPDATE, Scope.VERIFY);
        assertThat(found).filteredOn(grant -> Objects.equals(b, grant.authorId().value())).hasSize(1);
        assertThat(found.getFirst().authorId().value()).as("in author order").isEqualTo(a);
        assertThat(found.getLast().authorId().value()).isEqualTo(b);
        assertThat(state.findLiveOf(List.of(b), NOW.plusSeconds(1))).as("expired at that moment").isEmpty();
        assertThat(state.findLiveOf(List.of(a.toUpperCase(Locale.ROOT)), NOW)).as("exact author").isEmpty();
        assertThat(state.findLiveOf(List.of(), NOW)).isEmpty();
    }
}
