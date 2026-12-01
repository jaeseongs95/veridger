// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.GrantStateRepository.ScopeCount;
import org.veridger.database.repository.GrantStateRepository.ScopeOverlap;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/**
 * T0022-10 .. T0022-12 (PG_LEDGER_MCP-T-0022): the reads behind the paged grants list: a keyset page of the latest generation of
 * each session, the narrowing by search, host, project and scope, the counts of the whole list, and the aggregates of the live
 * grants. Each test gives its sessions a host and its grants authors of its own, so that what other tests left does not matter.
 */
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

    private void session(String author, long number, String alias, boolean deleted) {
        ctx.tx(() -> {
            sessions.insert(AuthorId.of(author), number, alias, true, null);
            if (deleted) {
                sessions.end(new LedgerSession(author, number, alias, LedgerSession.Flag.YES, LedgerSession.Flag.NO, 0,
                        null), true);
            }
            return null;
        });
    }

    private SessionGrant grant(Project project, String author, Scope scope, Instant expiresAt) {
        return ctx.tx(() -> store.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(author),
                project.id(), scope, AuthorId.OWNER, GRANTED, expiresAt, null)));
    }

    private List<String> authors(SessionFilter filter, Instant now) {
        List<String> found = sessions.listedPage(filter, now, null, 100).stream().map(LedgerSession::author).toList();
        assertThat(sessions.countListed(filter, now)).as("the count of the same narrowing").isEqualTo(found.size());
        return found;
    }

    @Test
    @DisplayName("T0022-10: a page is a keyset page of the latest generation of each session in author order; a deleted session is not listed")
    void t0022_10_keysetPageOfTheLatestGenerations() {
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
        SessionFilter byHost = new SessionFilter(null, host, null, null);

        List<LedgerSession> all = sessions.listedPage(byHost, NOW, null, 10);
        assertThat(all).extracting(LedgerSession::author).containsExactly(first, regranted, last);
        assertThat(all).extracting(LedgerSession::number).as("the latest generation of each").containsExactly(1L, 2L, 1L);
        assertThat(all).extracting(LedgerSession::alias).containsExactly("One", "Three", null);

        assertThat(sessions.listedPage(byHost, NOW, null, 2)).extracting(LedgerSession::author)
                .containsExactly(first, regranted);
        assertThat(sessions.listedPage(byHost, NOW, regranted, 2)).extracting(LedgerSession::author).containsExactly(last);
        assertThat(sessions.listedPage(byHost, NOW, first, 1)).extracting(LedgerSession::author)
                .containsExactly(regranted);
        assertThat(sessions.listedPage(byHost, NOW, last, 2)).as("past the last author").isEmpty();
        assertThat(sessions.listedPage(byHost, NOW, deleted, 5)).extracting(LedgerSession::author)
                .as("a cursor that is not listed (deleted) still starts after its place").containsExactly(regranted, last);

        assertThat(sessions.countListed(byHost, NOW)).isEqualTo(3);
        assertThat(sessions.countListed(SessionFilter.ALL, NOW)).isGreaterThanOrEqualTo(3);
        assertThat(sessions.countListedByHost()).containsEntry(host, 3);
        assertThat(sessions.listedPage(SessionFilter.ALL, NOW, null, 1000)).extracting(LedgerSession::author)
                .contains(first, regranted, last).doesNotContain(deleted, closedLast);
    }

    @Test
    @DisplayName("T0022-11: the narrowing: search in any case with % and _ literal, the exact host, a live grant on a project, a live grant of a scope, both in one grant, an empty list passes none")
    void t0022_11_narrowing() {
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
        grant(p1, one, Scope.ISSUE, null);
        grant(p2, one, Scope.VERIFY, null);
        grant(p1, two, Scope.TASK_CREATE, NOW.plusSeconds(60));
        grant(p2, two, Scope.SPEC, NOW);
        SessionGrant revoked = grant(p1, three, Scope.ISSUE, null);
        ctx.tx(() -> state.revoke(revoked.id(), NOW));

        assertThat(authors(new SessionFilter(null, host, null, null), NOW)).containsExactly(one, three, two);
        assertThat(authors(new SessionFilter(null, other, null, null), NOW)).containsExactly(other + ":one");
        assertThat(authors(new SessionFilter("nightly", host, null, null), NOW)).containsExactly(one);
        assertThat(authors(new SessionFilter("WEEK", host, null, null), NOW)).containsExactly(two);
        assertThat(authors(new SessionFilter(":T", host, null, null), NOW)).containsExactly(three, two);
        assertThat(authors(new SessionFilter("_", host, null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter("%", host, null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter("\\", host, null, null), NOW)).isEmpty();
        assertThat(authors(new SessionFilter(host + ":one", null, null, null), NOW))
                .containsExactly(one);

        assertThat(authors(new SessionFilter(null, host, List.of(p1.id().value()), null), NOW))
                .as("a live grant on the first project; the revoked one does not count").containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, host, List.of(p2.id().value()), null), NOW))
                .as("the grant that expires at now is not live at now").containsExactly(one);
        assertThat(authors(new SessionFilter(null, host, List.of(p2.id().value()), null), NOW.minusSeconds(1)))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, host, List.of(p1.id().value(), p2.id().value()), null), NOW))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, host, null, List.of("ISSUE")), NOW)).containsExactly(one);
        assertThat(authors(new SessionFilter(null, host, null, List.of("VERIFY", "TASK_CREATE")), NOW))
                .containsExactly(one, two);
        assertThat(authors(new SessionFilter(null, host, List.of(p2.id().value()), List.of("ISSUE")), NOW))
                .as("one grant must fit the project and the scope").isEmpty();
        assertThat(authors(new SessionFilter(null, host, List.of(p1.id().value()), List.of("ISSUE")), NOW))
                .containsExactly(one);
        assertThat(authors(new SessionFilter("nightly", host, List.of(p2.id().value()), List.of("VERIFY")), NOW))
                .as("every narrowing together").containsExactly(one);

        assertThat(sessions.listedPage(new SessionFilter(null, host, List.of(), null), NOW, null, 10)).isEmpty();
        assertThat(sessions.countListed(new SessionFilter(null, host, List.of(), null), NOW)).isZero();
        assertThat(sessions.listedPage(new SessionFilter(null, host, null, List.of()), NOW, null, 10)).isEmpty();
        assertThat(sessions.countListed(new SessionFilter(null, host, null, List.of()), NOW)).isZero();
        assertThat(sessions.countListedByHost()).containsEntry(host, 3).containsEntry(other, 1);
    }

    @Test
    @DisplayName("T0022-12: the grants of a page by key, the live grants by scope, and the pairs of a bundle and a scope that are live together, all as of a moment")
    void t0022_12_grantAggregates() {
        Project p = seed.project();
        Project q = seed.project();
        int number = SEQUENCE.incrementAndGet();
        String a = "claude:agg" + number + "a";
        String b = "claude:agg" + number + "b";
        Map<Scope, Long> scopesBefore = counts(state.countLiveByScope(NOW));
        Map<String, Long> overlapsBefore = overlaps(state.countLiveOverlaps(NOW));

        grant(p, a, Scope.ISSUE, null);
        grant(p, a, Scope.ISSUE_CREATE, null);
        grant(p, a, Scope.TASK, null);
        grant(p, a, Scope.TASK_CREATE, null);
        grant(p, a, Scope.VERIFY, null);
        grant(q, a, Scope.ISSUE, null);
        grant(p, b, Scope.ISSUE_CREATE, NOW.plusSeconds(1));
        SessionGrant closed = grant(p, a, Scope.SPEC, null);
        ctx.tx(() -> state.revoke(closed.id(), NOW));
        grant(p, a, Scope.DELIVERABLE, NOW);

        Map<Scope, Long> scopes = diff(counts(state.countLiveByScope(NOW)), scopesBefore);
        assertThat(scopes).containsEntry(Scope.ISSUE, 2L).containsEntry(Scope.ISSUE_CREATE, 2L)
                .containsEntry(Scope.TASK, 1L).containsEntry(Scope.TASK_CREATE, 1L).containsEntry(Scope.VERIFY, 1L)
                .doesNotContainKeys(Scope.SPEC, Scope.DELIVERABLE);

        Map<String, Long> overlaps = diff(overlaps(state.countLiveOverlaps(NOW)), overlapsBefore);
        assertThat(overlaps).as("every bundle with every scope of the same session and project, parts or not")
                .containsOnly(Map.entry("ISSUE/ISSUE_CREATE", 1L), Map.entry("ISSUE/TASK_CREATE", 1L),
                        Map.entry("ISSUE/VERIFY", 1L), Map.entry("TASK/ISSUE_CREATE", 1L),
                        Map.entry("TASK/TASK_CREATE", 1L), Map.entry("TASK/VERIFY", 1L));

        List<String> asked = new ArrayList<>();
        asked.add(a);
        IntStream.range(0, 1200).mapToObj(i -> "claude:agg" + number + "none" + i).forEach(asked::add);
        asked.add(b);
        List<SessionGrant> found = state.findLiveOf(asked, NOW);
        assertThat(found).extracting(grant -> grant.authorId().value()).containsOnly(a, b);
        assertThat(found).filteredOn(grant -> Objects.equals(a, grant.authorId().value())).hasSize(6);
        assertThat(found).filteredOn(grant -> Objects.equals(a, grant.authorId().value()) && Objects.equals(p.id(), grant.projectId()))
                .extracting(SessionGrant::scope).containsExactly(Scope.ISSUE, Scope.ISSUE_CREATE, Scope.TASK,
                        Scope.TASK_CREATE, Scope.VERIFY);
        assertThat(found).filteredOn(grant -> Objects.equals(b, grant.authorId().value())).hasSize(1);
        assertThat(found.getFirst().authorId().value()).as("in author order").isEqualTo(a);
        assertThat(found.getLast().authorId().value()).isEqualTo(b);
        assertThat(state.findLiveOf(List.of(b), NOW.plusSeconds(1))).as("expired at that moment").isEmpty();
        assertThat(state.findLiveOf(List.of(a.toUpperCase(Locale.ROOT)), NOW)).as("exact author").isEmpty();
        assertThat(state.findLiveOf(List.of(), NOW)).isEmpty();
    }

    private static Map<Scope, Long> counts(List<ScopeCount> rows) {
        Map<Scope, Long> counts = new HashMap<>();
        rows.forEach(row -> counts.merge(row.scope(), row.total(), Long::sum));
        return counts;
    }

    private static Map<String, Long> overlaps(List<ScopeOverlap> rows) {
        Map<String, Long> counts = new HashMap<>();
        rows.forEach(row -> counts.merge(row.bundle().name() + "/" + row.scope().name(), row.total(), Long::sum));
        return counts;
    }

    /** What {@code after} holds more than {@code before}, without the keys that did not change. */
    private static <K> Map<K, Long> diff(Map<K, Long> after, Map<K, Long> before) {
        Map<K, Long> changed = new HashMap<>();
        after.forEach((key, total) -> {
            long delta = total - before.getOrDefault(key, 0L);
            if (delta != 0) {
                changed.put(key, delta);
            }
        });
        return changed;
    }
}
