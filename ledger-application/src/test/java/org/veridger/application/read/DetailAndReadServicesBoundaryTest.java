// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.SpecCases;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.write.VerificationGate;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.StatsQueryRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.database.repository.AdrRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.Spec;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Unit boundary tests for read services ({@link DetailService}, {@link VerificationReadService},
 * {@link CatalogService}, {@link StatsService}, {@link AdrReadService}, and {@link VerifiedDetailService}) focusing on
 * project-scoped read filtering and convenience overloads.
 */
@VeridgerKind("UNIT")
class DetailAndReadServicesBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final ProjectId P1 = ProjectId.of("P1");
    private static final ProjectId P2 = ProjectId.of("P2");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0887")
    @Test
    @DisplayName("DetailService masks cross-project mergedInto, relations, child specs, criterion links, task summaries, and merge chains")
    void detailServiceFiltersCrossProjectReferences() {
        IssueRepository issues = mock(IssueRepository.class);
        SpecRepository specs = mock(SpecRepository.class);
        TaskRepository tasks = mock(TaskRepository.class);
        CriterionRepository criteria = mock(CriterionRepository.class);
        DeliverableRepository deliverables = mock(DeliverableRepository.class);
        IssueCaseRepository cases = mock(IssueCaseRepository.class);
        LinkRepository links = mock(LinkRepository.class);
        MergeChainRepository mergeChain = mock(MergeChainRepository.class);
        HistoryQueryRepository historyQueries = mock(HistoryQueryRepository.class);
        EntityLookupRepository entityLookup = mock(EntityLookupRepository.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        CriterionVersionArchiveRepository versionArchive = mock(CriterionVersionArchiveRepository.class);

        DetailService service = new DetailService(issues, specs, tasks, criteria, deliverables, cases, links,
                mergeChain, historyQueries, entityLookup, milestones, versionArchive, mock(SpecCases.class));

        // 1. Issue with mergedInto in disallowed project P2, relations in both directions (one allowed, one disallowed),
        //    task summary with null projectId + disallowed projectId, empty specs map, and merge chain with disallowed & missing issues
        IssueId i1 = IssueId.of("P1-I-0001");
        IssueId i2Allowed = IssueId.of("P1-I-0002");
        IssueId i3Hidden = IssueId.of("P2-I-0003");
        IssueId i4Ghost = IssueId.of("P2-I-0004");
        Issue mergedRow = new Issue(i1, P1, "Merged issue", CodeValue.of("BUG"), CodeValue.of("HIGH"),
                IssueStatus.MERGED, i3Hidden, "sym", null, null, 0, 1L, T0, T0, AuthorId.OWNER);
        Issue hiddenMergedIn = new Issue(i3Hidden, P2, "Hidden", CodeValue.of("BUG"), CodeValue.of("HIGH"),
                IssueStatus.OPEN, null, "hidden sym", null, null, 0, 1L, T0, T0, AuthorId.OWNER);

        when(issues.findByIdIn(List.of(i1))).thenReturn(List.of(mergedRow));
        when(issues.findByIdIn(List.of(i3Hidden, i4Ghost))).thenReturn(List.of(hiddenMergedIn));
        when(deliverables.findByTargetEntityAndTargetIdInOrderById(any(), any())).thenReturn(List.of());
        when(links.tasksOfIssues(List.of(i1.value())))
                .thenReturn(Map.of(i1.value(), List.of("P1-T-1", "P2-T-2", "NULLPROJ-T-3")));
        when(links.specsOfIssues(List.of(i1.value()))).thenReturn(Map.of(i1.value(), List.of()));
        when(links.criteriaOfIssues(List.of(i1.value()))).thenReturn(Map.of(i1.value(), List.of("P1-C-1", "P2-C-2")));
        when(links.relationsOfIssues(List.of(i1.value()))).thenReturn(Map.of(i1.value(), List.of(
                IssueRelation.between(i1, i2Allowed, CodeValue.of("RELATES"), CodeDirection.GIVEN, AuthorId.OWNER),
                IssueRelation.between(i3Hidden, i1, CodeValue.of("RELATES"), CodeDirection.GIVEN, AuthorId.OWNER))));
        when(entityLookup.issues(any())).thenReturn(List.of(
                new EntityLookupRepository.Found(i2Allowed.value(), P1.value(), "OPEN", 1L, null),
                new EntityLookupRepository.Found(i3Hidden.value(), P2.value(), "OPEN", 1L, null)));
        when(entityLookup.criteria(any())).thenReturn(List.of(
                new EntityLookupRepository.Found("P1-C-1", P1.value(), "UNKNOWN", 1L, null),
                new EntityLookupRepository.Found("P2-C-2", P2.value(), "UNKNOWN", 1L, null)));
        when(entityLookup.taskSummaries(any())).thenReturn(List.of(
                new EntityLookupRepository.TaskSummaryRow("P1-T-1", "PLANNED", null, P1.value()),
                new EntityLookupRepository.TaskSummaryRow("NULLPROJ-T-3", "PLANNED", null, null),
                new EntityLookupRepository.TaskSummaryRow("P2-T-2", "PLANNED", null, P2.value())));
        when(mergeChain.mergedIntoEach(List.of(i1))).thenReturn(Map.of(i1, Set.of(i3Hidden, i4Ghost)));
        when(cases.findByIssueIdInOrderById(any())).thenReturn(List.of());
        when(historyQueries.caseAttachments(any())).thenReturn(Map.of());
        when(historyQueries.newestSummariesOfEntity(any(), any(), eq(false), anyInt())).thenReturn(List.of());
        when(milestones.refsForItems(any(), any(), any())).thenReturn(Map.of());

        DetailService.IssueDetail issueDetail = service.issue(i1.value(), Set.of(P1));
        assertThat(issueDetail.mergedInto()).isNull();
        assertThat(issueDetail.relations()).extracting(DetailService.RelationView::other).containsExactly(i2Allowed.value());
        assertThat(issueDetail.tasks()).extracting(DetailService.TaskRef::task).containsExactly("P1-T-1");
        assertThat(issueDetail.criteria()).containsExactly("P1-C-1");
        assertThat(issueDetail.cases()).isEmpty();

        // Also check mergedInto preserved when allowedProjects includes P2
        DetailService.IssueDetail fullIssue = service.issue(i1.value(), Set.of(P1, P2));
        assertThat(fullIssue.mergedInto()).isEqualTo(i3Hidden.value());

        // 2. Spec with child specs in P1 (allowed) and P2 (filtered out)
        SpecId s1 = SpecId.of("P1-S-1");
        SpecId sChildOk = SpecId.of("P1-S-2");
        SpecId sChildHidden = SpecId.of("P2-S-3");
        Spec parentSpec = new Spec(s1, P1, null, "Parent", null, null, SpecStatus.DRAFT, null, null, null, null,
                1L, T0, T0, AuthorId.OWNER, null);
        Spec childOk = new Spec(sChildOk, P1, s1, "Child OK", null, null, SpecStatus.DRAFT, null, null, null, null,
                1L, T0, T0, AuthorId.OWNER, null);
        Spec childHidden = new Spec(sChildHidden, P2, s1, "Child Hidden", null, null, SpecStatus.DRAFT, null, null, null,
                null, 1L, T0, T0, AuthorId.OWNER, null);
        when(specs.findByIdIn(List.of(s1))).thenReturn(List.of(parentSpec));
        when(specs.findByParentIdIn(List.of(s1))).thenReturn(List.of(childOk, childHidden));
        when(historyQueries.transitionsOfEntities(eq(HistoryEntity.SPEC), any())).thenReturn(Map.of());
        when(links.tasksOfSpecs(any())).thenReturn(Map.of());
        when(links.issuesOfSpecs(any())).thenReturn(Map.of());
        when(links.criteriaOfSpecs(any())).thenReturn(Map.of());

        DetailService.SpecDetail specDetail = service.spec(s1.value(), Set.of(P1));
        assertThat(specDetail.childSpecs()).containsExactly(sChildOk.value());

        // 3. Criterion with issue, spec, and task links across allowed (P1) and disallowed (P2) projects
        CriterionId c1 = CriterionId.of("P1-C-1");
        Criterion critRow = new Criterion(c1, P1, "m-1", "G1", "C1", "Must pass", CriterionState.ACTIVE, 1L,
                AuthorId.OWNER, null);
        when(criteria.findByIdIn(List.of(c1))).thenReturn(List.of(critRow));
        when(links.linksOfCriteria(List.of(c1.value()))).thenReturn(Map.of(c1.value(), List.of(
                CriterionLink.toIssue(c1, i2Allowed, AuthorId.OWNER),
                CriterionLink.toIssue(c1, i3Hidden, AuthorId.OWNER),
                CriterionLink.toSpec(c1, sChildOk, AuthorId.OWNER),
                CriterionLink.toSpec(c1, sChildHidden, AuthorId.OWNER),
                CriterionLink.toTask(c1, TaskId.of("P1-T-1"), AuthorId.OWNER),
                CriterionLink.toTask(c1, TaskId.of("P2-T-2"), AuthorId.OWNER))));
        when(entityLookup.specs(any())).thenReturn(List.of(
                new EntityLookupRepository.Found(sChildOk.value(), P1.value(), "DRAFT", 1L, null),
                new EntityLookupRepository.Found(sChildHidden.value(), P2.value(), "DRAFT", 1L, null)));
        when(entityLookup.tasks(any())).thenReturn(List.of(
                new EntityLookupRepository.Found("P1-T-1", P1.value(), "PLANNED", 1L, null),
                new EntityLookupRepository.Found("P2-T-2", P2.value(), "PLANNED", 1L, null)));
        when(historyQueries.firstCreationsAt(eq(HistoryEntity.CRITERION), any())).thenReturn(Map.of(c1.value(), T0));
        when(versionArchive.archivedOf(any())).thenReturn(Map.of());
        when(milestones.names(any())).thenReturn(Map.of("m-1", "v1"));

        DetailService.CriterionDetail critDetail = service.criterion(c1.value(), Set.of(P1));
        assertThat(critDetail.issues()).containsExactly(i2Allowed.value());
        assertThat(critDetail.specs()).containsExactly(sChildOk.value());
        assertThat(critDetail.tasks()).containsExactly("P1-T-1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0888")
    @Test
    @DisplayName("VerificationReadService convenience constructors and allowedProjects target filtering")
    void verificationReadServiceConstructorsAndTargetFiltering() {
        // Convenience constructors & null ruleChecks normalization
        VerificationReadService.ForTarget ftNull = new VerificationReadService.ForTarget(
                true, true, "PASSED", null, List.of(), 0L, List.of(), null);
        assertThat(ftNull.ruleChecks()).isEmpty();
        VerificationReadService.ForTarget ft7 = new VerificationReadService.ForTarget(
                false, false, "NONE", null, List.of(), 0L, List.of());
        assertThat(ft7.ruleChecks()).isEmpty();

        VerificationReadService.ItemView item6 = new VerificationReadService.ItemView(
                1, "what", "how", "exp", "act", "PASS");
        assertThat(item6.ruleId()).isNull();
        assertThat(item6.ruleVerNo()).isNull();

        VerificationReadService.Detail detNull = new VerificationReadService.Detail(
                "V-1", "P1", "PASS", "m", "e", T0, T0, "claude:s1", List.of(), List.of(), List.of(), null, 1L, null);
        assertThat(detNull.ruleChecks()).isEmpty();
        VerificationReadService.Detail det13 = new VerificationReadService.Detail(
                "V-1", "P1", "PASS", "m", "e", T0, T0, "claude:s1", List.of(), List.of(), List.of(), null, 1L);
        assertThat(det13.ruleChecks()).isEmpty();

        // list(query, allowedProjects) filters disallowed waiver target and handles null/missing target hydration
        VerificationRepository verifications = mock(VerificationRepository.class);
        VerificationQueryRepository queries = mock(VerificationQueryRepository.class);
        VerificationGate gate = mock(VerificationGate.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        Cursors cursors = mock(Cursors.class);
        WorkRuleReadService workRules = mock(WorkRuleReadService.class);

        when(cursors.maxRows(any())).thenReturn(MaxRows.DEFAULT);
        VerificationQueryRepository.Row waiverDisallowed = new VerificationQueryRepository.Row(
                true, T0, null, 11L, P1.value(), null, false, "claude:s1", null, 0, 0, 0, 0, 0,
                DeliverableTarget.ISSUE, "P2-I-9", "RESOLVED", "waived");
        VerificationQueryRepository.Row verRow = new VerificationQueryRepository.Row(
                false, T0.plusSeconds(1), "V-10", 0L, P1.value(), VerificationVerdict.PASS, false, "claude:s1", T0,
                1, 1, 0, 0, 0, null, null, null, null);
        when(queries.page(any(), any(), any())).thenReturn(new KeysetPage<>(List.of(verRow, waiverDisallowed), false));
        when(queries.counts(any())).thenReturn(new VerificationQueryRepository.Counts(1, 0, 0, 1));
        when(verifications.targetsOf(List.of("V-10"))).thenReturn(Map.of("V-10", List.of(
                new VerificationRepository.Target(DeliverableTarget.ISSUE, "P1-I-1"),
                new VerificationRepository.Target(DeliverableTarget.SPEC, "GHOST-S-1"),
                new VerificationRepository.Target(DeliverableTarget.TASK, "NULLPROJ-T-1"),
                new VerificationRepository.Target(DeliverableTarget.ISSUE, "P2-I-9"))));
        when(lookup.targetSummaries(any(), any(), any())).thenReturn(List.of(
                new EntityLookupRepository.TargetSummaryRow(HistoryEntity.ISSUE, "P1-I-1", "Ok", "OPEN", P1.value()),
                new EntityLookupRepository.TargetSummaryRow(HistoryEntity.TASK, "NULLPROJ-T-1", "NullProj", "PLANNED"),
                new EntityLookupRepository.TargetSummaryRow(HistoryEntity.ISSUE, "P2-I-9", "Other", "OPEN", P2.value())));

        VerificationReadService service = new VerificationReadService(
                verifications, queries, gate, lookup, projects, cursors, workRules);
        VerificationReadService.ListPage listed = service.list(
                new VerificationReadService.Query(null, null, null, null, null, null, null, null, null, false),
                Set.of(P1));

        assertThat(listed.rows()).hasSize(2);
        // Verification row fails closed when allowedProjects != null: retains only P1-I-1, dropping GHOST-S-1, NULLPROJ-T-1, and P2-I-9
        assertThat(listed.rows().getFirst().targets()).extracting(VerificationReadService.TargetView::id)
                .containsExactly("P1-I-1");
        // Waiver row with disallowed P2 target yields empty targets list
        assertThat(listed.rows().get(1).targets()).isEmpty();

        // Unrestricted (admin console, allowedProjects == null) keeps all targets including missing GHOST-S-1
        VerificationReadService.ListPage unrestricted = service.list(
                new VerificationReadService.Query(null, null, null, null, null, null, null, null, null, false));
        assertThat(unrestricted.rows().getFirst().targets()).extracting(VerificationReadService.TargetView::id)
                .containsExactly("P1-I-1", "GHOST-S-1", "NULLPROJ-T-1", "P2-I-9");
        assertThat(unrestricted.rows().getFirst().targets().get(1).found()).isFalse();

        // a filter that holds a control character is refused; it is not a filter left out
        assertThatThrownBy(() -> service.list(
                new VerificationReadService.Query("\t", null, null, null, null, null, null, null, null, false)))
                .satisfies(refusal("project", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
        assertThatThrownBy(() -> service.list(
                new VerificationReadService.Query(null, "\t", null, null, null, null, null, null, null, false)))
                .satisfies(refusal("target_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));

        // VerificationReadService damaged cursors preserve NumberFormatException cause and reject out-of-range timestamps
        when(cursors.decode(eq("c-nfe"), any(), any()))
                .thenReturn(Optional.of(new Cursors.Position("9999999999999999999V", "V-1")));
        assertThatThrownBy(() -> service.list(
                new VerificationReadService.Query(null, null, null, null, null, null, null, null, "c-nfe", false)))
                .isInstanceOf(org.veridger.domain.error.ValidationException.class)
                .hasCauseInstanceOf(NumberFormatException.class);

        when(cursors.decode(eq("c-range"), any(), any()))
                .thenReturn(Optional.of(new Cursors.Position("9223372036854775807V", "V-1")));
        assertThatThrownBy(() -> service.list(
                new VerificationReadService.Query(null, null, null, null, null, null, null, null, "c-range", false)))
                .satisfies(refusal("cursor", ValidationReason.CURSOR_DAMAGED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0889")
    @Test
    @DisplayName("CatalogService, StatsService, AdrReadService, and VerifiedDetailService cover remaining overloads and scope filters")
    void catalogStatsAdrAndVerifiedDetailBoundaries() {
        // CatalogService
        CatalogService.ProjectView pvNull = new CatalogService.ProjectView(
                "P1", "P1", "T", "D", true, 1L, true, null, false, false);
        assertThat(pvNull.attributes()).isEmpty();
        CatalogService.CodeView cvNull = new CatalogService.CodeView(
                "ISSUE_CATEGORY", "BUG", "버그", "Bug", null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, null);
        assertThat(cvNull.attributes()).isEmpty();

        ProjectRepository projects = mock(ProjectRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        Cursors cursors = mock(Cursors.class);
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        VerificationRepository verifications = mock(VerificationRepository.class);
        ProjectAttrRepository attrs = mock(ProjectAttrRepository.class);
        WorkRuleReadRepository workRules = mock(WorkRuleReadRepository.class);
        ProjectAttrDef def = ProjectAttrDef.of("note", "메모", "Note", AttributeFormat.TEXT, null,
                false, false, false, false, 1, null, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER, T0);
        when(attrs.definitions()).thenReturn(List.of(def));
        when(cursors.maxRows(any())).thenReturn(MaxRows.DEFAULT);
        when(projects.findAllByOrderByCode()).thenReturn(List.of());
        when(verifications.projectsWithoutVerification()).thenReturn(Set.of());
        when(attrs.allValues()).thenReturn(Map.of());
        when(workRules.findAllHeads()).thenReturn(Map.of());

        CatalogService catalog = new CatalogService(projects, codes, cursors, milestones, verifications, attrs, workRules,
                mock(DefaultProjectRepository.class));
        assertThat(catalog.attributeDefinitions()).containsExactly(def);
        assertThat(catalog.projectCatalog(new CatalogService.ProjectsQuery(null, null), false, false, true).definitions())
                .containsExactly(def);
        assertThat(catalog.projectCatalog(new CatalogService.ProjectsQuery(null, null), false, false, false).definitions())
                .isNull();

        // StatsService allowedProjects day-counts branch
        StatsQueryRepository statsQueries = mock(StatsQueryRepository.class);
        when(codes.catalog(CodeGroup.ISSUE_SEVERITY)).thenReturn(new CodeCatalog(CodeGroup.ISSUE_SEVERITY, List.of()));
        when(statsQueries.issueBreakdown(null, null, Set.of(P1)))
                .thenReturn(new StatsQueryRepository.IssueBreakdown(Map.of(), Map.of()));
        when(statsQueries.specsByStatus(null, null, Set.of(P1))).thenReturn(Map.of());
        when(statsQueries.tasksByState(null, null, Set.of(P1))).thenReturn(Map.of());
        when(statsQueries.criteriaByState(null, null, Set.of(P1))).thenReturn(Map.of());
        when(statsQueries.issuesCreatedPerDay(null, null, Set.of(P1))).thenReturn(Map.of(LocalDate.of(2026, 12, 13), 2L));
        when(statsQueries.specsCreatedPerDay(null, null, Set.of(P1))).thenReturn(Map.of());
        when(statsQueries.tasksCreatedPerDay(null, null, Set.of(P1))).thenReturn(Map.of());

        when(codes.catalog(CodeGroup.PROJECT_KIND)).thenReturn(new CodeCatalog(CodeGroup.PROJECT_KIND, List.of()));
        Map<@Nullable String, Long> withoutKind = new java.util.LinkedHashMap<>();
        withoutKind.put(null, 1L); // the repository counts the projects without a main kind under the null key
        when(attrs.countByMainCode(ProjectAttrDef.KIND, Set.of(P1))).thenReturn(withoutKind);
        StatsService statsService = new StatsService(statsQueries, codes, milestones, attrs);
        StatsService.Stats stats = statsService.stats(new StatsService.StatsQuery(null, "day"), Set.of(P1));
        assertThat(stats.projectsByKind()).containsExactly(Map.entry(StatsService.UNSPECIFIED_KIND, 1L));
        assertThat(stats.createdPerDay()).singleElement().satisfies(d -> assertThat(d.issues()).isEqualTo(2L));

        // AdrReadService filters cross-project supersededBy and successor in chain
        AdrRepository adrs = mock(AdrRepository.class);
        HistoryQueryRepository hist = mock(HistoryQueryRepository.class);
        AdrId adrCur = AdrId.of("P1-ADR-0002");
        AdrId adrOldHidden = AdrId.of("P2-ADR-0001");
        AdrId adrNextHidden = AdrId.of("P2-ADR-0003");
        Adr currentAdr = new Adr(adrCur, P1, "Current", AdrStatus.SUPERSEDED, "ctx", "dec", null, null,
                T0, adrNextHidden, null, null, 1L, T0, T0, "claude:s1");
        Adr oldHiddenAdr = new Adr(adrOldHidden, P2, "Old Hidden", AdrStatus.SUPERSEDED, "ctx", "dec", null, null,
                T0, adrCur, null, null, 1L, T0, T0, "claude:s1");
        Adr nextHiddenAdr = new Adr(adrNextHidden, P2, "Next Hidden", AdrStatus.ACCEPTED, "ctx", "dec", null, null,
                T0, null, null, null, 1L, T0, T0, "claude:s1");
        when(adrs.findById(adrCur)).thenReturn(Optional.of(currentAdr));
        when(adrs.findById(adrNextHidden)).thenReturn(Optional.of(nextHiddenAdr));
        when(adrs.supersededBy(adrCur)).thenReturn(List.of(oldHiddenAdr));
        when(adrs.links(adrCur)).thenReturn(List.of());
        when(milestones.refsForItems(eq(P1.value()), eq(HistoryEntity.ADR), any())).thenReturn(Map.of());
        when(hist.newestSummariesOfEntity(eq(HistoryEntity.ADR), any(), eq(false), anyInt())).thenReturn(List.of());

        AdrReadService adrService = new AdrReadService(adrs, milestones, hist, cursors);
        AdrReadService.AdrDetail adrDetail = adrService.detail(adrCur.value(), Set.of(P1));
        assertThat(adrDetail.supersedes()).isEmpty();
        assertThat(adrDetail.chain().entries()).extracting(AdrReadService.ChainEntry::id)
                .containsExactly(adrCur.value());

        // VerifiedDetailService 1-arg overloads delegate to 2-arg overloads with null allowedProjects
        DetailService mockDetails = mock(DetailService.class);
        VerificationReadService mockVer = mock(VerificationReadService.class);
        DetailService.IssueDetail stubIssue = new DetailService.IssueDetail(
                "P1-I-1", "P1", "T", "BUG", "HIGH", "OPEN", null, "", "", null, 1L, T0, "u", null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), T0);
        DetailService.SpecDetail stubSpec = new DetailService.SpecDetail(
                "P1-S-1", "P1", null, "T", "", "", null, "DRAFT", null, null, null, 1L, T0, T0, "u", null, null,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        DetailService.TaskDetail stubTask = new DetailService.TaskDetail(
                "P1-T-1", "P1", "T", "", "", null, null, "PLANNED", null, 1L, T0, T0, "u", null,
                List.of(), List.of(), List.of(), List.of(), List.of());
        when(mockDetails.issue("P1-I-1", null)).thenReturn(stubIssue);
        when(mockDetails.spec("P1-S-1", null)).thenReturn(stubSpec);
        when(mockDetails.task("P1-T-1", null)).thenReturn(stubTask);
        VerificationReadService.ForTarget stubVer = new VerificationReadService.ForTarget(
                false, false, "NONE", null, List.of(), 0L, List.of());
        when(mockVer.forTarget(any(), any(), eq("P1"), eq(VerifiedDetailService.RECENT))).thenReturn(stubVer);

        VerifiedDetailService verifiedDetails = new VerifiedDetailService(mockDetails, mockVer,
                mock(TestScopeDropRepository.class));
        assertThat(verifiedDetails.issue("P1-I-1").detail()).isEqualTo(stubIssue);
        assertThat(verifiedDetails.spec("P1-S-1").detail()).isEqualTo(stubSpec);
        assertThat(verifiedDetails.task("P1-T-1").detail()).isEqualTo(stubTask);
    }
}
