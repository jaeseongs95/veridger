// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.ReceiptRepository;
import org.veridger.database.repository.ReceiptReservationRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionTokenRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.SessionToken;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.OptimisticLockingFailureException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * REPO-006 to REPO-008 and round trip of every aggregate through the real schema.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class AggregateRepositoryTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private ProjectRepository projects;

    @Autowired
    private IssueRepository issues;

    @Autowired
    private SpecRepository specs;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private CriterionRepository criteria;

    @Autowired
    private DeliverableRepository deliverables;

    @Autowired
    private IssueCaseRepository cases;

    @Autowired
    private HistoryRepository history;

    @Autowired
    private ReceiptRepository receipts;

    @Autowired
    private ReceiptReservationRepository reservations;

    @Autowired
    private SessionGrantRepository grants;

    @Autowired
    private SessionTokenRepository tokens;

    @Autowired
    private IdAllocator ids;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0084")
    @Test
    void roundTripOfTheVersionedAggregates() {
        Project project = seed.project();
        assertThat(project.version()).isEqualTo(1);
        assertThat(project.createdBy()).isEqualTo(AuthorId.OWNER);
        assertThat(projects.findById(project.id())).hasValueSatisfying(p -> {
            assertThat(p.code()).isEqualTo(project.code());
            assertThat(p.nextIssueNo()).isZero();
            assertThat(p.nextSpecNo()).isZero();
            assertThat(p.nextTaskNo()).isZero();
            assertThat(p.version()).isEqualTo(1);
        });
        assertThat(projects.findByCode(project.code())).isPresent();

        Instant created = Instant.parse("2026-11-05T10:00:00.123456Z");
        Issue issue = seed.issue(project, 1, "first issue", created);
        assertThat(issue.version()).isEqualTo(1);
        Issue read = issues.findById(issue.id()).orElseThrow();
        assertThat(read).isEqualTo(issue);
        assertThat(read.createdAt()).isEqualTo(created);
        assertThat(read.createdBy()).isEqualTo(Seed.ALICE);
        assertThat(read.status()).isEqualTo(IssueStatus.OPEN);
        assertThat(read.caseSeq()).isZero();

        Spec spec = seed.spec(project, 1, "first spec", created);
        assertThat(specs.findById(spec.id())).hasValue(spec);
        assertThat(spec.status()).isEqualTo(SpecStatus.PLANNED);

        Task task = seed.task(project, 1, "first task");
        assertThat(tasks.findById(task.id())).hasValue(task);
        assertThat(task.state()).isEqualTo(TaskState.PLANNED);

        Criterion criterion = seed.criterion(project, project.code().value() + "-C-1", "1.0", "C1");
        assertThat(criteria.findById(criterion.id())).hasValue(criterion);
        assertThat(criterion.state()).isEqualTo(CriterionState.UNKNOWN);
        assertThat(criteria.findByProjectIdAndMilestoneIdAndCode(project.id(), criterion.milestoneId(), "C1")).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0086")
    @DisplayName("REPO-006: created by is stamped on insert and never rewritten")
    @Test
    void repo006_createdByIsStampedOnInsertAndNeverRewritten() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "stamped", LedgerTestContext.START);
        spy.clear();
        Issue edited = LedgerTestContext.as(Seed.BOB, () -> issues.save(issue.edited(
                IssueFields.of(Patch.absent(), Patch.set("edited title"), Patch.absent(), Patch.absent(),
                        Patch.absent(), Patch.absent(), Patch.absent()), LedgerTestContext.START.plusSeconds(5))));
        assertThat(edited.version()).isEqualTo(2);
        assertThat(edited.createdBy()).isEqualTo(Seed.ALICE);
        assertThat(issues.findById(issue.id()).orElseThrow().createdBy()).isEqualTo(Seed.ALICE);
        List<String> updates = spy.statements().stream().filter(s -> s.toUpperCase().startsWith("UPDATE")).toList();
        assertThat(updates).isNotEmpty().noneMatch(s -> s.toLowerCase().contains("created_by"));
        assertThat(updates).noneMatch(s -> s.toLowerCase().contains("case_seq"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0085")
    @DisplayName("REPO-007: a write without an actor fails loudly")
    @Test
    void repo007_aWriteWithoutAnActorFailsLoudly() {
        Project project = seed.project();
        assertThatThrownBy(() -> issues.save(Issue.open(
                IssueId.of(project.code(), 1),
                IssueFields.of(Patch.set(project.id().value()), Patch.set("t"), Patch.set("PROCESS"), Patch.set("P1"),
                        Patch.set("b"), Patch.set("c"), Patch.absent()), LedgerTestContext.START)))
                .hasStackTraceContaining("no actor is bound");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0083")
    @DisplayName("REPO-008: stale update fails and the version grows by one")
    @Test
    void repo008_staleUpdateFailsAndTheVersionGrowsByOne() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "versioned", LedgerTestContext.START);
        IssueFields change = IssueFields.of(Patch.absent(), Patch.set("v2"), Patch.absent(), Patch.absent(),
                Patch.absent(), Patch.absent(), Patch.absent());
        Issue first = LedgerTestContext.as(Seed.ALICE, () -> issues.save(issue.edited(change, LedgerTestContext.START)));
        assertThat(first.version()).isEqualTo(2);
        assertThatThrownBy(() -> LedgerTestContext.as(Seed.BOB,
                () -> issues.save(issue.edited(change, LedgerTestContext.START))))
                .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(issues.findById(issue.id()).orElseThrow().version()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0087")
    @Test
    void historyReceiptsDeliverablesCasesTokensAndGrantsRoundTrip() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "with children", LedgerTestContext.START);
        Spec spec = seed.spec(project, 1, "spec with deliverable", LedgerTestContext.START);

        Deliverable issueDeliv = deliverables.insert(Deliverable.record(
                ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE, issue.id().value(),
                CodeValue.of("CODE_PATCH"), "commit:" + "a".repeat(40), "main", "fixed issue",
                "run-1", CheckResult.PASSED, Instant.parse("2026-11-05T10:01:00Z"), null,
                Seed.ALICE, LedgerTestContext.START));
        assertThat(deliverables.findById(issueDeliv.id())).hasValue(issueDeliv);
        Deliverable updated = deliverables.update(issueDeliv.withCheck("run-2", CheckResult.FAILED, null));
        assertThat(deliverables.findById(issueDeliv.id()).orElseThrow().checkResult()).isEqualTo(CheckResult.FAILED);
        assertThat(updated.checkRef()).isEqualTo("run-2");

        Deliverable specDeliv = deliverables.insert(Deliverable.record(
                ids.next(Counter.DELIVERABLE), DeliverableTarget.SPEC, spec.id().value(),
                CodeValue.of("DOCUMENT"), "doc:chapter-1", "drafts/", "script draft",
                null, null, null, null, Seed.ALICE, LedgerTestContext.START));
        assertThat(deliverables.findByTargetEntityAndTargetIdOrderById(DeliverableTarget.SPEC, spec.id().value()))
                .containsExactly(specDeliv);

        IssueCase observed = cases.insert(IssueCase.observe(
                ids.next(Counter.ISSUE_CASE), issue.id(), "seen in log", null, "quoted source", null,
                Seed.ALICE, LedgerTestContext.START));
        assertThat(cases.findByIssueIdOrderById(issue.id())).containsExactly(observed);

        OperationKey request = new OperationKey(UUID.randomUUID().toString());
        HistoryEntry entry = history.insert(new HistoryEntry(
                ids.next(Counter.HISTORY), LedgerTestContext.START, Seed.ALICE, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, issue.id().value(), HistoryOp.EDIT, null, null,
                JsonDocument.of("{\"title\":[\"a\",\"b\"]}"), JsonDocument.of("{\"version\":1}"),
                "a reason of enough length", "https://evidence", Sha256.of("c".repeat(64)), null, request, null,
                null));
        assertThat(history.findById(Objects.requireNonNull(entry.id(), "entry.id"))).hasValue(entry);
        assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE, issue.id().value()))
                .containsExactly(entry);

        Receipt receipt = receipts.insert(Receipt.reserve(request, ReceiptOperation.SAVE, Sha256.of("d".repeat(64)),
                Seed.ALICE, Channel.AUTHOR, LedgerTestContext.START));
        assertThat(receipts.findByAuthorIdAndOperationKey(Seed.ALICE, request)).hasValue(receipt);
        assertThat(receipt.response()).isNull();

        SessionGrant grant = grants.insert(SessionGrant.issue(
                ids.next(Counter.SESSION_GRANT), Seed.ALICE, project.id(), Scope.ISSUE_CREATE, AuthorId.OWNER,
                LedgerTestContext.START, null, "note"));
        assertThat(grants.findById(grant.id())).hasValue(grant);
        assertThat(grants.findByActiveKey(grant.activeKey())).hasValue(grant);

        SessionToken token = tokens.insert(SessionToken.issue(
                ids.next(Counter.SESSION_TOKEN), Seed.ALICE, "a".repeat(64), "pgtk_abc", AuthorId.OWNER,
                LedgerTestContext.START, LedgerTestContext.START.plusSeconds(3600), "http client"));
        assertThat(tokens.findById(token.id())).hasValue(token);
        assertThat(tokens.findByTokenHash("a".repeat(64))).hasValue(token);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10092")
    @Test
    @DisplayName("an operation key is reserved once per author and read back as it was reserved; the same key is free for another author")
    void anOperationKeyIsReservedOncePerAuthor() {
        OperationKey key = new OperationKey(UUID.randomUUID().toString());
        Receipt first = Receipt.reserve(key, ReceiptOperation.SAVE, Sha256.ofText("payload"), Seed.ALICE, Channel.AUTHOR,
                Instant.parse("2026-12-19T09:30:00.123456789Z"));
        Receipt again = Receipt.reserve(key, ReceiptOperation.LINK, Sha256.ofText("another"), Seed.ALICE, Channel.AUTHOR,
                Instant.parse("2026-12-19T09:31:00Z"));
        Receipt ofBob = Receipt.reserve(key, ReceiptOperation.SAVE, Sha256.ofText("payload"), Seed.BOB, Channel.AUTHOR,
                Instant.parse("2026-12-19T09:32:00Z"));

        assertThat(reservations.reserve(first)).isTrue();
        assertThat(reservations.reserve(again)).as("the key is taken").isFalse();
        assertThat(reservations.reserve(ofBob)).as("another author").isTrue();

        assertThat(receipts.findByAuthorIdAndOperationKey(Seed.ALICE, key)).as("the first reservation, to the microsecond")
                .hasValue(Receipt.reserve(key, ReceiptOperation.SAVE, Sha256.ofText("payload"), Seed.ALICE, Channel.AUTHOR,
                        Instant.parse("2026-12-19T09:30:00.123456Z")));
        assertThat(receipts.findByAuthorIdAndOperationKey(Seed.BOB, key)).hasValue(ofBob);
    }
}
