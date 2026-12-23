// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.DeliverableScreens;
import org.veridger.application.admin.DeliverableScreens.DeliverableRequest;
import org.veridger.application.admin.ListScreens.ListScreen;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.PageModel;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.read.Cursors;
import org.veridger.application.read.DateRange;
import org.veridger.application.read.DeliverableService;
import org.veridger.application.read.DeliverableService.DeliverableDetail;
import org.veridger.application.read.DeliverableService.DeliverableItem;
import org.veridger.application.read.DeliverableService.DeliverablesQuery;
import org.veridger.application.read.Page;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.PageCursor;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;

/**
 * DLM-01 to DLM-07: the deliverables of every project as the console lists them and shows one of them; the project of a row is the
 * project of its target, and the list reads no attachment file.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableScreensTest {

    private static final DateRange NO_DATES = DateRange.NONE;

    /** A deliverable kind that the owner retired: old rows keep it, so the filter accepts it. */
    private static final String RETIRED_KIND = "dlm_retired_kind";

    /**
     * The project of the class with the deliverables of {@link #record(Scenario)}, and one other project. They are shared by the
     * tests (which run one after the other) so that the class adds two projects to the schema of the application tests, not one per
     * test; a test that adds a row keeps it out of the rows the others count.
     */
    private static @Nullable Scenario shared;
    private static @Nullable Recorded recorded;
    private static @Nullable String other;

    @BeforeAll
    static void sharedProjects(Scenario s) {
        shared = s;
        recorded = record(s);
        other = s.otherProject();
    }

    /** The deliverables of one scenario: an issue (with a passed check and an attachment), a spec and a task. */
    private record Recorded(String issue, String spec, String task, long issueRow, long specRow, long taskRow) {
    }

    private static Recorded record(Scenario s) {
        String issue = s.newIssue("issue with a deliverable").id();
        String spec = s.newSpec("spec with a deliverable").id();
        String task = s.newTask("task with a deliverable").id();
        RecordDeliverableService service = s.bean(RecordDeliverableService.class);
        s.ctx().clock().set(Instant.parse("2026-11-06T10:00:00Z"));
        long issueRow = service.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue, "code_change", Scenario.ref('a'), Scenario.REASON, "repo/main",
                "Fix of the issue", "https://ci.example/runs/1", "passed", "2026-11-06T09:00:00Z", null)))
                .deliverableId();
        // a deliverable without an attachment: the record tools require one for a new deliverable, so it is a row as an
        // import leaves it
        long specRow = s.ctx().tx(() -> {
            long id = s.bean(IdAllocator.class).next(Counter.DELIVERABLE);
            s.bean(DeliverableRepository.class).insert(Deliverable.record(id, DeliverableTarget.SPEC, spec,
                    CodeValue.of("document"), "doc-" + id, null, "Spec document", null, null, null, null,
                    AuthorId.of(Scenario.AUTHOR), Instant.parse("2026-11-07T10:00:00Z")));
            return id;
        });
        s.ctx().clock().set(Instant.parse("2026-11-08T10:00:00Z"));
        long taskRow = service.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "task", task, "code_change", Scenario.ref('b'), Scenario.REASON, null, "Task change",
                "https://ci.example/runs/2", "failed", "2026-11-08T09:00:00Z", null))).deliverableId();
        return new Recorded(issue, spec, task, issueRow, specRow, taskRow);
    }

    private static DeliverableRequest request(@Nullable String project, @Nullable String milestone,
            @Nullable String target, @Nullable String kind, @Nullable String check, @Nullable String attachment,
            @Nullable String targetId) {
        return new DeliverableRequest(project, milestone, target, kind, check, attachment, targetId, 50, null);
    }

    private static DeliverableRequest movingSpec(String project, String spec) {
        return request(project, null, null, null, null, null, spec);
    }

    private static DeliverableRequest inProject(Scenario s) {
        return request(s.projectId(), null, null, null, null, null, null);
    }

    private static List<Long> ids(ListScreen<DeliverableItem> screen) {
        return Objects.requireNonNull(screen.page()).items().stream().map(DeliverableItem::id).toList();
    }

    private static List<Long> ids(Page<DeliverableItem> page) {
        return page.items().stream().map(DeliverableItem::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8197")
    @Test
    @DisplayName("DLM-01: the list of a project holds its deliverables newest first, each with its target, the project and title of "
            + "the target, kind, check and attachment; every filter narrows it; without a project every project is listed; the "
            + "choices of the filters and the names of the projects are beside the rows")
    void dlm01_listAndFilters() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        String otherProject = Objects.requireNonNull(other);
        DeliverableScreens screens = s.bean(DeliverableScreens.class);

        ListScreen<DeliverableItem> all = screens.deliverables(inProject(s), NO_DATES);

        assertThat(ids(all)).containsExactly(r.taskRow(), r.specRow(), r.issueRow());
        assertThat(Objects.requireNonNull(all.page()).matchingCount()).isEqualTo(3L);
        DeliverableItem issueItem = all.page().items().get(2);
        assertThat(issueItem.target()).isEqualTo("issue");
        assertThat(issueItem.targetId()).isEqualTo(r.issue());
        assertThat(issueItem.projectId()).isEqualTo(s.projectId());
        assertThat(issueItem.targetTitle()).isEqualTo("issue with a deliverable");
        assertThat(issueItem.kind()).isEqualTo("code_change");
        assertThat(issueItem.summary()).isEqualTo("Fix of the issue");
        assertThat(issueItem.checkResult()).isEqualTo("passed");
        assertThat(issueItem.attachmentId()).isNotNull();
        assertThat(issueItem.by()).isEqualTo(Scenario.AUTHOR);
        assertThat(issueItem.at()).isEqualTo(Instant.parse("2026-11-06T10:00:00Z"));
        DeliverableItem specItem = all.page().items().get(1);
        assertThat(specItem.target()).isEqualTo("spec");
        assertThat(specItem.checkResult()).isNull();
        assertThat(specItem.attachmentId()).isNull();
        assertThat(all.choice().selected()).isEqualTo(s.projectId());
        assertThat(all.data()).containsEntry("targets", List.of("issue", "spec", "task"))
                .containsEntry("checks", List.of("passed", "failed", "cancelled", "none"))
                .containsEntry("attachmentChoices", List.of("yes", "no"));
        assertThat(all.data().get("kinds")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(CodeView.class))
                .extracting(CodeView::code).contains("code_change", "document").allMatch(code -> !code.isEmpty());
        assertThat(all.data().get("projectNames")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsKeys(s.projectId(), otherProject);
        assertThat(all.sessions()).isNotNull();

        assertThat(ids(screens.deliverables(request(s.projectId(), null, "spec", null, null, null, null),
                NO_DATES))).containsExactly(r.specRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, "document", null, null, null),
                NO_DATES))).containsExactly(r.specRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, "passed", null, null),
                NO_DATES))).containsExactly(r.issueRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, "failed", null, null),
                NO_DATES))).containsExactly(r.taskRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, "cancelled", null, null),
                NO_DATES))).isEmpty();
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, "none", null, null),
                NO_DATES))).containsExactly(r.specRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, null, "yes", null),
                NO_DATES))).containsExactly(r.taskRow(), r.issueRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, null, "no", null),
                NO_DATES))).containsExactly(r.specRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, null, null, r.task()),
                NO_DATES))).containsExactly(r.taskRow());
        assertThat(ids(screens.deliverables(request(s.projectId(), null, null, null, null, null,
                r.task().substring(0, r.task().length() - 1)), NO_DATES))).as("the id is matched exactly").isEmpty();
        assertThat(ids(screens.deliverables(request(otherProject, null, null, null, null, null, null), NO_DATES)))
                .as("another project lists none of them").doesNotContain(r.issueRow(), r.specRow(), r.taskRow());
        ListScreen<DeliverableItem> everyProject = screens.deliverables(request(null, null, null, null, null, null, r.issue()),
                NO_DATES);
        assertThat(ids(everyProject)).containsExactly(r.issueRow());
        assertThat(everyProject.choice().projects()).extracting(ProjectView::id).contains(s.projectId(), otherProject);
        assertThat(ids(screens.deliverables(request("   ", null, null, null, null, null, r.spec()), NO_DATES)))
                .as("a blank project is every project").containsExactly(r.specRow());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8198")
    @Test
    @DisplayName("DLM-02: the project of a deliverable is the project of its target: a spec with a free-form id that names the first "
            + "project, moved to another project, lists its deliverable under the other project only")
    void dlm02_theProjectIsReadFromTheTarget() {
        Scenario s = Objects.requireNonNull(shared);
        String target = Objects.requireNonNull(other);
        s.grant(Scenario.AUTHOR, target, "spec", "deliverable");
        SaveService saves = s.bean(SaveService.class);
        SaveResult spec = saves.save(Scenario.AUTHOR, s.create("spec", s.projectId() + "-moving-spec",
                s.specFields("moving spec")));
        long row = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordDeliverableCommand(Scenario.uuid(), "spec", spec.id(), "document", "doc-moving", Scenario.REASON,
                        null, "Moving document", null, null, null, false))).deliverableId();
        DeliverableScreens screens = s.bean(DeliverableScreens.class);
        assertThat(ids(screens.deliverables(movingSpec(s.projectId(), spec.id()), NO_DATES))).containsExactly(row);

        saves.save(Scenario.AUTHOR, s.edit("spec", spec.id(), s.spec(spec.id()).version(), Map.of("project_id", target)));

        assertThat(ids(screens.deliverables(movingSpec(s.projectId(), spec.id()), NO_DATES))).isEmpty();
        ListScreen<DeliverableItem> moved = screens.deliverables(movingSpec(target, spec.id()), NO_DATES);
        assertThat(ids(moved)).containsExactly(row);
        assertThat(Objects.requireNonNull(moved.page()).items().getFirst().projectId()).isEqualTo(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8199")
    @Test
    @DisplayName("DLM-03: a milestone of the project narrows the list to the deliverables of its issues, specs and tasks; an "
            + "unknown milestone is an empty page; a milestone without a project is refused; the milestones of the project are "
            + "the choices of its filter")
    void dlm03_milestone() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "1.0", null);
        milestones.changeItemMilestone(HistoryEntity.ISSUE, r.issue(), "1.0", true);
        milestones.changeItemMilestone(HistoryEntity.TASK, r.task(), "1.0", true);
        DeliverableScreens screens = s.bean(DeliverableScreens.class);

        ListScreen<DeliverableItem> inMilestone = screens.deliverables(request(s.projectId(), "1.0", null, null, null, null,
                null), NO_DATES);

        assertThat(ids(inMilestone)).containsExactly(r.taskRow(), r.issueRow());
        assertThat(Objects.requireNonNull(inMilestone.page()).matchingCount()).isEqualTo(2L);
        assertThat(inMilestone.data()).containsEntry("milestoneOptions", List.of("1.0")).containsEntry("milestoneListed", true);
        Page<DeliverableItem> unknown = Objects.requireNonNull(screens.deliverables(request(s.projectId(), "9.9", null,
                null, null, null, null), NO_DATES).page());
        assertThat(unknown.items()).isEmpty();
        assertThat(unknown.matchingCount()).isZero();
        assertThatThrownBy(() -> screens.deliverables(request(null, "1.0", null, null, null, null, null), NO_DATES))
                .isInstanceOf(ValidationException.class).satisfies(failure -> assertThat(((ValidationException) failure)
                        .issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8200")
    @Test
    @DisplayName("DLM-04: the pages of the list follow each other by cursor (newest first, each row once, the count on every page); "
            + "a cursor with other filters (another target kind, another milestone), of another list, or damaged is refused")
    void dlm04_paging() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        DeliverableService service = s.bean(DeliverableService.class);
        List<Long> walked = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            Page<DeliverableItem> page = service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null,
                    null, 2, cursor), NO_DATES);
            assertThat(page.matchingCount()).isEqualTo(3L);
            walked.addAll(ids(page));
            cursor = page.nextCursor();
            assertThat(page.truncated()).isEqualTo(cursor != null);
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(2);
        assertThat(walked).containsExactly(r.taskRow(), r.specRow(), r.issueRow());
        String next = service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null, null, 2, null),
                NO_DATES).nextCursor();
        assertRefused(() -> service.deliverables(new DeliverablesQuery(s.projectId(), null, "spec", null, null, null, null, 2,
                next), NO_DATES), ValidationReason.CURSOR_OTHER_FILTERS);
        assertRefused(() -> service.deliverables(new DeliverablesQuery(s.projectId(), "9.9", null, null, null, null, null, 2,
                next), NO_DATES), ValidationReason.CURSOR_OTHER_FILTERS);
        String history = s.bean(Cursors.class).encode(PageCursor.Kind.HISTORY, List.of(), null, "1");
        assertRefused(() -> service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null, null, 2,
                history), NO_DATES), ValidationReason.CURSOR_OTHER_LIST);
        assertRefused(() -> service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null, null, 2,
                "garbage"), NO_DATES), ValidationReason.CURSOR_DAMAGED);
    }

    private static ValidationIssue firstIssueOf(Runnable call) {
        try {
            call.run();
        } catch (ValidationException refused) {
            return refused.issues().getFirst();
        }
        throw new AssertionError("the call was not refused");
    }

    private static void assertRefused(Runnable call, ValidationReason reason) {
        assertThatThrownBy(call::run).isInstanceOf(ValidationException.class)
                .satisfies(failure -> assertThat(((ValidationException) failure).issues().getFirst().reason()).isEqualTo(reason));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8201")
    @Test
    @DisplayName("DLM-05: a filter value that is not one of its closed set, a kind that is not a code, a code that is no deliverable "
            + "kind (naming the kinds, the retired one too) and a target id over 120 characters are refused; a retired kind and a "
            + "target id of 120 characters are accepted")
    void dlm05_invalidFilters() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        DeliverableService service = s.bean(DeliverableService.class);

        assertRefused(() -> query(service, s, "criterion", null, null, null, null), ValidationReason.UNKNOWN_VALUE);
        assertRefused(() -> query(service, s, null, "not a code", null, null, null), ValidationReason.MUST_MATCH);
        s.bean(CommonCodeService.class).set(new CodeCommand("DELIVERABLE_KIND", RETIRED_KIND, "옛 종류", "Old kind", null, null,
                90, "INACTIVE"), TestOwners.OWNER);
        ValidationIssue unknownKind = firstIssueOf(() -> query(service, s, null, "no_such_kind", null, null, null));
        assertThat(unknownKind.path()).isEqualTo("kind");
        assertThat(unknownKind.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(unknownKind.allowed()).as("the codes of the group, the retired one too")
                .contains("code_change", "document", RETIRED_KIND).doesNotContain("no_such_kind");
        assertThat(query(service, s, null, RETIRED_KIND, null, null, null).items()).as("a retired kind is accepted").isEmpty();
        assertThat(query(service, s, null, "document", null, null, null).items()).extracting(DeliverableItem::id)
                .containsExactly(r.specRow());
        assertRefused(() -> query(service, s, null, null, "unknown", null, null), ValidationReason.UNKNOWN_VALUE);
        assertRefused(() -> query(service, s, null, null, null, "maybe", null), ValidationReason.UNKNOWN_VALUE);
        assertRefused(() -> query(service, s, null, null, null, null, "x".repeat(121)),
                ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(query(service, s, null, null, null, null, "x".repeat(120)).items()).isEmpty();
        assertThatThrownBy(() -> service.deliverables(new DeliverablesQuery("bad project!", null, null, null, null, null, null,
                50, null), NO_DATES))
                .satisfies(refusal("project_id", ValidationReason.MUST_MATCH, ProjectId.FORMAT.pattern()));
    }

    private static Page<DeliverableItem> query(DeliverableService service, Scenario s, @Nullable String target,
            @Nullable String kind, @Nullable String check, @Nullable String attachment, @Nullable String targetId) {
        return service.deliverables(new DeliverablesQuery(s.projectId(), null, target, kind, check, attachment, targetId, 50,
                null), NO_DATES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8202")
    @Test
    @DisplayName("DLM-06: a date range keeps the deliverables recorded from its first instant and before its end")
    void dlm06_dateRange() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        DeliverableService service = s.bean(DeliverableService.class);
        DateRange range = new DateRange(DateRange.Column.OCCURRED, Instant.parse("2026-11-07T00:00:00Z"),
                Instant.parse("2026-11-08T00:00:00Z"), null, false);

        assertThat(ids(service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null, null, 50, null),
                range))).containsExactly(r.specRow());
        DateRange from = new DateRange(DateRange.Column.OCCURRED, Instant.parse("2026-11-07T10:00:00Z"), null, null, false);
        assertThat(ids(service.deliverables(new DeliverablesQuery(s.projectId(), null, null, null, null, null, null, 50, null),
                from))).containsExactly(r.taskRow(), r.specRow());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8203")
    @Test
    @DisplayName("DLM-07: the page of one deliverable has its target, the project and title of the target, the card of the "
            + "deliverable and the panel of its attachment with the sessions of the recorder; a deliverable without an attachment "
            + "has no panel; an id that is not a number is refused and an unknown id is not found")
    void dlm07_detail() {
        Scenario s = Objects.requireNonNull(shared);
        Recorded r = Objects.requireNonNull(recorded);
        DeliverableScreens screens = s.bean(DeliverableScreens.class);

        PageModel issuePage = screens.deliverable(Long.toString(r.issueRow()));

        DeliverableDetail detail = (DeliverableDetail) Objects.requireNonNull(
                issuePage.attributes().get("deliverableDetail"));
        assertThat(detail.target()).isEqualTo("issue");
        assertThat(detail.targetId()).isEqualTo(r.issue());
        assertThat(detail.projectId()).isEqualTo(s.projectId());
        assertThat(detail.targetTitle()).isEqualTo("issue with a deliverable");
        assertThat(detail.deliverable().id()).isEqualTo(r.issueRow());
        assertThat(detail.deliverable().location()).isEqualTo("repo/main");
        assertThat(detail.deliverable().checkRef()).isEqualTo("https://ci.example/runs/1");
        assertThat(detail.deliverable().checkResult()).isEqualTo("passed");
        assertThat(detail.deliverable().checkedAt()).isEqualTo(Instant.parse("2026-11-06T09:00:00Z"));
        assertThat(issuePage.attributes()).containsEntry("deliverables", List.of(detail.deliverable()))
                .containsEntry("projectName", s.bean(CatalogService.class).projectName(ProjectId.of(s.projectId())))
                .containsEntry("preview", true)
                .containsKey("attachedFiles");
        assertThat(issuePage.attributes().get("attachment")).isInstanceOf(AttachmentPanels.Panel.class);
        assertThat(((AttachmentPanels.Panel) Objects.requireNonNull(issuePage.attributes().get("attachment"))).id())
                .isEqualTo(detail.deliverable().attachmentId());
        assertThat(issuePage.sessions()).isNotNull();

        PageModel specPage = screens.deliverable(Long.toString(r.specRow()));
        assertThat(specPage.attributes()).doesNotContainKeys("attachment", "preview");
        assertThat(specPage.attributes().get("attachedFiles")).isEqualTo(Map.of());

        assertThatThrownBy(() -> screens.deliverable("abc")).satisfies(refusal("id", ValidationReason.NOT_AN_INTEGER));
        assertThatThrownBy(() -> screens.deliverable("1234567890123456789"))
                .satisfies(refusal("id", ValidationReason.NOT_AN_INTEGER));
        assertThatThrownBy(() -> screens.deliverable(null)).satisfies(refusal("id", ValidationReason.NOT_AN_INTEGER));
        assertThatThrownBy(() -> screens.deliverable("999999999999")).isInstanceOfSatisfying(LookupException.class,
                e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));
    }
}
