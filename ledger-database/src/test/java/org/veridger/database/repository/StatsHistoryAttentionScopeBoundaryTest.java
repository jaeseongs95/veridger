// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.AttentionQueryRepository.BoundedCount;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.workrule.WorkRuleId;

/**
 * Scope, multi-chunk pagination, empty-scope short-circuit, and repository helper boundary tests for
 * {@link StatsQueryRepository}, {@link HistoryQueryRepository}, {@link AttentionQueryRepository}, {@link AttentionSql},
 * {@link OwnerAuditQueryRepository}, {@link VerificationQueryRepository}, {@link SearchQueryRepository},
 * {@link EntityLookupRepository}, {@link LinkRepository}, {@link IdAllocator}, and {@link GrantStateRepository}.
 */
@DatabaseTest
class StatsHistoryAttentionScopeBoundaryTest {

    private static final Instant T0 = LedgerTestContext.START;

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    private Project seedNamedProject(String id, String code, String title) {
        Project p = Project.open(ProjectId.of(id), ProjectCode.of(code), title);
        return LedgerTestContext.as(AuthorId.OWNER,
                () -> ctx.tx(() -> ctx.bean(ProjectRepository.class).insert(p)));
    }

    private static Set<ProjectId> multiChunkAllowed(Project firstInChunk1, Project secondInChunk2) {
        Set<ProjectId> allowed = new LinkedHashSet<>();
        allowed.add(firstInChunk1.id());
        for (int i = 1; i <= 510; i++) {
            allowed.add(ProjectId.of(String.format("m-%04d", i)));
        }
        allowed.add(secondInChunk2.id());
        return allowed;
    }

