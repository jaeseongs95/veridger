// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionQueryRepository;
import org.veridger.database.repository.CriterionQueryRepository.CriterionSummary;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DateQuery;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionStatus;
import org.veridger.database.repository.SpecQueryRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.SpecSummary;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.Spec;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * A list and its count find what the given conditions let through, and write no other one: an optional condition
 * ({@code :x IS NULL OR ...}) makes the database plan a repeated statement for almost no rows. A condition that is written and not
 * given binds a parameter all the same, so the number of the parameters shows it, whatever the statement looks like.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class GivenConditionStatementShapeTest {

    private static final Instant NOW = Instant.parse("2026-11-05T00:00:00Z");

    private final ApplicationContext context;
    private final RecordingDataSource spy;
    private final SpecRepository specStore;
    private final SpecQueryRepository specs;
    private final CriterionRepository criterionStore;
    private final CriterionQueryRepository criteria;
    private final IdAllocator ids;
    private final HistoryRepository history;
    private final VerificationRepository verificationStore;
    private final VerificationQueryRepository verifications;
    private final SessionGrantRepository grants;
    private final LedgerSessionRepository sessions;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    /** What a read gives, and how many parameters its statements bind. */
    private record Read<T>(T found, int parameters) {
    }

    private <T> Read<T> read(Supplier<T> query) {
        spy.clear();
        T found = query.get();
        return new Read<>(found, spy.bindings().size());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10296")
    @Test
    @DisplayName("the specifications are read and counted by the conditions that are given")
    void specifications() {
        Project project = seed.project();
        Spec planned = seed.spec(project, 1, "planned", NOW);
        Spec owned = saved(seed.spec(project, 2, "planned and owned", NOW).ownedBy(AuthorId.of("claude:a"), NOW));
        Spec active = saved(seed.spec(project, 3, "active and owned", NOW).ownedBy(AuthorId.of("claude:a"), NOW)
                .transitioned(SpecStatus.ACTIVE, NOW));
        seed.spec(seed.project(), 1, "of another project", NOW);
        SpecQueryRepository.Filter given = new SpecQueryRepository.Filter(SpecStatus.PLANNED, null, null, "claude:a", null);

        var all = read(() -> specs.page(project.id(), SpecQueryRepository.Filter.NONE, MaxRows.DEFAULT, null));
        var some = read(() -> specs.page(project.id(), given, MaxRows.DEFAULT, null));
        assertThat(all.found().rows()).extracting(SpecSummary::id).containsExactlyInAnyOrder(planned.id(), owned.id(), active.id());
        assertThat(some.found().rows()).extracting(SpecSummary::id).containsExactly(owned.id());
        assertThat(some.parameters()).isEqualTo(all.parameters() + 2);

        var countOfAll = read(() -> specs.count(project.id(), SpecQueryRepository.Filter.NONE, DateQuery.NONE, null));
        var countOfSome = read(() -> specs.count(project.id(), given, DateQuery.NONE, null));
        assertThat(countOfAll).isEqualTo(new Read<>(3L, 1));
        assertThat(countOfSome).isEqualTo(new Read<>(1L, 3));
    }

    private Spec saved(Spec spec) {
        return LedgerTestContext.as(Seed.ALICE, () -> specStore.save(spec));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10297")
    @Test
    @DisplayName("the criteria are read and counted by the conditions that are given")
    void criteria() {
        Project project = seed.project();
        String prefix = project.id().value();
        Criterion open = seed.criterion(project, prefix + "-1", "1.0.0", "A-01");
        Criterion unmet = seed.criterion(project, prefix + "-2", "1.0.0", "A-02");
        Criterion met = LedgerTestContext.as(Seed.ALICE, () -> criterionStore.save(unmet.transitioned(CriterionState.MET)));
        Criterion later = seed.criterion(project, prefix + "-3", "2.0.0", "A-01");
        // no filter at all says nothing about archived milestones either, which Filter.NONE leaves out
        CriterionQueryRepository.Filter none = new CriterionQueryRepository.Filter(null, null, null);
        CriterionQueryRepository.Filter given = new CriterionQueryRepository.Filter(CriterionState.MET, met.milestoneId(), null);

        var all = read(() -> criteria.page(project.id(), none, MaxRows.DEFAULT, null));
        var some = read(() -> criteria.page(project.id(), given, MaxRows.DEFAULT, null));
        assertThat(all.found().rows()).extracting(CriterionSummary::id).containsExactly(later.id(), met.id(), open.id());
        assertThat(some.found().rows()).extracting(CriterionSummary::id).containsExactly(met.id());
        assertThat(some.parameters()).isEqualTo(all.parameters() + 2);

        assertThat(read(() -> criteria.count(project.id(), none, DateQuery.NONE))).isEqualTo(new Read<>(3L, 1));
        assertThat(read(() -> criteria.count(project.id(), given, DateQuery.NONE))).isEqualTo(new Read<>(1L, 3));
        // one end of a range is one condition more than the order by that date
        DateQuery ordered = new DateQuery(DateQuery.Column.CREATED, null, null, DateQuery.Column.CREATED, false);
        DateQuery since = new DateQuery(DateQuery.Column.CREATED, NOW, null, DateQuery.Column.CREATED, false);
        var undated = read(() -> criteria.page(project.id(), none, MaxRows.DEFAULT, ordered, null));
        var dated = read(() -> criteria.page(project.id(), none, MaxRows.DEFAULT, since, null));
        assertThat(undated.found().rows()).hasSize(3);
        assertThat(dated.found().rows()).as("nothing says when these criteria were made").isEmpty();
        assertThat(dated.parameters()).isEqualTo(undated.parameters() + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10298")
    @Test
    @DisplayName("the waived completions are counted by the conditions that are given")
    void waivedCompletions() {
        Project project = seed.project();
        waived(project, Seed.ALICE, NOW);
        waived(project, Seed.ALICE, NOW.minusSeconds(1));
        waived(project, Seed.BOB, NOW);
        waived(seed.project(), Seed.ALICE, NOW);

        VerificationQueryRepository.Filter given = new VerificationQueryRepository.Filter(project.id().value(), null, null, null,
                Seed.ALICE.value(), NOW, null);

        var all = read(() -> verifications.counts(VerificationQueryRepository.Filter.NONE).waived());
        var some = read(() -> verifications.counts(given).waived());
        assertThat(all.found()).isEqualTo(4);
        assertThat(some.found()).isEqualTo(1);
        assertThat(some.parameters()).as("three conditions of the waivers and of the records").isEqualTo(all.parameters() + 6);
    }

    private void waived(Project project, AuthorId author, Instant at) {
        HistoryEntry entry = history.insert(new HistoryEntry(ids.next(Counter.HISTORY), at, author, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.TASK, "T-1", HistoryOp.TRANSITION, "ACTIVE", "COMPLETED", null, null,
                "a reason of enough length", null, null, null, new OperationKey(UUID.randomUUID().toString()), null, null));
        verificationStore.insertWaiver(new VerificationRepository.Waiver(Objects.requireNonNull(entry.id()), project.id().value(),
                DeliverableTarget.TASK, "T-1", "COMPLETED", "no bench this week", author.value(), at));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10299")
    @Test
    @DisplayName("the sessions are counted by the conditions that are given")
    void listedSessions() {
        Project project = seed.project();
        sessions.insert(AuthorId.of("shape:granted"), 1, null, true, null);
        sessions.insert(AuthorId.of("shape:expired"), 1, null, true, null);
        grant(project, "shape:granted", null);
        grant(project, "shape:expired", NOW.minusSeconds(1));

        assertThat(read(() -> sessions.countListed(SessionFilter.ALL, NOW))).isEqualTo(new Read<>(2, 0));
        assertThat(read(() -> sessions.countListed(SessionFilter.ALL.withStatus(SessionStatus.GRANTED), NOW)))
                .isEqualTo(new Read<>(1, 1));
        assertThat(read(() -> sessions.countListed(SessionFilter.ALL.withStatus(SessionStatus.NONE).forAuthor("shape:expired"), NOW)))
                .isEqualTo(new Read<>(1, 2));
    }

    private void grant(Project project, String author, @Nullable Instant expiresAt) {
        grants.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(author), project.id(), Scope.READ,
                AuthorId.OWNER, NOW.minusSeconds(60), expiresAt, null));
    }
}
