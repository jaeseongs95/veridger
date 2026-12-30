// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.groups.Tuple;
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
import org.veridger.database.repository.SessionStatus;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/**
 * GRX-01 to GRX-03: the orders of the grants list (alias, latest use, earliest end of a live grant), each read page by page
 * after the place of the last session of the page before, with equal values and sessions without a value; the narrowing by
 * the status of the live grants and by one exact session. Each test gives its sessions a host of its own.
 */
@VeridgerKind("INT")
@DatabaseTest
class SessionListOrderTest {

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
        return "ord" + SEQUENCE.incrementAndGet();
    }

    /** The authors of five sessions on a host of their own; their names sort from {@code a} to {@code e}. */
    private record Authors(String host, String a, String b, String c, String d, String e) {

        static Authors onANewHost() {
            String host = newHost();
            return new Authors(host, host + ":a", host + ":b", host + ":c", host + ":d", host + ":e");
        }
    }

    private void session(String author, @Nullable String alias) {
        ctx.txVoid(() -> sessions.insert(AuthorId.of(author), 1, alias, true, null));
    }

    private SessionGrant grant(Project project, String author, Scope scope, @Nullable Instant expiresAt) {
        return ctx.tx(() -> store.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(author),
                project.id(), scope, AuthorId.OWNER, GRANTED, expiresAt, null)));
    }

    private void used(Project project, String author, Instant at) {
        assertThat(ctx.tx(() -> state.markUsed(AuthorId.of(author), project.id(), Scope.ISSUE_CREATE, at))).isTrue();
    }

    /** Every session the filter lets through in {@code sort}, read {@code limit} at a time after the last one of each page. */
    private List<String> pageByPage(SessionFilter filter, SessionSort sort, int limit) {
        List<String> authors = new ArrayList<>();
        SessionKey after = null;
        for (int round = 0; round < 50; round++) {
            List<ListedSession> page = sessions.listedPage(filter, NOW, sort, after, limit);
            page.forEach(row -> authors.add(row.session().author()));
            if (page.size() < limit) {
                return authors;
            }
            after = page.getLast().keyIn(sort);
        }
        throw new AssertionError("the pages did not end");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0382")
    @Test
    @DisplayName("GRX-01: the latest use orders the sessions most recent first, equal uses by author, never-used sessions last by author; every page size reads each session exactly once")
    void grx01_recentOrderPagesWithoutGapsOrRepeats() {
        Project p = seed.project();
        Authors by = Authors.onANewHost();
        for (String author : List.of(by.a(), by.b(), by.c(), by.d(), by.e())) {
            session(author, null);
            grant(p, author, Scope.ISSUE_CREATE, null);
        }
        Instant early = NOW.minusSeconds(3600);
        Instant late = NOW.minusSeconds(60);
        used(p, by.c(), late);
        used(p, by.a(), early);
        used(p, by.d(), early);
        SessionFilter byHost = new SessionFilter(null, List.of(by.host()), null, null);
        List<String> expected = List.of(by.c(), by.a(), by.d(), by.b(), by.e());

        List<ListedSession> all = sessions.listedPage(byHost, NOW, SessionSort.RECENT, null, 10);
        assertThat(all).extracting(row -> row.session().author()).containsExactly(expected.toArray(String[]::new));
        assertThat(all).extracting(ListedSession::lastUsedAt).containsExactly(late, early, early, null, null);
        for (int limit = 1; limit <= 5; limit++) {
            assertThat(pageByPage(byHost, SessionSort.RECENT, limit)).as("pages of %d", limit)
                    .containsExactlyElementsOf(expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0383")
    @Test
    @DisplayName("GRX-02: the earliest end of a live grant orders the sessions soonest first, equal ends by author, sessions without an ending live grant last; a revoked or ended grant does not count; alias order compares the alias in any case; every page size reads each session once")
    void grx02_expiryAndAliasOrdersPageWithoutGapsOrRepeats() {
        Project p = seed.project();
        Project q = seed.project();
        Authors by = Authors.onANewHost();
        session(by.a(), "beta");
        session(by.b(), "Alpha");
        session(by.c(), null);
        session(by.d(), "alpha");
        session(by.e(), "Gamma");
        Instant soon = NOW.plusSeconds(3600);
        Instant later = NOW.plusSeconds(7200);
        grant(p, by.a(), Scope.ISSUE_CREATE, later);
        grant(q, by.a(), Scope.SPEC_CREATE, null);
        grant(p, by.b(), Scope.ISSUE_CREATE, soon);
        grant(p, by.c(), Scope.ISSUE_CREATE, soon);
        SessionGrant revoked = grant(p, by.d(), Scope.ISSUE_CREATE, NOW.plusSeconds(60));
        ctx.tx(() -> state.revoke(revoked.id(), NOW));
        grant(q, by.d(), Scope.SPEC_CREATE, NOW);
        grant(p, by.e(), Scope.ISSUE_CREATE, null);
        SessionFilter byHost = new SessionFilter(null, List.of(by.host()), null, null);

        List<String> byExpiry = List.of(by.b(), by.c(), by.a(), by.d(), by.e());
        List<ListedSession> all = sessions.listedPage(byHost, NOW, SessionSort.EXPIRY, null, 10);
        assertThat(all).extracting(row -> row.session().author()).containsExactlyElementsOf(byExpiry);
        assertThat(all).extracting(ListedSession::earliestExpiry).containsExactly(soon, soon, later, null, null);
        List<String> byAlias = List.of(by.b(), by.d(), by.a(), by.e(), by.c());
        for (int limit = 1; limit <= 5; limit++) {
            assertThat(pageByPage(byHost, SessionSort.EXPIRY, limit)).as("expiry, pages of %d", limit)
                    .containsExactlyElementsOf(byExpiry);
            assertThat(pageByPage(byHost, SessionSort.ALIAS, limit)).as("alias, pages of %d", limit)
                    .containsExactlyElementsOf(byAlias);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0381")
    @Test
    @DisplayName("GRX-03: the status narrowing keeps sessions with a live grant, without one, or with a live grant that ends within 30 days, in the counts too; the author narrowing keeps exactly one session and none when it does not pass the other narrowing")
    void grx03_statusAndOneSession() {
        Project p = seed.project();
        String host = newHost();
        String granted = host + ":granted";
        String none = host + ":none";
        String expiring = host + ":expiring";
        String revokedOnly = host + ":revoked";
        session(granted, null);
        session(none, null);
        session(expiring, null);
        session(revokedOnly, null);
        grant(p, granted, Scope.ISSUE_CREATE, NOW.plus(SessionStatus.EXPIRING_WINDOW).plusSeconds(1));
        grant(p, expiring, Scope.ISSUE_CREATE, NOW.plus(SessionStatus.EXPIRING_WINDOW));
        SessionGrant revoked = grant(p, revokedOnly, Scope.ISSUE_CREATE, NOW.plusSeconds(60));
        ctx.tx(() -> state.revoke(revoked.id(), NOW));
        SessionFilter byHost = new SessionFilter(null, List.of(host), null, null);

        assertThat(authors(byHost.withStatus(SessionStatus.ANY))).containsExactly(expiring, granted, none, revokedOnly);
        assertThat(authors(byHost.withStatus(SessionStatus.GRANTED))).containsExactly(expiring, granted);
        assertThat(authors(byHost.withStatus(SessionStatus.NONE))).containsExactly(none, revokedOnly);
        assertThat(authors(byHost.withStatus(SessionStatus.EXPIRING))).as("ends within 30 days, inclusive")
                .containsExactly(expiring);
        assertThat(authors(new SessionFilter(null, List.of(host), List.of(p.id().value()), null).withStatus(SessionStatus.NONE)))
                .as("a live grant on the project and none at all: no session").isEmpty();

        assertThat(authors(byHost.forAuthor(granted))).containsExactly(granted);
        assertThat(authors(byHost.forAuthor(granted.toUpperCase(java.util.Locale.ROOT)))).as("exact author").isEmpty();
        assertThat(authors(byHost.withStatus(SessionStatus.NONE).forAuthor(granted))).isEmpty();
        assertThat(authors(SessionFilter.ALL.forAuthor(none))).containsExactly(none);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10440")
    @Test
    @DisplayName("the latest use and the earliest end of each session of a page come from its own grants: not from an earlier generation, a revoked or ended grant, or an author outside the page")
    void valuesOfAPageComeFromItsOwnAuthors() {
        Project p = seed.project();
        Authors by = Authors.onANewHost();
        session(by.a(), "a");
        SessionGrant earlier = grant(p, by.a(), Scope.SPEC_CREATE, NOW.plusSeconds(60));
        assertThat(ctx.tx(() -> state.markUsed(AuthorId.of(by.a()), p.id(), Scope.SPEC_CREATE, NOW.minusSeconds(10))))
                .isTrue();
        ctx.tx(() -> state.revoke(earlier.id(), NOW));
        ctx.txVoid(() -> sessions.insert(AuthorId.of(by.a()), 2, "a", true, null));
        Instant endOfA = NOW.plusSeconds(7200);
        ctx.tx(() -> store.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(by.a()), p.id(),
                Scope.ISSUE_CREATE, AuthorId.OWNER, GRANTED, endOfA, null, 2)));
        used(p, by.a(), NOW.minusSeconds(3600));
        session(by.b(), "b");
        grant(p, by.b(), Scope.ISSUE_CREATE, NOW);
        SessionFilter byHost = new SessionFilter(null, List.of(by.host()), null, null);
        List<Tuple> expected = List.of(tuple(by.a(), NOW.minusSeconds(3600), endOfA), tuple(by.b(), null, null));
        assertValues(byHost, expected);

        session(by.c(), "c");
        grant(p, by.c(), Scope.ISSUE_CREATE, NOW.plusSeconds(60));
        used(p, by.c(), NOW.minusSeconds(1));

        assertValues(byHost.forAuthor(by.a()), expected.subList(0, 1));
        assertThat(sessions.listedPage(byHost, NOW, SessionSort.ALIAS, null, 2))
                .extracting(row -> row.session().author(), ListedSession::lastUsedAt, ListedSession::earliestExpiry)
                .containsExactlyElementsOf(expected);
    }

    /** Every order gives each session of {@code filter} these values. */
    private void assertValues(SessionFilter filter, List<Tuple> expected) {
        for (SessionSort sort : SessionSort.values()) {
            assertThat(sessions.listedPage(filter, NOW, sort, null, 10)).as("%s", sort)
                    .extracting(row -> row.session().author(), ListedSession::lastUsedAt, ListedSession::earliestExpiry)
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    private List<String> authors(SessionFilter filter) {
        List<String> found = sessions.listedPage(filter, NOW, SessionSort.ALIAS, null, 100).stream()
                .map(row -> row.session().author()).toList();
        assertThat(sessions.countListed(filter, NOW)).as("the count of the same narrowing").isEqualTo(found.size());
        return found;
    }
}
