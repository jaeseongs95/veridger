// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the reads of several ids at once of the repositories that the details use: a list of ids of one
 * kind is one statement (more than one only for each chunk of 500), and each id is answered by its own rows.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class DetailBatchRepositoryTest {

    private static final Instant START = LedgerTestContext.START;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RecordingDataSource spy;

    @Autowired
    private IssueRepository issues;

    @Autowired
    private SpecRepository specs;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private CriterionRepository criteria;

    @Autowired
    private IssueCaseRepository cases;

    @Autowired
    private DeliverableRepository deliverables;

    @Autowired
    private LinkRepository links;

    @Autowired
    private MergeChainRepository mergeChains;

    @Autowired
    private MilestoneRepository milestones;

    @Autowired
    private IdAllocator ids;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    private IssueId mergeInto(Project project, long number, IssueId target) {
        Issue child = seed.issue(project, number, "merged " + number, START);
        LedgerTestContext.as(Seed.ALICE, () -> issues.save(child.transitioned(IssueStatus.MERGED, target, START)));
        return child.id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0487")
    @Test
    @DisplayName("the issues of a list of ids and the cases of a list of issues are read by one statement each, and are exactly the rows of the ids in the list")
    void issuesAndCasesOfAListOfIds() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        Issue i3 = seed.issue(project, 3, "three", START);
        IssueCase c1 = observe(i2.id(), "on two");
        IssueCase c2 = observe(i1.id(), "on one");
        IssueCase c3 = observe(i2.id(), "again on two");
        observe(i3.id(), "on three");
        assertIssuesByIdIn(project, i1, i2, i3);

        spy.clear();
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id(), i2.id()))).extracting(IssueCase::id)
                .containsExactly(c1.id(), c2.id(), c3.id());
        assertThat(spy.statements()).hasSize(1);
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id()))).extracting(IssueCase::issueId)
                .containsOnly(i1.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0488")
    @Test
    @DisplayName("the rows of a list of ids of a kind are exactly the rows of the ids in the list, for issues, specs, tasks and criteria")
    void aListOfIdsReadsExactlyThoseRows() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        Issue i3 = seed.issue(project, 3, "three", START);
        Spec s1 = seed.spec(project, 1, "one", START);
        Spec s2 = seed.spec(project, 2, "two", START);
        Task t1 = seed.task(project, 1, "one");
        Task t2 = seed.task(project, 2, "two");
        Criterion c1 = seed.criterion(project, project.code().value() + "-C1", "1.0", "a");
        Criterion c2 = seed.criterion(project, project.code().value() + "-C2", "1.0", "b");
        assertIssuesByIdIn(project, i1, i2, i3);
        assertThat(specs.findByIdIn(List.of(s2.id()))).extracting(Spec::id).containsExactly(s2.id());
        assertThat(specs.findByIdIn(List.of(s1.id(), s2.id()))).hasSize(2);
        assertThat(tasks.findByIdIn(List.of(t1.id(), t2.id()))).extracting(Task::id)
                .containsExactlyInAnyOrder(t1.id(), t2.id());
        assertThat(criteria.findByIdIn(List.of(c2.id()))).extracting(Criterion::id).containsExactly(c2.id());
        assertThat(criteria.findByIdIn(List.of(c1.id(), CriterionId.of(c2.id().value())))).hasSize(2);
        assertThat(specs.findByParentIdIn(List.of(s1.id()))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0489")
    @Test
    @DisplayName("the deliverables and the cases of several targets are read at once, in id order, each with its own target")
    void deliverablesAndCasesOfSeveralTargets() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        Spec spec = seed.spec(project, 1, "spec", START);
        Deliverable d1 = issueDeliverable(i1.id().value(), "a");
        Deliverable d2 = issueDeliverable(i2.id().value(), "b");
        Deliverable d3 = issueDeliverable(i1.id().value(), "c");
        specDeliverable(spec);
        IssueCase c1 = observe(i2.id(), "on two");
        IssueCase c2 = observe(i1.id(), "on one");
        IssueCase c3 = observe(i2.id(), "again on two");

        assertThat(deliverables.findByTargetEntityAndTargetIdInOrderById(DeliverableTarget.ISSUE,
                List.of(i2.id().value(), i1.id().value()))).extracting(Deliverable::id)
                .containsExactly(d1.id(), d2.id(), d3.id());
        assertThat(deliverables.findByTargetEntityAndTargetIdInOrderById(DeliverableTarget.SPEC,
                List.of(spec.id().value(), i1.id().value()))).hasSize(1);
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id(), i2.id()))).extracting(IssueCase::id)
                .containsExactly(c1.id(), c2.id(), c3.id());
        assertThat(cases.findByIssueIdInOrderById(List.of(i1.id()))).extracting(IssueCase::issueId)
                .containsOnly(i1.id());
    }

    private void assertIssuesByIdIn(Project project, Issue i1, Issue i2, Issue i3) {
        spy.clear();
        assertThat(issues.findByIdIn(List.of(i1.id(), i3.id()))).extracting(Issue::id)
                .containsExactlyInAnyOrder(i1.id(), i3.id());
        assertThat(spy.statements()).hasSize(1);
        assertThat(issues.findByIdIn(List.of(i2.id(), IssueId.of(project.code(), 99)))).extracting(Issue::id)
                .containsExactly(i2.id());
    }

    private Deliverable issueDeliverable(String id, String ref) {
        return deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE, id,
                CodeValue.of("CODE_PATCH"), "commit:" + ref.repeat(40), "main", "summary", "run-1",
                CheckResult.PASSED, Instant.parse("2026-11-05T10:01:00Z"), null, Seed.ALICE, START));
    }

    private void specDeliverable(Spec spec) {
        deliverables.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.SPEC,
                spec.id().value(), CodeValue.of("DOCUMENT"), "doc:chapter-1", "drafts/", "script draft", null, null,
                null, null, Seed.ALICE, START));
    }

    private IssueCase observe(IssueId issue, String observation) {
        return cases.insert(IssueCase.observe(ids.next(Counter.ISSUE_CASE), issue, observation, null, null, null,
                Seed.ALICE, START));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0485")
    @Test
    @DisplayName("the merge chains of several roots are followed together, one statement for each level of the deepest chain, each root with its own issues in the order of the levels")
    void mergeChainsOfSeveralRoots() {
        Project project = seed.project();
        Issue a = seed.issue(project, 1, "a", START);
        IssueId b = mergeInto(project, 2, a.id());
        IssueId c = mergeInto(project, 3, b);
        Issue d = seed.issue(project, 4, "d", START);
        IssueId e = mergeInto(project, 5, d.id());
        Issue lonely = seed.issue(project, 6, "lonely", START);
        spy.clear();

        Map<IssueId, Set<IssueId>> chains = mergeChains.mergedIntoEach(List.of(a.id(), b, d.id(),
                lonely.id()));

        assertThat(chains.keySet()).containsExactly(a.id(), b, d.id(), lonely.id());
        assertThat(chains.get(a.id())).containsExactly(b, c);
        assertThat(chains.get(b)).containsExactly(c);
        assertThat(chains.get(d.id())).containsExactly(e);
        assertThat(chains.get(lonely.id())).isEmpty();
        assertThat(spy.statements()).as("levels 1 and 2 have merged issues, level 3 has none").hasSize(3);
        assertThat(mergeChains.mergedInto(a.id())).containsExactly(b, c);
        assertThat(mergeChains.mergedIntoEach(List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0484")
    @Test
    @DisplayName("the links of several items are read at once and keyed by the item that holds them; a list of more than 500 ids is read in chunks, and a relation between two asked issues goes to both exactly once")
    void linksOfSeveralItems() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        Issue i3 = seed.issue(project, 3, "three", START);
        Task task = seed.task(project, 1, "task");
        Spec spec = seed.spec(project, 1, "spec", START);
        Criterion criterion = seed.criterion(project, project.code().value() + "-C1", "1.0", "a");
        links.add(new IssueTaskLink(i1.id(), task.id(), Seed.ALICE));
        links.add(new IssueTaskLink(i2.id(), task.id(), Seed.ALICE));
        links.add(IssueRelation.between(i1.id(), i2.id(), CodeValue.of("blocks"), CodeDirection.GIVEN, Seed.ALICE));
        links.add(IssueRelation.between(i2.id(), i3.id(), CodeValue.of("blocks"), CodeDirection.GIVEN, Seed.ALICE));
        links.add(CriterionLink.toTask(criterion.id(), task.id(), Seed.ALICE));
        links.add(CriterionLink.toIssue(criterion.id(), i1.id(), Seed.ALICE));
        links.add(CriterionLink.toSpec(criterion.id(), spec.id(), Seed.ALICE));
        List<String> filler = IntStream.range(0, 1200).mapToObj(n -> "NONE-I-" + String.format("%04d", n + 1000))
                .toList();
        List<String> asked = new ArrayList<>(filler);
        asked.add(i1.id().value());
        spy.clear();

        Map<String, List<String>> tasksOfIssues = links.tasksOfIssues(asked);

        assertThat(spy.statements()).as("1,201 ids are 3 chunks").hasSize(3);
        assertThat(tasksOfIssues).containsOnlyKeys(i1.id().value()).containsEntry(i1.id().value(),
                List.of(task.id().value()));
        assertThat(links.issuesOfTasks(List.of(task.id().value())).get(task.id().value()))
                .containsExactly(i1.id().value(), i2.id().value());
        assertThat(links.criteriaOfIssues(List.of(i1.id().value(), i2.id().value())))
                .containsOnlyKeys(i1.id().value()).containsEntry(i1.id().value(), List.of(criterion.id().value()));
        assertThat(links.criteriaOfTasks(List.of(task.id().value()))).containsEntry(task.id().value(),
                List.of(criterion.id().value()));
        assertThat(links.criteriaOfSpecs(List.of(spec.id().value()))).containsEntry(spec.id().value(),
                List.of(criterion.id().value()));
        assertThat(links.tasksOfIssues(List.of())).isEmpty();

        Map<String, List<IssueRelation>> both = links.relationsOfIssues(List.of(i1.id().value(), i2.id().value()));
        assertThat(both.get(i1.id().value())).extracting(IssueRelation::b).containsExactly(i2.id());
        assertThat(both.get(i2.id().value())).extracting(IssueRelation::a).containsExactly(i1.id(), i2.id());
        assertThat(links.relationsOfIssues(List.of(i3.id().value())).get(i3.id().value()))
                .extracting(IssueRelation::a).containsExactly(i2.id());
        List<String> apart = new ArrayList<>(List.of(i1.id().value()));
        apart.addAll(filler.subList(0, 600));
        apart.add(i2.id().value());
        Map<String, List<IssueRelation>> split = links.relationsOfIssues(apart);
        assertThat(split.get(i1.id().value())).hasSize(1);
        assertThat(split.get(i2.id().value())).as("the relation of both and the one to the third issue, once each")
                .extracting(IssueRelation::b).containsExactly(i2.id(), i3.id());

        Map<String, List<CriterionLink>> byCriterion = links.linksOfCriteria(List.of(criterion.id().value()));
        assertThat(byCriterion.get(criterion.id().value()))
                .containsExactlyElementsOf(links.linksOf(criterion.id()));
        assertThat(byCriterion.get(criterion.id().value())).hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0486")
    @Test
    @DisplayName("the milestones that hold several items of a project are read at once, each item with its milestones by name, and an item that no milestone holds is not in the result")
    void milestonesOfSeveralItems() {
        Project project = seed.project();
        String id = project.id().value();
        Issue i1 = seed.issue(project, 1, "one", START);
        Issue i2 = seed.issue(project, 2, "two", START);
        milestones.insert(id, "m1", "1.0.0", "first");
        milestones.insert(id, "m0", "0.9.0", "before");
        assertThat(milestones.linkItem(id, HistoryEntity.ISSUE, i1.id().value(), "m1")).isTrue();
        assertThat(milestones.linkItem(id, HistoryEntity.ISSUE, i1.id().value(), "m0")).isTrue();
        spy.clear();

        Map<String, List<MilestoneRepository.Stored>> found = milestones.milestonesForItems(id, HistoryEntity.ISSUE,
                List.of(i1.id().value(), i2.id().value()));

        assertThat(spy.statements()).hasSize(1);
        assertThat(found).containsOnlyKeys(i1.id().value());
        assertThat(found.get(i1.id().value())).extracting(MilestoneRepository.Stored::name)
                .containsExactly("0.9.0", "1.0.0");
        assertThat(found.get(i1.id().value()))
                .isEqualTo(milestones.milestonesForItem(id, HistoryEntity.ISSUE, i1.id().value()));
        assertThat(milestones.milestonesForItems(id, HistoryEntity.SPEC, List.of(i1.id().value()))).isEmpty();
        assertThat(milestones.milestonesForItems(id, HistoryEntity.ISSUE, List.of())).isEmpty();
    }
}