    private HistoryEntry insertHistory(HistoryEntity entity, String entityId, String projectId, Instant at) {
        IdAllocator ids = ctx.bean(IdAllocator.class);
        return ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(
                ids.next(Counter.HISTORY), at, Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED,
                entity, entityId, HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                "scope boundary test", null, null, null, new OperationKey(UUID.randomUUID().toString()),
                null, null, null, projectId)));
    }

    @Test
    @DisplayName("StatsQueryRepository covers empty scopes, disallowed single project, milestone count overloads, and multi-chunk allowedProjects")
    void statsQueryCoversEmptyScopesMilestoneOverloadsAndMultiChunkAllowed() {
        Project p1 = seedNamedProject("a-stat-1", "AST1", "Stats One");
        Project p2 = seedNamedProject("z-stat-2", "ZST2", "Stats Two");
        Issue i1 = seed.issue(p1, 1, "stat issue 1", T0);
        Issue i2 = seed.issue(p2, 1, "stat issue 2", T0.plusSeconds(3600));
        Spec s1 = seed.spec(p1, 1, "stat spec 1", T0);
        Spec s2 = seed.spec(p2, 1, "stat spec 2", T0);
        Task t1 = seed.task(p1, 1, "stat task 1");
        Task t2 = seed.task(p2, 1, "stat task 2");
        seed.criterion(p1, p1.code().value() + "-C-1", "m1", "G1");
        seed.criterion(p2, p2.code().value() + "-C-1", "m2", "G2");

        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        String m1Id = milestones.find(p1.id().value(), "m1").orElseThrow().id();
        ctx.tx(() -> {
            milestones.linkItem(p1.id().value(), HistoryEntity.ISSUE, i1.id().value(), m1Id);
            milestones.linkItem(p1.id().value(), HistoryEntity.SPEC, s1.id().value(), m1Id);
            milestones.linkItem(p1.id().value(), HistoryEntity.TASK, t1.id().value(), m1Id);
            return null;
        });

        StatsQueryRepository stats = ctx.bean(StatsQueryRepository.class);

        // 2-arg milestone count overloads
        assertThat(stats.countIssues(p1.id(), m1Id)).isEqualTo(1L);
        assertThat(stats.countSpecs(p1.id(), m1Id)).isEqualTo(1L);
        assertThat(stats.countTasks(p1.id(), m1Id)).isEqualTo(1L);

        // Empty allowedProjects and disallowed single-project short-circuits across all 11 query methods
        for (Set<ProjectId> denied : List.of(Set.<ProjectId>of(), Set.of(p2.id()))) {
            ProjectId target = denied.isEmpty() ? null : p1.id();
            assertThat(stats.issueBreakdown(target, null, denied).byStatus()).isEmpty();
            assertThat(stats.specsByStatus(target, null, denied)).isEmpty();
            assertThat(stats.tasksByState(target, null, denied)).isEmpty();
            assertThat(stats.criteriaByState(target, null, denied)).isEmpty();
            assertThat(stats.issuesCreatedPerDay(target, null, denied)).isEmpty();
            assertThat(stats.specsCreatedPerDay(target, null, denied)).isEmpty();
            assertThat(stats.tasksCreatedPerDay(target, null, denied)).isEmpty();
            assertThat(stats.countIssues(target, null, denied)).isZero();
            assertThat(stats.countSpecs(target, null, denied)).isZero();
            assertThat(stats.countTasks(target, null, denied)).isZero();
            assertThat(stats.countCriteria(target, null, denied)).isZero();
        }

        // Single-project allowed (project != null && allowedProjects.contains(project))
        assertThat(stats.countIssues(p1.id(), null, Set.of(p1.id()))).isEqualTo(1L);

        // Multi-chunk allowedProjects (project == null) across singleCount and perDay
        Set<ProjectId> wideAllowed = multiChunkAllowed(p1, p2);
        assertThat(stats.countIssues(null, null, wideAllowed)).isEqualTo(2L);
        assertThat(stats.countSpecs(null, null, wideAllowed)).isEqualTo(2L);
        assertThat(stats.countTasks(null, null, wideAllowed)).isEqualTo(2L);
        assertThat(stats.countCriteria(null, null, wideAllowed)).isEqualTo(2L);
        assertThat(stats.issuesCreatedPerDay(null, null, wideAllowed).values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(2L);
        assertThat(stats.specsCreatedPerDay(null, null, wideAllowed).values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(2L);
        assertThat(stats.tasksCreatedPerDay(null, null, wideAllowed).values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(2L);
        assertThat(stats.issueBreakdown(null, null, wideAllowed).byStatus().values().stream().mapToLong(Long::longValue).sum())
                .isEqualTo(2L);
        assertThat(i2.id()).isNotNull();
        assertThat(s2.id()).isNotNull();
        assertThat(t2.id()).isNotNull();
    }

    @Test
    @DisplayName("HistoryQueryRepository covers empty scopes, multi-chunk positions sorting/truncation, counts, and unkeyed allowedProjects fallback")
    void historyQueryCoversMultiChunkAndUnkeyedAllowedProjects() {
        Project p1 = seedNamedProject("a-hist-1", "AHS1", "Hist One");
        Project p2 = seedNamedProject("z-hist-2", "ZHS2", "Hist Two");
        Issue i1 = seed.issue(p1, 1, "hist issue 1", T0);
        Issue i2 = seed.issue(p2, 1, "hist issue 2", T0.plusSeconds(10));
        Issue i3 = seed.issue(p2, 2, "hist issue 3", T0.plusSeconds(20));

        insertHistory(HistoryEntity.ISSUE, i1.id().value(), p1.id().value(), T0);
        insertHistory(HistoryEntity.ISSUE, i2.id().value(), p2.id().value(), T0.plusSeconds(10));
        insertHistory(HistoryEntity.ISSUE, i3.id().value(), p2.id().value(), T0.plusSeconds(20));

        HistoryQueryRepository history = ctx.bean(HistoryQueryRepository.class);

        // Empty allowedProjects & disallowed project short-circuits
        HistoryQueryRepository.Filter emptyAllowed = new HistoryQueryRepository.Filter(
                List.of(), null, null, null, null, null, null, null, null, null, Set.of());
        assertThat(history.positions(emptyAllowed, MaxRows.DEFAULT, DateQuery.NONE, null).rows()).isEmpty();
        assertThat(history.count(emptyAllowed, DateQuery.NONE, null)).isZero();

        HistoryQueryRepository.Filter disallowedProject = new HistoryQueryRepository.Filter(
                List.of(), null, null, null, null, p1.id(), null, null, null, null, Set.of(p2.id()));
        assertThat(history.positions(disallowedProject, MaxRows.DEFAULT, DateQuery.NONE, null).rows()).isEmpty();
        assertThat(history.count(disallowedProject, DateQuery.NONE, null)).isZero();

        HistoryQueryRepository.Filter allowedSingle = new HistoryQueryRepository.Filter(
                List.of(), null, null, null, null, p1.id(), null, null, null, null, Set.of(p1.id()));
        assertThat(history.count(allowedSingle, DateQuery.NONE, null)).isEqualTo(1L);

        // Multi-chunk allowedProjects (2 chunks) with keyed rows only
        Set<ProjectId> wideAllowed = multiChunkAllowed(p1, p2);
        HistoryQueryRepository.Filter multiFilter = new HistoryQueryRepository.Filter(
                List.of(), null, null, HistoryEntity.ISSUE, null, null, null, null, null, null, wideAllowed);
        assertThat(history.count(multiFilter, DateQuery.NONE, null)).isEqualTo(3L);

        // Multi-chunk positions: DateQuery.NONE (both truncated merged.size() > limit and non-truncated)
        var pageTruncNone = history.positions(multiFilter, new MaxRows(1), DateQuery.NONE, null);
        assertThat(pageTruncNone.rows()).hasSize(1);
        assertThat(pageTruncNone.truncated()).isTrue();
        var pageFullNone = history.positions(multiFilter, new MaxRows(10), DateQuery.NONE, null);
        assertThat(pageFullNone.rows()).hasSize(3);
        assertThat(pageFullNone.truncated()).isFalse();

        // Multi-chunk positions: DateQuery ASC and DESC
        DateQuery ascOccurred = new DateQuery(DateQuery.Column.OCCURRED, T0.minusSeconds(1), T0.plusSeconds(60),
                DateQuery.Column.OCCURRED, true);
        DateQuery descOccurred = new DateQuery(DateQuery.Column.OCCURRED, T0.minusSeconds(1), T0.plusSeconds(60),
                DateQuery.Column.OCCURRED, false);
        var ascPage = history.positions(multiFilter, new MaxRows(1), ascOccurred, null);
        var descPage = history.positions(multiFilter, new MaxRows(1), descOccurred, null);
        assertThat(ascPage.rows().getFirst().at()).isEqualTo(T0);
        assertThat(descPage.rows().getFirst().at()).isEqualTo(T0.plusSeconds(20));

        // Insert one unkeyed history row (project_id = null) so hasUnkeyedProjectRows() == true and inProjectsFor() runs
        insertHistory(HistoryEntity.ISSUE, i1.id().value(), null, T0.plusSeconds(30));
        assertThat(history.count(multiFilter, DateQuery.NONE, null)).isEqualTo(4L);
    }

    @Test
    @DisplayName("AttentionQueryRepository, AttentionSql, SearchQueryRepository, and VerificationQueryRepository cover scope and multi-chunk edges")
    void attentionSearchAndVerificationCoverScopeAndMultiChunkEdges() {
        Project p1 = seedNamedProject("a-att-1", "AAT1", "Att One");
        Project p2 = seedNamedProject("z-att-2", "ZAT2", "Att Two");
        seed.issue(p1, 1, "needle alpha", T0);
        seed.issue(p1, 2, "needle beta", T0.plusSeconds(1));
        seed.issue(p2, 1, "needle gamma", T0.plusSeconds(2));
        seed.criterion(p1, p1.code().value() + "-C-1", "m1", "needle crit 1");
        seed.criterion(p2, p2.code().value() + "-C-1", "m2", "needle crit 2");
        seed.criterion(p2, p2.code().value() + "-C-2", "m2", "needle crit 3");

        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);
        Set<ProjectId> wideAllowed = multiChunkAllowed(p1, p2);

        // AttentionQueryRepository empty / disallowed scopes for both page() and counts()
        assertThat(attention.page(null, AttentionKind.OPEN_NO_OWNER, null, MaxRows.DEFAULT, null, Set.of()).rows()).isEmpty();
        assertThat(attention.page(p1.id(), AttentionKind.OPEN_NO_OWNER, null, MaxRows.DEFAULT, null, Set.of(p2.id())).rows())
                .isEmpty();

        Set<AttentionKind> subset = Set.of(AttentionKind.OPEN_NO_OWNER);
        Map<AttentionKind, BoundedCount> emptyCounts = attention.counts(null, 5, subset, null, Set.of());
        assertThat(emptyCounts).containsOnly(Map.entry(AttentionKind.OPEN_NO_OWNER, new BoundedCount(0, false)));
        Map<AttentionKind, BoundedCount> deniedCounts = attention.counts(p1.id(), 5, subset, null, Set.of(p2.id()));
        assertThat(deniedCounts).containsOnly(Map.entry(AttentionKind.OPEN_NO_OWNER, new BoundedCount(0, false)));

        // Multi-chunk page() with merged.size() > limit AND merged.size() <= limit
        var attTrunc = attention.page(null, AttentionKind.OPEN_NO_OWNER, null, new MaxRows(1), null, wideAllowed);
        assertThat(attTrunc.rows()).hasSize(1);
        assertThat(attTrunc.truncated()).isTrue();
        var attFull = attention.page(null, AttentionKind.OPEN_NO_OWNER, null, new MaxRows(10), null, wideAllowed);
        assertThat(attFull.rows()).hasSize(3);

        // Multi-chunk counts() hitting both cap exceeded (break) and under cap
        Map<AttentionKind, BoundedCount> capped = attention.counts(null, 1, subset, null, wideAllowed);
        assertThat(capped.get(AttentionKind.OPEN_NO_OWNER)).isEqualTo(new BoundedCount(1, true));
        Map<AttentionKind, BoundedCount> uncapped = attention.counts(null, 10, subset, null, wideAllowed);
        assertThat(uncapped.get(AttentionKind.OPEN_NO_OWNER)).isEqualTo(new BoundedCount(3, false));
        Map<AttentionKind, BoundedCount> singleAllowedCounts = attention.counts(p1.id(), 10, subset, null, Set.of(p1.id()));
        assertThat(singleAllowedCounts.get(AttentionKind.OPEN_NO_OWNER)).isEqualTo(new BoundedCount(2, false));

        // AttentionSql boolean convenience overloads (both true and false)
        SqlBuilder sqlBuilder = ctx.bean(SqlBuilder.class);
        assertThat(AttentionSql.branch(AttentionKind.OPEN_NO_OWNER, true, false, false)).contains("project_id = :project");
        assertThat(AttentionSql.branch(AttentionKind.OPEN_NO_OWNER, false, false, false)).doesNotContain(":project");
        assertThat(AttentionSql.idsBranch(AttentionKind.OPEN_NO_OWNER, true, false)).contains("project_id = :project");
        assertThat(AttentionSql.idsBranch(AttentionKind.OPEN_NO_OWNER, false, false)).doesNotContain(":project");
        assertThat(AttentionSql.countLimited(sqlBuilder, AttentionKind.OPEN_NO_OWNER, true, false)).contains("project_id = :project");
        assertThat(AttentionSql.countLimited(sqlBuilder, AttentionKind.OPEN_NO_OWNER, false, false)).doesNotContain(":project");

        // SearchQueryRepository empty/disallowed scopes + multi-chunk timed and criteria merged.size() > limit
        SearchQueryRepository search = ctx.bean(SearchQueryRepository.class);
        assertThat(search.page(new SearchQueryRepository.Filter(null, Set.of(SearchQueryRepository.Kind.ISSUE),
                List.of("needle"), KeywordMatch.ALL, Set.of(), null, null, Set.of()), MaxRows.DEFAULT, null).rows()).isEmpty();
        assertThat(search.page(new SearchQueryRepository.Filter(p1.id(), Set.of(SearchQueryRepository.Kind.ISSUE),
                List.of("needle"), KeywordMatch.ALL, Set.of(), null, null, Set.of(p2.id())), MaxRows.DEFAULT, null).rows())
                .isEmpty();

        var timedMulti = search.page(new SearchQueryRepository.Filter(null, Set.of(SearchQueryRepository.Kind.ISSUE),
                List.of("needle"), KeywordMatch.ALL, Set.of(), null, null, wideAllowed), new MaxRows(1), null);
        assertThat(timedMulti.rows()).hasSize(1);
        assertThat(timedMulti.truncated()).isTrue();

        var critMulti = search.page(new SearchQueryRepository.Filter(null, Set.of(SearchQueryRepository.Kind.CRITERION),
                List.of("needle"), KeywordMatch.ALL, Set.of(), null, null, wideAllowed), new MaxRows(1), null);
        assertThat(critMulti.rows()).hasSize(1);
        assertThat(critMulti.truncated()).isTrue();

        // VerificationQueryRepository empty/disallowed scopes
        VerificationQueryRepository verQuery = ctx.bean(VerificationQueryRepository.class);
        VerificationQueryRepository.Filter verEmpty = new VerificationQueryRepository.Filter(
                null, null, null, null, null, null, null, false, Set.of());
        assertThat(verQuery.page(verEmpty, MaxRows.DEFAULT, null).rows()).isEmpty();
        assertThat(verQuery.counts(verEmpty)).isEqualTo(new VerificationQueryRepository.Counts(0, 0, 0, 0));

        VerificationQueryRepository.Filter verDenied = new VerificationQueryRepository.Filter(
                p1.id().value(), null, null, null, null, null, null, false, Set.of(p2.id().value()));
        assertThat(verQuery.page(verDenied, MaxRows.DEFAULT, null).rows()).isEmpty();
        assertThat(verQuery.counts(verDenied)).isEqualTo(new VerificationQueryRepository.Counts(0, 0, 0, 0));
    }

    @Test
    @DisplayName("OwnerAuditQueryRepository, LinkRepository, IdAllocator, EntityLookupRepository, and GrantStateRepository cover remaining edges")
    void miscDatabaseRepositoriesCoverRemainingBranches() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "link rule issue", T0);

        // OwnerAuditQueryRepository: null/empty actions, limit <= 0, and keyset afterId pagination
        IdAllocator ids = ctx.bean(IdAllocator.class);
        OwnerAuditRepository auditRepo = ctx.bean(OwnerAuditRepository.class);
        OwnerAuditEntry first = ctx.tx(() -> auditRepo.insert(new OwnerAuditEntry(
                ids.next(Counter.OWNER_AUDIT), T0, "token:owner", OwnerAction.PROJECT_ADDED, project.id().value(), "one")));
        OwnerAuditEntry second = ctx.tx(() -> auditRepo.insert(new OwnerAuditEntry(
                ids.next(Counter.OWNER_AUDIT), T0.plusSeconds(1), "token:owner", OwnerAction.PROJECT_ADDED,
                project.id().value(), "two")));

        OwnerAuditQueryRepository auditQuery = ctx.bean(OwnerAuditQueryRepository.class);
        assertThat(auditQuery.pageByActions(null, null, 10)).isEmpty();
        assertThat(auditQuery.pageByActions(List.of(), null, 10)).isEmpty();
        assertThat(auditQuery.pageByActions(List.of(OwnerAction.PROJECT_ADDED), null, 0)).isEmpty();

        List<OwnerAuditEntry> page1 = auditQuery.pageByActions(List.of(OwnerAction.PROJECT_ADDED), null, 1);
        assertThat(page1).singleElement().extracting(OwnerAuditEntry::id).isEqualTo(second.id());
        List<OwnerAuditEntry> page2 = auditQuery.pageByActions(List.of(OwnerAction.PROJECT_ADDED), second.id(), 5);
        assertThat(page2).extracting(OwnerAuditEntry::id).contains(first.id()).doesNotContain(second.id());

        // LinkRepository issue_rule_link add (true/false), issuesOfRule, remove (true/false)
        WorkRuleMutationRepository workRuleMut = ctx.bean(WorkRuleMutationRepository.class);
        LinkRepository links = ctx.bean(LinkRepository.class);
        WorkRuleId ruleId = WorkRuleId.of("CORE-R-0001");
        ctx.tx(() -> {
            workRuleMut.insertNamespace("CORE", org.veridger.domain.workrule.WorkRuleSetKind.SHARED);
            workRuleMut.insertSet("CORE", org.veridger.domain.workrule.WorkRuleSetKind.SHARED, null, "Core Rules", false);
            workRuleMut.insertRule(ruleId.value(), "CORE", 1L, org.veridger.domain.workrule.WorkRuleSetState.ACTIVE);
            return null;
        });
        IssueRuleLink link = new IssueRuleLink(issue.id(), ruleId, Seed.ALICE);
        assertThat(ctx.tx(() -> links.add(link))).isTrue();
        assertThat(ctx.tx(() -> links.add(link))).isFalse();
        assertThat(links.issuesOfRule(ruleId)).containsExactly(issue.id().value());
        assertThat(ctx.tx(() -> links.remove(issue.id(), ruleId))).isTrue();
        assertThat(ctx.tx(() -> links.remove(issue.id(), ruleId))).isFalse();

        // IdAllocator.nextTestCaseNos validation & missing project
        assertThatThrownBy(() -> ids.nextTestCaseNos(project.code(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ctx.tx(() -> ids.nextTestCaseNos(ProjectCode.of("NOPE99"), 1)))
                .isInstanceOf(LookupException.class)
                .extracting(ex -> ((LookupException) ex).code())
                .isEqualTo(LookupCode.NOT_FOUND);

        // EntityLookupRepository convenience record constructors
        EntityLookupRepository.TaskSummaryRow tsr = new EntityLookupRepository.TaskSummaryRow("T-1", "PLANNED", null);
        assertThat(tsr.projectId()).isNull();
        EntityLookupRepository.TargetSummaryRow tgt = new EntityLookupRepository.TargetSummaryRow(
                HistoryEntity.ISSUE, "I-1", "Title", "OPEN");
        assertThat(tgt.projectId()).isNull();

        // GrantStateRepository.liveReadProjectIds enforces exact Java case comparison on author_id
        JdbcClient mockJdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<Object> querySpec = mock();
        java.sql.ResultSet rsMatch = mock(java.sql.ResultSet.class);
        java.sql.ResultSet rsWrongCase = mock(java.sql.ResultSet.class);
        try {
            when(rsMatch.getString("author_id")).thenReturn("claude:case-exact");
            when(rsMatch.getString("project_id")).thenReturn("P1");
            when(rsWrongCase.getString("author_id")).thenReturn("claude:CASE-EXACT");
            when(rsWrongCase.getString("project_id")).thenReturn("P2");
        } catch (java.sql.SQLException impossible) {
            throw new AssertionError(impossible);
        }
        when(mockJdbc.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.query(org.mockito.ArgumentMatchers.<RowMapper<Object>>any())).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(0);
            List<Object> rows = List.of(mapper.mapRow(rsMatch, 0), mapper.mapRow(rsWrongCase, 1));
            when(querySpec.list()).thenReturn(rows);
            return querySpec;
        });
        GrantStateRepository mockGrants = new GrantStateRepository(mockJdbc);
        assertThat(mockGrants.liveReadProjectIds(AuthorId.of("claude:case-exact"), T0))
                .containsExactly(ProjectId.of("P1"));
    }
}
