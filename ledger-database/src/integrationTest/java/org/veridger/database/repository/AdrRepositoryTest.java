// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AdrRepository.Filter;
import org.veridger.database.repository.AdrRepository.LinkKind;
import org.veridger.database.repository.AdrRepository.StatusCount;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.value.AdrId;
import org.veridger.testing.Waits;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.ClonedDatabase;

/**
 * ADR-05 to ADR-08: the repository of architecture decision records on the database: numbering, the conditional update,
 * the page of a filter (newest number first, statuses, a text of the id or title with LIKE wildcards taken literally), the
 * counts, the records a record superseded, and the links with their kinds, titles and states.
 */
@VeridgerKind("INT")
@DatabaseTest
class AdrRepositoryTest {

    private static final Instant T0 = LedgerTestContext.START;

    private LedgerTestContext ctx;
    private Seed seed;
    private AdrRepository adrs;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        adrs = ctx.bean(AdrRepository.class);
    }

    private Adr insert(Project project, String title, AdrStatus status, @Nullable AdrId supersededBy) {
        return ctx.tx(() -> {
            long no = ctx.bean(IdAllocator.class).nextAdrNo(project.code());
            Adr adr = new Adr(AdrId.of(project.code(), no), project.id(), title, status, "context", "decision", null,
                    null, status == AdrStatus.PROPOSED ? null : T0, supersededBy, null, null, 1, T0, T0, "claude:alice");
            adrs.insert(adr);
            return adr;
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0063")
    @Test
    @DisplayName("ADR-05: numbers start at 1 per project; an update writes only over the version it read and gives the next one; a stale "
            + "version writes nothing")
    void numbersAndTheConditionalUpdate() {
        Project project = seed.project();
        Project other = seed.project();
        Adr first = insert(project, "First", AdrStatus.PROPOSED, null);
        Adr second = insert(project, "Second", AdrStatus.PROPOSED, null);
        Adr elsewhere = insert(other, "Elsewhere", AdrStatus.PROPOSED, null);
        assertThat(List.of(first.id().number(), second.id().number(), elsewhere.id().number())).containsExactly(1L, 2L,
                1L);
        assertThat(first.id().value()).isEqualTo(project.code().value() + "-ADR-0001");

        Adr accepted = first.moved(AdrStatus.ACCEPTED, null, T0.plusSeconds(5));
        assertThat(ctx.tx(() -> adrs.update(accepted))).isTrue();
        Adr read = adrs.findById(first.id()).orElseThrow();
        assertThat(read.status()).isEqualTo(AdrStatus.ACCEPTED);
        assertThat(read.version()).isEqualTo(2);
        assertThat(read.decidedAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(ctx.tx(() -> adrs.update(accepted))).as("the version it read is gone").isFalse();
        assertThat(adrs.findById(AdrId.of(project.code(), 99))).isEmpty();
        assertThat(adrs.findAll(List.of(second.id(), first.id(), AdrId.of(project.code(), 99), first.id())))
                .extracting(adr -> adr.id().value()).containsExactly(first.id().value(), second.id().value());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10813")
    @Test
    @DisplayName("the records of a project are named by id and title in the order of their numbers, without those of another project")
    void namesOfOneProject() {
        Project project = seed.project();
        Adr first = insert(project, "First", AdrStatus.ACCEPTED, null);
        insert(seed.project(), "Elsewhere", AdrStatus.PROPOSED, null);
        Adr second = insert(project, "Second", AdrStatus.PROPOSED, null);

        assertThat(adrs.namesOfProject(project.id())).containsExactly(
                new AdrRepository.Named(first.id().value(), "First"), new AdrRepository.Named(second.id().value(), "Second"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0064")
    @Test
    @DisplayName("ADR-06: a page lists the filter newest number first and stops at the number before; the statuses narrow it, none means "
            + "all; the text matches the id or the title, ignores case and takes % and _ literally; count and countByStatus agree")
    void pagesFiltersAndCounts() {
        Project project = seed.project();
        Adr one = insert(project, "Use PostgreSQL", AdrStatus.ACCEPTED, null);
        insert(project, "Use 100% tests", AdrStatus.REJECTED, null);
        Adr three = insert(project, "Cache_layer", AdrStatus.PROPOSED, null);
        Adr four = insert(project, "Replace the cache", AdrStatus.ACCEPTED, null);
        insert(seed.project(), "Use PostgreSQL", AdrStatus.ACCEPTED, null);

        Filter valid = new Filter(project.id(), AdrStatus.VALID, null);
        KeysetPage<Adr> page = adrs.page(valid, null, 2);
        assertThat(page.rows()).extracting(adr -> adr.id().number()).containsExactly(4L, 3L);
        assertThat(page.truncated()).isTrue();
        KeysetPage<Adr> next = adrs.page(valid, three.id().number(), 2);
        assertThat(next.rows()).extracting(adr -> adr.id().number()).containsExactly(1L);
        assertThat(next.truncated()).isFalse();
        assertThat(adrs.count(valid)).isEqualTo(3);

        Filter all = new Filter(project.id(), null, null);
        assertThat(adrs.page(all, null, 10).rows()).hasSize(4);
        assertThat(adrs.count(all)).isEqualTo(4);
        assertThat(adrs.page(new Filter(project.id(), Set.of(AdrStatus.REJECTED), null), null, 10).rows())
                .extracting(Adr::title).containsExactly("Use 100% tests");

        assertThat(adrs.page(new Filter(project.id(), null, "CACHE"), null, 10).rows()).extracting(Adr::title)
                .containsExactly("Replace the cache", "Cache_layer");
        assertThat(adrs.page(new Filter(project.id(), null, "e_l"), null, 10).rows()).extracting(Adr::title)
                .containsExactly("Cache_layer");
        assertThat(adrs.page(new Filter(project.id(), null, "0%"), null, 10).rows()).extracting(Adr::title)
                .containsExactly("Use 100% tests");
        assertThat(adrs.page(new Filter(project.id(), null, "adr-0001"), null, 10).rows())
                .extracting(adr -> adr.id().value()).containsExactly(one.id().value());
        assertThat(adrs.count(new Filter(project.id(), null, "cache"))).isEqualTo(2);

        assertThat(adrs.countByStatus(project.id())).extracting(StatusCount::status, StatusCount::count)
                .containsExactly(tuple(AdrStatus.PROPOSED, 1L), tuple(AdrStatus.ACCEPTED, 2L),
                        tuple(AdrStatus.REJECTED, 1L));
        assertThat(four.status()).isEqualTo(AdrStatus.ACCEPTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0062")
    @Test
    @DisplayName("ADR-07: the records a record superseded are the rows that name it, in number order")
    void supersededByListsTheRowsThatNameTheRecord() {
        Project project = seed.project();
        Adr successor = insert(project, "New", AdrStatus.ACCEPTED, null);
        Adr old1 = insert(project, "Old 1", AdrStatus.SUPERSEDED, successor.id());
        Adr old2 = insert(project, "Old 2", AdrStatus.SUPERSEDED, successor.id());
        insert(project, "Unrelated", AdrStatus.ACCEPTED, null);
        assertThat(adrs.supersededBy(successor.id())).extracting(adr -> adr.id().value())
                .containsExactly(old1.id().value(), old2.id().value());
        assertThat(adrs.supersededBy(old1.id())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0065")
    @Test
    @DisplayName("ADR-08: a link is added once and removed once; the links list the issue, specification and task with title, state and "
            + "project, by kind and id")
    void linksAreAddedOnceAndListedWithTheirTargets() {
        Project project = seed.project();
        var issue = seed.issue(project, 1, "An issue", T0);
        var spec = seed.spec(project, 1, "A spec", T0);
        var task = seed.task(project, 1, "A task");
        Adr adr = insert(project, "Linked", AdrStatus.PROPOSED, null);

        assertThat(ctx.tx(() -> adrs.link(adr.id(), LinkKind.TASK, task.id().value(), "claude:alice"))).isTrue();
        assertThat(ctx.tx(() -> adrs.link(adr.id(), LinkKind.ISSUE, issue.id().value(), "claude:alice"))).isTrue();
        assertThat(ctx.tx(() -> adrs.link(adr.id(), LinkKind.SPEC, spec.id().value(), "claude:alice"))).isTrue();
        assertThat(ctx.tx(() -> adrs.link(adr.id(), LinkKind.SPEC, spec.id().value(), "claude:alice"))).isFalse();

        assertThat(adrs.links(adr.id())).extracting(AdrRepository.LinkedRecord::kind, AdrRepository.LinkedRecord::id,
                AdrRepository.LinkedRecord::title, AdrRepository.LinkedRecord::projectId)
                .containsExactly(tuple(LinkKind.ISSUE, issue.id().value(), "An issue", project.id().value()),
                        tuple(LinkKind.SPEC, spec.id().value(), "A spec", project.id().value()),
                        tuple(LinkKind.TASK, task.id().value(), "A task", project.id().value()));
        assertThat(adrs.links(adr.id())).extracting(AdrRepository.LinkedRecord::state)
                .containsExactly("OPEN", "PLANNED", "PLANNED");
        // a read gives its connection back: more reads than the pool has connections
        for (int n = 0; n <= ClonedDatabase.OWNER_POOL_SIZE; n++) {
            assertThat(adrs.links(adr.id())).hasSize(3);
        }

        assertThat(ctx.tx(() -> adrs.unlink(adr.id(), LinkKind.SPEC, spec.id().value()))).isTrue();
        assertThat(ctx.tx(() -> adrs.unlink(adr.id(), LinkKind.SPEC, spec.id().value()))).isFalse();
        assertThat(adrs.links(adr.id())).extracting(AdrRepository.LinkedRecord::kind)
                .containsExactly(LinkKind.ISSUE, LinkKind.TASK);
        assertThat(LinkKind.ISSUE.key(adr.id(), "X-I-0001")).isEqualTo(adr.id().value() + "|issue:X-I-0001");
        assertThat(LinkKind.TASK.token()).isEqualTo("task");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9837")
    @Test
    @DisplayName("ADR-08: of two transactions that add the same link at the same time one adds it; the other waits for it and answers "
            + "that it was there, without a duplicate key")
    void theSameLinkAddedTwiceAtTheSameTimeIsAddedOnce() throws Exception {
        Project project = seed.project();
        var issue = seed.issue(project, 1, "An issue", T0);
        Adr adr = insert(project, "Linked", AdrStatus.PROPOSED, null);
        JdbcClient jdbc = ctx.jdbc();
        CountDownLatch added = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        Future<Boolean> first = Parallel.start(() -> ctx.tx(() -> {
            boolean linked = adrs.link(adr.id(), LinkKind.ISSUE, issue.id().value(), "claude:alice");
            holder.set(LockWaits.backendPid(jdbc));
            added.countDown();
            awaitRelease(release);
            return linked;
        }));
        assertThat(added.await(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
        Future<Boolean> second = Parallel.start(() -> ctx.tx(() -> {
            boolean linked = adrs.link(adr.id(), LinkKind.ISSUE, issue.id().value(), "claude:bob");
            // the transaction goes on after the link that was there already
            assertThat(adrs.links(adr.id())).hasSize(1);
            return linked;
        }));
        LockWaits.awaitWaitingFor(jdbc, holder.get());
        release.countDown();

        assertThat(first.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(second.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(jdbc.sql("SELECT created_by FROM adr_link WHERE adr_id = :adr").param("adr", adr.id().value())
                .query(String.class).list()).containsExactly("claude:alice");
    }

    private static void awaitRelease(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).as("released by the test within 30 seconds").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted before the test released the transaction", e);
        }
    }
}
