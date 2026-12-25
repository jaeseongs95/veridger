// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.groups.Tuple.tuple;

import java.sql.SQLException;
import java.sql.Types;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TaskId;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** REPO-021, REPO-022: normalized link keys, unique keys and foreign keys, those of decision records and of archived links included. */
@VeridgerKind("INT")
@DatabaseTest
class ConstraintTest {

    private LedgerTestContext ctx;
    private Seed seed;
    private LinkRepository links;
    private JdbcClient jdbc;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        links = ctx.bean(LinkRepository.class);
        jdbc = JdbcClient.create(ctx.pool());
    }

    private static final AuthorId BY = Seed.ALICE;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0189")
    @DisplayName("REPO-021: task issue and spec with the same id text are distinct targets of a criterion")
    @Test
    void repo021_taskIssueAndSpecWithTheSameIdTextAreDistinctTargetsOfACriterion() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "linked", LedgerTestContext.START);
        Spec spec = seed.spec(project, 1, "spec", LedgerTestContext.START);
        Task sameText = seed.task(project, TaskId.of(issue.id().value()), "same text");
        Criterion c = seed.criterion(project, project.code().value() + "-C", "1.0", "C");
        CriterionLink toTask = CriterionLink.toTask(c.id(), sameText.id(), BY);
        CriterionLink toIssue = CriterionLink.toIssue(c.id(), issue.id(), BY);
        CriterionLink toSpec = CriterionLink.toSpec(c.id(), spec.id(), BY);
        assertThat(ctx.tx(() -> links.add(toTask))).isTrue();
        assertThat(ctx.tx(() -> links.add(toTask))).as("a duplicate adds nothing").isFalse();
        assertThat(ctx.tx(() -> links.add(toIssue))).isTrue();
        assertThat(ctx.tx(() -> links.add(toSpec))).isTrue();
        assertThat(links.linksOf(c.id())).containsExactlyInAnyOrder(toTask, toIssue, toSpec);
        assertThat(ctx.tx(() -> links.remove(toTask))).isTrue();
        assertThat(ctx.tx(() -> links.remove(toTask))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0191")
    @DisplayName("REPO-021: a pipe in an id never makes two different pairs collide")
    @Test
    void repo021_aPipeInAnIdNeverMakesTwoDifferentPairsCollide() {
        Project project = seed.project();
        Task pipeTask = seed.task(project, TaskId.of("A|T"), "pipe task");
        Task plainTask = seed.task(project, TaskId.of("T"), "plain task");
        Criterion first = seed.criterion(project, "OLD-PIPE-C", "1.0", "P1");
        Criterion second = seed.criterion(project, "OLD-PIPE-C|A", "1.0", "P2");
        assertThat(ctx.tx(() -> links.add(CriterionLink.toTask(first.id(), pipeTask.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(CriterionLink.toTask(second.id(), plainTask.id(), BY)))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0188")
    @DisplayName("REPO-021: the link key is never null and an sql duplicate is refused by it")
    @Test
    void repo021_theLinkKeyIsNeverNullAndAnSqlDuplicateIsRefusedByIt() {
        Project project = seed.project();
        Task task = seed.task(project, 1, "keyed");
        Criterion c = seed.criterion(project, project.code().value() + "-K", "1.0", "K");
        CriterionLink link = CriterionLink.toTask(c.id(), task.id(), BY);
        ctx.tx(() -> links.add(link));
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by) "
                + "VALUES (:key, :c, :t, 'user:owner')").param("key", link.linkKey()).param("c", c.id().value())
                .param("t", task.id().value()).update()).isInstanceOf(DuplicateKeyException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0187")
    @DisplayName("REPO-022: deliverable is unique per target kind and ref")
    @Test
    void repo022_deliverableIsUniquePerTargetKindAndRef() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", LedgerTestContext.START);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        DeliverableRepository delivs = ctx.bean(DeliverableRepository.class);
        CodeValue kind = CodeValue.of("CODE_PATCH");
        String ref = "commit:" + "c".repeat(40);
        ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE,
                i1.id().value(), kind, ref, null, "first", null, null, null, null, BY, LedgerTestContext.START)));
        assertThatThrownBy(() -> ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, null, "dup", null, null, null, null, BY,
                LedgerTestContext.START))))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-a", "with location", null, null, null,
                null, BY, LedgerTestContext.START)))).isNotNull();
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-b", "other location", null, null, null,
                null, BY, LedgerTestContext.START)))).isNotNull();
        assertThatThrownBy(() -> ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-a", "dup location", null, null, null,
                null, BY, LedgerTestContext.START))))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), CodeValue.of("DOCUMENT"), ref, null, "other kind", "ref",
                CheckResult.PASSED, null, null, BY, LedgerTestContext.START)))).isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0185")
    @DisplayName("REPO-022: a criterion is unique per project milestone and code")
    @Test
    void repo022_aCriterionIsUniquePerProjectMilestoneAndCode() {
        Project project = seed.project();
        Criterion first = seed.criterion(project, project.code().value() + "-C1", "1.0", "X");
        assertThatThrownBy(() -> seed.criterion(project, project.code().value() + "-C2", "1.0", "X"))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.bean(CriterionRepository.class)
                .findByProjectIdAndMilestoneIdAndCode(project.id(), first.milestoneId(), "X")).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0190")
    @DisplayName("REPO-022 / LDIR-03: relations and spec links enforce uniqueness and direction")
    @Test
    void repo022_relationsAndSpecLinksEnforceUniquenessAndDirection() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", LedgerTestContext.START);
        Issue i2 = seed.issue(project, 2, "two", LedgerTestContext.START);
        Spec spec = seed.spec(project, 1, "spec", LedgerTestContext.START);
        Task task = seed.task(project, 1, "task");
        CodeValue sameSite = CodeValue.of("same_site");
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i2.id(), i1.id(), sameSite, CodeDirection.CANONICAL,
                BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i1.id(), i2.id(), sameSite, CodeDirection.CANONICAL,
                BY)))).as("the pair is the same relation in either order").isFalse();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i1.id(), i2.id(), CodeValue.of("blocks"),
                CodeDirection.GIVEN, BY)))).as("another kind is another relation").isTrue();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i2.id(), i1.id(), CodeValue.of("blocks"),
                CodeDirection.GIVEN, BY)))).isTrue();
        assertThat(links.relationsOf(i1.id())).extracting(IssueRelation::a, IssueRelation::b, r -> r.relation().value())
                .containsExactlyInAnyOrder(
                        tuple(i1.id(), i2.id(), "same_site"),
                        tuple(i1.id(), i2.id(), "blocks"),
                        tuple(i2.id(), i1.id(), "blocks"));
        assertThat(links.countRelations(CodeValue.of("blocks"))).isEqualTo(2);
        assertThat(links.countRelations(sameSite)).isEqualTo(1);
        assertThat(ctx.tx(() -> links.add(new IssueTaskLink(i1.id(), task.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(new IssueTaskLink(i1.id(), task.id(), BY)))).isFalse();
        assertThat(links.tasksOf(i1.id())).hasSize(1);
        assertThat(ctx.tx(() -> links.add(new IssueSpecLink(i1.id(), spec.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(new SpecTaskLink(spec.id(), task.id(), BY)))).isTrue();
        assertThat(links.specsOfIssue(i1.id())).containsExactly(spec.id().value());
        assertThat(links.tasksOfSpec(spec.id())).containsExactly(task.id().value());
    }

    @RequiredArgsConstructor
    private enum OrphanRow {
        ORPHAN_TASK("INSERT INTO task (id, id_key, project_id, title, purpose, success_condition, state, version, created_at, "
                + "updated_at, created_by) VALUES ('ORPHAN-T', 'ORPHAN-T', 'nope', 't', 'p', 's', 'PLANNED', 1, "
                + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'user:owner')"),
        ORPHAN_SPEC("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                + "VALUES ('ORPHAN-S', 'ORPHAN-S', 'nope', 's', 'PLANNED', 1, TIMESTAMP '2026-11-05 10:00:00', "
                + "TIMESTAMP '2026-11-05 10:00:00', 'user:owner')"),
        ORPHAN_ISSUE("INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, "
                + "version, created_at, updated_at, created_by) VALUES ('ORPHAN-I-0001', 'nope', 't', 'PROCESS', "
                + "'P1', 'OPEN', 'b', 'c', 1, TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 "
                + "10:00:00', 'user:owner')"),
        ISSUE_MERGED_INTO_MISSING("UPDATE issue SET status = 'MERGED', merged_into = 'NOSUCH-I-0001' WHERE id = :issue"),
        ORPHAN_ISSUE_CASE("INSERT INTO issue_case (id, issue_id, observation, recorded_by, recorded_at) VALUES (990001, "
                + "'NOSUCH-I-0001', 'o', 'claude:a', TIMESTAMP '2026-11-05 10:00:00')"),
        ORPHAN_ISSUE_TASK("INSERT INTO issue_task (issue_id, task_id, created_by) VALUES ('NOSUCH-I-0001', 'X', 'user:owner')"),
        ORPHAN_ISSUE_RELATION("INSERT INTO issue_relation (a, b, kind, created_by) VALUES ('AAA-I-0001', 'AAA-I-0002', 'k', "
                + "'user:owner')"),
        ORPHAN_CRITERION("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, "
                + "version, created_by) VALUES ('ORPHAN-C', 'ORPHAN-C', 'nope', 'nope-ms', 'c', 't', 'UNKNOWN', 1, "
                + "'user:owner')"),
        ORPHAN_CRITERION_LINK("INSERT INTO criterion_link (link_key, criterion_id, task_id, created_by) VALUES ('k', 'NOSUCH', "
                + "'X', 'user:owner')"),
        ORPHAN_SESSION_GRANT("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, active_key) "
                + "VALUES (990002, 'claude:a', 'nope', 'ISSUE', 'user:owner', TIMESTAMP '2026-11-05 "
                + "10:00:00', 'orphan-key')"),
        ORPHAN_HISTORY_CORRECTION("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, corrects_id, operation_key) VALUES (990003, TIMESTAMP '2026-11-05 10:00:00', "
                + "'claude:a', 'ledger_author', 'DECLARED', 'ISSUE', 'X', 'CORRECT', '{}', "
                + "'a reason of length', 424242, '11111111-1111-1111-1111-111111111111')");

        private final String sql;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9529")
    @DisplayName("REPO-022: a child without its parent is refused with class23")
    @ParameterizedTest
    @EnumSource(OrphanRow.class)
    void repo022_aChildWithoutItsParentIsRefusedWithClass23(OrphanRow row) {
        Issue issue = seed.issue(seed.project(), 1, "host", LedgerTestContext.START);
        Throwable thrown = catchThrowable(() -> jdbc.sql(row.sql).param("issue", issue.id().value()).update());
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(thrown)).getSQLState())
                .startsWith("23");
    }

    /** The statement is refused by the key {@code constraint} of the table and by nothing else. */
    private static void assertRefusedBy(String constraint, Supplier<Integer> insert) {
        assertThatThrownBy(insert::get).as(constraint).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("\"" + constraint + "\"");
    }

    private int insertRecord(Project project, String id, long number, @Nullable String supersededBy) {
        return insertRecord(project.id().value(), id, number, supersededBy);
    }

    private int insertRecord(String project, String id, long number, @Nullable String supersededBy) {
        return jdbc.sql("INSERT INTO adr (id, project_id, adr_no, title, status, superseded_by, version, created_at, updated_at, "
                + "created_by) VALUES (:id, :project, :no, 'a title', 'ACCEPTED', :superseded, 1, :at, :at, 'claude:a')")
                .param("id", id).param("project", project).param("no", number)
                .param("superseded", supersededBy, Types.VARCHAR).param("at", UtcTime.toDb(LedgerTestContext.START)).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9467")
    @Test
    @DisplayName("ADR-02: a decision record has a number of its own in its project, its project exists, and the record that "
            + "supersedes it is an existing one of the same project")
    void theKeysOfADecisionRecord() {
        Project project = seed.project();
        Project other = seed.project();
        String code = project.code().value();
        String ofOther = other.code().value() + "-ADR-0001";
        assertThat(insertRecord(project, code + "-ADR-0001", 1, null)).isEqualTo(1);
        assertThat(insertRecord(project, code + "-ADR-0002", 2, code + "-ADR-0001")).isEqualTo(1);
        assertThat(insertRecord(other, ofOther, 1, null)).as("the same number in another project").isEqualTo(1);

        assertRefusedBy("uq_adr_no", () -> insertRecord(project, code + "-ADR-0003", 1, null));
        assertRefusedBy("fk_adr_superseded", () -> insertRecord(project, code + "-ADR-0003", 3, ofOther));
        assertRefusedBy("fk_adr_superseded", () -> insertRecord(project, code + "-ADR-0003", 3, code + "-ADR-0404"));
        assertRefusedBy("fk_adr_project", () -> insertRecord("nope", "NOPE-ADR-0001", 1, null));
    }

    private int insertRecordLink(String record, @Nullable String issue, @Nullable String spec, @Nullable String task) {
        return jdbc.sql("INSERT INTO adr_link (link_key, adr_id, issue_id, spec_id, task_id, created_by) VALUES (:key, :adr, "
                + ":issue, :spec, :task, 'claude:a')").param("key", record + "|" + issue + "|" + spec + "|" + task)
                .param("adr", record).param("issue", issue, Types.VARCHAR).param("spec", spec, Types.VARCHAR)
                .param("task", task, Types.VARCHAR).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9468")
    @Test
    @DisplayName("ADR-03: the decision record of a link and the issue, specification or task that it names exist")
    void theEndsOfADecisionRecordLinkExist() {
        Project project = seed.project();
        String record = project.code().value() + "-ADR-0001";
        insertRecord(project, record, 1, null);
        String issue = seed.issue(project, 1, "linked", LedgerTestContext.START).id().value();
        String spec = seed.spec(project, 1, "linked", LedgerTestContext.START).id().value();
        String task = seed.task(project, 1, "linked").id().value();
        assertThat(insertRecordLink(record, issue, null, null)).isEqualTo(1);
        assertThat(insertRecordLink(record, null, spec, null)).isEqualTo(1);
        assertThat(insertRecordLink(record, null, null, task)).isEqualTo(1);

        assertRefusedBy("fk_adr_link_adr", () -> insertRecordLink("NOPE-ADR-0001", issue, null, null));
        assertRefusedBy("fk_adr_link_issue", () -> insertRecordLink(record, "NOPE-I-0001", null, null));
        assertRefusedBy("fk_adr_link_spec", () -> insertRecordLink(record, null, "NOPE-S-0001", null));
        assertRefusedBy("fk_adr_link_task", () -> insertRecordLink(record, null, null, "NOPE-T-0001"));
    }

    private int insertVersionLink(String project, String criterion, String version, String milestone) {
        return jdbc.sql("INSERT INTO criterion_version_link (project_id, criterion_id, version_name, milestone_id, source_kind, "
                + "restored_at, restored_by) VALUES (:project, :criterion, :version, :milestone, 'BACKUP', :at, 'cli:owner')")
                .param("project", project).param("criterion", criterion).param("version", version)
                .param("milestone", milestone).param("at", UtcTime.toDb(LedgerTestContext.START)).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0431")
    @Test
    @DisplayName("CVL-02: the archive of the version links has one row per project, criterion and version name, and its criterion, "
            + "its project and its milestone, which is one of that project, exist")
    void theKeysOfAnArchivedVersionLink() {
        Project project = seed.project();
        String id = project.id().value();
        Criterion criterion = seed.criterion(project, project.code().value() + "-V", "1.0", "V");
        String own = criterion.id().value();
        String milestone = criterion.milestoneId();
        Project other = seed.project();
        String ofOther = seed.criterion(other, other.code().value() + "-V", "1.0", "V").milestoneId();
        assertThat(insertVersionLink(id, own, "2.0", milestone)).isEqualTo(1);
        assertThat(insertVersionLink(id, own, "2.0-rc", milestone)).isEqualTo(1);

        assertRefusedBy("pk_criterion_version_link", () -> insertVersionLink(id, own, "2.0", milestone));
        assertRefusedBy("fk_cvl_criterion", () -> insertVersionLink(id, "NOPE-C", "3.0", milestone));
        assertRefusedBy("fk_cvl_milestone", () -> insertVersionLink(id, own, "3.0", ofOther));
        assertRefusedBy("fk_cvl_milestone", () -> insertVersionLink(id, own, "3.0", "nope"));
        assertThatThrownBy(() -> insertVersionLink("nope", own, "3.0", milestone)).as("a project that does not exist")
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
