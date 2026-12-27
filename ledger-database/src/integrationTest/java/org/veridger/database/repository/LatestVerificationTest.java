// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.VerificationQueryRepository.Counts;
import org.veridger.database.repository.VerificationQueryRepository.Filter;
import org.veridger.database.repository.VerificationQueryRepository.Row;
import org.veridger.database.repository.VerificationRepository.Retraction;
import org.veridger.database.repository.VerificationRepository.Stored;
import org.veridger.database.repository.VerificationRepository.Target;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * The list and the counts of the latest records of the targets name exactly the records that a completion is decided on
 * ({@link VerificationRepository#latestStanding}), whichever filters narrow them.
 */
@VeridgerKind("INT")
@DatabaseTest
class LatestVerificationTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");
    private static final String ALICE = "claude:alice";
    private static final String BOB = "codex:bob";
    private static final MaxRows ALL = MaxRows.of(200);
    private static final MaxRows PAGE = MaxRows.of(3);

    private record Kept(Stored stored, List<Target> targets) {
    }

    private LedgerTestContext ctx;
    private VerificationRepository verifications;
    private VerificationQueryRepository queries;
    private List<Project> projects;
    private List<Target> targets;
    private final Map<String, Long> numbers = new HashMap<>();
    private final Set<String> retracted = new HashSet<>();

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        verifications = ctx.bean(VerificationRepository.class);
        queries = ctx.bean(VerificationQueryRepository.class);
        // a filter may span every project, so the records and the waived completions of the other tests have to go
        JdbcClient jdbc = ctx.jdbc();
        jdbc.sql("DELETE FROM verification_waiver").update();
        for (String part : List.of("retraction", "target", "item", "evidence")) {
            jdbc.sql("DELETE FROM verification_" + part + " WHERE verification_id IN (SELECT id FROM verification)").update();
        }
        jdbc.sql("DELETE FROM verification WHERE project_id IN (SELECT id FROM project)").update();
        Seed seed = new Seed(ctx);
        projects = List.of(seed.project(), seed.project(), seed.project());
        targets = new ArrayList<>();
        for (Project project : projects) {
            for (int n = 1; n <= 2; n++) {
                targets.add(new Target(DeliverableTarget.ISSUE, seed.issue(project, n, "issue " + n, T0).id().value()));
                targets.add(new Target(DeliverableTarget.SPEC, seed.spec(project, n, "spec " + n, T0).id().value()));
                targets.add(new Target(DeliverableTarget.TASK, seed.task(project, n, "task " + n).id().value()));
            }
        }
    }

    private Kept record(Project project, VerificationVerdict verdict, String actor, Instant at, List<Target> of) {
        long no = numbers.merge(project.id().value(), 1L, Long::sum);
        Stored stored = new Stored(project.code().value() + "-VER-" + String.format(Locale.ROOT, "%04d", no), project.id().value(),
                no, verdict, "ran the suite", "JDK 25", at, at, actor);
        ctx.txVoid(() -> verifications.insert(stored, of, List.of(), List.of()));
        return new Kept(stored, of);
    }

    private long history(Kept record, HistoryOp op) {
        return ctx.tx(() -> {
            long id = ctx.bean(IdAllocator.class).next(Counter.HISTORY);
            ctx.bean(HistoryRepository.class).insert(new HistoryEntry(id, T0, AuthorId.of(BOB), "ledger_reviewer",
                    ActorAssurance.DECLARED, HistoryEntity.VERIFICATION, record.stored().id(), op, null, null,
                    JsonDocument.EMPTY_OBJECT, null, "a reason of the test", null, null, null,
                    new OperationKey(UUID.randomUUID().toString()), null, null, null, record.stored().projectId()));
            return id;
        });
    }

    private void retract(Kept record) {
        long correction = history(record, HistoryOp.EDIT);
        ctx.txVoid(() -> verifications.insertRetraction(
                new Retraction(record.stored().id(), correction, "wrong build", BOB, T0.plusSeconds(9_000))));
        retracted.add(record.stored().id());
    }

    private static List<@Nullable String> idsOf(List<Row> rows) {
        return rows.stream().map(Row::id).toList();
    }

    /** Records whose creation order is not the order of their time, some retracted and some without a creation row. */
    private List<Kept> records(Random random) {
        List<Kept> out = new ArrayList<>();
        for (int n = 0; n < 60; n++) {
            Project project = projects.get(random.nextInt(projects.size()));
            List<Target> of = new ArrayList<>(targets);
            Collections.shuffle(of, random);
            out.add(record(project, random.nextBoolean() ? VerificationVerdict.PASS : VerificationVerdict.FAIL,
                    random.nextBoolean() ? ALICE : BOB, T0.plusSeconds(60L * random.nextInt(20)),
                    List.copyOf(of.subList(0, 1 + random.nextInt(3)))));
        }
        List<Kept> created = new ArrayList<>(out);
        Collections.shuffle(created, random);
        created.subList(3, created.size()).forEach(kept -> history(kept, HistoryOp.CREATE));
        created.subList(0, 12).forEach(kept -> {
            if (random.nextBoolean()) {
                retract(kept);
            }
        });
        return out;
    }

    /** The id of the latest standing record of each target that has one, as a completion reads it. */
    private Map<Target, String> decidedOn() {
        Map<Target, String> out = new HashMap<>();
        targets.forEach(t -> verifications.latestStanding(t.entity(), t.id()).ifPresent(latest -> out.put(t, latest.id())));
        return out;
    }

    private static boolean matches(Kept kept, Filter filter, Map<Target, String> decidedOn) {
        Stored stored = kept.stored();
        return (filter.project() == null || Objects.equals(filter.project(), stored.projectId()))
                && (filter.allowedProjects() == null || filter.allowedProjects().contains(stored.projectId()))
                && (filter.actor() == null || Objects.equals(filter.actor(), stored.createdBy()))
                && (filter.from() == null || !stored.recordedAt().isBefore(filter.from()))
                && (filter.until() == null || stored.recordedAt().isBefore(filter.until()))
                && kept.targets().stream().filter(t -> filter.targetKind() == null || filter.targetKind() == t.entity())
                        .filter(t -> filter.targetId() == null || Objects.equals(filter.targetId(), t.id()))
                        .anyMatch(t -> !filter.latestOnly() || Objects.equals(decidedOn.get(t), stored.id()));
    }

    @SafeVarargs
    private static <T> @Nullable T maybe(Random random, T... values) {
        return random.nextBoolean() ? null : values[random.nextInt(values.length)];
    }

    private Filter anyFilter(Random random) {
        String first = projects.getFirst().id().value();
        String second = projects.get(1).id().value();
        Target target = maybe(random, targets.toArray(Target[]::new));
        DeliverableTarget kind = target != null && random.nextBoolean() ? target.entity()
                : target == null ? maybe(random, DeliverableTarget.values()) : null;
        return new Filter(maybe(random, first, second), target == null ? null : target.id(), kind,
                maybe(random, VerificationShow.PASS, VerificationShow.FAIL, VerificationShow.RETRACTED),
                maybe(random, ALICE, BOB), maybe(random, T0.plusSeconds(300), T0.plusSeconds(600)),
                maybe(random, T0.plusSeconds(700), T0.plusSeconds(1000)), random.nextInt(4) > 0,
                random.nextInt(3) == 0 ? Set.of(first, second) : null);
    }

    /** What the list and the counts call the record: passing, failing or retracted. */
    private VerificationShow kindOf(Kept kept) {
        if (retracted.contains(kept.stored().id())) {
            return VerificationShow.RETRACTED;
        }
        return kept.stored().verdict() == VerificationVerdict.PASS ? VerificationShow.PASS : VerificationShow.FAIL;
    }

    /** The whole list, read in small pages. */
    private List<Row> paged(Filter filter) {
        KeysetPage<Row> page = queries.page(filter, PAGE, null);
        List<Row> out = new ArrayList<>(page.rows());
        while (page.truncated()) {
            page = queries.page(filter, PAGE, page.rows().getLast().cursor());
            out.addAll(page.rows());
        }
        return out;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9946")
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3})
    @DisplayName("under any filters the list, its pages and the counts hold the records that match; those of the latest records only hold the ones that a completion of a target is decided on")
    void theListIsWhatACompletionIsDecidedOn(long seed) {
        Random random = new Random(seed);
        // one transaction: the records are read when all of them are there
        List<Kept> all = ctx.tx(() -> records(random));
        Map<Target, String> decidedOn = decidedOn();
        assertThat(decidedOn).isNotEmpty();
        for (int n = 0; n < 200; n++) {
            Filter filter = anyFilter(random);
            List<Kept> expected = all.stream().filter(kept -> matches(kept, filter, decidedOn))
                    .sorted(Comparator.comparing((Kept kept) -> kept.stored().recordedAt())
                            .thenComparing(kept -> kept.stored().id()).reversed()).toList();
            List<String> shown = expected.stream().filter(kept -> filter.show() == null || filter.show() == kindOf(kept))
                    .map(kept -> kept.stored().id()).toList();
            Map<VerificationShow, Long> counted = expected.stream()
                    .collect(Collectors.groupingBy(this::kindOf, Collectors.counting()));

            assertThat(idsOf(queries.page(filter, ALL, null).rows())).as("%s", filter).isEqualTo(shown);
            assertThat(idsOf(paged(filter))).as("pages of %s", filter).isEqualTo(shown);
            assertThat(queries.counts(filter)).as("%s", filter).isEqualTo(new Counts(
                    counted.getOrDefault(VerificationShow.PASS, 0L), counted.getOrDefault(VerificationShow.FAIL, 0L),
                    counted.getOrDefault(VerificationShow.RETRACTED, 0L), 0));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9947")
    @Test
    @DisplayName("a record is not the latest when a later one exists outside the filter: after the end of the period, in another project, or by another author")
    void aLaterRecordOutsideTheFilterCounts() {
        Target task = targets.stream().filter(t -> t.entity() == DeliverableTarget.TASK).findFirst().orElseThrow();
        Kept early = record(projects.getFirst(), VerificationVerdict.PASS, ALICE, T0.plusSeconds(600), List.of(task));
        history(early, HistoryOp.CREATE);
        String project = early.stored().projectId();
        Filter until = new Filter(null, null, null, null, null, null, T0.plusSeconds(700), true);
        Filter inProject = new Filter(project, null, null, null, null, null, null, true);
        Filter allowed = new Filter(null, null, null, null, null, null, null, true, Set.of(project));
        Filter byAlice = new Filter(null, null, null, null, ALICE, null, null, true);
        List<Filter> filters = List.of(until, inProject, allowed, byAlice);
        assertThat(filters).allSatisfy(filter -> assertThat(idsOf(queries.page(filter, ALL, null).rows()))
                .containsExactly(early.stored().id()));

        Kept later = record(projects.get(1), VerificationVerdict.PASS, BOB, T0.plusSeconds(800), List.of(task));
        history(later, HistoryOp.CREATE);

        assertThat(filters).allSatisfy(filter -> {
            assertThat(queries.page(filter, ALL, null).rows()).isEmpty();
            assertThat(queries.counts(filter)).isEqualTo(new Counts(0, 0, 0, 0));
        });
        retract(later);
        assertThat(filters).allSatisfy(filter -> assertThat(queries.counts(filter)).isEqualTo(new Counts(1, 0, 0, 0)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9948")
    @Test
    @DisplayName("the record that was written last is the latest, also when its time is earlier than that of the one before it")
    void theOrderOfWritingDecides() {
        Target issue = targets.getFirst();
        Kept clockAhead = record(projects.getFirst(), VerificationVerdict.PASS, ALICE, T0.plusSeconds(60), List.of(issue));
        Kept writtenLast = record(projects.getFirst(), VerificationVerdict.FAIL, BOB, T0, List.of(issue));
        history(clockAhead, HistoryOp.CREATE);
        history(writtenLast, HistoryOp.CREATE);

        assertThat(verifications.latestStanding(issue.entity(), issue.id())).map(VerificationRepository.Latest::id)
                .contains(writtenLast.stored().id());
        assertThat(idsOf(queries.page(new Filter(null, issue.id(), null, null, null, null, null, true), ALL, null).rows()))
                .containsExactly(writtenLast.stored().id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9949")
    @Test
    @DisplayName("projects of more than one statement each narrow the list and the counts of the latest records")
    void manyAllowedProjects() {
        Kept seen = record(projects.getFirst(), VerificationVerdict.PASS, ALICE, T0, targets.subList(0, 3));
        history(seen, HistoryOp.CREATE);
        Kept hidden = record(projects.get(1), VerificationVerdict.PASS, ALICE, T0, targets.subList(3, 6));
        history(hidden, HistoryOp.CREATE);
        Set<String> allowed = new HashSet<>(Set.of(seen.stored().projectId()));
        for (int n = 0; n < 1_100; n++) {
            allowed.add("other-" + n);
        }
        Filter filter = new Filter(null, null, null, null, null, null, null, true, allowed);

        assertThat(idsOf(queries.page(filter, ALL, null).rows())).containsExactly(seen.stored().id());
        assertThat(queries.counts(filter)).isEqualTo(new Counts(1, 0, 0, 0));
    }
}
