// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.AttentionQueryRepository.BoundedCount;
import org.veridger.database.repository.CriterionQueryRepository.LinkCounts;
import org.veridger.database.repository.CriterionQueryRepository.MilestoneRollup;
import org.veridger.database.repository.EntityLookupRepository.AttentionDetailRow;
import org.veridger.database.repository.EntityLookupRepository.TaskSummaryRow;
import org.veridger.database.repository.EntityLookupRepository.TypedFound;
import org.veridger.database.repository.HistoryQueryRepository.DeliverableAttachmentOrigin;
import org.veridger.database.repository.HistoryQueryRepository.Filter;
import org.veridger.database.repository.HistoryQueryRepository.PageMeta;
import org.veridger.database.repository.HistoryQueryRepository.Position;
import org.veridger.database.repository.HistoryQueryRepository.SummaryRow;
import org.veridger.database.repository.HistoryQueryRepository.TransitionMeta;
import org.veridger.database.repository.HistoryQueryRepository.TransitionRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.value.Patch;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * Boundary and branch tests for {@link EntityLookupRepository}, {@link HistoryQueryRepository},
 * {@link AttentionQueryRepository}, {@link StatsQueryRepository}, {@link CriterionQueryRepository},
 * and {@link LinkRepository}.
 */
@DatabaseTest
class QueryRepositoriesBoundaryTest {

    private static final Instant T0 = LedgerTestContext.START;

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private HistoryEntry insertHistory(HistoryEntity entity, String entityId, HistoryOp op, String fromState,
            String toState, JsonDocument changes, JsonDocument beforeData, Long correctsId, String sourceRef,
            String attachmentId, String ownerKey, Instant at) {
        return insertHistory(entity, entityId, op, fromState, toState, changes, beforeData, correctsId, sourceRef,
                attachmentId, ownerKey, null, at);
    }

