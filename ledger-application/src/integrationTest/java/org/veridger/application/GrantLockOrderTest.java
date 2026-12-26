// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.application.support.LockRow.lockedWhileWaitingFor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LockRow;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * SVC-LOCK-01 and SVC-LOCK-02: the order of the locks of the writes and of the session grants, made deterministic by the lock of
 * the database (a second connection holds one row, the statement under test is waited for, and the rows it holds are read from a
 * third connection) and not by the clock. No test mocks a lock order and none retries a deadlock.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class GrantLockOrderTest {

    /**
     * Project ids of every kind of character a project id may have, in the order of their bytes (the order of {@code String}):
     * upper case before {@code _} before lower case, and {@code a-b} before {@code alpha} because {@code -} is below
     * {@code l}. A database that sorts with a linguistic collation (for example en_US.UTF-8) orders them differently, which
     * is why the order of the locks must not be the one of an {@code ORDER BY}.
     */
    private static final List<String> BYTE_ORDER = List.of("Zeta", "_x", "a-b", "alpha");

    /** The scopes granted on every project, in the order of their names. */
    private static final List<Scope> SCOPES = List.of(Scope.ISSUE_CREATE, Scope.TASK_CREATE);

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    private static List<String> projects(Scenario s) {
        String suffix = suffix();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < BYTE_ORDER.size(); i++) {
            String id = BYTE_ORDER.get(i) + suffix;
            s.bean(ProjectService.class).add(new ProjectCommand(id, "LK" + suffix.toUpperCase() + i, "lock order " + id),
                    TestOwners.OWNER);
            ids.add(id);
        }
        return ids;
    }

    /** A new author with a live grant of every scope of {@link #SCOPES} on every project, and those rows in lock order. */
    private record Grants(String author, List<String> projects, List<LockRow> rowsInLockOrder) {
    }

    /** The live grant of this scope that the author holds on the project. */
    private static LockRow liveGrant(Scenario s, String author, String project, Scope scope) {
        return LockRow.of("session_grant", s.ctx().jdbc().sql("SELECT id FROM session_grant WHERE author_id = :author "
                + "AND project_id = :project AND grant_scope = :scope AND revoked_at IS NULL")
                .param("author", author).param("project", project).param("scope", scope.name())
                .query(Long.class).single());
    }

    private static Grants granted(Scenario s, List<String> projects) {
        String author = "claude:lo" + suffix();
        GrantService grants = s.bean(GrantService.class);
        List<String> shuffled = new ArrayList<>(projects);
        Collections.reverse(shuffled);
        for (String project : shuffled) {
            grants.grant(new GrantCommand(author, project, SCOPES.stream().map(Scope::token).toList(), null, null),
                    TestOwners.OWNER);
        }
        return new Grants(author, projects, projects.stream()
                .flatMap(project -> SCOPES.stream().map(scope -> liveGrant(s, author, project, scope))).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8271")
    @Test
    @DisplayName("SVC-LOCK-01: a revocation without a project locks the live grants in the order of the write gate: project by its characters, then scope, whatever the collation of the database, and a batch locks them so too")
    void lock01_revocationLocksInTheOrderOfTheWriteGate(Scenario s) throws Exception {
        List<String> projects = projects(s);
        GrantService grants = s.bean(GrantService.class);
        WriteGate gate = s.bean(WriteGate.class);
        for (int heldIndex = 1; heldIndex < projects.size() * SCOPES.size(); heldIndex++) {
            assertLockOrderAt(s, projects, grants, gate, heldIndex);
        }
    }

    private static void assertLockOrderAt(Scenario s, List<String> projects, GrantService grants, WriteGate gate,
            int held) throws Exception {
        Grants revoked = granted(s, projects);
        assertThat(lockedWhileWaitingFor(s, revoked.rowsInLockOrder(), held, () -> grants.revoke(
                new RevokeCommand(revoked.author(), null, null), TestOwners.OWNER)))
                .as("the revocation waits for the row %d of the lock order, so it holds exactly the rows before it", held)
                .containsExactlyElementsOf(revoked.rowsInLockOrder().subList(0, held + 1));

        assertGateLocksInOrder(s, projects, held, gate::authorizeAll);
        assertGateLocksInOrder(s, projects, held, gate::authorizeAvailable);
    }

    private static void assertGateLocksInOrder(Scenario s, List<String> projects, int held,
            BiConsumer<AuthorId, List<Target>> authorize) throws Exception {
        Grants gated = granted(s, projects);
        List<Target> targets = new ArrayList<>();
        for (String project : gated.projects().reversed()) {
            SCOPES.reversed().forEach(scope -> targets.add(new Target(ProjectId.of(project), scope)));
        }
        assertThat(lockedWhileWaitingFor(s, gated.rowsInLockOrder(), held, () -> s.ctx().tx(() -> {
            authorize.accept(AuthorId.of(gated.author()), targets);
            return Boolean.TRUE;
        }))).as("the write gate waits for the row %d of the lock order, so it holds exactly the rows before it", held)
                .containsExactlyElementsOf(gated.rowsInLockOrder().subList(0, held + 1));
    }

    /** The number row that every write to a record takes last. */
    private static final LockRow HISTORY_NUMBER = new LockRow("id_counter", "name", Counter.HISTORY.name());

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10084")
    @Test
    @DisplayName("a batch whose operations name the records in the opposite order locks them in the one order: projects, issues, specifications, tasks, criteria, the grants of its author, numbers")
    void aBatchLocksItsRowsInTheOneOrder(Scenario s) throws Exception {
        String other = s.otherProject();
        String author = s.actorWith("issue", "spec", "task");
        s.grant(author, other, "issue", "spec", "task");
        SaveService save = s.bean(SaveService.class);
        List<String> projects = Stream.of(s.projectId(), other).sorted().toList();
        List<String> issues = projects.stream().map(project -> save.save(author,
                s.create("issue", null, Scenario.issueFieldsIn(project, "issue"))).id()).sorted().toList();
        List<String> tasks = projects.stream().map(project -> save.save(author,
                s.create("task", null, Scenario.taskFieldsIn(project, "task"))).id()).sorted().toList();
        String spec = s.newSpec("spec").id();
        String criterion = s.newCriterion("1", "one", "criterion").id();

        List<LockRow> rows = new ArrayList<>();
        projects.forEach(id -> rows.add(LockRow.of("project", id)));
        issues.forEach(id -> rows.add(LockRow.of("issue", id)));
        rows.add(LockRow.of("spec", spec));
        tasks.forEach(id -> rows.add(LockRow.of("task", id)));
        rows.add(LockRow.of("milestone_criterion", criterion));
        for (String project : projects) {
            List<Scope> scopes = project.equals(other) ? List.of(Scope.ISSUE_UPDATE, Scope.TASK_UPDATE)
                    : List.of(Scope.CRITERION_UPDATE, Scope.ISSUE_UPDATE, Scope.SPEC_UPDATE, Scope.TASK_UPDATE);
            scopes.forEach(scope -> rows.add(liveGrant(s, author, project, scope)));
        }
        rows.add(HISTORY_NUMBER);

        for (int held = 1; held < rows.size(); held++) {
            String text = "text " + held;
            long version = held;
            List<BatchOpInput> ops = new ArrayList<>();
            ops.add(new BatchOpInput.Save("criterion", Fields.of("criterion_text", text), Scenario.REASON, criterion,
                    version));
            // an edit that names the project of its task holds that project too
            tasks.reversed().forEach(id -> ops.add(new BatchOpInput.Save("task",
                    Fields.of(Map.of("project_id", s.task(id).projectId().value(), "title", text)), Scenario.REASON, id,
                    version)));
            ops.add(new BatchOpInput.Save("spec", Fields.of("title", text), Scenario.REASON, spec, version));
            issues.reversed().forEach(id -> ops.add(
                    new BatchOpInput.RecordCase(id, text, Scenario.REASON, null, null, null, null)));

            assertThat(lockedWhileWaitingFor(s, rows, held,
                    () -> s.bean(BatchService.class).batch(author, Scenario.uuid(), ops)))
                    .as("the batch waits for row %d of the lock order, so it holds exactly the rows before it", held)
                    .containsExactlyElementsOf(rows.subList(0, held + 1));
        }
    }

    /** A write to an issue that locks one grant of its author. */
    @RequiredArgsConstructor
    private enum IssueWrite {
        COMPLETION(Scope.ISSUE_UPDATE) {
            @Override
            Runnable on(Scenario s, String issue) {
                return transition(s, issue, "RESOLVED");
            }
        },
        DISPUTE(Scope.ISSUE_UPDATE) {
            @Override
            Runnable on(Scenario s, String issue) {
                return transition(s, issue, "DISPUTED");
            }
        },
        DELIVERABLE(Scope.DELIVERABLE_ADD) {
            @Override
            Runnable on(Scenario s, String issue) {
                RecordDeliverableCommand command = s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(),
                        "issue", issue, "code_change", Scenario.ref('b'), Scenario.REASON, "repo/e2e", "Second deliverable",
                        null, null, null, false));
                return () -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, command);
            }
        };

        private final Scope scope;

        /** The write to the issue, ready to run. */
        abstract Runnable on(Scenario s, String issue);

        private static Runnable transition(Scenario s, String issue, String to) {
            TransitionCommand command = s.withEvidence(Scenario.AUTHOR,
                    s.move("issue", issue, s.issue(issue).version(), to, Scenario.EVIDENCE));
            return () -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, command);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10085")
    @ParameterizedTest
    @EnumSource(IssueWrite.class)
    @DisplayName("a transition of an issue and a deliverable that leaves it open lock the issue, then the grant of their author, and only then the test summary of the milestone and a number")
    void issueWritesLockTheIssueThenTheGrant(IssueWrite write, Scenario s) throws Exception {
        String milestone = "one";
        TestRuns.enable(s, milestone);
        TestRuns.sync(s, milestone, "a::one");
        TestRuns.publish(s, milestone, "PASS", "a::one");
        String issue = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("gated issue")), Scenario.REASON, milestone)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "issue", issue, null, "TAG", "a")));
        s.deliverOpen(issue);
        String milestoneId = s.bean(MilestoneRepository.class).find(s.projectId(), milestone).orElseThrow().id();
        List<LockRow> rows = List.of(LockRow.of("issue", issue), liveGrant(s, Scenario.AUTHOR, s.projectId(), write.scope),
                new LockRow("test_ms_summary", "milestone_id", milestoneId), HISTORY_NUMBER);

        assertThat(lockedWhileWaitingFor(s, rows, 1, write.on(s, issue)))
                .containsExactlyElementsOf(rows.subList(0, 2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8545")
    @Test
    @DisplayName("a grant of several scopes closes the live grants of these scopes in the order of the locks, and answers the numbers of the new ones in the order in which the scopes were asked for")
    void aGrantClosesTheLiveGrantsInTheOrderOfTheLocks(Scenario s) throws Exception {
        Grants live = granted(s, List.of(s.projectId()));
        List<Scope> asked = SCOPES.reversed();
        GrantCommand command = new GrantCommand(live.author(), s.projectId(), asked.stream().map(Scope::token).toList(),
                null, null);
        List<Long> issued = new ArrayList<>();

        assertThat(lockedWhileWaitingFor(s, live.rowsInLockOrder(), 1,
                () -> issued.addAll(s.bean(GrantService.class).grant(command, TestOwners.OWNER))))
                .as("the grant waits for the second row of the lock order, so it holds the first one")
                .containsExactlyElementsOf(live.rowsInLockOrder());
        assertThat(asked.stream().map(scope -> liveGrant(s, live.author(), s.projectId(), scope).value()).toList())
                .as("the live grant of each scope, in the order asked for").isEqualTo(issued);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10089")
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("a merge locks the issue whose number comes first before the other one, whichever of the two is merged into the other")
    void aMergeLocksTheIssueOfTheFirstNumberFirst(boolean firstIsMerged, Scenario s) throws Exception {
        String first = s.newIssue("first").id();
        String second = s.newIssue("second").id();
        List<LockRow> rows = List.of(LockRow.of("issue", first), LockRow.of("issue", second));

        // a merge that took the second issue first would wait here with the first one still free
        assertThat(lockedWhileWaitingFor(s, rows, 1, () -> MergeFixture.merge(s, firstIsMerged ? first : second, 1,
                firstIsMerged ? second : first)))
                .containsExactlyElementsOf(rows);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10090")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    @DisplayName("an edit that moves a specification or a task to another project locks the two projects in the one order, whichever of them it leaves")
    void aMoveLocksTheTwoProjectsInTheOneOrder(String entity, Scenario s) throws Exception {
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "spec", "task");
        List<String> projects = Stream.of(s.projectId(), other).sorted().toList();
        List<LockRow> rows = projects.stream().map(id -> LockRow.of("project", id)).toList();
        SaveService save = s.bean(SaveService.class);

        for (List<String> move : List.of(projects, projects.reversed())) {
            // only a record with an id of free text moves: an id that the server issued names its project
            Map<String, String> fields = "spec".equals(entity) ? s.specFields("movable") : s.taskFields("movable");
            fields.put("project_id", move.getFirst());
            String id = save.save(Scenario.AUTHOR, s.create(entity, "movable-" + entity + "-" + suffix(), fields)).id();

            // a move that took the second project first would wait here with the first one still free
            assertThat(lockedWhileWaitingFor(s, rows, 1, () -> save.save(Scenario.AUTHOR,
                    s.edit(entity, id, 1, Map.of("project_id", move.getLast())))))
                    .as("from %s to %s", move.getFirst(), move.getLast()).containsExactlyElementsOf(rows);
        }
    }

    private static Runnable directGrant(Scenario s) {
        String author = "claude:wk" + suffix();
        GrantService grants = s.bean(GrantService.class);
        GrantCommand command = new GrantCommand(author, s.projectId(), List.of("issue_create", "task_create"), null, null);
        return () -> grants.grant(command, TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8272")
    @Test
    @DisplayName("SVC-LOCK-02: a grant holds no counter row of the owner while it waits for the project row: project, then grant rows, then numbers")
    void lock02_grantHoldsNoNumberWhileItWaitsForTheProject(Scenario s) throws Exception {
        List<LockRow> rows = List.of(LockRow.of("project", s.projectId()),
                new LockRow("id_counter", "name", Counter.OWNER_AUDIT.name()),
                new LockRow("id_counter", "name", Counter.SESSION_GRANT.name()));

        assertThat(lockedWhileWaitingFor(s, rows, 0, directGrant(s)))
                .as("a grant that waits for the project row holds no number row").containsExactly(rows.getFirst());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8274")
    @Test
    void concurrentRegrantOnAnotherProjectStartsAfterTheRevokedGeneration(Scenario s) throws Exception {
        List<String> projectIds = projects(s);
        String author = "claude:regrant" + suffix();
        GrantService grants = s.bean(GrantService.class);
        grants.grant(new GrantCommand(author, projectIds.getFirst(), List.of("issue_create"), null, null), TestOwners.OWNER);
        var closing = HeldTransaction.start(s.ctx(), () -> grants.revoke(new RevokeCommand(author, null, null), TestOwners.OWNER));
        int holderPid = closing.awaitHeld();
        Future<?> regrant = Parallel.start(() -> grants.grant(
                new GrantCommand(author, projectIds.getLast(), List.of("task_create"), null, null), TestOwners.OWNER));
        try {
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holderPid);
        } finally {
            assertThat(closing.release()).isOne();
        }
        regrant.get(60, TimeUnit.SECONDS);
        assertThat(grants.live(author)).singleElement().satisfies(row -> {
            assertThat(row.projectId()).isEqualTo(ProjectId.of(projectIds.getLast()));
            assertThat(row.sessionNo()).isEqualTo(2L);
        });
    }
}
