// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableQueryRepository;
import org.veridger.database.repository.DeliverableQueryRepository.CheckFilter;
import org.veridger.database.repository.DeliverableQueryRepository.Filter;
import org.veridger.database.repository.DeliverableQueryRepository.Row;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * DLM-08: the list query of the deliverables of every project: the project and the title come from the target row, every filter
 * is a condition of the one statement, the page is one statement with the row limit of the product, and no attachment table is
 * read.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class DeliverableQueryRepositoryTest {

    private final ApplicationContext context;

    private final RecordingDataSource spy;

    private final DeliverableQueryRepository queries;

    private final DeliverableRepository deliverables;

    private final MilestoneRepository milestones;

    private final IdAllocator ids;

    private Seed seed;

    @BeforeEach
    void setUp() {
        seed = new Seed(context);
    }

    private long deliver(DeliverableTarget target, String targetId, String kind, @Nullable CheckResult check,
            @Nullable String attachment, Instant at) {
        long id = ids.next(Counter.DELIVERABLE);
        deliverables.insert(Deliverable.record(id, target, targetId, CodeValue.of(kind), "ref-" + id, null, "summary " + id,
                check == null ? null : "https://ci.example/" + id, check, check == null ? null : at, attachment, Seed.ALICE,
                at));
        return id;
    }

    private static Filter of(Project project) {
        return new Filter(project.id(), null, List.of(), List.of(), List.of(), null, null, null, null);
    }

    private static List<Long> idsOf(KeysetPage<Row> page) {
        return page.rows().stream().map(Row::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0243")
    @Test
    @DisplayName("DLM-08: the rows of a project come from its issues, specs and tasks (a target that does not exist has no project "
            + "and no title), newest first; each filter narrows the one statement; the page is one statement with the row limit "
            + "and reads no attachment table; the count and the row of one id agree")
    void dlm08_query() {
        Project project = seed.project();
        Project other = seed.project();
        Instant start = LedgerTestContext.START;
        Issue issue = seed.issue(project, 1, "the issue", start);
        Spec spec = seed.spec(project, SpecId.of("free-spec-" + project.id().value()), "the spec", start);
        Task task = seed.task(project, TaskId.of("free-task-" + project.id().value()), "the task");
        Issue otherIssue = seed.issue(other, 1, "the other issue", start);
        String attachment = UUID.randomUUID().toString();
        long first = deliver(DeliverableTarget.ISSUE, issue.id().value(), "code_change", CheckResult.PASSED, attachment,
                start.plusSeconds(1));
        long second = deliver(DeliverableTarget.SPEC, spec.id().value(), "document", null, null, start.plusSeconds(2));
        long third = deliver(DeliverableTarget.TASK, task.id().value(), "code_change", CheckResult.FAILED, null,
                start.plusSeconds(3));
        long foreign = deliver(DeliverableTarget.ISSUE, otherIssue.id().value(), "code_change", null, null,
                start.plusSeconds(4));
        long orphan = deliver(DeliverableTarget.TASK, "no-such-task-" + project.id().value(), "other", null, null,
                start.plusSeconds(5));

        spy.clear();
        KeysetPage<Row> page = queries.page(of(project), new MaxRows(2), null);

        assertThat(idsOf(page)).containsExactly(third, second);
        assertThat(page.truncated()).isTrue();
        assertThat(spy.statements()).hasSize(1).allSatisfy(statement -> assertThat(statement)
                .endsWith(" FETCH FIRST ? ROWS ONLY").doesNotContainIgnoringCase("attachment_file")
                .doesNotContainPattern("(?i)\\bJOIN attachment\\b"));
        assertThat(idsOf(queries.page(of(project), new MaxRows(2), second))).containsExactly(first);
        assertThat(queries.count(of(project))).isEqualTo(3);
        Row specRow = page.rows().get(1);
        assertThat(specRow.target()).isEqualTo(DeliverableTarget.SPEC);
        assertThat(specRow.targetId()).isEqualTo(spec.id().value());
        assertThat(specRow.projectId()).isEqualTo(project.id().value());
        assertThat(specRow.targetTitle()).isEqualTo("the spec");
        assertThat(specRow.kind()).isEqualTo(CodeValue.of("document"));
        assertThat(specRow.checkResult()).isNull();
        assertThat(specRow.checkedAt()).isNull();
        assertThat(specRow.recordedBy()).isEqualTo(Seed.ALICE.value());
        assertThat(specRow.recordedAt()).isEqualTo(start.plusSeconds(2));

        Row orphanRow = queries.find(orphan).orElseThrow();
        assertThat(orphanRow.projectId()).isNull();
        assertThat(orphanRow.targetTitle()).isNull();
        Row firstRow = queries.find(first).orElseThrow();
        assertThat(firstRow.attachmentId()).isEqualTo(attachment);
        assertThat(firstRow.checkResult()).isEqualTo(CheckResult.PASSED);
        assertThat(firstRow.checkRef()).isEqualTo("https://ci.example/" + first);
        assertThat(firstRow.deliverableRef()).isEqualTo("ref-" + first);
        assertThat(queries.find(Long.MAX_VALUE)).isEmpty();

        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(DeliverableTarget.TASK), List.of(), List.of(), null,
                null, null,
                null), new MaxRows(50), null))).containsExactly(third);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(CodeValue.of("document")), List.of(),
                null, null, null,
                null), new MaxRows(50), null))).containsExactly(second);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(), List.of(CheckFilter.NONE), null, null,
                null, null),
                new MaxRows(50), null))).containsExactly(second);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(), List.of(CheckFilter.FAILED), null,
                null, null, null),
                new MaxRows(50), null))).containsExactly(third);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(DeliverableTarget.TASK, DeliverableTarget.SPEC),
                List.of(), List.of(), null, null, null, null), new MaxRows(50), null))).containsExactly(third, second);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(),
                List.of(CheckFilter.NONE, CheckFilter.PASSED), null, null, null, null), new MaxRows(50), null)))
                .containsExactly(second, first);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(), List.of(), true, null, null, null),
                new MaxRows(50), null))).containsExactly(first);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(), List.of(), false, null, null, null),
                new MaxRows(50), null))).containsExactly(third, second);
        assertThat(idsOf(queries.page(new Filter(null, null, List.of(), List.of(), List.of(), null, spec.id().value(), null,
                null),
                new MaxRows(50), null))).containsExactly(second);
        assertThat(idsOf(queries.page(new Filter(project.id(), null, List.of(), List.of(), List.of(), null, null,
                start.plusSeconds(2),
                start.plusSeconds(3)), new MaxRows(50), null))).containsExactly(second);
        assertThat(idsOf(queries.page(of(other), new MaxRows(50), null))).containsExactly(foreign);
        assertThat(idsOf(queries.page(Filter.NONE, new MaxRows(1000), null))).contains(orphan, foreign, third, second, first);

        String milestone = "ms:" + project.id().value() + ":1.0";
        milestones.insert(project.id().value(), milestone, "1.0", null);
        milestones.linkItem(project.id().value(), HistoryEntity.SPEC, spec.id().value(), milestone);
        milestones.linkItem(project.id().value(), HistoryEntity.ISSUE, issue.id().value(), milestone);
        Filter inMilestone = new Filter(project.id(), milestone, List.of(), List.of(), List.of(), null, null, null, null);
        assertThat(idsOf(queries.page(inMilestone, new MaxRows(50), null))).containsExactly(second, first);
        assertThat(queries.count(inMilestone)).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9532")
    @Test
    @DisplayName("the list of a project or of a milestone has the deliverables of its issues, specs and tasks alone, in one order over "
            + "the kinds and the pages, also when records of several kinds and projects have the same id")
    void theListOfAProject() {
        Project project = seed.project();
        Project other = seed.project();
        Instant start = LedgerTestContext.START;
        String shared = "shared-" + project.id().value();
        String issue = seed.issue(project, 1, "issue", start).id().value();
        String otherIssue = seed.issue(other, 1, "other issue", start).id().value();
        seed.spec(project, SpecId.of(shared), "spec", start);
        seed.task(other, TaskId.of(shared), "other task");
        String task = seed.task(project, TaskId.of("own-" + shared), "task").id().value();
        long taskFirst = deliver(DeliverableTarget.TASK, task, "document", null, null, start);
        long foreignTask = deliver(DeliverableTarget.TASK, shared, "document", null, null, start);
        long specFirst = deliver(DeliverableTarget.SPEC, shared, "document", null, null, start);
        long issueOnly = deliver(DeliverableTarget.ISSUE, issue, "document", null, null, start);
        long foreignIssue = deliver(DeliverableTarget.ISSUE, otherIssue, "document", null, null, start);
        deliver(DeliverableTarget.ISSUE, "gone-" + shared, "document", null, null, start);
        long specLast = deliver(DeliverableTarget.SPEC, shared, "document", null, null, start);
        long taskLast = deliver(DeliverableTarget.TASK, task, "document", null, null, start);

        assertThat(pagesOf(of(project))).containsExactly(List.of(taskLast, specLast), List.of(issueOnly, specFirst),
                List.of(taskFirst));
        assertThat(queries.count(of(project))).isEqualTo(5);
        assertThat(pagesOf(of(other))).containsExactly(List.of(foreignIssue, foreignTask));

        String milestone = "ms:" + project.id().value() + ":1.0";
        milestones.insert(project.id().value(), milestone, "1.0", null);
        milestones.linkItem(project.id().value(), HistoryEntity.SPEC, shared, milestone);
        milestones.linkItem(project.id().value(), HistoryEntity.TASK, task, milestone);
        Filter inMilestone = new Filter(project.id(), milestone, List.of(), List.of(), List.of(), null, null, null, null);
        assertThat(pagesOf(inMilestone)).containsExactly(List.of(taskLast, specLast), List.of(specFirst, taskFirst));
        assertThat(queries.count(inMilestone)).isEqualTo(4);
        assertThat(pagesOf(new Filter(project.id(), milestone, List.of(DeliverableTarget.ISSUE), List.of(), List.of(), null,
                null, null, null)))
                .containsExactly(List.of());
        assertThat(pagesOf(new Filter(other.id(), milestone, List.of(), List.of(), List.of(), null, null, null, null)))
                .as("the milestone of another project").containsExactly(List.of());

        spy.clear();
        assertThat(pagesOf(new Filter(project.id(), null, List.of(DeliverableTarget.SPEC), List.of(), List.of(), null, null,
                null, null)))
                .containsExactly(List.of(specLast, specFirst));
        assertThat(spy.statements()).as("only the specifications are read, by the filters that are given").singleElement().asString()
                .contains("FROM spec target").doesNotContain("FROM issue", "FROM task", "milestone_item", "d.kind =", "CAST(");
    }

    /** The ids of every page of two rows. */
    private List<List<Long>> pagesOf(Filter filter) {
        List<List<Long>> pages = new ArrayList<>();
        KeysetPage<Row> page = queries.page(filter, new MaxRows(2), null);
        pages.add(idsOf(page));
        while (page.truncated()) {
            page = queries.page(filter, new MaxRows(2), page.rows().getLast().id());
            pages.add(idsOf(page));
        }
        return pages;
    }
}