    private HistoryEntry insertHistory(HistoryEntity entity, String entityId, HistoryOp op, String fromState,
            String toState, JsonDocument changes, JsonDocument beforeData, Long correctsId, String sourceRef,
            String attachmentId, String ownerKey, String projectId, Instant at) {
        IdAllocator ids = ctx.bean(IdAllocator.class);
        return ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(
                ids.next(Counter.HISTORY), at, Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED,
                entity, entityId, op, fromState, toState, changes, beforeData, "recorded boundary test reason",
                null, null, correctsId, new OperationKey(UUID.randomUUID().toString()), sourceRef, attachmentId,
                ownerKey, projectId)));
    }

    @Test
    @DisplayName("entity lookup repository covers findAny across all kinds, empty inputs, task summaries, and dialects")
    void entityLookupCoversFindAnyEmptyInputsTaskSummariesAndSqlDialects() throws SQLException {
        Project project = seed.project();
        Issue root = seed.issue(project, 1, "root issue", T0);
        Issue merged = seed.issue(project, 2, "merged issue", T0.plusSeconds(1));
        Issue withDelivOnly = seed.issue(project, 3, "deliverable owner fallback", T0.plusSeconds(2));
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(IssueRepository.class)
                .save(merged.transitioned(IssueStatus.MERGED, root.id(), T0.plusSeconds(5)))));
        IdAllocator ids = ctx.bean(IdAllocator.class);
        ctx.tx(() -> ctx.bean(DeliverableRepository.class).insert(Deliverable.record(
                ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE, withDelivOnly.id().value(),
                CodeValue.of("CODE_PATCH"), "c".repeat(40), null, "fallback owner", null, null, null, null,
                Seed.BOB, T0.plusSeconds(3))));
        Spec spec = seed.spec(project, 1, "lookup spec", T0);
        Task t2 = seed.task(project, 2, "task two");
        Task t1 = seed.task(project, 1, "task one");
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(TaskRepository.class)
                .save(t1.edited(new TaskFields(Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent(),
                        Patch.set(Seed.BOB), Patch.absent(), Patch.absent()), T0.plusSeconds(4)))));
        Criterion criterion = seed.criterion(project, project.code().value() + "-C-1", "v1", "G1");

        EntityLookupRepository lookup = ctx.bean(EntityLookupRepository.class);

        // Null and empty guard branches
        assertThat(lookup.findAny(null)).isEmpty();
        assertThat(lookup.findAny(List.of())).isEmpty();
        assertThat(lookup.attentionDetails(null, null, null)).isEmpty();
        assertThat(lookup.attentionDetails(List.of(), List.of(), List.of())).isEmpty();
        assertThat(lookup.taskSummaries(null)).isEmpty();
        assertThat(lookup.taskSummaries(List.of())).isEmpty();
        assertThat(lookup.issues(null)).isEmpty();
        assertThat(lookup.issues(List.of())).isEmpty();
        assertThat(lookup.specs(null)).isEmpty();
        assertThat(lookup.specs(List.of())).isEmpty();
        assertThat(lookup.tasks(null)).isEmpty();
        assertThat(lookup.tasks(List.of())).isEmpty();
        assertThat(lookup.criteria(null)).isEmpty();
        assertThat(lookup.criteria(List.of())).isEmpty();

        List<TypedFound> found = lookup.findAny(List.of(
                root.id().value(), merged.id().value(), spec.id().value(),
                t1.id().value(), criterion.id().value(), "UNKNOWN-ID"));
        assertThat(found).extracting(TypedFound::entity, tf -> tf.row().id(), tf -> tf.row().mergedInto())
                .containsExactlyInAnyOrder(
                        tuple(HistoryEntity.ISSUE, root.id().value(), null),
                        tuple(HistoryEntity.ISSUE, merged.id().value(), root.id().value()),
                        tuple(HistoryEntity.SPEC, spec.id().value(), null),
                        tuple(HistoryEntity.TASK, t1.id().value(), null),
                        tuple(HistoryEntity.CRITERION, criterion.id().value(), null));

        // attentionDetails with deliverable recorder fallback for issue owner
        List<AttentionDetailRow> details = lookup.attentionDetails(
                List.of(withDelivOnly.id().value()), null, List.of());
        assertThat(details).singleElement().satisfies(row -> {
            assertThat(row.entity()).isEqualTo(HistoryEntity.ISSUE);
            assertThat(row.id()).isEqualTo(withDelivOnly.id().value());
            assertThat(row.ownerActorId()).isEqualTo(Seed.BOB.value());
        });

        // taskSummaries sorted by id regardless of input order
        List<TaskSummaryRow> summaries = lookup.taskSummaries(List.of(t2.id().value(), t1.id().value(), "NO-TASK"));
        assertThat(summaries).extracting(TaskSummaryRow::id, TaskSummaryRow::ownerActorId)
                .containsExactly(
                        tuple(t1.id().value(), Seed.BOB.value()),
                        tuple(t2.id().value(), null));

        // Dialect branch selection in findAny for MySQL (CHAR) and Oracle (VARCHAR2)
        assertDialectFindAnySql("MySQL", "CAST(NULL AS CHAR(120))");
        assertDialectFindAnySql("Oracle", "CAST(NULL AS VARCHAR2(120))");
    }

    private static void assertDialectFindAnySql(String productName, String expectedCast) throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn(productName);

        List<String> capturedSql = new ArrayList<>();
        JdbcClient mockJdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<TypedFound> querySpec = mock();
        when(mockJdbc.sql(anyString())).thenAnswer(inv -> {
            capturedSql.add(inv.getArgument(0));
            return spec;
        });
        when(spec.param(eq("ids"), any())).thenReturn(spec);
        when(spec.query(org.mockito.ArgumentMatchers.<RowMapper<TypedFound>>any())).thenReturn(querySpec);
        when(querySpec.list()).thenReturn(List.of());

        EntityLookupRepository dialectRepo = new EntityLookupRepository(mockJdbc, new SqlBuilder(ds));
        assertThat(dialectRepo.findAny(List.of("P1-I-0001"))).isEmpty();
        assertThat(capturedSql).singleElement().asString().contains(expectedCast);
    }

    @Test
    @DisplayName("history query repository resolves page metadata, legacy fallbacks, attachments, versions, and projections")
    void historyQueryCoversPageMetaAttachmentsVersionsDateSeekAndProjections() {
        Project project = seed.project();
        Project otherProject = seed.project();
        Issue issue = seed.issue(project, 1, "hist issue", T0);
        Issue otherIssue = seed.issue(otherProject, 1, "other issue", T0);
        Spec spec = seed.spec(project, 1, "hist spec", T0);
        Task task = seed.task(project, 1, "hist task");
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String verId = "v-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            milestones.insert(project.id().value(), verId, "1.0.0", "First release");
            milestones.linkItem(project.id().value(), HistoryEntity.ISSUE, issue.id().value(), verId);
            milestones.linkItem(project.id().value(), HistoryEntity.SPEC, spec.id().value(), verId);
            milestones.linkItem(project.id().value(), HistoryEntity.TASK, task.id().value(), verId);
            return null;
        });
        Criterion criterion = seed.criterion(project, project.code().value() + "-C-1", "1.0.0", "G1");

        IdAllocator ids = ctx.bean(IdAllocator.class);
        ctx.tx(() -> {
            DeliverableRepository deliverables = ctx.bean(DeliverableRepository.class);
            deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.SPEC,
                    spec.id().value(), CodeValue.of("CODE_PATCH"), "spec-ref-1", null, "spec deliv",
                    null, null, null, null, Seed.ALICE, T0));
            deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.TASK,
                    task.id().value(), CodeValue.of("CODE_PATCH"), "task-ref-1", null, "task deliv",
                    null, null, null, null, Seed.ALICE, T0));
            deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE,
                    issue.id().value(), CodeValue.of("CODE_PATCH"), "issue-ref-1", null, "issue deliv",
                    null, null, null, null, Seed.ALICE, T0));
            return null;
        });

        String attId = "att-" + UUID.randomUUID().toString().substring(0, 8);
        String attDelivId = "attd-" + UUID.randomUUID().toString().substring(0, 8);
        String caseKey = issue.id().value() + "|1";

        HistoryEntry hIssue = insertHistory(HistoryEntity.ISSUE, issue.id().value(), HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, attId, null, T0);
        HistoryEntry hIssueImport = insertHistory(HistoryEntity.ISSUE, issue.id().value(), HistoryOp.IMPORT,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, "legacy:1", null, null, T0.plusSeconds(1));
        HistoryEntry hIssueTrans = insertHistory(HistoryEntity.ISSUE, issue.id().value(), HistoryOp.TRANSITION,
                "OPEN", "RESOLVED", JsonDocument.EMPTY_OBJECT, JsonDocument.EMPTY_OBJECT, null, null, null, null,
                T0.plusSeconds(2));
        HistoryEntry hSpec = insertHistory(HistoryEntity.SPEC, spec.id().value(), HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(3));
        HistoryEntry hTask = insertHistory(HistoryEntity.TASK, task.id().value(), HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(4));
        HistoryEntry hCrit = insertHistory(HistoryEntity.CRITERION, criterion.id().value(), HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(5));
        HistoryEntry hCaseWithOwner = insertHistory(HistoryEntity.ISSUE_CASE, caseKey, HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, attId, issue.id().value(), T0.plusSeconds(6));
        HistoryEntry hCaseNoSep = insertHistory(HistoryEntity.ISSUE_CASE, "noseparator", HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(7));
        HistoryEntry hCaseBothSep = insertHistory(HistoryEntity.ISSUE_RELATION, issue.id().value() + "@x|y",
                HistoryOp.LINK, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null,
                T0.plusSeconds(8));
        HistoryEntry hSpecTaskOwned = insertHistory(HistoryEntity.SPEC_TASK, spec.id().value() + "|" + task.id().value(),
                HistoryOp.LINK, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, spec.id().value(),
                T0.plusSeconds(9));
        HistoryEntry hSpecTaskLegacy = insertHistory(HistoryEntity.SPEC_TASK, spec.id().value() + "|" + task.id().value(),
                HistoryOp.LINK, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null,
                T0.plusSeconds(10));
        HistoryEntry hCritLinkOwned = insertHistory(HistoryEntity.CRITERION_LINK,
                criterion.id().value() + "|" + task.id().value(), HistoryOp.LINK, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, criterion.id().value(), T0.plusSeconds(11));
        HistoryEntry hCritLinkLegacy = insertHistory(HistoryEntity.CRITERION_LINK,
                criterion.id().value() + "|" + task.id().value(), HistoryOp.LINK, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(12));
        HistoryEntry hDelivSpecOwned = insertHistory(HistoryEntity.DELIVERABLE,
                "spec:" + spec.id().value() + "@CODE_PATCH:spec-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.of("{\"target\":\"spec\"}"), null, null, null, attDelivId, spec.id().value(),
                T0.plusSeconds(13));
        HistoryEntry hDelivSpecLegacy = insertHistory(HistoryEntity.DELIVERABLE,
                "spec:" + spec.id().value() + "@CODE_PATCH:spec-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(14));
        HistoryEntry hDelivTaskOwned = insertHistory(HistoryEntity.DELIVERABLE,
                "task:" + task.id().value() + "@CODE_PATCH:task-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, task.id().value(), T0.plusSeconds(15));
        HistoryEntry hDelivTaskLegacy = insertHistory(HistoryEntity.DELIVERABLE,
                "task:" + task.id().value() + "@CODE_PATCH:task-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(16));
        HistoryEntry hDelivIssuePrefix = insertHistory(HistoryEntity.DELIVERABLE,
                "issue:" + issue.id().value() + "@CODE_PATCH:issue-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(17));
        HistoryEntry hDelivIssueShort = insertHistory(HistoryEntity.DELIVERABLE,
                "issue:", HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null,
                T0.plusSeconds(18));
        HistoryEntry hDelivIssueNoAt = insertHistory(HistoryEntity.DELIVERABLE,
                "issue:no-at-sign", HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null,
                null, T0.plusSeconds(19));
        HistoryEntry hDelivIssueLegacy = insertHistory(HistoryEntity.DELIVERABLE,
                issue.id().value() + "@CODE_PATCH:issue-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(20));
        HistoryEntry hDelivCorrect = insertHistory(HistoryEntity.DELIVERABLE,
                "spec:" + spec.id().value() + "@CODE_PATCH:spec-ref-1", HistoryOp.CORRECT, null, null,
                JsonDocument.EMPTY_OBJECT, null, hDelivSpecOwned.id(), null, attDelivId, spec.id().value(),
                T0.plusSeconds(21));
        HistoryEntry hMissingIssue = insertHistory(HistoryEntity.ISSUE, "GHOST-I-9999", HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(22));
        HistoryEntry hDelivIssueOwned = insertHistory(HistoryEntity.DELIVERABLE,
                "issue:" + issue.id().value() + "@CODE_PATCH:issue-ref-1", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, issue.id().value(), T0.plusSeconds(23));

        HistoryQueryRepository historyQueries = ctx.bean(HistoryQueryRepository.class);

        // Filter normalizes null ids to empty list
        Filter nullIdsFilter = new Filter(null, null, null, null, null, null, null, null, null, null);
        assertThat(nullIdsFilter.ids()).isEmpty();

        // attachmentInProjects
        assertThat(historyQueries.attachmentInProjects(attId, List.of())).isFalse();
        assertThat(historyQueries.attachmentInProjects(attId, List.of(project.id().value()))).isTrue();
        assertThat(historyQueries.attachmentInProjects(attId, List.of(otherProject.id().value()))).isFalse();

        // deliverableAttachmentOrigins returns both original CREATE and CORRECT referencing original CREATE
        List<DeliverableAttachmentOrigin> origins = historyQueries.deliverableAttachmentOrigins(attDelivId);
        assertThat(origins).hasSize(2).allSatisfy(o -> assertThat(o.changes()).contains("spec"));

        // deliverableTargetInProjects across all three DeliverableTarget kinds
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.ISSUE, issue.id().value(),
                List.of(project.id().value()))).isTrue();
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.ISSUE, otherIssue.id().value(),
                List.of(project.id().value()))).isFalse();
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.SPEC, spec.id().value(),
                List.of(project.id().value()))).isTrue();
        assertThat(historyQueries.deliverableTargetInProjects(DeliverableTarget.TASK, task.id().value(),
                List.of(project.id().value()))).isTrue();

        // caseAttachments
        assertThat(historyQueries.caseAttachments(List.of())).isEmpty();
        assertThat(historyQueries.caseAttachments(List.of(caseKey))).containsEntry(caseKey, attId);

        // pageMeta & projectVersions edge cases
        assertThat(historyQueries.pageMeta(null)).isEqualTo(PageMeta.EMPTY);
        assertThat(historyQueries.pageMeta(List.of())).isEqualTo(PageMeta.EMPTY);
        assertThat(historyQueries.pageMeta(List.of(999_999_999L))).isEqualTo(PageMeta.EMPTY);

        List<Long> allMetaIds = List.of(hIssue.id(), hSpec.id(), hTask.id(), hCrit.id(), hCaseWithOwner.id(),
                hCaseNoSep.id(), hCaseBothSep.id(), hSpecTaskOwned.id(), hSpecTaskLegacy.id(), hCritLinkOwned.id(),
                hCritLinkLegacy.id(), hDelivSpecOwned.id(), hDelivSpecLegacy.id(), hDelivTaskOwned.id(),
                hDelivTaskLegacy.id(), hDelivIssuePrefix.id(), hDelivIssueShort.id(), hDelivIssueNoAt.id(),
                hDelivIssueLegacy.id(), hDelivCorrect.id(), hMissingIssue.id(), hDelivIssueOwned.id());
        PageMeta meta = historyQueries.pageMeta(allMetaIds);
        assertThat(meta.projects())
                .containsEntry(hIssue.id(), project.id().value())
                .containsEntry(hSpec.id(), project.id().value())
                .containsEntry(hTask.id(), project.id().value())
                .containsEntry(hCrit.id(), project.id().value())
                .containsEntry(hCaseWithOwner.id(), project.id().value())
                .containsEntry(hCaseBothSep.id(), project.id().value())
                .containsEntry(hSpecTaskOwned.id(), project.id().value())
                .containsEntry(hSpecTaskLegacy.id(), project.id().value())
                .containsEntry(hCritLinkOwned.id(), project.id().value())
                .containsEntry(hCritLinkLegacy.id(), project.id().value())
                .containsEntry(hDelivSpecOwned.id(), project.id().value())
                .containsEntry(hDelivSpecLegacy.id(), project.id().value())
                .containsEntry(hDelivTaskOwned.id(), project.id().value())
                .containsEntry(hDelivTaskLegacy.id(), project.id().value())
                .containsEntry(hDelivIssuePrefix.id(), project.id().value())
                .containsEntry(hDelivIssueLegacy.id(), project.id().value())
                .containsEntry(hDelivIssueOwned.id(), project.id().value())
                .doesNotContainKey(hCaseNoSep.id())
                .doesNotContainKey(hDelivIssueShort.id())
                .doesNotContainKey(hDelivIssueNoAt.id())
                .doesNotContainKey(hMissingIssue.id());
        assertThat(historyQueries.milestones(List.of(hIssue.id(), hSpecTaskLegacy.id(), hCritLinkLegacy.id())))
                .containsEntry(hIssue.id(), List.of("1.0.0"))
                .containsEntry(hSpecTaskLegacy.id(), List.of("1.0.0"))
                .containsEntry(hCritLinkLegacy.id(), List.of("1.0.0"));

        // inProjectFor every HistoryEntity kind via count()
        for (HistoryEntity entityKind : HistoryEntity.values()) {
            Filter byEntityInProject = new Filter(List.of(), null, null, entityKind, null, project.id(), null,
                    null, null, null);
            assertThat(historyQueries.count(byEntityInProject, DateQuery.NONE, null))
                    .as("count for %s", entityKind).isGreaterThanOrEqualTo(0L);
        }

        // positions and count with projectVersionId and DateQuery sort + seek
        DateQuery descOccurred = new DateQuery(DateQuery.Column.OCCURRED, T0, T0.plusSeconds(30),
                DateQuery.Column.OCCURRED, false);
        Filter projectFilter = new Filter(List.of(), null, null, null, null, project.id(), null, null, null, null);
        assertThat(historyQueries.count(projectFilter, descOccurred, verId)).isPositive();
        KeysetPage<Position> firstDated = historyQueries.positions(projectFilter, new MaxRows(2), descOccurred, null,
                verId);
        assertThat(firstDated.rows()).hasSize(2);
        Position cursor = firstDated.rows().getLast();
        KeysetPage<Position> nextDated = historyQueries.positions(projectFilter, new MaxRows(2), descOccurred, cursor,
                verId);
        assertThat(nextDated.rows()).isNotEmpty();
        assertThat(nextDated.rows()).extracting(Position::id).doesNotContain(firstDated.rows().getFirst().id());

        // positions with DateQuery.NONE and after == null
        assertThat(historyQueries.positions(projectFilter, new MaxRows(2), DateQuery.NONE, null).rows()).hasSize(2);

        // idsOfEntity, firstCreationAt, newestOfEntity, newestSummariesOfEntity, transitions, firstCreationsAt
        assertThat(historyQueries.idsOfEntity(HistoryEntity.ISSUE, issue.id().value(), 0, MaxRows.DEFAULT).rows())
                .containsExactly(hIssue.id(), hIssueImport.id(), hIssueTrans.id());
        assertThat(historyQueries.firstCreationAt(HistoryEntity.ISSUE, issue.id().value())).isEqualTo(T0);
        assertThat(historyQueries.firstCreationAt(HistoryEntity.ISSUE, "NO-SUCH-ISSUE")).isNull();
        assertThat(historyQueries.newestOfEntity(HistoryEntity.ISSUE, issue.id().value(), false, 10))
                .containsExactly(hIssueTrans.id(), hIssueImport.id(), hIssue.id());
        assertThat(historyQueries.newestSummariesOfEntity(HistoryEntity.ISSUE, issue.id().value(), false, 10))
                .extracting(SummaryRow::op)
                .containsExactly(HistoryOp.TRANSITION, HistoryOp.IMPORT, HistoryOp.CREATE);
        assertThat(historyQueries.newestSummariesOfEntity(HistoryEntity.ISSUE, issue.id().value(), true, 10))
                .extracting(SummaryRow::op)
                .containsExactly(HistoryOp.TRANSITION, HistoryOp.CREATE);
        assertThat(historyQueries.transitionsOfEntity(HistoryEntity.ISSUE, issue.id().value()))
                .containsExactly(new TransitionRow("OPEN", "RESOLVED", Seed.ALICE));
        assertThat(historyQueries.transitionsOfEntities(HistoryEntity.ISSUE, List.of(issue.id().value())))
                .containsEntry(issue.id().value(), List.of(new TransitionRow("OPEN", "RESOLVED", Seed.ALICE)));
        assertThat(historyQueries.firstCreationsAt(HistoryEntity.ISSUE, List.of(issue.id().value(), "NO-SUCH")))
                .containsExactly(Map.entry(issue.id().value(), T0));
    }

    @Test
    @DisplayName("history pageMeta covers compile-time unkeyed SQL constant, empty direct targets, missing owner kind, and owner key guards")
    void historyPageMetaCoversUnkeyedConstantAndRemainingBranches() throws IOException {
        // Verify UNKEYED_PROJECTS is folded as a compile-time ConstantValue in the bytecode (no runtime SQL assembly)
        assertThat(HistoryQueryRepository.UNKEYED_PROJECTS)
                .startsWith("SELECT h.id, CASE ")
                .contains("'SPEC_TASK'", "'CRITERION_LINK'", "'spec:'", "'task:'", "'#'");
        String classFile = HistoryQueryRepository.class.getSimpleName() + ".class";
        try (InputStream in = HistoryQueryRepository.class.getResourceAsStream(classFile)) {
            assertThat(in).as(classFile).isNotNull();
            boolean hasConstantValue = ClassFile.of().parse(in.readAllBytes()).fields().stream()
                    .filter(f -> f.fieldName().equalsString("UNKEYED_PROJECTS"))
                    .map(f -> f.findAttribute(Attributes.constantValue()).isPresent())
                    .findFirst().orElseThrow();
            assertThat(hasConstantValue).isTrue();
        }

        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "edge issue", T0);
        Spec spec = seed.spec(project, 1, "edge spec", T0);
        Task task = seed.task(project, 1, "edge task");

        HistoryEntry unkeyedSpecTask = insertHistory(HistoryEntity.SPEC_TASK,
                spec.id().value() + "|" + task.id().value(), HistoryOp.LINK, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0);
        HistoryEntry ghostUnkeyedSpecTask = insertHistory(HistoryEntity.SPEC_TASK,
                "ghost-spec|ghost-task", HistoryOp.LINK, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(1));
        HistoryEntry ghostOnlyIssue = insertHistory(HistoryEntity.ISSUE, "GHOST-ONLY-I-9999", HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(2));
        HistoryEntry noSepIssueCase = insertHistory(HistoryEntity.ISSUE_CASE, "plain-no-sep", HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(3));
        HistoryEntry emptyOwnerKeyCase = insertHistory(HistoryEntity.ISSUE_CASE, "empty-owner-case", HistoryOp.CREATE,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(4));
        ctx.tx(() -> ctx.bean(JdbcClient.class)
                .sql("UPDATE history SET owner_key = '' WHERE id = :id")
                .param("id", emptyOwnerKeyCase.id())
                .update());
        HistoryEntry barOnlyCase = insertHistory(HistoryEntity.ISSUE_CASE, issue.id().value() + "|2",
                HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null, null, null, null, null,
                T0.plusSeconds(5));
        HistoryEntry unkeyedIssueDeliv = insertHistory(HistoryEntity.DELIVERABLE,
                "issue:" + issue.id().value() + "@CODE_PATCH:unkeyed-ref", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(6));
        HistoryEntry bareOwnedDeliv = insertHistory(HistoryEntity.DELIVERABLE,
                issue.id().value() + "@CODE_PATCH:bare-owned", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, issue.id().value(), T0.plusSeconds(7));
        HistoryEntry bareNoSepDeliv = insertHistory(HistoryEntity.DELIVERABLE,
                "bare-without-separator", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(8));

        HistoryQueryRepository historyQueries = ctx.bean(HistoryQueryRepository.class);

        // Only unkeyed rows -> idsByKind.isEmpty() true in resolveDirectMeta; resolves valid unkeyed row and ignores ghost
        PageMeta unkeyedOnly = historyQueries.pageMeta(List.of(unkeyedSpecTask.id(), ghostUnkeyedSpecTask.id()));
        assertThat(unkeyedOnly.projects())
                .containsEntry(unkeyedSpecTask.id(), project.id().value())
                .doesNotContainKey(ghostUnkeyedSpecTask.id());

        // Only a missing direct entity -> resolveItemProjects returns empty -> kindProjects.get(kind) is null
        PageMeta missingKindOnly = historyQueries.pageMeta(List.of(ghostOnlyIssue.id()));
        assertThat(missingKindOnly.projects()).isEmpty();
        assertThat(missingKindOnly.milestones()).isEmpty();

        // Rows whose resolveOwnerTarget returns null without unkeyed fallback:
        // empty non-null owner_key (ownerKey != null guard), ISSUE_CASE without separator (default), bare deliverable without separator
        PageMeta nonFallbackNullTargets = historyQueries.pageMeta(
                List.of(emptyOwnerKeyCase.id(), noSepIssueCase.id(), bareNoSepDeliv.id()));
        assertThat(nonFallbackNullTargets.projects()).isEmpty();
        assertThat(nonFallbackNullTargets.milestones()).isEmpty();

        // Unkeyed issue: deliverable, bare deliverable with ownerKey, and bar-only ISSUE_CASE
        PageMeta issueTargets = historyQueries.pageMeta(
                List.of(barOnlyCase.id(), unkeyedIssueDeliv.id(), bareOwnedDeliv.id()));
        assertThat(issueTargets.projects())
                .containsEntry(barOnlyCase.id(), project.id().value())
                .containsEntry(unkeyedIssueDeliv.id(), project.id().value())
                .containsEntry(bareOwnedDeliv.id(), project.id().value());
    }

    @Test
    @DisplayName("attention query repository handles single-kind keyset bounds, all-project scans, and bounded counts")
    void attentionQueryCoversSingleKindCursorsAllProjectAndBoundedCounts() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "open one", T0);
        Issue i2 = seed.issue(project, 2, "open two", T0.plusSeconds(1));
        Task t1 = seed.task(project, 1, "unknown task");
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(TaskRepository.class)
                .save(t1.transitioned(TaskState.UNKNOWN, T0.plusSeconds(2)))));

        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);

        // Single-kind: after.kind() > kind alphabetically -> cmp < 0 -> empty page
        assertThat(attention.page(project.id(), AttentionKind.OPEN_NO_OWNER, MaxRows.DEFAULT,
                new AttentionQueryRepository.Position(AttentionKind.TASK_UNKNOWN, "Z")).rows()).isEmpty();
        // Single-kind: after.kind() == kind -> cmp == 0 -> binds afterId
        assertThat(attention.page(project.id(), AttentionKind.OPEN_NO_OWNER, MaxRows.DEFAULT,
                new AttentionQueryRepository.Position(AttentionKind.OPEN_NO_OWNER, i1.id().value())).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(i2.id().value());
        // Single-kind: after.kind() < kind -> cmp > 0 -> returns all of kind
        assertThat(attention.page(project.id(), AttentionKind.TASK_UNKNOWN, MaxRows.DEFAULT,
                new AttentionQueryRepository.Position(AttentionKind.OPEN_NO_OWNER, i2.id().value())).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(t1.id().value());
        // Single-kind with null project (global scan)
        assertThat(attention.page(null, AttentionKind.TASK_UNKNOWN, MaxRows.DEFAULT, null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .contains(t1.id().value());

        // All-kinds with null project and mid-enum cursor
        assertThat(attention.page(null, null, new MaxRows(MaxRows.MAX),
                new AttentionQueryRepository.Position(AttentionKind.OPEN_NO_OWNER, i1.id().value())).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .contains(i2.id().value(), t1.id().value());

        // counts validation and truncation boundaries
        assertThatThrownBy(() -> attention.counts(project.id(), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 1");

        Map<AttentionKind, BoundedCount> capped = attention.counts(project.id(), 1);
        assertThat(capped.get(AttentionKind.OPEN_NO_OWNER)).isEqualTo(new BoundedCount(1, true));
        assertThat(capped.get(AttentionKind.TASK_UNKNOWN)).isEqualTo(new BoundedCount(1, false));
        assertThat(capped.get(AttentionKind.OPEN_WITH_DELIVERABLE)).isEqualTo(new BoundedCount(0, false));

        Map<AttentionKind, BoundedCount> globalCounts = attention.counts(null, 50);
        assertThat(globalCounts.get(AttentionKind.OPEN_NO_OWNER).count()).isGreaterThanOrEqualTo(2);

        // Filtered kinds overload: null/empty returns empty map, subset returns only requested kinds
        assertThat(attention.counts(project.id(), 10, null)).isEmpty();
        assertThat(attention.counts(project.id(), 10, Set.of())).isEmpty();
        assertThatThrownBy(() -> attention.counts(project.id(), 0, Set.of(AttentionKind.OPEN_NO_OWNER)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 1");
        Map<AttentionKind, BoundedCount> subsetCounts = attention.counts(project.id(), 10,
                Set.of(AttentionKind.OPEN_NO_OWNER, AttentionKind.TASK_UNKNOWN));
        assertThat(subsetCounts).containsOnlyKeys(AttentionKind.OPEN_NO_OWNER, AttentionKind.TASK_UNKNOWN);
        assertThat(subsetCounts.get(AttentionKind.OPEN_NO_OWNER)).isEqualTo(new BoundedCount(2, false));
        assertThat(subsetCounts.get(AttentionKind.TASK_UNKNOWN)).isEqualTo(new BoundedCount(1, false));
    }

    @Test
    @DisplayName("stats and criterion query repositories cover all count, date, archive, and rollup branches")
    void statsAndCriterionQueriesCoverAllCountsDatesArchivesAndRollups() {
        Project project = seed.project();
        seed.issue(project, 1, "stat issue", T0);
        seed.spec(project, 1, "stat spec", T0);
        seed.task(project, 1, "stat task");

        String prefix = project.code().value() + "-CR-";
        Criterion cMet = seed.criterion(project, prefix + "1", "m-active", "C1");
        Criterion cComp = seed.criterion(project, prefix + "2", "m-active", "C2");
        Criterion cAct = seed.criterion(project, prefix + "3", "m-active", "C3");
        Criterion cPlan = seed.criterion(project, prefix + "4", "m-active", "C4");
        Criterion cNotMet = seed.criterion(project, prefix + "5", "m-active", "C5");
        Criterion cUnk = seed.criterion(project, prefix + "6", "m-active", "C6");
        Criterion cArch = seed.criterion(project, prefix + "7", "m-archived", "C7");

        CriterionRepository criterionRepo = ctx.bean(CriterionRepository.class);
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> {
            criterionRepo.save(cMet.transitioned(CriterionState.MET));
            criterionRepo.save(cComp.transitioned(CriterionState.COMPLETED));
            criterionRepo.save(cAct.transitioned(CriterionState.ACTIVE));
            criterionRepo.save(cPlan.transitioned(CriterionState.PLANNED));
            criterionRepo.save(cNotMet.transitioned(CriterionState.NOT_MET));
            return null;
        }));
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String activeId = milestones.find(project.id().value(), "m-active").orElseThrow().id();
        String archId = milestones.find(project.id().value(), "m-archived").orElseThrow().id();
        ctx.tx(() -> milestones.updateStatus(project.id().value(), archId, MilestoneStatus.ARCHIVED));

        // Add history rows to cMet and cComp so dated queries have both non-null and null history dates
        insertHistory(HistoryEntity.CRITERION, cMet.id().value(), HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0);
        insertHistory(HistoryEntity.CRITERION, cComp.id().value(), HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, T0.plusSeconds(10));

        StatsQueryRepository stats = ctx.bean(StatsQueryRepository.class);
        assertThat(stats.countIssues(project.id())).isEqualTo(1L);
        assertThat(stats.countSpecs(project.id())).isEqualTo(1L);
        assertThat(stats.countTasks(project.id())).isEqualTo(1L);
        assertThat(stats.countCriteria(project.id())).isEqualTo(6L);
        assertThat(stats.countCriteria(project.id(), activeId)).isEqualTo(6L);
        assertThat(stats.countCriteria(project.id(), archId)).isEqualTo(1L);
        assertThat(stats.tasksCreatedPerDay(project.id())).containsEntry(LocalDate.of(2026, 11, 5), 1L);
        assertThatThrownBy(() -> stats.countIssues(null, activeId))
                .isInstanceOf(IllegalArgumentException.class);

        // Global (project == null) counts and breakdowns
        assertThat(stats.countIssues(null)).isGreaterThanOrEqualTo(1L);
        assertThat(stats.countSpecs(null)).isGreaterThanOrEqualTo(1L);
        assertThat(stats.countTasks(null)).isGreaterThanOrEqualTo(1L);
        assertThat(stats.countCriteria(null)).isGreaterThanOrEqualTo(6L);
        assertThat(stats.specsByStatus(null)).isNotEmpty();
        assertThat(stats.tasksByState(null)).isNotEmpty();
        assertThat(stats.criteriaByState(null)).isNotEmpty();
        assertThat(stats.issuesCreatedPerDay(null)).isNotEmpty();
        assertThat(stats.specsCreatedPerDay(null)).isNotEmpty();
        assertThat(stats.tasksCreatedPerDay(null)).isNotEmpty();

        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);
        assertThat(attention.page(project.id(), AttentionKind.CRITERION_NOT_MET, activeId, MaxRows.DEFAULT, null).rows())
                .extracting(AttentionQueryRepository.Item::id).containsExactly(cNotMet.id().value());
        assertThat(attention.page(project.id(), AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED, activeId,
                MaxRows.DEFAULT, null).rows())
                .extracting(AttentionQueryRepository.Item::id).containsExactly(cComp.id().value());
        assertThat(attention.page(project.id(), AttentionKind.CRITERION_NOT_MET, archId, MaxRows.DEFAULT, null).rows())
                .isEmpty();
        assertThat(attention.counts(project.id(), 10,
                Set.of(AttentionKind.CRITERION_NOT_MET, AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED), activeId))
                .containsEntry(AttentionKind.CRITERION_NOT_MET, new BoundedCount(1, false))
                .containsEntry(AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED, new BoundedCount(1, false));
        assertThatThrownBy(() -> attention.page(null, null, activeId, MaxRows.DEFAULT, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> attention.counts(null, 5, Set.of(AttentionKind.CRITERION_NOT_MET), activeId))
                .isInstanceOf(IllegalArgumentException.class);

        CriterionQueryRepository critQueries = ctx.bean(CriterionQueryRepository.class);
        // Rollup covers every CriterionState switch arm
        List<MilestoneRollup> activeRollups = critQueries.milestoneRollups(project.id());
        assertThat(activeRollups).containsExactly(new MilestoneRollup(activeId, "m-active", 6L, 1L, 1L, 1L, 1L, 1L, 1L));
        List<MilestoneRollup> archivedRollups = critQueries.milestoneRollups(project.id(), true, null);
        assertThat(archivedRollups).containsExactly(new MilestoneRollup(archId, "m-archived", 1L, 0L, 0L, 0L, 0L, 0L, 1L));
        List<MilestoneRollup> milestoneFilteredRollups = critQueries.milestoneRollups(project.id(), false, activeId);
        assertThat(milestoneFilteredRollups)
                .containsExactly(new MilestoneRollup(activeId, "m-active", 6L, 1L, 1L, 1L, 1L, 1L, 1L));
        // No archive narrowing (null): the archived milestone named explicitly is rolled up (as the criteria list shows it)
        assertThat(critQueries.milestoneRollups(project.id(), null, archId))
                .containsExactly(new MilestoneRollup(archId, "m-archived", 1L, 0L, 0L, 0L, 0L, 0L, 1L));
        assertThat(critQueries.milestoneRollups(project.id(), Boolean.FALSE, archId)).isEmpty();
        // the most recent milestone (by sort order) first: m-archived was made after m-active
        assertThat(critQueries.milestoneRollups(project.id(), null, null)).extracting(MilestoneRollup::milestone)
                .containsExactly("m-archived", "m-active");

        // Dated page & count (sort != null, from != null, until != null) + nullable date seek
        DateQuery createdDesc = new DateQuery(DateQuery.Column.CREATED, null, null, DateQuery.Column.CREATED, false);
        var firstDated = critQueries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(2),
                createdDesc, null);
        assertThat(firstDated.rows()).extracting(r -> r.id().value())
                .containsExactly(cComp.id().value(), cMet.id().value());
        var afterDated = critQueries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(10),
                createdDesc, new CriterionQueryRepository.Position(firstDated.rows().getLast().createdAt(),
                        firstDated.rows().getLast().id()));
        assertThat(afterDated.rows()).extracting(r -> r.id().value()).contains(cUnk.id().value());

        // Nullable date seek where after.at() is null
        var afterNullDate = critQueries.page(project.id(), CriterionQueryRepository.Filter.NONE, new MaxRows(10),
                createdDesc, new CriterionQueryRepository.Position(null, cUnk.id()));
        assertThat(afterNullDate.rows()).extracting(r -> r.id().value()).doesNotContain(cUnk.id().value());

        DateQuery rangeOnly = new DateQuery(DateQuery.Column.CREATED, T0, T0.plusSeconds(5), null, false);
        assertThat(critQueries.count(project.id(), CriterionQueryRepository.Filter.NONE, rangeOnly))
                .isEqualTo(1L);
        assertThat(critQueries.count(project.id(), new CriterionQueryRepository.Filter(null, null, true),
                DateQuery.NONE)).isEqualTo(1L);
        assertThat(critQueries.page(project.id(), new CriterionQueryRepository.Filter(null, archId, true),
                MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(r -> r.id().value()).containsExactly(cArch.id().value());
        assertThat(critQueries.page(project.id(), new CriterionQueryRepository.Filter(null, archId, (Boolean) null),
                MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(r -> r.id().value()).containsExactly(cArch.id().value());

        // Renaming a milestone changes the one milestone row: the criteria keep its id and read the new name through it
        ctx.tx(() -> {
            milestones.update(project.id().value(), activeId, "m-renamed", "Updated");
            return null;
        });
        assertThat(criterionRepo.findById(cMet.id())).get().extracting(Criterion::milestoneId).isEqualTo(activeId);
        assertThat(critQueries.page(project.id(), new CriterionQueryRepository.Filter(null, activeId, (Boolean) null),
                MaxRows.DEFAULT, DateQuery.NONE, null).rows())
                .extracting(CriterionQueryRepository.CriterionSummary::milestone).containsOnly("m-renamed");
        assertThat(milestones.items(project.id().value(), activeId, HistoryEntity.CRITERION, null, 10)).hasSize(6);

        assertThat(critQueries.linkCounts(null)).isEmpty();
        assertThat(critQueries.linkCounts(List.of())).isEmpty();
        assertThat(LinkCounts.ZERO).isEqualTo(new LinkCounts(0L, 0L, 0L));
    }

    @Test
    @DisplayName("link repository covers duplicate inserts, removals, single-side and batched relation queries")
    void linkRepositoryCoversDuplicatesRemovalsAndAllBatchQueries() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "link i1", T0);
        Issue i2 = seed.issue(project, 2, "link i2", T0.plusSeconds(1));
        Spec spec = seed.spec(project, 1, "link spec", T0);
        Task task = seed.task(project, 1, "link task");
        Criterion crit = seed.criterion(project, project.code().value() + "-LC-1", "m1", "G1");

        LinkRepository links = ctx.bean(LinkRepository.class);
        IssueTaskLink itLink = new IssueTaskLink(i1.id(), task.id(), Seed.ALICE);
        IssueSpecLink isLink = new IssueSpecLink(i1.id(), spec.id(), Seed.ALICE);
        SpecTaskLink stLink = new SpecTaskLink(spec.id(), task.id(), Seed.ALICE);
        IssueRelation rel = new IssueRelation(i1.id(), i2.id(), CodeValue.of("same_site"), Seed.ALICE);
        CriterionLink clTask = CriterionLink.toTask(crit.id(), task.id(), Seed.ALICE);
        CriterionLink clIssue = CriterionLink.toIssue(crit.id(), i1.id(), Seed.ALICE);
        CriterionLink clSpec = CriterionLink.toSpec(crit.id(), spec.id(), Seed.ALICE);

        ctx.tx(() -> {
            assertThat(links.add(itLink)).isTrue();
            assertThat(links.add(itLink)).as("duplicate issue-task link").isFalse();
            assertThat(links.add(isLink)).isTrue();
            assertThat(links.add(isLink)).as("duplicate issue-spec link").isFalse();
            assertThat(links.add(stLink)).isTrue();
            assertThat(links.add(stLink)).as("duplicate spec-task link").isFalse();
            assertThat(links.add(rel)).isTrue();
            assertThat(links.add(rel)).as("duplicate issue relation").isFalse();
            assertThat(links.add(clTask)).isTrue();
            assertThat(links.add(clTask)).as("duplicate criterion link").isFalse();
            assertThat(links.add(clIssue)).isTrue();
            assertThat(links.add(clSpec)).isTrue();
            return null;
        });

        assertThat(links.tasksOf(i1.id())).containsExactly(itLink);
        assertThat(links.issuesOfSpec(spec.id())).containsExactly(i1.id().value());
        assertThat(links.specsOfTask(task.id())).containsExactly(spec.id().value());
        assertThat(links.countRelations(CodeValue.of("same_site"))).isGreaterThanOrEqualTo(1L);
        assertThat(links.relationsOf(i1.id())).containsExactly(rel);
        assertThat(links.relationsOf(i2.id())).containsExactly(rel);
        assertThat(links.linksOf(crit.id())).containsExactlyInAnyOrder(clTask, clIssue, clSpec);

        // All batch methods
        assertThat(links.tasksOfIssues(List.of(i1.id().value()))).containsEntry(i1.id().value(), List.of(task.id().value()));
        assertThat(links.specsOfIssues(List.of(i1.id().value()))).containsEntry(i1.id().value(), List.of(spec.id().value()));
        assertThat(links.criteriaOfIssues(List.of(i1.id().value()))).containsEntry(i1.id().value(), List.of(crit.id().value()));
        assertThat(links.tasksOfSpecs(List.of(spec.id().value()))).containsEntry(spec.id().value(), List.of(task.id().value()));
        assertThat(links.issuesOfSpecs(List.of(spec.id().value()))).containsEntry(spec.id().value(), List.of(i1.id().value()));
        assertThat(links.criteriaOfSpecs(List.of(spec.id().value()))).containsEntry(spec.id().value(), List.of(crit.id().value()));
        assertThat(links.issuesOfTasks(List.of(task.id().value()))).containsEntry(task.id().value(), List.of(i1.id().value()));
        assertThat(links.specsOfTasks(List.of(task.id().value()))).containsEntry(task.id().value(), List.of(spec.id().value()));
        assertThat(links.criteriaOfTasks(List.of(task.id().value()))).containsEntry(task.id().value(), List.of(crit.id().value()));
        assertThat(links.linksOfCriteria(List.of(crit.id().value()))).containsKey(crit.id().value());

        // relationsOfIssues: both ends, only a, and only b
        assertThat(links.relationsOfIssues(List.of(i1.id().value(), i2.id().value())))
                .containsEntry(i1.id().value(), List.of(rel))
                .containsEntry(i2.id().value(), List.of(rel));
        assertThat(links.relationsOfIssues(List.of(i1.id().value())))
                .containsOnlyKeys(i1.id().value());
        assertThat(links.relationsOfIssues(List.of(i2.id().value())))
                .containsOnlyKeys(i2.id().value());

        // Remove each link once (true) and twice (false)
        ctx.tx(() -> {
            assertThat(links.remove(i1.id(), task.id())).isTrue();
            assertThat(links.remove(i1.id(), task.id())).isFalse();
            assertThat(links.remove(i1.id(), spec.id())).isTrue();
            assertThat(links.remove(i1.id(), spec.id())).isFalse();
            assertThat(links.remove(spec.id(), task.id())).isTrue();
            assertThat(links.remove(spec.id(), task.id())).isFalse();
            assertThat(links.remove(rel)).isTrue();
            assertThat(links.remove(rel)).isFalse();
            assertThat(links.remove(clTask)).isTrue();
            assertThat(links.remove(clTask)).isFalse();
            return null;
        });
    }

    @Test
    @DisplayName("history transition reversal helpers, project_id attachment checks, and chunked case/version lookups")
    void historyReversalHelpersProjectAttachmentChecksAndChunkedLookups() {
        Project project = seed.project();
        Project other = seed.project();
        Issue issue = seed.issue(project, 1, "rev issue", T0);
        Spec spec = seed.spec(project, 1, "rev spec", T0);
        Task task = seed.task(project, 1, "rev task");
        Criterion crit = seed.criterion(project, project.code().value() + "-RV-1", "m1", "G1");

        HistoryQueryRepository hq = ctx.bean(HistoryQueryRepository.class);
        assertThat(hq.latestTransition(HistoryEntity.ISSUE, issue.id().value())).isEmpty();

        IdAllocator ids = ctx.bean(IdAllocator.class);
        HistoryEntry returned = ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(
                ids.next(Counter.HISTORY), T0, Seed.BOB, Channel.REVIEWER.login(), ActorAssurance.DECLARED,
                HistoryEntity.ISSUE, issue.id().value(), HistoryOp.TRANSITION, "RESOLVED", "OPEN",
                JsonDocument.EMPTY_OBJECT, JsonDocument.EMPTY_OBJECT, "review return reason",
                null, null, null, new OperationKey(UUID.randomUUID().toString()), null, null, null,
                project.id().value())));

        assertThat(hq.latestTransition(HistoryEntity.ISSUE, issue.id().value()))
                .contains(new TransitionMeta(returned.id(), "RESOLVED", "OPEN", Channel.REVIEWER.login(), null));
        assertThat(hq.hasNonReviewerChangeAfter(HistoryEntity.ISSUE, issue.id().value(), returned.id())).isFalse();

        // A reviewer-channel entry after returned.id() does NOT trigger hasNonReviewerChangeAfter
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(
                ids.next(Counter.HISTORY), T0.plusSeconds(1), Seed.BOB, Channel.REVIEWER.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, issue.id().value(), HistoryOp.CORRECT, null, null,
                JsonDocument.EMPTY_OBJECT, null, "reviewer note reason", null, null, returned.id(),
                new OperationKey(UUID.randomUUID().toString()), null, null, null, project.id().value())));
        assertThat(hq.hasNonReviewerChangeAfter(HistoryEntity.ISSUE, issue.id().value(), returned.id())).isFalse();

        // No child changes yet
        String caseKey = issue.id().value() + "|1";
        assertThat(hq.hasChildNonReviewerChangeAfter(HistoryEntity.ISSUE_CASE, issue.id().value(),
                List.of(), returned.id(), Channel.REVIEWER.login())).isFalse();
        assertThat(hq.hasChildNonReviewerChangeAfter(HistoryEntity.ISSUE_CASE, issue.id().value(),
                List.of(caseKey), returned.id(), Channel.REVIEWER.login())).isFalse();

        // Unkeyed (owner_key IS NULL) child row triggers entityIds fallback
        String delivKey = "issue:" + issue.id().value() + "@CODE_PATCH:rev1";
        insertHistory(HistoryEntity.DELIVERABLE, delivKey, HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, null, project.id().value(), T0.plusSeconds(2));
        assertThat(hq.hasChildNonReviewerChangeAfter(HistoryEntity.DELIVERABLE, issue.id().value(),
                List.of(delivKey), returned.id(), Channel.REVIEWER.login())).isTrue();

        // Keyed (owner_key non-null) child row hits owner_key branch directly
        insertHistory(HistoryEntity.ISSUE_CASE, caseKey, HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, null, issue.id().value(), project.id().value(),
                T0.plusSeconds(3));
        assertThat(hq.hasChildNonReviewerChangeAfter(HistoryEntity.ISSUE_CASE, issue.id().value(),
                null, returned.id(), Channel.REVIEWER.login())).isTrue();

        // Direct non-reviewer edit triggers hasNonReviewerChangeAfter
        insertHistory(HistoryEntity.ISSUE, issue.id().value(), HistoryOp.EDIT, null, null,
                JsonDocument.EMPTY_OBJECT, JsonDocument.EMPTY_OBJECT, null, null, null, null, project.id().value(),
                T0.plusSeconds(4));
        assertThat(hq.hasNonReviewerChangeAfter(HistoryEntity.ISSUE, issue.id().value(), returned.id())).isTrue();

        // attachmentInProjects: project_id fast-path and null project_id + owner_key paths
        String attProj = "attp-" + UUID.randomUUID().toString().substring(0, 8);
        String attSpecOwned = "atts-" + UUID.randomUUID().toString().substring(0, 8);
        String attCritOwned = "attc-" + UUID.randomUUID().toString().substring(0, 8);
        insertHistory(HistoryEntity.ISSUE, issue.id().value(), HistoryOp.EDIT, null, null,
                JsonDocument.EMPTY_OBJECT, JsonDocument.EMPTY_OBJECT, null, null, attProj, null,
                project.id().value(), T0.plusSeconds(5));
        insertHistory(HistoryEntity.SPEC_TASK, spec.id().value() + "|" + task.id().value(), HistoryOp.LINK,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, attSpecOwned, spec.id().value(),
                null, T0.plusSeconds(6));
        insertHistory(HistoryEntity.CRITERION_LINK, crit.id().value() + "|" + task.id().value(), HistoryOp.LINK,
                null, null, JsonDocument.EMPTY_OBJECT, null, null, null, attCritOwned, crit.id().value(),
                null, T0.plusSeconds(7));

        assertThat(hq.attachmentInProjects(attProj, null)).isFalse();
        assertThat(hq.attachmentInProjects(attProj, List.of(project.id().value()))).isTrue();
        assertThat(hq.attachmentInProjects(attProj, List.of(other.id().value()))).isFalse();
        assertThat(hq.attachmentInProjects(attSpecOwned, List.of(project.id().value()))).isTrue();
        assertThat(hq.attachmentInProjects(attCritOwned, List.of(project.id().value()))).isTrue();

        // Chunked caseAttachments (> 500 keys) and ProjectVersionRepository.namesForItems (> 500 ids)
        List<String> manyCaseKeys = new ArrayList<>();
        manyCaseKeys.add(caseKey);
        for (int i = 0; i < 505; i++) {
            manyCaseKeys.add(issue.id().value() + "|missing-" + i);
        }
        String attCase = "attk-" + UUID.randomUUID().toString().substring(0, 8);
        String caseKey2 = issue.id().value() + "|99";
        insertHistory(HistoryEntity.ISSUE_CASE, caseKey2, HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, null, null, attCase, issue.id().value(), project.id().value(),
                T0.plusSeconds(8));
        manyCaseKeys.add(caseKey2);
        assertThat(hq.caseAttachments(null)).isEmpty();
        assertThat(hq.caseAttachments(manyCaseKeys)).containsExactly(Map.entry(caseKey2, attCase));

        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String verId = "vc-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            milestones.insert(project.id().value(), verId, "9.0.0", "Chunk test");
            milestones.linkItem(project.id().value(), HistoryEntity.ISSUE, issue.id().value(), verId);
            return null;
        });
        List<String> manyIssueIds = new ArrayList<>();
        for (int i = 0; i < 505; i++) {
            manyIssueIds.add("NO-ISSUE-" + i);
        }
        manyIssueIds.add(issue.id().value());
        assertThat(milestones.namesForItems(project.id().value(), HistoryEntity.ISSUE, null)).isEmpty();
        assertThat(milestones.namesForItems(project.id().value(), HistoryEntity.ISSUE, manyIssueIds))
                .containsEntry(issue.id().value(), List.of("9.0.0"));
        assertThat(milestones.unlinkAllForItem(project.id().value(), HistoryEntity.ISSUE, issue.id().value()))
                .isEqualTo(1);
    }
}
