// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.CodesQuery;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.Page;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveService;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.PageCursor;
import org.veridger.testing.TestOwners;

/**
 * the read side of the services. The cursor of a list of codes, the project of a
 * history row whose entity has a {@code |} or an {@code @} in its id, a null in the list of history ids, and the one
 * constructor of {@link DetailService}.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ReadEdgeCasesTest {

    private static final String GROUP = "ISSUE_CATEGORY";

    private static CodeCommand code(String code, int order, @Nullable String state) {
        return new CodeCommand(GROUP, code, "이름 " + code, "Name " + code, null, null, order, state);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8565")
    @Test
    @DisplayName("a cursor whose code was retired after the page was read goes on with the codes after it; a cursor that names no code is refused")
    void theCursorOfARetiredCodeStillHasItsPlace(Scenario s) {
        CommonCodeService codes = s.bean(CommonCodeService.class);
        CatalogService catalog = s.bean(CatalogService.class);
        String tag = s.code().toLowerCase(Locale.ROOT);
        for (int i = 1; i <= 3; i++) {
            codes.set(code("r9_" + tag + "_" + i, 900 + i, null), TestOwners.OWNER);
        }
        int active = catalog.codes(new CodesQuery(GROUP, null, 1000, null)).items().size();
        Page<CodeView> first = catalog.codes(new CodesQuery(GROUP, null, active - 1, null));
        assertThat(first.truncated()).isTrue();
        CodeView lastOfFirst = first.items().getLast();
        codes.set(code(lastOfFirst.code(), lastOfFirst.sortOrder(), "INACTIVE"), TestOwners.OWNER);

        Page<CodeView> second = catalog.codes(new CodesQuery(GROUP, null, active - 1, first.nextCursor()));

        assertThat(second.items()).as("the one code that came after the retired one").extracting(CodeView::code)
                .containsExactly("r9_" + tag + "_3");
        assertThat(second.truncated()).isFalse();

        String unknown = s.bean(Cursors.class).encode(PageCursor.Kind.CODES, List.of(GROUP, false), null,
                GROUP + ":no_such_code_" + tag);
        ValidationException refused = (ValidationException) Expect.failure(
                () -> catalog.codes(new CodesQuery(GROUP, null, 10, unknown)), ValidationCode.VALIDATION_FAILED);
        assertThat(refused.args()).containsExactly("cursor");
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
    }

    private static List<String> entityIds(Scenario s, String project) {
        return s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null, project, null,
                null, null, null, null, 1000, null)).items().stream().map(HistoryView::entityId).toList();
    }

    /** A second project on which the author may write. */
    private static String otherProject(Scenario s) {
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue", "spec", "task", "deliverable");
        return other;
    }

    private static String save(Scenario s, String entity, @Nullable String id, Map<String, String> fields, String project) {
        fields.put("project_id", project);
        if ("criterion".equals(entity)) {
            String ms = fields.get("milestone");
            if (ms != null && s.bean(org.veridger.database.repository.MilestoneRepository.class).find(project, ms)
                    .isEmpty()) {
                s.bean(org.veridger.application.admin.MilestoneService.class).add(project, ms, null);
            }
        }
        return s.bean(SaveService.class).save(Scenario.AUTHOR, s.create(entity, id, fields)).id();
    }

    private static String link(Scenario s, String kind, String a, String b) {
        return s.bean(LinkService.class)
                .link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), kind, a, b, Scenario.REASON, null)).id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8566")
    @Test
    @DisplayName("the link of a criterion whose id continues the id of a criterion of another project with | is not a row of that project")
    void aCriterionLinkBelongsToTheProjectOfItsCriterion(Scenario s) {
        String other = otherProject(s);
        String shortId = s.code() + "-c9";
        String longId = shortId + "|x";
        save(s, "criterion", shortId, s.criterionFields("m", "a"), s.projectId());
        save(s, "criterion", longId, s.criterionFields("m", "b"), other);
        String task = save(s, "task", null, s.taskFields("t"), other);
        String linkId = link(s, "criterion_task", longId, task);

        assertThat(entityIds(s, other)).contains(linkId);
        assertThat(entityIds(s, s.projectId())).doesNotContain(linkId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8567")
    @Test
    @DisplayName("the link of a spec whose id continues the id of a spec of another project with | is not a row of that project")
    void aSpecTaskLinkBelongsToTheProjectOfItsSpec(Scenario s) {
        String other = otherProject(s);
        String shortId = s.code() + "-sp";
        String longId = shortId + "|x";
        save(s, "spec", shortId, s.specFields("short"), s.projectId());
        save(s, "spec", longId, s.specFields("long"), other);
        String task = save(s, "task", null, s.taskFields("t"), other);
        String linkId = link(s, "spec_task", longId, task);

        assertThat(entityIds(s, other)).contains(linkId);
        assertThat(entityIds(s, s.projectId())).doesNotContain(linkId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8568")
    @Test
    @DisplayName("the deliverable of a spec whose id continues the id of a spec of another project with @ is not a row of that project")
    void aDeliverableBelongsToTheProjectOfItsSpec(Scenario s) {
        String other = otherProject(s);
        String shortId = s.code() + "-sd";
        String longId = shortId + "@x";
        save(s, "spec", shortId, s.specFields("short"), s.projectId());
        save(s, "spec", longId, s.specFields("long"), other);
        String ref = Scenario.ref('d');
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.deliverableCommand("spec", longId, ref)));
        String key = HistoryKey.deliverableEntityId("spec", longId, "code_change", ref);

        assertThat(entityIds(s, other)).contains(key);
        assertThat(entityIds(s, s.projectId())).doesNotContain(key);
    }

    /** The keys of the history rows of two deliverables with one reference: of a spec, and of the spec named "spec:" and its id. */
    private record DeliverableKeys(String plain, String prefixed) {

        static DeliverableKeys recorded(Scenario s, String plainId, String prefixedId, String ref) {
            var service = s.bean(RecordDeliverableService.class);
            for (String id : List.of(plainId, prefixedId)) {
                service.recordDeliverable(Scenario.AUTHOR,
                        s.withEvidence(Scenario.AUTHOR, s.deliverableCommand("spec", id, ref)));
            }
            return new DeliverableKeys(HistoryKey.deliverableEntityId("spec", plainId, "code_change", ref),
                    HistoryKey.deliverableEntityId("spec", prefixedId, "code_change", ref));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8569")
    @ParameterizedTest
    @ValueSource(strings = {"dddddddddddddddddddddddddddddddddddddddd", "LONG"})
    @DisplayName("the deliverable of a spec belongs to the project of that spec, not to the project of a spec whose id is the spec: key prefix and the id")
    void aDeliverableKeyIsNotTheChildOfASpecNamedLikeItsPrefix(String refKind, Scenario s) {
        String other = otherProject(s);
        String plainId = s.code() + "-sk";
        String prefixedId = "spec:" + plainId;
        String ref = "LONG".equals(refKind) ? "x".repeat(300) : refKind;
        save(s, "spec", plainId, s.specFields("plain"), s.projectId());
        save(s, "spec", prefixedId, s.specFields("prefixed"), other);
        DeliverableKeys keys = DeliverableKeys.recorded(s, plainId, prefixedId, ref);

        assertThat(entityIds(s, s.projectId())).contains(keys.plain()).doesNotContain(keys.prefixed());
        assertThat(entityIds(s, other)).contains(keys.prefixed()).doesNotContain(keys.plain());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8570")
    @ParameterizedTest
    @ValueSource(strings = {"dddddddddddddddddddddddddddddddddddddddd", "LONG"})
    @DisplayName("the deliverable of a spec is a row of the version of that spec, not of the version of a spec whose id is the spec: key prefix and the id")
    void aDeliverableKeyBelongsToTheVersionOfItsSpec(String refKind, Scenario s) {
        String other = otherProject(s);
        String plainId = s.code() + "-sv";
        String prefixedId = "spec:" + plainId;
        String ref = "LONG".equals(refKind) ? "x".repeat(300) : refKind;
        save(s, "spec", plainId, s.specFields("plain"), s.projectId());
        save(s, "spec", prefixedId, s.specFields("prefixed"), other);
        String actor = s.actorWith("milestone_create", "spec_update");
        s.grant(actor, other, "milestone_create", "spec_update");
        var batch = s.bean(BatchService.class);
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "1.0.0",
                Scenario.REASON, true, null,
                new BatchOpInput.MilestoneItems(null, List.of(plainId), null), null)));
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(other, "1.0.0", Scenario.REASON,
                true, null, new BatchOpInput.MilestoneItems(null, List.of(prefixedId), null),
                null)));
        DeliverableKeys keys = DeliverableKeys.recorded(s, plainId, prefixedId, ref);

        assertThat(versionEntityIds(s, s.projectId())).contains(keys.plain()).doesNotContain(keys.prefixed());
        assertThat(versionEntityIds(s, other)).contains(keys.prefixed()).doesNotContain(keys.plain());
    }

    private static Map<String, String> fieldsOf(Scenario s, String target, String title) {
        return "spec".equals(target) ? s.specFields(title) : s.taskFields(title);
    }

    private static void deliver(Scenario s, String target, String id, String kind, String ref) {
        var command = s.deliverableCommand(target, id, ref);
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordDeliverableCommand(command.operationKey(),
                        command.targetEntity(), command.targetId(), kind, command.deliverableRef(), command.reason(),
                        command.location(), command.summary(), command.checkRef(), command.checkResult(),
                        command.checkedAt(), command.markDone(), command.attachmentId())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8571")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    @DisplayName("a deliverable whose reference holds @ is a row of its own spec or task, not of one whose id continues the id with @<kind>:<text> in another project")
    void aDeliverableReferenceWithAtDoesNotMoveTheRowToALongerId(String target, Scenario s) {
        String other = otherProject(s);
        String plainId = s.code() + "-" + target + "-d80";
        String longId = plainId + "@code_change:abc";
        save(s, target, plainId, fieldsOf(s, target, "plain"), s.projectId());
        save(s, target, longId, fieldsOf(s, target, "long"), other);
        deliver(s, target, plainId, "code_change", "abc@def");
        String key = HistoryKey.deliverableEntityId(target, plainId, "code_change", "abc@def");

        assertThat(entityIds(s, s.projectId())).contains(key);
        assertThat(entityIds(s, other)).doesNotContain(key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8572")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    @DisplayName("a deliverable whose reference reads as the kind and the reference of a deliverable of a longer id in another project stays a row of its own project")
    void aDeliverableReferenceThatReadsAsAnotherKeyKeepsItsOwner(String target, Scenario s) {
        String other = otherProject(s);
        String plainId = s.code() + "-" + target + "-d81";
        String longId = plainId + "@code_change:abc";
        save(s, target, plainId, fieldsOf(s, target, "plain"), s.projectId());
        save(s, target, longId, fieldsOf(s, target, "long"), other);
        deliver(s, target, plainId, "code_change", "abc@document:def");
        deliver(s, target, longId, "document", "zzz");
        String plainKey = HistoryKey.deliverableEntityId(target, plainId, "code_change", "abc@document:def");
        String longKey = HistoryKey.deliverableEntityId(target, longId, "document", "zzz");

        assertThat(entityIds(s, s.projectId())).contains(plainKey).doesNotContain(longKey);
        assertThat(entityIds(s, other)).contains(longKey).doesNotContain(plainKey);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8573")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    @DisplayName("the same deliverable is a row of the version of its own spec or task, not of the version of one whose id continues the id with @<kind>:<text>")
    void aDeliverableReferenceWithAtBelongsToTheVersionOfItsOwner(String target, Scenario s) {
        String other = otherProject(s);
        String plainId = s.code() + "-" + target + "-d82";
        String longId = plainId + "@code_change:abc";
        save(s, target, plainId, fieldsOf(s, target, "plain"), s.projectId());
        save(s, target, longId, fieldsOf(s, target, "long"), other);
        String actor = s.actorWith("milestone_create", target + "_update");
        s.grant(actor, other, "milestone_create", target + "_update");
        var batch = s.bean(BatchService.class);
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "1.0.0",
                Scenario.REASON, true, null, milestoneItems(target, plainId), null)));
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(other, "1.0.0", Scenario.REASON,
                true, null, milestoneItems(target, longId), null)));
        deliver(s, target, plainId, "code_change", "abc@def");
        String key = HistoryKey.deliverableEntityId(target, plainId, "code_change", "abc@def");

        assertThat(versionEntityIds(s, s.projectId())).contains(key);
        assertThat(versionEntityIds(s, other)).doesNotContain(key);
    }

    private static BatchOpInput.MilestoneItems milestoneItems(String target, String id) {
        return "spec".equals(target) ? new BatchOpInput.MilestoneItems(null, List.of(id), null)
                : new BatchOpInput.MilestoneItems(null, null, List.of(id));
    }

    private static List<Long> historyIds(Scenario s, String project, @Nullable String version) {
        return s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null, project, null, null,
                null, null, null, 1000, null), DateRange.NONE, false, version).items().stream().map(HistoryView::id)
                .toList();
    }

    /** One item of each linkable kind in a milestone of {@code project}. */
    private static void inMilestone(Scenario s, String actor, String project, String milestone, String issue, String spec,
            String task) {
        s.bean(BatchService.class).batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(project,
                milestone, Scenario.REASON, false, null,
                new BatchOpInput.MilestoneItems(List.of(issue), List.of(spec), List.of(task)),
                null)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8574")
    @Test
    @DisplayName("the rows about an issue, a spec, a task and a criterion (cases, links, deliverables) are the rows of the project and of the milestone of the entity they are about, and of no other")
    void theRowsAboutAnEntityBelongToItsProjectAndVersion(Scenario s) {
        String other = otherProject(s);
        String actor = s.actorWith("milestone_create", "issue_update", "spec_update", "task_update");
        s.grant(actor, other, "milestone_create", "issue_update", "spec_update", "task_update");
        String issueA = save(s, "issue", null, s.issueFields("a"), s.projectId());
        String specA = save(s, "spec", s.code() + "-sa", s.specFields("a"), s.projectId());
        String taskA = save(s, "task", null, s.taskFields("a"), s.projectId());
        String criterionA = save(s, "criterion", s.code() + "-ca", s.criterionFields("2.0.0", "a"), s.projectId());
        String issueB = save(s, "issue", null, s.issueFields("b"), other);
        String specB = save(s, "spec", s.code() + "-sb", s.specFields("b"), other);
        String taskB = save(s, "task", null, s.taskFields("b"), other);
        String criterionB = save(s, "criterion", s.code() + "-cb", s.criterionFields("3.0.0", "b"), other);
        inMilestone(s, actor, s.projectId(), "2.0.0", issueA, specA, taskA);
        inMilestone(s, actor, other, "3.0.0", issueB, specB, taskB);
        LinkService links = s.bean(LinkService.class);
        List<Long> rowsA = List.of(
                s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                        new RecordCaseCommand(Scenario.uuid(), issueA, "seen", Scenario.REASON, null, null, null))
                        .historyId(),
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issueA, taskA,
                        Scenario.REASON, null)).historyId(),
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", specA, taskA,
                        Scenario.REASON, null)).historyId(),
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", criterionA, taskA,
                        Scenario.REASON, null)).historyId(),
                s.deliver(Scenario.AUTHOR, issueA, Scenario.ref('a')).historyId());
        List<Long> rowsB = List.of(
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issueB, taskB,
                        Scenario.REASON, null)).historyId(),
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", specB, taskB,
                        Scenario.REASON, null)).historyId(),
                links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", criterionB, taskB,
                        Scenario.REASON, null)).historyId(),
                s.deliver(Scenario.AUTHOR, issueB, Scenario.ref('b')).historyId());

        assertThat(historyIds(s, s.projectId(), null)).containsAll(rowsA).doesNotContainAnyElementsOf(rowsB);
        assertThat(historyIds(s, other, null)).containsAll(rowsB).doesNotContainAnyElementsOf(rowsA);
        assertThat(historyIds(s, s.projectId(), "2.0.0")).containsAll(rowsA).doesNotContainAnyElementsOf(rowsB);
        assertThat(historyIds(s, other, "3.0.0")).containsAll(rowsB).doesNotContainAnyElementsOf(rowsA);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8575")
    @Test
    @DisplayName("the rows of the filter by milestone are the rows whose list of milestones names it (the filter and the list of a page read the same ownership)")
    void theFilterByVersionAndTheVersionsOfARowAgree(Scenario s) {
        String actor = s.actorWith("milestone_create", "issue_update", "spec_update", "task_update");
        String issue = save(s, "issue", null, s.issueFields("v"), s.projectId());
        String spec = save(s, "spec", s.code() + "-sv2", s.specFields("v"), s.projectId());
        String task = save(s, "task", null, s.taskFields("v"), s.projectId());
        String criterion = save(s, "criterion", s.code() + "-cv2", s.criterionFields("4.0.0", "v"), s.projectId());
        String lonely = save(s, "task", null, s.taskFields("lonely"), s.projectId());
        LinkService links = s.bean(LinkService.class);
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "issue_task", issue, task, Scenario.REASON, null));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "spec_task", spec, task, Scenario.REASON, null));
        links.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "criterion_task", criterion, task, Scenario.REASON, null));
        s.deliver(Scenario.AUTHOR, issue, Scenario.ref('v'));
        s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.deliverableCommand("spec", spec, Scenario.ref('w'))));
        BatchService batch = s.bean(BatchService.class);
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "4.0.0",
                Scenario.REASON, false, null,
                new BatchOpInput.MilestoneItems(List.of(issue), List.of(spec), null), null)));
        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "5.0.0",
                Scenario.REASON, true, null,
                new BatchOpInput.MilestoneItems(null, null, List.of(lonely)), null)));
        List<HistoryView> all = s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                s.projectId(), null, null, null, null, null, 1000, null)).items();
        Map<Long, List<String>> milestonesOfRows = s.bean(HistoryService.class).pageMeta(all).milestones();

        for (String milestone : List.of("4.0.0", "5.0.0")) {
            List<Long> named = all.stream().map(HistoryView::id)
                    .filter(id -> milestonesOfRows.getOrDefault(id, List.of()).contains(milestone)).toList();
            assertThat(named).as(milestone).isNotEmpty();
            assertThat(historyIds(s, s.projectId(), milestone)).as(milestone).containsExactlyInAnyOrderElementsOf(named);
        }
    }

    private static List<String> versionEntityIds(Scenario s, String project) {
        return s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null, project, null,
                null, null, null, null, 1000, null), DateRange.NONE, false, "1.0.0").items().stream()
                .map(HistoryView::entityId).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8576")
    @Test
    @DisplayName("a null in the list of history ids is VALIDATION_FAILED on ids, not an internal error")
    void aNullIdIsAValidationFailure(Scenario s) {
        List<@Nullable Long> ids = Arrays.asList(1L, null);

        Throwable failure = catchThrowable(() -> s.bean(HistoryService.class).history(new HistoryQuery(ids, null, null,
                null, null, null, null, null, null, null, null, 1000, null)));

        assertThat(failure).as("a business failure, not %s", failure).isInstanceOf(ValidationException.class);
        ValidationException refused = (ValidationException) failure;
        assertThat(refused.args()).containsExactly("ids");
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8577")
    @Test
    @DisplayName("DetailService has the one constructor that the container calls, none that leaves the criteria out")
    void detailServiceHasOneConstructor() {
        assertThat(Arrays.stream(DetailService.class.getDeclaredConstructors())
                .filter(c -> Modifier.isPublic(c.getModifiers()))).hasSize(1);
    }
}
