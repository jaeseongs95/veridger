// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.VerificationRepository.Item;
import org.veridger.database.repository.VerificationRepository.Retraction;
import org.veridger.database.repository.VerificationRepository.Stored;
import org.veridger.database.repository.VerificationRepository.Summary;
import org.veridger.database.repository.VerificationRepository.Target;
import org.veridger.database.repository.VerificationRepository.Waiver;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.MaxRows;

/** The verification records of issues, specifications and tasks as they are written once and read back: whole, in short, newest first, retracted and waived. */
@VeridgerKind("INT")
@DatabaseTest
class VerificationRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.500000Z");

    private LedgerTestContext ctx;
    private VerificationRepository verifications;
    private IdAllocator ids;
    private JdbcClient jdbc;
    private Project project;
    private String issue;
    private String spec;
    private String task;
    private int nextNo;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        verifications = ctx.bean(VerificationRepository.class);
        ids = ctx.bean(IdAllocator.class);
        jdbc = ctx.bean(JdbcClient.class);
        Seed seed = new Seed(ctx);
        project = seed.project();
        issue = seed.issue(project, 1, "an issue", T0).id().value();
        spec = seed.spec(project, 1, "a spec", T0).id().value();
        task = seed.task(project, 1, "a task").id().value();
    }

    private Stored record(VerificationVerdict verdict, Instant recordedAt, List<Target> targets, List<Item> items,
            List<String> evidence) {
        int no = ++nextNo;
        Stored stored = new Stored(project.code().value() + "-VER-" + String.format(Locale.ROOT, "%04d", no), project.id().value(), no,
                verdict, "ran the suite", "JDK 25 on Windows", recordedAt.minusSeconds(30), recordedAt, "codex:bob");
        ctx.txVoid(() -> verifications.insert(stored, targets, items, evidence));
        return stored;
    }

    private Stored record(Instant recordedAt, Target... targets) {
        return record(VerificationVerdict.PASS, recordedAt, List.of(targets), List.of(), List.of());
    }

    /** A history row of the test: a creation of a record, a correction, or a transition of a target. */
    private long history(String entity, String entityId, String op, @Nullable String from, @Nullable String to,
            String login) {
        long id = ctx.tx(() -> ids.next(Counter.HISTORY));
        jdbc.sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, from_state, to_state,
                                     changes, reason, operation_key, project_id)
                VALUES (:id, :at, 'codex:bob', :login, 'DECLARED', :entity, :entityId, :op, :from, :to, '{}', 'a reason of the test',
                        :key, :project)
                """).param("id", id).param("at", UtcTime.toDb(T0)).param("login", login).param("entity", entity)
                .param("entityId", entityId).param("op", op).param("from", from).param("to", to)
                .param("key", UUID.randomUUID().toString()).param("project", project.id().value()).update();
        return id;
    }

    private Target onIssue() {
        return new Target(DeliverableTarget.ISSUE, issue);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7486")
    @Test
    @DisplayName("a record reads back whole: its row, its targets in link order, its items in order with their outcome, and its "
            + "evidence in id order")
    void aRecordReadsBackWhole() {
        List<Target> targets = List.of(new Target(DeliverableTarget.TASK, task), onIssue(), new Target(DeliverableTarget.SPEC, spec));
        List<Item> items = List.of(new Item(1, "build", "gradle check", "green", "green", CheckOutcome.PASS),
                new Item(2, "docs", "read", "in step", "one stale line", CheckOutcome.FAIL),
                new Item(3, "linux", "none", "n/a", "n/a", CheckOutcome.NA));
        Stored stored = record(VerificationVerdict.FAIL, T0, targets, items, List.of("att-b", "att-a"));

        assertThat(verifications.find(stored.id())).contains(stored);
        assertThat(verifications.targets(stored.id())).containsExactlyInAnyOrderElementsOf(targets);
        assertThat(verifications.items(stored.id())).containsExactlyElementsOf(items);
        assertThat(verifications.evidence(stored.id())).containsExactly("att-a", "att-b");
        assertThat(verifications.targetsOf(List.of(stored.id(), "none"))).containsOnlyKeys(stored.id());
        assertThat(verifications.targetsOf(List.of(stored.id())).get(stored.id())).isEqualTo(verifications.targets(stored.id()));
        assertThat(verifications.find("none")).isEmpty();
        assertThat(verifications.retraction(stored.id())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7487")
    @Test
    @DisplayName("the short form of a record counts its items by outcome and says whether it is retracted")
    void theSummaryCountsItems() {
        Stored stored = record(VerificationVerdict.PASS, T0, List.of(onIssue()), List.of(
                new Item(1, "a", "b", "c", "d", CheckOutcome.PASS), new Item(2, "a", "b", "c", "d", CheckOutcome.PASS),
                new Item(3, "a", "b", "c", "d", CheckOutcome.NA)), List.of());

        assertThat(verifications.summaryById(stored.id())).contains(new Summary(stored.id(), VerificationVerdict.PASS,
                T0.minusSeconds(30), T0, "codex:bob", false, 3, 2, 0, 1));

        long correction = history("VERIFICATION", stored.id(), "EDIT", null, null, Channel.REVIEWER.login());
        Retraction retraction = new Retraction(stored.id(), correction, "measured the wrong build", "codex:bob", T0.plusSeconds(60));
        ctx.txVoid(() -> verifications.insertRetraction(retraction));

        assertThat(verifications.retraction(stored.id())).contains(retraction);
        assertThat(verifications.summaryById(stored.id())).map(Summary::retracted).contains(true);
        assertThat(verifications.summaryById("none")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7488")
    @Test
    @DisplayName("the latest standing record of a target is the newest one written, without retracted passes, also those that "
            + "the caller names; a target without one has none")
    void theLatestStandingRecord() {
        Stored first = record(T0, onIssue());
        history("VERIFICATION", first.id(), "CREATE", null, null, Channel.REVIEWER.login());
        Stored second = record(T0.plusSeconds(10), onIssue());
        history("VERIFICATION", second.id(), "CREATE", null, null, Channel.REVIEWER.login());
        Stored unflushed = record(T0.minusSeconds(10), onIssue());

        assertThat(verifications.latestStanding(DeliverableTarget.ISSUE, issue)).as("a record without its creation row sorts newest")
                .map(VerificationRepository.Latest::id).contains(unflushed.id());
        assertThat(verifications.latestStanding(DeliverableTarget.ISSUE, issue, List.of(unflushed.id())))
                .contains(new VerificationRepository.Latest(second.id(), VerificationVerdict.PASS, second.verNo()));
        assertThat(verifications.latestStanding(DeliverableTarget.ISSUE, issue, null)).map(VerificationRepository.Latest::id)
                .contains(unflushed.id());

        long correction = history("VERIFICATION", second.id(), "EDIT", null, null, Channel.REVIEWER.login());
        ctx.txVoid(() -> verifications.insertRetraction(
                new Retraction(second.id(), correction, "wrong build", "codex:bob", T0.plusSeconds(60))));
        assertThat(verifications.latestStanding(DeliverableTarget.ISSUE, issue, List.of(unflushed.id())))
                .map(VerificationRepository.Latest::id).contains(first.id());
        assertThat(verifications.latestStanding(DeliverableTarget.TASK, task)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7489")
    @Test
    @DisplayName("the recent records of a target are newest first, retracted ones included, at most as many as asked for, and counted")
    void theRecentRecordsOfATarget() {
        Stored first = record(T0, onIssue());
        history("VERIFICATION", first.id(), "CREATE", null, null, Channel.REVIEWER.login());
        Stored second = record(T0.plusSeconds(10), onIssue(), new Target(DeliverableTarget.TASK, task));
        history("VERIFICATION", second.id(), "CREATE", null, null, Channel.REVIEWER.login());

        assertThat(verifications.recent(DeliverableTarget.ISSUE, issue, new MaxRows(10))).extracting(Summary::id)
                .containsExactly(second.id(), first.id());
        assertThat(verifications.recent(DeliverableTarget.ISSUE, issue, new MaxRows(1))).extracting(Summary::id)
                .containsExactly(second.id());
        assertThat(verifications.recent(DeliverableTarget.SPEC, spec, new MaxRows(10))).isEmpty();
        assertThat(verifications.countFor(DeliverableTarget.ISSUE, issue)).isEqualTo(2);
        assertThat(verifications.countFor(DeliverableTarget.TASK, task)).isEqualTo(1);
        assertThat(verifications.countFor(DeliverableTarget.SPEC, spec)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7490")
    @Test
    @DisplayName("the recent records of several targets of every kind are each record once, newest recorded first, at most as many as "
            + "asked for; no targets have none")
    void theRecentRecordsOfSeveralTargets() {
        Stored onIssue = record(T0, onIssue());
        Stored onBoth = record(T0.plusSeconds(10), onIssue(), new Target(DeliverableTarget.SPEC, spec));
        Stored onTask = record(T0.plusSeconds(20), new Target(DeliverableTarget.TASK, task));
        List<Target> all = List.of(onIssue(), new Target(DeliverableTarget.SPEC, spec), new Target(DeliverableTarget.TASK, task));

        assertThat(verifications.recentForTargets(all, new MaxRows(10))).extracting(Summary::id)
                .containsExactly(onTask.id(), onBoth.id(), onIssue.id());
        assertThat(verifications.recentForTargets(all, new MaxRows(2))).extracting(Summary::id).containsExactly(onTask.id(), onBoth.id());
        assertThat(verifications.recentForTargets(List.of(new Target(DeliverableTarget.SPEC, spec)), new MaxRows(10)))
                .extracting(Summary::id).containsExactly(onBoth.id());
        assertThat(verifications.recentForTargets(List.of(), new MaxRows(10))).isEmpty();
        assertThat(verifications.recentForTargets(null, new MaxRows(10))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7491")
    @Test
    @DisplayName("the waivers of a target are newest first and each is found by its transition row")
    void theWaiversOfATarget() {
        long older = history("TASK", task, "TRANSITION", "ACTIVE", "COMPLETED", Channel.AUTHOR.login());
        long newer = history("TASK", task, "TRANSITION", "ACTIVE", "COMPLETED", Channel.AUTHOR.login());
        Waiver first = new Waiver(older, project.id().value(), DeliverableTarget.TASK, task, "COMPLETED", "no build yet", "claude:alice",
                T0);
        Waiver second = new Waiver(newer, project.id().value(), DeliverableTarget.TASK, task, "COMPLETED", "docs only", "claude:alice",
                T0.plusSeconds(5));
        ctx.txVoid(() -> {
            verifications.insertWaiver(first);
            verifications.insertWaiver(second);
        });

        assertThat(verifications.waivers(DeliverableTarget.TASK, task)).containsExactly(second, first);
        assertThat(verifications.waivers(DeliverableTarget.ISSUE, issue)).isEmpty();
        assertThat(verifications.waiver(older)).contains(first);
        assertThat(verifications.waiver(-1)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7492")
    @Test
    @DisplayName("the last return of an issue or a task is the latest reviewer transition back to work; other moves are not returns")
    void theLastReturn() {
        assertThat(verifications.lastReturn(DeliverableTarget.ISSUE, issue)).isEmpty();
        long returned = history("ISSUE", issue, "TRANSITION", "RESOLVED", "OPEN", Channel.REVIEWER.login());
        long again = history("ISSUE", issue, "TRANSITION", "RESOLVED", "OPEN", Channel.REVIEWER.login());
        history("ISSUE", issue, "TRANSITION", "RESOLVED", "OPEN", Channel.AUTHOR.login());
        history("TASK", task, "TRANSITION", "ACTIVE", "COMPLETED", Channel.REVIEWER.login());

        assertThat(verifications.lastReturn(DeliverableTarget.ISSUE, issue)).hasValue(Math.max(returned, again));
        assertThat(verifications.lastReturn(DeliverableTarget.TASK, task)).isEmpty();
        long taskReturn = history("TASK", task, "TRANSITION", "COMPLETED", "ACTIVE", Channel.REVIEWER.login());
        assertThat(verifications.lastReturn(DeliverableTarget.TASK, task)).hasValue(taskReturn);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7493")
    @Test
    @DisplayName("the creation of a record is its first creation row, absent until it is written")
    void theCreationOfARecord() {
        Stored stored = record(T0, onIssue());
        assertThat(verifications.creation(stored.id())).isEmpty();

        long created = history("VERIFICATION", stored.id(), "CREATE", null, null, Channel.REVIEWER.login());
        history("VERIFICATION", stored.id(), "CREATE", null, null, Channel.REVIEWER.login());

        assertThat(verifications.creation(stored.id())).hasValue(created);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7494")
    @Test
    @DisplayName("a project requires verification until its rule is turned off; an unknown project requires it and cannot be changed")
    void theVerificationRuleOfAProject() {
        String id = project.id().value();
        assertThat(verifications.verifyRequired(id)).isTrue();
        assertThat(verifications.projectsWithoutVerification()).doesNotContain(id);

        assertThat(verifications.setVerifyRequired(id, false)).isTrue();
        assertThat(verifications.verifyRequired(id)).isFalse();
        assertThat(verifications.projectsWithoutVerification()).contains(id);

        assertThat(verifications.setVerifyRequired(id, true)).isTrue();
        assertThat(verifications.verifyRequired(id)).isTrue();
        assertThat(verifications.verifyRequired("no-such-project")).isTrue();
        assertThat(verifications.setVerifyRequired("no-such-project", false)).isFalse();
    }
}
