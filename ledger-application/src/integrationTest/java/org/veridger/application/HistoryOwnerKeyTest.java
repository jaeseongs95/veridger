// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;

/**
 * (13b): the history row stores the id of the entity it belongs to ({@code history.owner_key}), written from the command
 * and never read from the key. The filter by milestone and the projects and milestones of a page read that id. A row of an
 * issue that stores none is read by the fixed syntax of the issue id in its key; a spec_task, criterion_link or spec or task
 * deliverable row that stores none (a row that migration V28 could not give one owner) is about no entity: the id of a spec,
 * task or criterion is free text, so its key is never matched against the ids to pick one.
 */
@LedgerServiceTest
class HistoryOwnerKeyTest {

    private static String save(Scenario s, String entity, @Nullable String id, Map<String, String> fields,
            String project) {
        fields.put("project_id", project);
        if ("criterion".equals(entity)) {
            String ms = fields.get("milestone");
            if (ms != null && s.bean(MilestoneRepository.class).find(project, ms).isEmpty()) {
                s.bean(MilestoneService.class).add(project, ms, null);
            }
        }
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create(entity, id, fields)).id();
    }

    /** A second project on which the author may write. */
    private static String otherProject(Scenario s) {
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue", "spec", "task", "deliverable");
        return other;
    }

    private static long link(Scenario s, String kind, String a, String b) {
        return s.bean(LinkService.class)
                .link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), kind, a, b, Scenario.REASON, null)).historyId();
    }

    private static long unlinkSpecTask(Scenario s, String a, String b) {
        return s.bean(LinkService.class)
                .link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", a, b, Scenario.REASON, true))
                .historyId();
    }

    private static long recordCase(Scenario s, String issue) {
        return s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), issue, "seen", Scenario.REASON, null, null, null)).historyId();
    }

    private static long deliver(Scenario s, String target, String id, String ref) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.deliverableCommand(target, id, ref))).historyId();
    }

    /** The second call of the same deliverable with check facts: an EDIT row of the same key. */
    private static long amend(Scenario s, String target, String id, String ref) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordDeliverableCommand(Scenario.uuid(), target, id, "code_change", ref, Scenario.REASON,
                        "repo/e2e", "Deliverable for " + id, "ci/1", "passed", null, Boolean.FALSE))).historyId();
    }

    private static @Nullable String ownerOf(Scenario s, long historyId) {
        return s.historyRow(historyId).ownerKey();
    }

    @Test
    @DisplayName("a case, a link and a deliverable row store the entity of the command as owner (also an id that holds | or @), a row of an entity itself stores none")
    void aRowStoresTheOwnerOfItsCommand(Scenario s) {
        String issue = save(s, "issue", null, s.issueFields("i"), s.projectId());
        String spec = save(s, "spec", s.code() + "-sp|1@x", s.specFields("s"), s.projectId());
        String task = save(s, "task", null, s.taskFields("t"), s.projectId());
        String criterion = save(s, "criterion", s.code() + "-c|1", s.criterionFields("m", "c"), s.projectId());
        String second = save(s, "task", null, s.taskFields("t2"), s.projectId());

        assertThat(ownerOf(s, recordCase(s, issue))).as("a case: the issue").isEqualTo(issue);
        assertThat(ownerOf(s, link(s, "issue_task", issue, task))).as("issue_task: the issue").isEqualTo(issue);
        assertThat(ownerOf(s, link(s, "issue_spec", issue, spec))).as("issue_spec: the issue").isEqualTo(issue);
        assertThat(ownerOf(s, link(s, "spec_task", spec, task))).as("spec_task: the spec").isEqualTo(spec);
        assertThat(ownerOf(s, link(s, "criterion_task", criterion, task))).as("criterion_task: the criterion")
                .isEqualTo(criterion);
        assertThat(ownerOf(s, link(s, "criterion_spec", criterion, spec))).as("criterion_spec: the criterion")
                .isEqualTo(criterion);
        assertThat(ownerOf(s, link(s, "criterion_issue", criterion, issue))).as("criterion_issue: the criterion")
                .isEqualTo(criterion);
        assertThat(ownerOf(s, link(s, "spec_task", spec, second))).isEqualTo(spec);
        assertThat(ownerOf(s, unlinkSpecTask(s, spec, second))).as("the unlink row of a link").isEqualTo(spec);
        assertThat(ownerOf(s, deliver(s, "issue", issue, Scenario.ref('i')))).as("a deliverable of an issue")
                .isEqualTo(issue);
        assertThat(ownerOf(s, deliver(s, "spec", spec, Scenario.ref('s')))).as("a deliverable of a spec")
                .isEqualTo(spec);
        assertThat(ownerOf(s, deliver(s, "task", task, "abc@def"))).as("a deliverable of a task").isEqualTo(task);
        assertThat(ownerOf(s, amend(s, "spec", spec, Scenario.ref('s')))).as("the amendment of a deliverable")
                .isEqualTo(spec);
        String key = HistoryKey.deliverableEntityId("spec", spec, "code_change", Scenario.ref('s'));
        assertThat(s.history(HistoryEntity.DELIVERABLE, key)).extracting(HistoryEntry::ownerKey)
                .containsExactly(spec, spec);
        assertHasNoOwner(s, HistoryEntity.ISSUE, issue);
        assertHasNoOwner(s, HistoryEntity.SPEC, spec);
        assertHasNoOwner(s, HistoryEntity.TASK, task);
        assertHasNoOwner(s, HistoryEntity.CRITERION, criterion);
    }

    private static void assertHasNoOwner(Scenario s, HistoryEntity entity, String id) {
        assertThat(s.history(entity, id)).as("the rows of the entity " + id).isNotEmpty()
                .extracting(HistoryEntry::ownerKey).containsOnlyNulls();
    }

    @Test
    @DisplayName("the rows of a batch (a case that is written when the batch flushes, a link) store their owner too")
    void theRowsOfABatchStoreTheirOwner(Scenario s) {
        String issue = save(s, "issue", null, s.issueFields("i"), s.projectId());
        String spec = save(s, "spec", s.code() + "-sb", s.specFields("s"), s.projectId());
        String task = save(s, "task", null, s.taskFields("t"), s.projectId());

        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.RecordCase(issue, "seen", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Link("spec_task", spec, task, Scenario.REASON, null)));

        assertThat(s.history(HistoryEntity.SPEC_TASK, spec + "|" + task)).extracting(HistoryEntry::ownerKey)
                .containsExactly(spec);
        assertThat(s.ctx().jdbc().sql("SELECT owner_key FROM history WHERE entity = 'ISSUE_CASE' AND entity_id LIKE :key")
                .param("key", issue + "|%").query(String.class).list()).containsExactly(issue);
    }

    @Test
    @DisplayName("the row that corrects a case, a link or a deliverable row has the owner of the row it corrects")
    void aCorrectionKeepsTheOwnerOfTheRowItCorrects(Scenario s) {
        String issue = save(s, "issue", null, s.issueFields("i"), s.projectId());
        String spec = save(s, "spec", s.code() + "-sc", s.specFields("s"), s.projectId());
        String task = save(s, "task", null, s.taskFields("t"), s.projectId());
        CorrectService corrections = s.bean(CorrectService.class);

        for (long row : List.of(recordCase(s, issue), link(s, "spec_task", spec, task), deliver(s, "spec", spec, "abc"))) {
            long correction = corrections.correct(Scenario.AUTHOR,
                    new CorrectCommand(Scenario.uuid(), row, Scenario.REASON)).historyId();
            assertThat(ownerOf(s, row)).isNotNull();
            assertThat(ownerOf(s, correction)).isEqualTo(ownerOf(s, row));
            assertThat(s.historyRow(correction).entity()).isEqualTo(s.historyRow(row).entity());
        }
    }

    private static List<Long> historyIds(Scenario s, String project, @Nullable String version) {
        return s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null, project, null, null,
                null, null, null, 1000, null), DateRange.NONE, false, version).items().stream().map(HistoryView::id)
                .toList();
    }

    /** The rows of the project whose list of milestones (the page list of the history) names the milestone. */
    private static List<Long> namedVersion(Scenario s, String project, String version) {
        List<HistoryView> all = s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                project, null, null, null, null, null, 1000, null)).items();
        Map<Long, List<String>> milestones = s.bean(HistoryService.class).milestones(all);
        return all.stream().map(HistoryView::id).filter(id -> milestones.getOrDefault(id, List.of()).contains(version))
                .toList();
    }

    /** The milestone of the project of the scenario, and the one of the other project. */
    private static final String VERSION_OF_A = "6.0.0";
    private static final String VERSION_OF_B = "7.0.0";

    /** What the filter by project and by milestone returns for the two projects: four lists, then the two lists of the page list. */
    private static List<List<Long>> readAll(Scenario s, String b) {
        String a = s.projectId();
        return List.of(historyIds(s, a, null), historyIds(s, b, null), historyIds(s, a, VERSION_OF_A),
                historyIds(s, b, VERSION_OF_B), namedVersion(s, a, VERSION_OF_A), namedVersion(s, b, VERSION_OF_B));
    }

    /**
     * The rows among {@code ids} whose owner is a spec, task or criterion (free text) and that store no owner: a link of a
     * spec or criterion, or a deliverable of a spec or task.
     */
    private static List<Long> freeTextRowsWithoutOwner(Scenario s, List<Long> ids) {
        List<@Nullable Long> rows = s.ctx().jdbc().sql("SELECT id FROM history WHERE id IN (:ids) AND owner_key IS NULL AND (entity IN "
                + "('SPEC_TASK', 'CRITERION_LINK') OR (entity = 'DELIVERABLE' AND (SUBSTRING(entity_id FROM 1 FOR 5) = "
                + "'spec:' OR SUBSTRING(entity_id FROM 1 FOR 5) = 'task:'))) ORDER BY id")
                .param("ids", ids).query(Long.class).list();
        List<Long> nonNull = new ArrayList<>(rows.size());
        for (Long row : rows) {
            nonNull.add(Objects.requireNonNull(row));
        }
        return nonNull;
    }

    /**
     * What {@link #readAll} returns once the rows {@code withoutOwner} store no owner, from what it returned while every row
     * stored one: the same project lists ({@code history.project_id} still names the project), and the milestone lists and
     * the page lists without those rows.
     */
    private static List<List<Long>> withoutMilestones(List<List<Long>> stored, List<Long> withoutOwner) {
        List<List<Long>> out = new ArrayList<>();
        for (int i = 0; i < stored.size(); i++) {
            out.add(i < 2 ? stored.get(i)
                    : stored.get(i).stream().filter(id -> !withoutOwner.contains(id)).toList());
        }
        return out;
    }

    private static BatchOpInput.MilestoneItems items(@Nullable List<@Nullable String> issue,
            @Nullable List<@Nullable String> spec, @Nullable List<@Nullable String> task) {
        return new BatchOpInput.MilestoneItems(issue, spec, task);
    }

    @Test
    @DisplayName("the filter by project and by milestone gives every row to the project of its stored owner, also for ids of the other project that continue an id of this one; a link or deliverable row of a spec, task or criterion that stores no owner is in no milestone and, without its project id, in no project, while a row of an issue is still read by its key")
    void theFilterReadsTheStoredOwnerAndNeverGuessesAFreeTextOwner(Scenario s) {
        String other = otherProject(s);
        String scopes = "milestone_create";
        String actor = s.actorWith(scopes, "issue_update", "spec_update", "task_update");
        s.grant(actor, other, scopes, "issue_update", "spec_update", "task_update");
        // ids of the other project that continue an id of this project with | or @: the key of a row of this project also
        // starts with the shorter id
        String specA = save(s, "spec", s.code() + "-sp", s.specFields("a"), s.projectId());
        String specB = save(s, "spec", specA + "|x", s.specFields("b"), other);
        String taskA = save(s, "task", null, s.taskFields("a"), s.projectId());
        String taskB = save(s, "task", null, s.taskFields("b"), other);
        String criterionA = save(s, "criterion", s.code() + "-ca", s.criterionFields(VERSION_OF_A, "a"), s.projectId());
        String criterionB = save(s, "criterion", criterionA + "|x", s.criterionFields(VERSION_OF_B, "b"), other);
        String plainSpec = s.code() + "-dp";
        String longSpec = plainSpec + "@code_change:abc";
        save(s, "spec", plainSpec, s.specFields("plain"), s.projectId());
        save(s, "spec", longSpec, s.specFields("long"), other);
        String plainTask = s.code() + "-tp";
        String longTask = plainTask + "@code_change:abc";
        save(s, "task", plainTask, s.taskFields("plain"), s.projectId());
        save(s, "task", longTask, s.taskFields("long"), other);
        String issueA = save(s, "issue", null, s.issueFields("a"), s.projectId());
        String issueB = save(s, "issue", null, s.issueFields("b"), other);

        List<Long> rowsA = new ArrayList<>(List.of(recordCase(s, issueA), link(s, "issue_task", issueA, taskA),
                link(s, "spec_task", specA, taskA), link(s, "criterion_task", criterionA, taskA),
                deliver(s, "issue", issueA, Scenario.ref('a')), deliver(s, "spec", plainSpec, "abc@def"),
                deliver(s, "task", plainTask, "abc@def")));
        List<Long> rowsB = new ArrayList<>(List.of(recordCase(s, issueB), link(s, "issue_task", issueB, taskB),
                link(s, "spec_task", specB, taskB), link(s, "criterion_task", criterionB, taskB),
                deliver(s, "issue", issueB, Scenario.ref('b')), deliver(s, "spec", longSpec, "zzz"),
                deliver(s, "task", longTask, "zzz")));
        rowsA.add(amend(s, "spec", plainSpec, "abc@def"));
        rowsB.add(amend(s, "task", longTask, "zzz"));
        BatchService batch = s.bean(BatchService.class);
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), VERSION_OF_A,
                Scenario.REASON, false, null,
                items(List.of(issueA), List.of(specA, plainSpec), List.of(taskA, plainTask)),
                null)));
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(other, VERSION_OF_B, Scenario.REASON,
                false, null,
                items(List.of(issueB), List.of(specB, longSpec), List.of(taskB, longTask)),
                null)));

        List<List<Long>> stored = readAll(s, other);
        assertThat(stored.get(0)).as("the rows of the project A").containsAll(rowsA).doesNotContainAnyElementsOf(rowsB);
        assertThat(stored.get(1)).as("the rows of the project B").containsAll(rowsB).doesNotContainAnyElementsOf(rowsA);
        assertThat(stored.get(2)).as("the rows of the version of A").containsAll(rowsA)
                .doesNotContainAnyElementsOf(rowsB);
        assertThat(stored.get(3)).as("the rows of the version of B").containsAll(rowsB)
                .doesNotContainAnyElementsOf(rowsA);
        assertThat(stored.get(4)).as("the page list names the version of A for the rows of the filter")
                .containsExactlyInAnyOrderElementsOf(stored.get(2));
        assertThat(stored.get(5)).containsExactlyInAnyOrderElementsOf(stored.get(3));
        List<Long> rows = new ArrayList<>(rowsA);
        rows.addAll(rowsB);
        assertThat(freeTextRowsWithoutOwner(s, rows)).as("every free-text row stores its owner").isEmpty();
        List<String> projects = List.of(s.projectId(), other);
        s.ctx().jdbc().sql("UPDATE history SET owner_key = NULL WHERE MOD(id, 2) = 0 AND project_id IN (:projects)")
                .param("projects", projects).update();
        List<Long> halfWithoutOwner = freeTextRowsWithoutOwner(s, rows);
        assertThat(halfWithoutOwner).as("some of the free-text rows of the filter no longer store it").isNotEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT id FROM history WHERE id IN (:ids) AND owner_key IS NOT NULL AND entity IN "
                + "('SPEC_TASK', 'CRITERION_LINK', 'DELIVERABLE')").param("ids", rows).query(Long.class).list())
                .as("and some still do").isNotEmpty();
        List<List<Long>> half = readAll(s, other);
        assertThat(half).as("half of the rows store the owner: the rows that store none leave the milestones only")
                .isEqualTo(withoutMilestones(stored, halfWithoutOwner));
        assertThat(half.get(2)).as("a row of an issue without owner stays in the milestone by its key")
                .containsAll(rowsA.stream().filter(id -> !halfWithoutOwner.contains(id)).toList());

        s.ctx().jdbc().sql("UPDATE history SET owner_key = NULL WHERE project_id IN (:projects)")
                .param("projects", projects).update();
        List<Long> noneWithOwner = freeTextRowsWithoutOwner(s, rows);
        assertThat(readAll(s, other))
                .as("no row stores the owner: the rows of an issue are read by the key, the free-text rows by nothing")
                .isEqualTo(withoutMilestones(stored, noneWithOwner));

        // a row of an older ledger stores no project either: the free-text rows then belong to no project
        s.ctx().jdbc().sql("UPDATE history SET project_id = NULL WHERE id IN (:ids)").param("ids", rows).update();
        List<Long> issueRowsA = rowsA.stream().filter(id -> !noneWithOwner.contains(id)).toList();
        List<Long> issueRowsB = rowsB.stream().filter(id -> !noneWithOwner.contains(id)).toList();
        assertThat(historyIds(s, s.projectId(), null)).as("the project of the rows of A, read by the key of an issue only")
                .containsAll(issueRowsA).doesNotContainAnyElementsOf(noneWithOwner);
        assertThat(historyIds(s, other, null)).as("the decoys of B take none of the rows of A")
                .containsAll(issueRowsB).doesNotContainAnyElementsOf(noneWithOwner).doesNotContainAnyElementsOf(issueRowsA);
    }

    @Test
    @DisplayName("pageMeta resolves owning projects and milestones across all 11 entity types and long deliverable keys by the stored owner; without it, a row of an issue is read by its key and a free-text row has neither")
    void pageMetaResolvesProjectsAndVersionsByTheStoredOwner(Scenario s) {
        String other = otherProject(s);
        String actor = s.actorWith("milestone_create", "issue_update", "spec_update", "task_update");
        s.grant(actor, other, "milestone_create", "issue_update", "spec_update", "task_update");

        String issue1 = save(s, "issue", null, s.issueFields("i1"), s.projectId());
        String issue2 = save(s, "issue", null, s.issueFields("i2"), s.projectId());
        String spec = save(s, "spec", s.code() + "-pm-sp", s.specFields("sp"), s.projectId());
        String task = save(s, "task", null, s.taskFields("tk"), s.projectId());
        String criterion = save(s, "criterion", s.code() + "-pm-cr", s.criterionFields("8.0.0", "cr"), s.projectId());

        String specOther = save(s, "spec", spec + "@code_change:prefix", s.specFields("sp2"), other);
        String longRef = "x".repeat(140);

        List<Long> projectARows = new ArrayList<>();
        projectARows.add(Objects.requireNonNull(s.history(HistoryEntity.ISSUE, issue1).getFirst().id()));
        projectARows.add(Objects.requireNonNull(s.history(HistoryEntity.SPEC, spec).getFirst().id()));
        projectARows.add(Objects.requireNonNull(s.history(HistoryEntity.TASK, task).getFirst().id()));
        projectARows.add(Objects.requireNonNull(s.history(HistoryEntity.CRITERION, criterion).getFirst().id()));
        projectARows.add(recordCase(s, issue1));
        projectARows.add(link(s, "issue_task", issue1, task));
        projectARows.add(link(s, "issue_spec", issue1, spec));
        projectARows.add(link(s, "caused_by", issue1, issue2));
        List<Long> freeTextRows = new ArrayList<>(List.of(link(s, "spec_task", spec, task),
                link(s, "criterion_task", criterion, task)));
        projectARows.add(deliver(s, "issue", issue1, "ref-issue"));
        freeTextRows.add(deliver(s, "spec", spec, longRef));
        freeTextRows.add(deliver(s, "task", task, longRef));
        projectARows.addAll(freeTextRows);

        long otherLongDeliverable = deliver(s, "spec", specOther, "zzz");

        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(
                new BatchOpInput.Milestone(s.projectId(), "8.0.0", Scenario.REASON, false, null,
                        items(List.of(issue1), List.of(spec), List.of(task)), null),
                new BatchOpInput.Milestone(other, "9.0.0", Scenario.REASON, true, null,
                        items(null, List.of(specOther), null), null)));

        HistoryService historyService = s.bean(HistoryService.class);
        assertThat(historyService.pageMeta(List.of())).isEqualTo(new HistoryService.PageMeta(Map.of(), Map.of()));

        List<Long> allTargetIds = new ArrayList<>(projectARows);
        allTargetIds.add(otherLongDeliverable);
        List<HistoryView> page = historyService.history(new HistoryQuery(allTargetIds, null, null, null, null,
                null, null, null, null, null, null, 200, null)).items();
        HistoryService.PageMeta fastMeta = historyService.pageMeta(page);

        for (long id : projectARows) {
            assertThat(fastMeta.projects()).containsEntry(id, s.projectId());
            assertThat(fastMeta.milestones().get(id)).containsExactly("8.0.0");
        }
        assertThat(fastMeta.projects()).containsEntry(otherLongDeliverable, other);
        assertThat(fastMeta.milestones().get(otherLongDeliverable)).containsExactly("9.0.0");

        // the same rows without owner_key (rows of an older ledger that V28 could not give one owner)
        s.ctx().jdbc().sql("UPDATE history SET owner_key = NULL WHERE id IN (:ids)")
                .param("ids", allTargetIds).update();
        HistoryService.PageMeta withoutOwner = historyService.pageMeta(page);
        freeTextRows.add(otherLongDeliverable);
        for (long id : allTargetIds) {
            if (freeTextRows.contains(id)) {
                assertThat(withoutOwner.projects()).as("a free-text row without owner is about no entity")
                        .doesNotContainKey(id);
                assertThat(withoutOwner.milestones()).doesNotContainKey(id);
            } else {
                assertThat(withoutOwner.projects().get(id)).as("a row of an entity or an issue").isEqualTo(
                        fastMeta.projects().get(id));
                assertThat(withoutOwner.milestones().get(id)).isEqualTo(fastMeta.milestones().get(id));
            }
        }
    }

    @Test
    @DisplayName("Writes populate history.project_id directly across moves, cross-project links, batches, and corrections")
    void everyWritePopulatesProjectId(Scenario s) {
        String other = otherProject(s);
        String actor = s.actorWith("milestone_create", "issue_update", "spec_update", "task_update", "criterion_update",
                "criterion_create", "verify");
        s.grant(actor, other, "milestone_create", "issue_update", "spec_update", "task_update", "criterion_update",
                "criterion_create", "verify");

        String issue = save(s, "issue", null, s.issueFields("i"), s.projectId());
        String spec = save(s, "spec", s.code() + "-h2-sp", s.specFields("s"), s.projectId());
        String task = save(s, "task", null, s.taskFields("t"), s.projectId());
        String criterion = save(s, "criterion", s.code() + "-h2-cr", s.criterionFields("m", "h2"), s.projectId());

        // Move a free-text spec to other project via SaveService.EDIT
        var editedSpec = s.bean(SaveService.class).save(actor,
                s.edit("spec", spec, 1L, Map.of("project_id", other)));
        assertThat(s.historyRow(editedSpec.historyId()).projectId()).isEqualTo(other);

        // Transition spec in other project and issue in s.projectId()
        var specDone = s.bean(org.veridger.application.write.TransitionService.class).transition(actor,
                s.withEvidence(actor, s.move("spec", spec, editedSpec.version(), "COMPLETED", Scenario.EVIDENCE)));
        assertThat(s.historyRow(specDone.historyId()).projectId()).isEqualTo(other);

        long delivId = deliver(s, "issue", issue, Scenario.ref('p'));
        assertThat(s.historyRow(delivId).projectId()).isEqualTo(s.projectId());
        long amendId = amend(s, "issue", issue, Scenario.ref('p'));
        assertThat(s.historyRow(amendId).projectId()).isEqualTo(s.projectId());
        long caseId = recordCase(s, issue);
        assertThat(s.historyRow(caseId).projectId()).isEqualTo(s.projectId());

        // Cross-project link: spec_task -> spec's project (other); criterion_task -> criterion's project (s.projectId())
        long specTaskLink = link(s, "spec_task", spec, task);
        assertThat(s.historyRow(specTaskLink).projectId()).isEqualTo(other);
        long critTaskLink = s.bean(LinkService.class).link(actor,
                new LinkCommand(Scenario.uuid(), "criterion_task", criterion, task, Scenario.REASON, null)).historyId();
        assertThat(s.historyRow(critTaskLink).projectId()).isEqualTo(s.projectId());

        // Canonical issue relation across projects: when second issue id < first issue id, owner is second (other)
        String otherIssue = save(s, "issue", null, s.issueFields("oi"), other);
        String firstArg = issue.compareTo(otherIssue) > 0 ? issue : otherIssue;
        String secondArg = issue.compareTo(otherIssue) > 0 ? otherIssue : issue;
        String expectedOwnerProject = issue.compareTo(otherIssue) > 0 ? other : s.projectId();
        long relLink = link(s, "same_family", firstArg, secondArg);
        assertThat(s.historyRow(relLink).projectId()).isEqualTo(expectedOwnerProject);

        // Batch: deferred RecordCase + Milestone link/unlink
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(
                new BatchOpInput.RecordCase(issue, "batched case", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Milestone(s.projectId(), "10.0.0", Scenario.REASON, true, null,
                        items(List.of(issue), null, null), null)));
        assertThat(s.ctx().jdbc().sql("SELECT project_id FROM history WHERE entity = 'ISSUE_CASE' AND entity_id LIKE :key")
                .param("key", issue + "|%").query(String.class).list()).containsOnly(s.projectId());
        assertThat(s.history(HistoryEntity.ISSUE, issue)).extracting(HistoryEntry::projectId).containsOnly(s.projectId());

        // CorrectOperation on keyed row preserves projectId, and on legacy null projectId row resolves primary project
        long keyedCorrect = s.bean(CorrectService.class).correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), delivId, Scenario.REASON)).historyId();
        assertThat(s.historyRow(keyedCorrect).projectId()).isEqualTo(s.projectId());

        s.ctx().jdbc().sql("UPDATE history SET project_id = NULL WHERE id = ?").param(specTaskLink).update();
        long legacyCorrect = s.bean(CorrectService.class).correct(actor,
                new CorrectCommand(Scenario.uuid(), specTaskLink, Scenario.REASON)).historyId();
        assertThat(s.historyRow(legacyCorrect).projectId()).isEqualTo(other);
    }
}
