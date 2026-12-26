// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;

@VeridgerKind("UNIT")
class SessionNamesTest {

    private static final Instant T1 = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-10T00:00:00Z");
    private static final LedgerSession GEN1 = new LedgerSession("claude:s1", 1L, "Alpha One", Flag.YES, Flag.NO, 0L, T1);
    private static final LedgerSession GEN2 = new LedgerSession("claude:s1", 2L, "Alpha Two", Flag.YES, Flag.NO, 100L, T2);
    private static final LedgerSession OTHER = new LedgerSession("codex:s2", 1L, "Beta", Flag.YES, Flag.NO, 0L, null);
    private static final List<LedgerSession> TABLE = List.of(GEN1, GEN2, OTHER);

    /**
     * A repository that answers only the lookup by author, from {@link #TABLE}, and records the authors of each lookup; any
     * other read (the whole table above all) fails the test.
     */
    private static LedgerSessionRepository byAuthorsOnly(List<List<String>> lookups) {
        return mock(LedgerSessionRepository.class, invocation -> {
            if (!"findByAuthors".equals(invocation.getMethod().getName())) {
                throw new AssertionError("a read other than by author: " + invocation.getMethod().getName());
            }
            List<String> authors = invocation.getArgument(0);
            lookups.add(List.copyOf(authors));
            return TABLE.stream().filter(row -> authors.contains(row.author())).toList();
        });
    }

    /** The names over a service that answers from {@link #TABLE}; a label neither reads grants nor writes an audit row. */
    private static SessionNames names(List<List<String>> lookups) {
        return new SessionNames(new SessionAliasService(byAuthorsOnly(lookups), mock(GrantService.class),
                mock(OwnerAuditWriter.class)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7315")
    @Test
    @DisplayName("a page that carries no sessions reads the generations of only the authors its template asks for, each once, "
            + "and never the whole session table; the labels are those of the generations")
    void aPageWithoutSessionsReadsOnlyTheAuthorsAsked() {
        List<List<String>> lookups = new ArrayList<>();
        SessionNames names = names(lookups);
        names.use(null);

        assertThat(names.label("claude:s1")).isEqualTo("Alpha Two");
        assertThat(names.label("claude:s1", null)).as("without a time the last generation").isEqualTo("Alpha Two");
        assertThat(names.label("claude:s1", T1)).isEqualTo("Alpha One");
        assertThat(names.label("claude:s1", T2)).as("from its first moment on").isEqualTo("Alpha Two");
        assertThat(names.label("claude:s1", Instant.parse("2026-10-01T00:00:00Z"))).isEqualTo("claude:s1");
        assertThat(names.labelHistory("claude:s1", 0L)).as("before the first history row").isEqualTo("claude:s1");
        assertThat(names.labelHistory("claude:s1", 50L)).isEqualTo("Alpha One");
        assertThat(names.labelHistory("claude:s1", 101L)).isEqualTo("Alpha Two");
        assertThat(names.alias("claude:unknown")).isNull();
        assertThat(names.label("claude:unknown")).isEqualTo("claude:unknown");
        assertThat(names.label("user:owner")).as("an author that is no session is never looked up").isEqualTo("user:owner");
        assertThat(names.label("codex:s2", T1)).as("a session without the time of its opening").isEqualTo("Beta");

        assertThat(lookups).containsExactly(List.of("claude:s1"), List.of("claude:unknown"), List.of("codex:s2"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7316")
    @Test
    @DisplayName("a page that carries its sessions labels from them and reads nothing, also for an author it did not carry")
    void aPageWithSessionsReadsNothing() {
        List<List<String>> lookups = new ArrayList<>();
        SessionNames names = names(lookups);
        names.use(List.of(GEN1, GEN2));

        assertThat(names.label("claude:s1")).isEqualTo("Alpha Two");
        assertThat(names.label("codex:s2")).isEqualTo("codex:s2");
        assertThat(lookups).isEmpty();
    }
}
