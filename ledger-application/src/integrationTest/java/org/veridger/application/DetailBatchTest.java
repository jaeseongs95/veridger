// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.CaseView;
import org.veridger.application.read.DetailService.CriterionDetail;
import org.veridger.application.read.DetailService.Details;
import org.veridger.application.read.DetailService.IssueDetail;
import org.veridger.application.read.DetailService.MilestoneRef;
import org.veridger.application.read.DetailService.RelationView;
import org.veridger.application.read.DetailService.SpecDetail;
import org.veridger.application.read.DetailService.TaskDetail;
import org.veridger.application.read.GetService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.SpecCases;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.RelationEnd;
import org.veridger.domain.value.ImportedActorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/**
 * The details of several ids are read by kind, one statement for each kind of row. The result is the one that the detail of
 * each id alone gives: input order, repeated ids, the id that is not found, the last change that skips imports, the cases of
 * a merge chain in their order.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DetailBatchTest {

    private static final String MILESTONE_ACTOR_SCOPES = "milestone_create";

    private static List<GetService.Item> items(Scenario s, String... ids) {
        return s.bean(GetService.class).get(List.of(ids)).items();
    }

    private static void link(Scenario s, String kind, String a, String b) {
        s.bean(LinkService.class).link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), kind, a, b, Scenario.REASON, null));
    }

    private static void observe(Scenario s, String issue, String observation, @Nullable String observedAt) {
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(), issue,
                observation, Scenario.REASON, null, null, observedAt));
    }

    private static void milestone(Scenario s, String actor, String name, BatchOpInput.MilestoneItems items) {
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(
                s.projectId(), name, Scenario.REASON, true, null, items, null)));
    }

    private static SaveResult childSpec(Scenario s, String parent) {
        var fields = s.specFields("sp2");
        fields.put("parent_id", parent);
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8215")
    @Test
    @DisplayName("the details of three issues, two specs, two tasks and two criteria in one call give each id its own links, relations, deliverables, cases, versions and children, as the detail of the id alone does")
    void everyIdGetsItsOwnRows(Scenario s) {
        SaveResult i1 = s.newIssue("one");
        SaveResult i2 = s.newIssue("two");
        SaveResult i3 = s.newIssue("three");
        SaveResult t1 = s.newTask("t1");
        SaveResult t2 = s.newTask("t2");
        SaveResult sp1 = s.newSpec("sp1");
        SaveResult sp2 = childSpec(s, sp1.id());
        SaveResult c1 = s.newCriterion("1", "m", "c1");
        SaveResult c2 = s.newCriterion("2", "m", "c2");
        link(s, "issue_task", i1.id(), t1.id());
        link(s, "issue_task", i1.id(), t2.id());
        link(s, "issue_task", i2.id(), t1.id());
        link(s, "issue_spec", i1.id(), sp1.id());
        link(s, "issue_spec", i3.id(), sp1.id());
        link(s, "issue_spec", i2.id(), sp2.id());
        link(s, "spec_task", sp1.id(), t1.id());
        link(s, "spec_task", sp2.id(), t2.id());
        link(s, "criterion_issue", c1.id(), i1.id());
        link(s, "criterion_issue", c1.id(), i2.id());
        link(s, "criterion_issue", c2.id(), i2.id());
        link(s, "criterion_spec", c1.id(), sp1.id());
        link(s, "criterion_task", c2.id(), t1.id());
        link(s, "blocks", i1.id(), i2.id());
        link(s, "blocks", i2.id(), i3.id());
        observe(s, i1.id(), "on one", "2026-11-05T09:00:00Z");
        observe(s, i2.id(), "on two", "2026-11-05T09:30:00Z");
        String actor = s.actorWith(MILESTONE_ACTOR_SCOPES, "issue_update", "spec_update", "task_update");
        milestone(s, actor, "1.0.0", new BatchOpInput.MilestoneItems(List.of(i1.id()), List.of(sp1.id()),
                List.of(t1.id())));
        milestone(s, actor, "2.0.0", new BatchOpInput.MilestoneItems(List.of(i1.id()), null, List.of(t2.id())));
        s.deliver(Scenario.AUTHOR, i1.id(), Scenario.ref('a'));
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.deliverableCommand("spec", sp1.id(), Scenario.ref('s'))));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("task", t2.id(), 1, "COMPLETED", Scenario.EVIDENCE)));

        DetailService service = s.bean(DetailService.class);
        Details details = service.details(items(s, i2.id(), sp2.id(), t1.id(), c1.id(), i1.id(), sp1.id(), i3.id(),
                t2.id(), c2.id()));

        assertThat(details.issues()).extracting(IssueDetail::id).containsExactly(i2.id(), i1.id(), i3.id());
        IssueDetail d2 = details.issues().get(0);
        IssueDetail d1 = details.issues().get(1);
        IssueDetail d3 = details.issues().get(2);
        assertThat(d1.tasks()).extracting(DetailService.TaskRef::task).containsExactly(t1.id(), t2.id());
        assertThat(d2.tasks()).extracting(DetailService.TaskRef::task).containsExactly(t1.id());
        assertThat(d3.tasks()).isEmpty();
        assertThat(d1.specs()).containsExactly(sp1.id());
        assertThat(d2.specs()).containsExactly(sp2.id());
        assertThat(d3.specs()).containsExactly(sp1.id());
        assertThat(d1.criteria()).containsExactly(c1.id());
        assertThat(d2.criteria()).containsExactly(c1.id(), c2.id());
        assertThat(d3.criteria()).isEmpty();
        assertThat(d1.relations()).extracting(RelationView::other, RelationView::end)
                .containsExactly(tuple(i2.id(), RelationEnd.A));
        assertThat(d2.relations()).extracting(RelationView::other, RelationView::end).containsExactly(
                tuple(i1.id(), RelationEnd.B),
                tuple(i3.id(), RelationEnd.A));
        assertThat(d3.relations()).extracting(RelationView::other, RelationView::end)
                .containsExactly(tuple(i2.id(), RelationEnd.B));
        assertThat(d1.deliverables()).extracting(DetailService.DeliverableView::deliverableRef)
                .containsExactly(Scenario.ref('a'));
        assertThat(d1.resolvedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(d2.deliverables()).isEmpty();
        assertThat(d3.resolvedBy()).isNull();
        assertThat(d1.cases()).extracting(CaseView::observation).containsExactly("on one");
        assertThat(d2.cases()).extracting(CaseView::observation).containsExactly("on two");
        assertThat(d3.cases()).isEmpty();
        assertThat(d1.milestones()).extracting(MilestoneRef::name).containsExactly("1.0.0", "2.0.0");
        assertThat(d2.milestones()).isEmpty();
        assertThat(d1.recentChanges()).isNotEmpty();
        assertThat(d1.lastChange()).isNotNull();

        assertThat(details.specs()).extracting(SpecDetail::id).containsExactly(sp2.id(), sp1.id());
        SpecDetail e2 = details.specs().get(0);
        SpecDetail e1 = details.specs().get(1);
        assertThat(e1.childSpecs()).containsExactly(sp2.id());
        assertThat(e2.childSpecs()).isEmpty();
        assertThat(e1.parentId()).isNull();
        assertThat(e2.parentId()).isEqualTo(sp1.id());
        assertThat(e1.tasks()).containsExactly(t1.id());
        assertThat(e2.tasks()).containsExactly(t2.id());
        assertThat(e1.issues()).containsExactly(i1.id(), i3.id());
        assertThat(e2.issues()).containsExactly(i2.id());
        assertThat(e1.criteria()).containsExactly(c1.id());
        assertThat(e2.criteria()).isEmpty();
        assertThat(e1.deliverables()).hasSize(1);
        assertThat(e2.deliverables()).isEmpty();
        assertThat(e1.completedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(e2.completedBy()).isNull();
        assertThat(e1.milestones()).extracting(MilestoneRef::name).containsExactly("1.0.0");
        assertThat(e2.milestones()).isEmpty();

        assertThat(details.tasks()).extracting(TaskDetail::id).containsExactly(t1.id(), t2.id());
        TaskDetail u1 = details.tasks().get(0);
        TaskDetail u2 = details.tasks().get(1);
        assertThat(u1.issues()).containsExactly(i1.id(), i2.id());
        assertThat(u2.issues()).containsExactly(i1.id());
        assertThat(u1.specs()).containsExactly(sp1.id());
        assertThat(u2.specs()).containsExactly(sp2.id());
        assertThat(u1.criteria()).containsExactly(c2.id());
        assertThat(u2.criteria()).isEmpty();
        assertThat(u1.completedBy()).isNull();
        assertThat(u2.completedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(u1.milestones()).extracting(MilestoneRef::name).containsExactly("1.0.0");
        assertThat(u2.milestones()).extracting(MilestoneRef::name).containsExactly("2.0.0");

        assertThat(details.criteria()).extracting(CriterionDetail::id).containsExactly(c1.id(), c2.id());
        CriterionDetail k1 = details.criteria().get(0);
        CriterionDetail k2 = details.criteria().get(1);
        assertThat(k1.issues()).containsExactly(i1.id(), i2.id());
        assertThat(k2.issues()).containsExactly(i2.id());
        assertThat(k1.specs()).containsExactly(sp1.id());
        assertThat(k2.specs()).isEmpty();
        assertThat(k1.tasks()).isEmpty();
        assertThat(k2.tasks()).containsExactly(t1.id());
        assertThat(k1.milestone()).isEqualTo("m");
        assertThat(k2.milestone()).isEqualTo("m");
        assertThat(k1.recentChanges()).isNotEmpty();
        assertThat(k1.createdAt()).isNotNull();

        assertThat(d1).isEqualTo(service.issue(i1.id()));
        assertThat(d2).isEqualTo(service.issue(i2.id()));
        assertThat(d3).isEqualTo(service.issue(i3.id()));
        assertThat(e1).isEqualTo(service.spec(sp1.id()));
        assertThat(e2).isEqualTo(service.spec(sp2.id()));
        assertThat(u1).isEqualTo(service.task(t1.id()));
        assertThat(u2).isEqualTo(service.task(t2.id()));
        assertThat(k1).isEqualTo(service.criterion(c1.id()));
        assertThat(k2).isEqualTo(service.criterion(c2.id()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8216")
    @Test
    @DisplayName("a repeated id repeats its detail, no ids of a kind give an empty list, and the first id that is not found is refused whatever kind the other ids are")
    void repeatedAndMissingIds(Scenario s) {
        SaveResult i1 = s.newIssue("one");
        SaveResult i2 = s.newIssue("two");
        SaveResult t1 = s.newTask("t1");
        DetailService service = s.bean(DetailService.class);
        List<GetService.Item> found = items(s, i1.id(), t1.id(), i2.id());
        List<GetService.Item> repeated = new ArrayList<>(found);
        repeated.add(found.get(0));
        repeated.add(found.get(2));

        Details details = service.details(repeated);

        assertThat(details.issues()).extracting(IssueDetail::id).containsExactly(i1.id(), i2.id(), i1.id(), i2.id());
        assertThat(details.issues().get(0)).isEqualTo(details.issues().get(2));
        assertThat(details.tasks()).extracting(TaskDetail::id).containsExactly(t1.id());
        assertThat(details.specs()).isEmpty();
        assertThat(details.criteria()).isEmpty();
        assertThat(service.details(List.of())).isEqualTo(new Details(List.of(), List.of(), List.of(), List.of()));

        GetService.Item ghost = new GetService.Item("issue", s.issueId(98), s.projectId(), "OPEN", 1, null);
        GetService.Item ghostToo = new GetService.Item("issue", s.issueId(99), s.projectId(), "OPEN", 1, null);
        LedgerException first = Expect.failure(() -> service.details(List.of(found.getFirst(), ghostToo, ghost)),
                LookupCode.NOT_FOUND);
        assertThat(first.args()).containsExactly("issue", s.issueId(99));
        GetService.Item ghostTask = new GetService.Item("task", s.taskId(98), s.projectId(), "PLANNED", 1, null);
        LedgerException task = Expect.failure(() -> service.details(List.of(found.getFirst(), ghostTask)),
                LookupCode.NOT_FOUND);
        assertThat(task.args()).containsExactly("task", s.taskId(98));
        GetService.Item ghostSpec = new GetService.Item("spec", s.specId(98), s.projectId(), "PLANNED", 1, null);
        assertThat(Expect.failure(() -> service.details(List.of(ghostSpec)), LookupCode.NOT_FOUND).args())
                .containsExactly("spec", s.specId(98));
        GetService.Item ghostCriterion = new GetService.Item("criterion", s.criterionId("98"), s.projectId(),
                "UNKNOWN", 1, null);
        assertThat(Expect.failure(() -> service.details(List.of(ghostCriterion)), LookupCode.NOT_FOUND).args())
                .containsExactly("criterion", s.criterionId("98"));
        Expect.fails(() -> service.issue(s.issueId(97)), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8217")
    @Test
    @DisplayName("the newest five changes of each id are read by the id, and the last change skips the imports (a read of its own only when the newest five are all imports)")
    void recentChangesOfSeveralIds(Scenario s) {
        SaveResult many = s.newIssue("many");
        long version = 1;
        for (int n = 1; n <= 6; n++) {
            s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("issue", many.id(), version++,
                    Map.of("title", "edit " + n)));
        }
        SaveResult imports = s.newIssue("imported");
        SaveResult oneImport = s.newIssue("one import");
        List<Long> importIds = new ArrayList<>();
        for (int n = 1; n <= 5; n++) {
            importIds.add(importRow(s, imports.id(), "import-" + n, n));
        }
        long singleImport = importRow(s, oneImport.id(), "import-single", 1);

        Details details = s.bean(DetailService.class)
                .details(items(s, many.id(), imports.id(), oneImport.id()));

        IssueDetail dMany = details.issues().getFirst();
        List<Long> allIds = new ArrayList<>();
        for (HistoryEntry entry : s.history(HistoryEntity.ISSUE, many.id())) {
            allIds.add(Objects.requireNonNull(entry.id()));
        }
        List<Long> newestFive = allIds.stream().sorted(Comparator.reverseOrder()).limit(5).toList();
        assertThat(dMany.recentChanges()).extracting(DetailService.ChangeSummary::id).containsExactlyElementsOf(newestFive);
        assertThat(Objects.requireNonNull(dMany.lastChange()).op()).isEqualTo("EDIT");
        IssueDetail dImports = details.issues().get(1);
        assertThat(dImports.recentChanges()).extracting(DetailService.ChangeSummary::id)
                .containsExactlyElementsOf(importIds.reversed());
        assertThat(dImports.recentChanges()).extracting(DetailService.ChangeSummary::op).containsOnly("IMPORT");
        assertThat(Objects.requireNonNull(dImports.lastChange()).op()).isEqualTo("CREATE");
        IssueDetail dOne = details.issues().get(2);
        assertThat(dOne.recentChanges()).extracting(DetailService.ChangeSummary::op).containsExactly("IMPORT",
                "CREATE");
        assertThat(dOne.recentChanges().getFirst().id()).isEqualTo(singleImport);
        assertThat(Objects.requireNonNull(dOne.lastChange()).op()).isEqualTo("CREATE");
    }

    private static long importRow(Scenario s, String issue, String key, int minute) {
        IdAllocator ids = s.bean(IdAllocator.class);
        return s.ctx().tx(() -> {
            long id = ids.next(Counter.HISTORY);
            s.bean(HistoryRepository.class).insert(new HistoryEntry(id,
                    Instant.parse("2027-01-01T00:0" + minute + ":00Z"), new ImportedActorId("claude:old"),
                    "ledger_author", ActorAssurance.IMPORTED_LOGIN, HistoryEntity.ISSUE, issue, HistoryOp.IMPORT, null,
                    null, JsonDocument.EMPTY_OBJECT, null, "imported by a migration", null, null, null,
                    new OperationKey(Scenario.uuid()), key));
            return id;
        });
    }

    /** An issue, a spec, a task and a criterion, linked to each other, with a case on the issue. */
    private static List<String> featured(Scenario s, int n) {
        SaveResult issue = s.newIssue("issue " + n);
        SaveResult spec = s.newSpec("spec " + n);
        SaveResult task = s.newTask("task " + n);
        SaveResult criterion = s.newCriterion("f" + n, "m", "f" + n);
        link(s, "issue_task", issue.id(), task.id());
        link(s, "issue_spec", issue.id(), spec.id());
        link(s, "spec_task", spec.id(), task.id());
        link(s, "criterion_issue", criterion.id(), issue.id());
        link(s, "criterion_spec", criterion.id(), spec.id());
        link(s, "criterion_task", criterion.id(), task.id());
        observe(s, issue.id(), "case " + n, null);
        return List.of(issue.id(), spec.id(), task.id(), criterion.id());
    }

    private static int statementsOfDetails(Scenario s, List<String> ids) {
        List<GetService.Item> items = s.bean(GetService.class).get(ids).items();
        s.ctx().spy().clear();
        Details details = s.bean(DetailService.class).details(items);
        assertThat(details.issues().size() + details.specs().size() + details.tasks().size()
                + details.criteria().size()).isEqualTo(ids.size());
        return s.ctx().spy().statements().size();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8218")
    @Test
    @DisplayName("the statements of the details are one set for each kind plus one history digest for each issue, spec and criterion (4 ids, or 20 ids)")
    void statementsDoNotFollowTheIds(Scenario s) {
        List<List<String>> sets = Stream.of(1, 2, 3, 4, 5).map(n -> featured(s, n)).toList();
        List<String> one = sets.getFirst();
        List<String> all = sets.stream().flatMap(List::stream).toList();

        int forFour = statementsOfDetails(s, one);
        int forTwenty = statementsOfDetails(s, all);

        // What is counted (no merge, no import, one project, every kind present, linked as featured() does):
        //   issues    11: rows, deliverables, tasks, relations, specs, criteria, task summaries, merge chain (1 level),
        //                 cases, attachments of the cases, milestones
        //   specs      9: rows, deliverables, transitions, children, tasks, issues, criteria, milestones, test cases
        //   tasks      7: rows, deliverables, transitions, issues, specs, criteria, milestones
        //   criteria   5: rows, links, first creation, the archived 12.x links to other versions, the current names of
        //                 their milestones and of the milestones of those links (a criterion keeps only the milestone id)
        // plus one read of the newest five history rows for each issue, spec and criterion (a task has no digest; the
        // read is by id because one read for all the ids reads their whole history).
        int perKind = 11 + 9 + 7 + 5;
        int digestsPerSet = 3;
        assertThat(forFour).as("statements for 4 ids").isEqualTo(perKind + digestsPerSet);
        assertThat(forTwenty).as("statements for 20 ids").isEqualTo(perKind + 5 * digestsPerSet);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9610")
    @Test
    @DisplayName("the test cases of several specifications are read together: each more specification adds its history digest only, and each keeps its own cases")
    void theCasesOfSpecificationsAreReadTogether(Scenario s) {
        TestRuns.enable(s, "15.1.0");
        List<String> specIds = new ArrayList<>();
        List<String> caseIds = new ArrayList<>();
        for (int n = 1; n <= 5; n++) {
            specIds.add(s.newSpec("spec " + n).id());
            caseIds.add(TestRuns.newCase(s, "a::case " + n, "15.1.0").id());
            link(s, "test_case_spec", caseIds.getLast(), specIds.getLast());
        }
        link(s, "test_case_spec", caseIds.getFirst(), specIds.getLast());

        int forOne = statementsOfDetails(s, specIds.subList(0, 1));
        assertThat(statementsOfDetails(s, specIds)).isEqualTo(forOne + 4);

        List<SpecDetail> details = s.bean(DetailService.class).details(s.bean(GetService.class).get(specIds).items()).specs();
        assertThat(details.get(1).testCases()).extracting(SpecCases.SpecCase::caseId).containsExactly(caseIds.get(1));
        assertThat(details.getLast().testCases()).extracting(SpecCases.SpecCase::caseId)
                .containsExactly(caseIds.getFirst(), caseIds.getLast());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8219")
    @Test
    @DisplayName("the versions of items of two projects in one call are read for each project, and each item gets the versions that hold it")
    void versionsOfTwoProjects(Scenario s) {
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue", "spec", "task");
        SaveResult here = s.newIssue("here");
        SaveResult hereSpec = s.newSpec("here spec");
        var fields = s.issueFields("there");
        fields.put("project_id", other);
        SaveResult there = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));
        String actor = s.actorWith(MILESTONE_ACTOR_SCOPES, "issue_update", "spec_update");
        s.grant(actor, other, MILESTONE_ACTOR_SCOPES, "issue_update", "spec_update");
        milestone(s, actor, "1.0.0", new BatchOpInput.MilestoneItems(List.of(here.id()), List.of(hereSpec.id()), null));
        milestone(s, actor, "0.9.0", new BatchOpInput.MilestoneItems(List.of(here.id()), null, null));
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(other,
                "9.0.0", Scenario.REASON, true, null,
                new BatchOpInput.MilestoneItems(List.of(there.id()), null, null), null)));

        Details details = s.bean(DetailService.class).details(items(s, there.id(), here.id(), hereSpec.id()));

        assertThat(details.issues()).extracting(IssueDetail::id).containsExactly(there.id(), here.id());
        assertThat(details.issues().get(0).milestones()).extracting(MilestoneRef::name).containsExactly("9.0.0");
        assertThat(details.issues().get(1).milestones()).extracting(MilestoneRef::name).containsExactly("0.9.0", "1.0.0");
        assertThat(details.specs().getFirst().milestones()).extracting(MilestoneRef::name).containsExactly("1.0.0");
    }

    /** A chain d into c into b into a: one case on each, the ones of b and c observed at the same instant. */
    private static List<String> chain(Scenario s, String tag) {
        SaveResult a = s.newIssue(tag + " a");
        SaveResult b = s.newIssue(tag + " b");
        SaveResult c = s.newIssue(tag + " c");
        SaveResult d = s.newIssue(tag + " d");
        observe(s, b.id(), tag + " b1", "2026-11-05T08:00:00Z");
        observe(s, c.id(), tag + " c1", "2026-11-05T08:00:00Z");
        observe(s, a.id(), tag + " a1", "2026-11-05T09:00:00Z");
        observe(s, d.id(), tag + " d1", "2026-11-05T12:00:00Z");
        MergeFixture.merge(s, d.id(), 1, c.id());
        MergeFixture.merge(s, c.id(), 1, b.id());
        MergeFixture.merge(s, b.id(), 1, a.id());
        return List.of(a.id(), b.id(), c.id(), d.id());
    }

    private static List<String> order(List<CaseView> cases) {
        return cases.stream().map(c -> c.source() + ":" + c.issue()).toList();
    }

    /** The cases of the root of {@link #chain}: those of its own chain in the order of their instants. */
    private static void assertCasesOfTheRoot(List<CaseView> cases, List<String> ids) {
        String a = ids.get(0);
        String b = ids.get(1);
        String c = ids.get(2);
        String d = ids.get(3);
        assertThat(order(cases)).containsExactly("case:" + b, "case:" + c, "case:" + a, "merged_symptom:" + b,
                "merged_symptom:" + c, "merged_symptom:" + d, "case:" + d);
        assertThat(cases).filteredOn(v -> "case".equals(v.source())).extracting(CaseView::observation)
                .containsExactly("x b1", "x c1", "x a1", "x d1");
        assertThat(cases).filteredOn(v -> "merged_symptom".equals(v.source())).extracting(CaseView::caseId)
                .containsOnlyNulls();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8220")
    @Test
    @DisplayName("the cases of an issue and of the issues merged into it, down a chain of depth three, are in the order of the observed instant, the case id and the issue, and a merged symptom has its own place")
    void casesOfAMergeChain(Scenario s) {
        List<String> ids = chain(s, "x");
        String b = ids.get(1);
        String c = ids.get(2);
        String d = ids.get(3);
        DetailService service = s.bean(DetailService.class);

        assertCasesOfTheRoot(service.issue(ids.getFirst()).cases(), ids);
        assertThat(order(service.issue(b).cases())).containsExactly("case:" + b, "case:" + c,
                "merged_symptom:" + c, "merged_symptom:" + d, "case:" + d);
        assertThat(service.issue(d).cases()).extracting(CaseView::observation).containsExactly("x d1");
    }

    /** An issue with {@code merged} issues merged into it directly, each of them with a case. */
    private static String flat(Scenario s, String tag, int merged) {
        SaveResult root = s.newIssue(tag + " root");
        List<SaveResult> sources = IntStream.rangeClosed(1, merged).mapToObj(n -> s.newIssue(tag + " " + n)).toList();
        for (SaveResult source : sources) {
            observe(s, source.id(), "on " + source.id(), null);
        }
        sources.forEach(source -> MergeFixture.merge(s, source.id(), 1, root.id()));
        return root.id();
    }

    private static int statementsOfDetail(Scenario s, String issue) {
        s.ctx().spy().clear();
        List<CaseView> cases = s.bean(DetailService.class).issue(issue).cases();
        assertThat(cases).filteredOn(v -> "merged_symptom".equals(v.source())).isNotEmpty();
        return s.ctx().spy().statements().size();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8221")
    @Test
    @DisplayName("the number of statements of the cases does not follow the number of issues merged into the issue (one source, or six)")
    void statementsDoNotFollowTheSources(Scenario s) {
        String one = flat(s, "one", 1);
        String six = flat(s, "six", 6);

        int forOne = statementsOfDetail(s, one);
        int forSix = statementsOfDetail(s, six);

        assertThat(forOne).isPositive();
        assertThat(forSix).as("statements with 6 merged issues, against %s with 1", forOne).isEqualTo(forOne);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8222")
    @Test
    @DisplayName("the root of a chain and the issue merged into it asked in one call: each has the cases of its own chain, in the order of the detail of the id alone")
    void casesOfChainsAskedTogether(Scenario s) {
        List<String> ids = chain(s, "x");
        String a = ids.get(0);
        String b = ids.get(1);
        String c = ids.get(2);
        String d = ids.get(3);

        Details details = s.bean(DetailService.class).details(items(s, a, b));

        List<CaseView> ofA = details.issues().getFirst().cases();
        assertCasesOfTheRoot(ofA, ids);
        List<CaseView> ofB = details.issues().get(1).cases();
        assertThat(order(ofB)).containsExactly("case:" + b, "case:" + c, "merged_symptom:" + c,
                "merged_symptom:" + d, "case:" + d);
        assertThat(s.bean(DetailService.class).issue(a).cases()).isEqualTo(ofA);
        assertThat(s.bean(DetailService.class).issue(b).cases()).isEqualTo(ofB);
        assertThat(s.bean(DetailService.class).issue(d).cases()).extracting(CaseView::observation)
                .containsExactly("x d1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8223")
    @Test
    @DisplayName("the cases of several chains in one call, each chain with its own cases only")
    void severalChainsInOneCall(Scenario s) {
        List<String> first = chain(s, "p");
        List<String> second = chain(s, "q");

        Details details = s.bean(DetailService.class).details(items(s, second.getFirst(), first.getFirst()));

        assertThat(details.issues()).extracting(IssueDetail::id).containsExactly(second.getFirst(), first.getFirst());
        assertThat(details.issues().get(0).cases()).filteredOn(v -> "case".equals(v.source()))
                .extracting(CaseView::observation).containsExactly("q b1", "q c1", "q a1", "q d1");
        assertThat(details.issues().get(1).cases()).filteredOn(v -> "case".equals(v.source()))
                .extracting(CaseView::observation).containsExactly("p b1", "p c1", "p a1", "p d1");
        assertThat(details.issues().get(0).cases()).hasSize(7);
        assertThat(details.issues().get(1).cases()).hasSize(7);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8224")
    @Test
    @DisplayName("the merge chains of several roots are read together: three chains of the same depth need the statements of one chain plus one history digest for each added root")
    void chainsAreFollowedTogether(Scenario s) {
        List<String> first = chain(s, "r");
        List<String> second = chain(s, "s");
        List<String> third = chain(s, "t");

        int one = statementsOfDetails(s, List.of(first.getFirst()));
        int three = statementsOfDetails(s, List.of(first.getFirst(), second.getFirst(), third.getFirst()));

        assertThat(one).isPositive();
        // the levels of the chains are read together (the same statements); each root has its own history digest read
        assertThat(three).as("statements for three chains, against %s for one", one).isEqualTo(one + 2);
    }
}
