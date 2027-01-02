// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.veridger.testing.Refusals.refusal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.RecordCoverageScreens;
import org.veridger.application.admin.TestCaseScreens;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.history.Change;
import org.veridger.application.read.DeliverableService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.tests.RecordChecks.Row;
import org.veridger.application.tests.RecordChecks.Standing;
import org.veridger.application.tests.RecordEvidence;
import org.veridger.application.tests.RecordItems;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * How far the records of a project are checked by their test cases: the items of a text, a link that names an item that changed or
 * left the text, the standing of each record by kind, what is left out, and the gate that holds a completion until its record is
 * checked. Every reading comes from {@link RecordChecks}, which the coverage page and {@code ledger_tests view=coverage} share.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class RecordCoverageTest {

    private static final String MILESTONE = "18.9.0";

    private static String in(Scenario s, String entity, Map<String, String> fields) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), entity, null, 0L,
                Fields.of(fields), Scenario.REASON, MILESTONE)).id();
    }

    private static String specIn(Scenario s, String title, String criteria) {
        Map<String, String> fields = s.specFields(title);
        fields.put("acceptance_criteria", criteria);
        return in(s, "spec", fields);
    }

    private static String taskIn(Scenario s, String title, String condition) {
        Map<String, String> fields = s.taskFields(title);
        fields.put("success_condition", condition);
        return in(s, "task", fields);
    }

    private static TestLinkResult link(Scenario s, String entity, String id, String caseId, @Nullable Integer item) {
        return (TestLinkResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), entity, id, "add", null, null, null, "CASE", caseId, item, null, Scenario.REASON))).results()
                .getFirst();
    }

    /** Carries link {@code linkNo} of the specification to the first item of its text. */
    private static TestLinkResult carry(Scenario s, String spec, int linkNo) {
        return (TestLinkResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(
                s.projectId(), "spec", spec, "carry", null, null, null, null, null, 1, linkNo, Scenario.REASON))).results()
                .getFirst();
    }

    private static String milestoneId(Scenario s) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id();
    }

    private static RecordChecks.Coverage coverage(Scenario s) {
        return s.bean(RecordChecks.class).milestone(s.projectId(), milestoneId(s));
    }

    private static RecordChecks.OfKind kind(RecordChecks.Coverage coverage, HistoryEntity kind) {
        return coverage.kinds().stream().filter(k -> k.kind() == kind).findFirst().orElseThrow();
    }

    private static Row row(Scenario s, String id) {
        return coverage(s).kinds().stream().flatMap(k -> k.rows().stream()).filter(r -> r.id().equals(id)).findFirst()
                .orElseThrow();
    }

    /** What the coverage page lists for one count of a kind, of one record or of all of them. */
    private static List<RecordCoverageScreens.Entry> listed(Scenario s, String kind, String list, @Nullable String record) {
        Object entries = s.bean(RecordCoverageScreens.class).coverage(new RecordCoverageScreens.CoverageRequest(s.projectId(),
                MILESTONE, kind, null, false, list, record)).attributes().get("entries");
        return ((List<?>) Objects.requireNonNull(entries)).stream().map(RecordCoverageScreens.Entry.class::cast).toList();
    }

    private static TestReadService.View read(Scenario s, String view, @Nullable String id) {
        return s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, null, view, id), Set.of());
    }

    private static TestReadService.LinksRow links(Scenario s, String id) {
        return Objects.requireNonNull(read(s, "links", id).links());
    }

    private static void edit(Scenario s, String spec, String criteria) {
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("spec", spec, s.spec(spec).version(),
                Map.of("acceptance_criteria", criteria)));
    }

    private static void completeSpec(Scenario s, String spec) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("spec", spec, s.spec(spec).version(), "COMPLETED", Scenario.EVIDENCE)));
    }

    private static TransitionCommand completion(Scenario s, String entity, String id, long version, @Nullable String testsWaiver) {
        return new TransitionCommand(Scenario.uuid(), entity, id, version, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null,
                null, s.archivedAttachment(Scenario.AUTHOR), null, testsWaiver, null, null, null);
    }

    private static String keyOf(String item) {
        return new RecordItems(new LedgerApplicationConfiguration().recordItemParser()).of("- " + item).getFirst().key();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10380")
    @Test
    @DisplayName("a record is confirmed when its cases pass and every item of its text has one; an item without a case leaves it "
            + "partly checked, a text without items is confirmed as one whole, and a text that holds an item twice is refused")
    void theItemsDecideHowARecordStands(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "i::one", "i::two");
        TestRuns.publish(s, MILESTONE, "PASS", "i::one", "i::two");
        String one = TestRuns.caseId(s, "i::one");
        String two = TestRuns.caseId(s, "i::two");
        String listed = specIn(s, "listed", "1. Pays\n2. Ships\n");
        String plain = specIn(s, "plain", "Works as described.");
        link(s, "spec", listed, one, 2);
        link(s, "spec", plain, one, null);

        assertThat(row(s, listed)).extracting(Row::standing, Row::itemsWithoutCase, Row::cases)
                .containsExactly(Standing.PARTIAL, 1, 1);
        assertThat(listed(s, "spec", "ITEMS_WITHOUT_CASE", listed)).extracting(RecordCoverageScreens.Entry::text)
                .containsExactly("Pays");
        assertThat(row(s, plain).standing()).isEqualTo(Standing.CONFIRMED_UNSPLIT);
        assertThat(links(s, listed).items()).extracting(TestReadService.ItemRow::no, TestReadService.ItemRow::text,
                TestReadService.ItemRow::caseIds).containsExactly(tuple(1, "Pays", List.of()), tuple(2, "Ships", List.of(one)));

        link(s, "spec", listed, two, 1);
        assertThat(row(s, listed)).extracting(Row::standing, Row::itemsWithoutCase).containsExactly(Standing.CONFIRMED, 0);

        Map<String, String> twice = s.specFields("twice");
        twice.put("acceptance_criteria", "- Pays\n- Ships\n-  Pays\n");
        assertThatThrownBy(() -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, twice)))
                .satisfies(refusal("acceptance_criteria", ValidationReason.DUPLICATE_ITEM, "Pays"));
        Map<String, String> task = s.taskFields("twice");
        task.put("success_condition", "1. Done\n2. Done\n");
        assertThatThrownBy(() -> s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, task)))
                .satisfies(refusal("success_condition", ValidationReason.DUPLICATE_ITEM, "Done"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10381")
    @Test
    @DisplayName("a link to an item whose text changed is to be checked again and does not count until the author carries it to "
            + "the item it checks now; the carried link counts at once and the history keeps the old and the new text")
    void aChangedItemCountsAgainWhenItsLinkIsCarried(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "r::one");
        TestRuns.publish(s, MILESTONE, "PASS", "r::one");
        String one = TestRuns.caseId(s, "r::one");
        String spec = specIn(s, "reworded", "1. The total is summed\n");
        int linkNo = Objects.requireNonNull(link(s, "spec", spec, one, 1).linkNo());
        assertThat(row(s, spec).standing()).isEqualTo(Standing.CONFIRMED);

        edit(s, spec, "1. The total is summed with taxes\n");
        assertThat(row(s, spec)).extracting(Row::standing, Row::recheck, Row::itemsWithoutCase)
                .containsExactly(Standing.PARTIAL, 1, 1);
        assertThat(listed(s, "spec", "RECHECK", spec)).extracting(RecordCoverageScreens.Entry::text)
                .containsExactly("The total is summed");
        assertThat(links(s, spec).links()).singleElement().satisfies(l -> {
            assertThat(l.recheck()).isTrue();
            assertThat(l.itemNo()).isNull();
            assertThat(l.itemText()).isEqualTo("The total is summed");
        });

        TestLinkResult carried = carry(s, spec, linkNo);
        assertThat(row(s, spec)).extracting(Row::standing, Row::recheck).containsExactly(Standing.CONFIRMED, 0);
        assertThat(links(s, spec).links()).singleElement().satisfies(l -> {
            assertThat(l.recheck()).isFalse();
            assertThat(l.carried()).isTrue();
            assertThat(l.itemNo()).isEqualTo(1);
        });
        assertThat(s.changes(carried.historyId()).entries().get("item"))
                .isEqualTo(new Change("The total is summed", "The total is summed with taxes"));
        Expect.fails(() -> carry(s, spec, linkNo), TransitionCode.NOTHING_CHANGES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10382")
    @Test
    @DisplayName("an item that a save takes out of the text is kept and leaves the record partly checked; a reviewer who returns "
            + "the work asks it back, and the work is not complete until the text has it again with a case")
    void aLostItemIsAskedBack(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "d::one");
        TestRuns.publish(s, MILESTONE, "PASS", "d::one");
        String one = TestRuns.caseId(s, "d::one");
        String spec = specIn(s, "shrunk", "1. Pays\n2. Ships\n");
        link(s, "spec", spec, one, 1);
        link(s, "spec", spec, one, 2);
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("SPEC", spec);

        edit(s, spec, "1. Pays\n");
        assertThat(s.bean(TestItemRepository.class).dropsOf(owner)).extracting(TestItemRepository.Change::text)
                .containsExactly("Ships");
        assertThat(row(s, spec)).extracting(Row::standing, Row::droppedItems).containsExactly(Standing.PARTIAL, 1);
        assertThat(listed(s, "spec", "DROPPED_ITEMS", spec)).extracting(RecordCoverageScreens.Entry::text)
                .containsExactly("Ships");
        completeSpec(s, spec);

        ReviewService reviews = s.bean(ReviewService.class);
        long version = s.spec(spec).version();
        assertThatThrownBy(() -> reviews.review(Scenario.REVIEWER, ret(s, spec, version, keyOf("Pays"))))
                .satisfies(refusal("items_to_return[0]", ValidationReason.ITEM_NOT_DROPPED, keyOf("Pays")));
        reviews.review(Scenario.REVIEWER, ret(s, spec, version, keyOf("Ships")));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        assertThatThrownBy(() -> completeSpec(s, spec)).isInstanceOfSatisfying(TransitionException.class, e -> {
            assertThat(e.code()).isEqualTo(TransitionCode.ITEMS_NOT_RETURNED);
            assertThat(e.details()).containsEntry("items", List.of("Ships"));
        });

        edit(s, spec, "1. Pays\n2. Ships\n");
        TestRuns.publish(s, MILESTONE, "PASS", "d::one");
        assertThat(s.bean(TestItemRepository.class).dropsOf(owner)).isEmpty();
        assertThat(row(s, spec).standing()).isEqualTo(Standing.CONFIRMED);
        completeSpec(s, spec);
        assertThat(s.spec(spec).status().name()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10459")
    @Test
    @DisplayName("the page of a specification offers the waiver reason when only an item asked back or the coverage gate holds "
            + "its completion, and a completion past the items alone keeps the reason as a waiver")
    void theOwnerCompletesPastItemsAndCoverage(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "w::one");
        TestRuns.publish(s, MILESTONE, "PASS", "w::one");
        String spec = specIn(s, "withdrawn", "1. Pays\n2. Ships\n");
        link(s, "spec", spec, TestRuns.caseId(s, "w::one"), 1);
        edit(s, spec, "1. Pays\n");
        completeSpec(s, spec);
        s.bean(ReviewService.class).review(Scenario.REVIEWER, ret(s, spec, s.spec(spec).version(), keyOf("Ships")));
        // while the return stands, completing undoes it and nothing holds; after the author worked on the text again it is held
        assertThat(page(s, spec).get("completionHolds")).isEqualTo(List.of());
        edit(s, spec, "1. Pays\n2. Logs\n");
        String why = "The second item is not needed any more.";

        assertThat(page(s, spec)).satisfies(model -> {
            assertThat(((ItemStatusService.Choices) Objects.requireNonNull(model.get("statusChoices"))).testsBlocked()).isTrue();
            assertThat(model.get("completionHolds")).isEqualTo(List.of(
                    new ConsoleTransitionService.Hold(ConsoleTransitionService.Held.ITEMS, "Ships")));
        });
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "spec", spec, s.spec(spec).version(),
                "COMPLETED", Scenario.REASON, null, why);
        HistoryEntry completed = s.history(HistoryEntity.SPEC, spec).getLast();
        Change waived = s.changes(Objects.requireNonNull(completed.id())).entries().get("tests_waived");
        assertThat(Objects.requireNonNull(waived).after()).isEqualTo(why);
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.SPEC, spec))
                .extracting(TestCompletionWaiverRepository.Waiver::reason).containsExactly(why);

        TestRuns.attribute(s, "coverage_gate", "Y");
        String unchecked = specIn(s, "unchecked", "Works");
        assertThat(page(s, unchecked).get("completionHolds")).isEqualTo(List.of(
                new ConsoleTransitionService.Hold(ConsoleTransitionService.Held.COVERAGE, MILESTONE)));
    }

    private static Map<String, @Nullable Object> page(Scenario s, String spec) {
        return s.bean(DetailScreens.class).spec(spec).attributes();
    }

    private static TransitionCommand ret(Scenario s, String spec, long version, String item) {
        return ret(s, "spec", spec, version, null, item);
    }

    private static TransitionCommand ret(Scenario s, String entity, String id, long version, @Nullable List<@Nullable String> cases,
            String item) {
        return new TransitionCommand(Scenario.uuid(), entity, id, version, "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null,
                null, s.archivedAttachment(Scenario.REVIEWER), null, null, null, cases, List.of(item));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10841")
    @Test
    @DisplayName("a corrected return no longer asks back the items that it named, for a specification and for a task, and the "
            + "work can be completed")
    void aCorrectedReturnAsksNoItemsBack(Scenario s) {
        twoCases(s);
        for (HistoryEntity kind : List.of(HistoryEntity.SPEC, HistoryEntity.TASK)) {
            String entity = kind.token();
            String id = completedShort(s, kind);
            long first = sendBack(s, entity, id, keyOf("Ships"));
            refusedForItem(s, entity, id, "Ships");
            write(s, entity, id, "1. Pays\n2. Ships\n");
            complete(s, entity, id);
            long second = sendBack(s, entity, id, keyOf("Logs"));
            refusedForItem(s, entity, id, "Logs");

            long corrected = takeBack(s, Scenario.REVIEWER, first);

            assertThat(askedItems(s, kind, id)).containsExactly("Logs");
            assertThat(s.changes(corrected).entries().get("items_to_return")).isEqualTo(new Change(keyOf("Ships"), null));
            refusedForItem(s, entity, id, "Logs");
            takeBack(s, Scenario.REVIEWER, second);
            assertThat(askedItems(s, kind, id)).isEmpty();
            complete(s, entity, id);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10842")
    @Test
    @DisplayName("only a reviewer who took no part in the work, or the owner, takes back the items that a return asked for")
    void onlyAReviewerOrTheOwnerTakesItemsBack(Scenario s) {
        twoCases(s);
        s.grant(Scenario.AUTHOR, s.projectId(), "verify");
        for (HistoryEntity kind : List.of(HistoryEntity.SPEC, HistoryEntity.TASK)) {
            String entity = kind.token();
            String id = completedShort(s, kind);
            long back = sendBack(s, entity, id, keyOf("Ships"));
            int rows = s.history(kind, id).size();

            // the session that did the work gets no way around it, whatever it may do in the project
            Expect.fails(() -> takeBack(s, Scenario.AUTHOR, back), TransitionCode.SAME_SESSION);
            Expect.fails(() -> s.bean(CorrectService.class).correct(Scenario.AUTHOR,
                    CorrectCommand.of(Scenario.uuid(), back, Scenario.REASON)), TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
            assertThat(askedItems(s, kind, id)).containsExactly("Ships");
            assertThat(s.history(kind, id)).hasSize(rows);
            takeBack(s, Scenario.REVIEWER, back);
            assertThat(askedItems(s, kind, id)).isEmpty();

            // the owner undoes a standing return at the console, which takes back what it asked for
            complete(s, entity, id);
            sendBack(s, entity, id, keyOf("Ships"));
            s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), entity, id, versionOf(s, entity, id),
                    "COMPLETED", Scenario.REASON, null, null);
            assertThat(askedItems(s, kind, id)).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10843")
    @Test
    @DisplayName("a correction that names cases takes back only these cases and leaves the items asked back")
    void aCorrectionOfCasesLeavesTheItems(Scenario s) {
        twoCases(s);
        String task = taskIn(s, "both asked back", "1. Pays\n2. Ships\n");
        link(s, "task", task, TestRuns.caseId(s, "r::one"), 1);
        // dropped is a case that leaves the scope before it is met: one without a result
        TestRuns.sync(s, MILESTONE, "r::one", "r::two", "r::lost");
        String lost = TestRuns.caseId(s, "r::lost");
        batch(s, TestRuns.rule(s, "task", task, null, "CASE", lost), TestRuns.rule(s, "task", task, "EXCLUDE", "CASE", lost));
        editTask(s, task, "1. Pays\n");
        complete(s, "task", task);
        long back = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                ret(s, "task", task, s.task(task).version(), List.of(lost), keyOf("Ships"))).historyId();
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));

        long corrected = s.bean(ReviewService.class).reviewCorrect(Scenario.REVIEWER,
                new CorrectCommand(Scenario.uuid(), back, Scenario.REASON, null, List.of(lost))).historyId();

        assertThat(s.bean(TestCaseDemandRepository.class).ofOwner(new TestScopeRepository.Owner("TASK", task))).isEmpty();
        assertThat(askedItems(s, HistoryEntity.TASK, task)).containsExactly("Ships");
        assertThat(s.changes(corrected).entries()).containsEntry("cases_to_return", new Change(lost, null))
                .doesNotContainKey("items_to_return");
        refusedForItem(s, "task", task, "Ships");
    }

    private static void twoCases(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_gate", "N");
        TestRuns.sync(s, MILESTONE, "r::one", "r::two");
        TestRuns.publish(s, MILESTONE, "PASS", "r::one", "r::two");
    }

    /** A completed record whose text lost the items Ships and Logs; a case is linked to Pays and one to Ships. */
    private static String completedShort(Scenario s, HistoryEntity kind) {
        String text = "1. Pays\n2. Ships\n3. Logs\n";
        String id = kind == HistoryEntity.SPEC ? specIn(s, "corrected", text) : taskIn(s, "corrected", text);
        link(s, kind.token(), id, TestRuns.caseId(s, "r::one"), 1);
        link(s, kind.token(), id, TestRuns.caseId(s, "r::two"), 2);
        write(s, kind.token(), id, "1. Pays\n");
        complete(s, kind.token(), id);
        return id;
    }

    private static void write(Scenario s, String entity, String id, String text) {
        if ("spec".equals(entity)) {
            edit(s, id, text);
        } else {
            editTask(s, id, text);
        }
    }

    private static long versionOf(Scenario s, String entity, String id) {
        return "spec".equals(entity) ? s.spec(id).version() : s.task(id).version();
    }

    private static void complete(Scenario s, String entity, String id) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, entity, id, versionOf(s, entity, id), null));
    }

    /** Returns the record for the item; only results that are published after the return count. */
    private static long sendBack(Scenario s, String entity, String id, String item) {
        long back = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                ret(s, entity, id, versionOf(s, entity, id), null, item)).historyId();
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TestRuns.publish(s, MILESTONE, "PASS", "r::one", "r::two");
        return back;
    }

    private static long takeBack(Scenario s, String reviewer, long historyId) {
        return s.bean(ReviewService.class).reviewCorrect(reviewer,
                CorrectCommand.of(Scenario.uuid(), historyId, Scenario.REASON)).historyId();
    }

    private static void refusedForItem(Scenario s, String entity, String id, String item) {
        assertThatThrownBy(() -> complete(s, entity, id)).isInstanceOfSatisfying(TransitionException.class, e -> {
            assertThat(e.code()).isEqualTo(TransitionCode.ITEMS_NOT_RETURNED);
            assertThat(e.details()).containsEntry("items", List.of(item));
        });
    }

    private static List<String> askedItems(Scenario s, HistoryEntity kind, String id) {
        return s.bean(TestItemRepository.class).demandsOf(new TestScopeRepository.Owner(kind.name(), id)).stream()
                .map(TestItemRepository.Change::text).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10383")
    @Test
    @DisplayName("each record of a milestone has one of seven standings, counted by kind and never merged; a waived completion "
            + "keeps its reason, and an issue that no case names directly has no regression case")
    void everyStandingOfAMilestone(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_gate", "Y");
        TestRuns.sync(s, MILESTONE, "s::pass", "s::fail", "s::idle");
        TestRuns.publish(s, MILESTONE, "PASS", "s::pass");
        TestRuns.publish(s, MILESTONE, "FAIL", "s::fail");
        String pass = TestRuns.caseId(s, "s::pass");
        String none = specIn(s, "no case", "1. Pays\n");
        String failed = taskIn(s, "failed", "Done when it works");
        link(s, "task", failed, TestRuns.caseId(s, "s::fail"), null);
        String idle = in(s, "issue", s.issueFields("idle"));
        link(s, "issue", idle, TestRuns.caseId(s, "s::idle"), null);
        String bare = in(s, "issue", s.issueFields("bare"));
        String partial = specIn(s, "partial", "1. Pays\n2. Ships\n");
        link(s, "spec", partial, pass, 1);
        String confirmed = specIn(s, "confirmed", "1. Pays\n");
        link(s, "spec", confirmed, pass, 1);
        String unsplit = taskIn(s, "unsplit", "Done when it works");
        link(s, "task", unsplit, pass, null);
        String waived = taskIn(s, "waived", "A written plan");
        String reason = "The work is a document; no test can check it.";
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, "task", waived, s.task(waived).version(), reason));

        RecordChecks.Coverage coverage = coverage(s);
        assertThat(Map.of(none, Standing.NO_CASE, failed, Standing.FAILED, idle, Standing.NOT_RUN, bare, Standing.NO_CASE,
                partial, Standing.PARTIAL, confirmed, Standing.CONFIRMED, unsplit, Standing.CONFIRMED_UNSPLIT, waived,
                Standing.WAIVED)).allSatisfy((id, standing) -> assertThat(row(s, id).standing()).as(id).isEqualTo(standing));
        assertThat(kind(coverage, HistoryEntity.SPEC).counts()).containsEntry(Standing.NO_CASE, 1)
                .containsEntry(Standing.PARTIAL, 1).containsEntry(Standing.CONFIRMED, 1).containsEntry(Standing.FAILED, 0);
        assertThat(kind(coverage, HistoryEntity.TASK).counts()).containsEntry(Standing.FAILED, 1)
                .containsEntry(Standing.CONFIRMED_UNSPLIT, 1).containsEntry(Standing.WAIVED, 1).containsEntry(Standing.NO_CASE, 0);
        assertThat(kind(coverage, HistoryEntity.ISSUE).counts()).containsEntry(Standing.NOT_RUN, 1)
                .containsEntry(Standing.NO_CASE, 1).containsEntry(Standing.CONFIRMED, 0);
        assertThat(row(s, waived).waiverReason()).isEqualTo(reason);
        assertThat(row(s, idle).regression()).isTrue();
        assertThat(row(s, bare).regression()).isFalse();
        assertThat(row(s, partial).regression()).as("only an issue has a regression case").isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10384")
    @Test
    @DisplayName("records that are not one or were cancelled, cases that are disabled or not of the milestone, and results from "
            + "before a reviewer returned the work are left out, and how many is shown")
    void whatIsLeftOut(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, List.of(TestRuns.test(s, "x::kept", false), TestRuns.test(s, "x::disabled", true)));
        TestRuns.publish(s, MILESTONE, "PASS", "x::kept");
        String kept = TestRuns.caseId(s, "x::kept");
        String outside = TestRuns.newCase(s, "x::outside").id();
        String cancelled = specIn(s, "cancelled", "Works");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("spec", cancelled, s.spec(cancelled).version(), "CANCELLED", Scenario.EVIDENCE)));
        String notOne = in(s, "issue", s.issueFields("not one"));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("issue", notOne, s.issue(notOne).version(), "NOT_AN_ISSUE", Scenario.EVIDENCE)));
        String spec = specIn(s, "mixed", "Works");
        for (String caseId : List.of(kept, TestRuns.caseId(s, "x::disabled"), outside)) {
            link(s, "spec", spec, caseId, null);
        }
        String returnedSpec = specIn(s, "returned specification", "Works");
        link(s, "spec", returnedSpec, kept, null);
        completeSpec(s, returnedSpec);
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "spec", returnedSpec,
                s.spec(returnedSpec).version(), "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, null));
        String task = taskIn(s, "returned", "Done when it works");
        link(s, "task", task, kept, null);
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, "task", task, s.task(task).version(), null));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));

        RecordChecks.Coverage coverage = coverage(s);
        assertThat(kind(coverage, HistoryEntity.SPEC).leftOut()).isEqualTo(1);
        assertThat(kind(coverage, HistoryEntity.ISSUE).leftOut()).isEqualTo(1);
        assertThat(kind(coverage, HistoryEntity.SPEC).rows()).extracting(Row::id).doesNotContain(cancelled);
        assertThat(row(s, spec)).extracting(Row::standing, Row::cases, Row::casesLeftOut)
                .containsExactly(Standing.CONFIRMED_UNSPLIT, 1, 2);
        assertThat(row(s, task).standing()).as("the pass came before the return").isEqualTo(Standing.NOT_RUN);
        assertThat(row(s, returnedSpec).standing()).as("the pass came before the return").isEqualTo(Standing.NOT_RUN);
        assertThat(row(s, returnedSpec).returnedResults()).isEqualTo(1);
        assertThat(row(s, spec).returnedResults()).as("this one was never returned").isZero();
        assertThat(kind(coverage, HistoryEntity.SPEC).returnedResults()).isEqualTo(1);
        assertThat(kind(coverage, HistoryEntity.TASK).returnedResults()).isEqualTo(1);
        // every count lists what it is made of
        assertThat(listed(s, "spec", "RETURNED_RESULTS", null)).extracting(RecordCoverageScreens.Entry::record,
                RecordCoverageScreens.Entry::caseId).containsExactly(tuple(returnedSpec, kept));
        assertThat(listed(s, "spec", "LEFT_OUT", null)).extracting(RecordCoverageScreens.Entry::record)
                .containsExactly(cancelled);
        assertThat(listed(s, "issue", "LEFT_OUT", null)).extracting(RecordCoverageScreens.Entry::record).containsExactly(notOne);
        assertThat(listed(s, "spec", "CASES", spec)).extracting(RecordCoverageScreens.Entry::caseId).containsExactly(kept);
        assertThat(listed(s, "spec", "CASES_LEFT_OUT", spec)).extracting(RecordCoverageScreens.Entry::caseId)
                .containsExactlyInAnyOrder(TestRuns.caseId(s, "x::disabled"), outside);

        TestRuns.publish(s, MILESTONE, "PASS", "x::kept");
        assertThat(row(s, task).standing()).isEqualTo(Standing.CONFIRMED_UNSPLIT);
        assertThat(row(s, returnedSpec).standing()).isEqualTo(Standing.CONFIRMED_UNSPLIT);
        assertThat(row(s, returnedSpec).returnedResults()).as("a result after the return counts").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10386")
    @Test
    @DisplayName("from a record to the result: its items name the cases, a case names its test and the records it checks directly "
            + "and through the records linked to them, and the run of the milestone has its result")
    void aRecordLeadsToItsResults(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "f::one");
        TestRuns.publish(s, MILESTONE, "PASS", "f::one");
        String one = TestRuns.caseId(s, "f::one");
        String spec = specIn(s, "traced", "1. Pays\n");
        String task = taskIn(s, "built", "Done when it works");
        s.link("spec_task", spec, task);
        link(s, "spec", spec, one, 1);

        assertThat(row(s, spec).standing()).isEqualTo(Standing.CONFIRMED);
        String named = links(s, spec).items().getFirst().caseIds().getFirst();
        TestReadService.CaseRow shown = Objects.requireNonNull(read(s, "case", named).testCase());
        assertThat(Objects.requireNonNull(shown.test()).name()).contains("f::one");
        assertThat(shown.checks()).containsExactly(new TestReadService.CheckRef("spec", spec));
        assertThat(shown.indirect()).containsExactly(new TestReadService.CheckRef("task", task));
        TestReadService.View runs = s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, MILESTONE, "runs", null),
                Set.of());
        String run = Objects.requireNonNull(runs.runs()).getFirst().id();
        assertThat(Objects.requireNonNull(read(s, "run", run).results())).filteredOn(r -> r.caseId().equals(one))
                .extracting(TestReadService.ResultRow::outcome).containsExactly("PASS");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10387")
    @Test
    @DisplayName("the catalog narrowed to the cases that no record checks lists only those, and a link to any kind of record takes "
            + "a case out of it")
    void theCasesThatNoRecordChecks(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        List<String> cases = TestRuns.newCases(s, List.of("u::spec", "u::issue", "u::none"));
        link(s, "spec", s.newSpec("checked").id(), cases.get(0), null);
        link(s, "issue", in(s, "issue", s.issueFields("checked")), cases.get(1), null);

        TestReadService.View unlinked = s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, null,
                "catalog", null, null, null, null, null, null, null, null, null, 50, null, true), Set.of());
        assertThat(Objects.requireNonNull(unlinked.cases())).extracting(TestReadService.CaseRow::id).containsExactly(cases.get(2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10388")
    @Test
    @DisplayName("the records outside milestones (decision records, work rules, purposes and observed cases) read each case in the "
            + "latest active milestone that counts it, and a retired purpose is left out")
    void recordsOutsideMilestones(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String later = "18.9.1";
        s.ensureMilestone(later);
        TestRuns.sync(s, MILESTONE, "p::one");
        TestRuns.publish(s, MILESTONE, "FAIL", "p::one");
        TestRuns.sync(s, later, "p::one");
        TestRuns.publish(s, later, "PASS", "p::one");
        String one = TestRuns.caseId(s, "p::one");
        String adr = RecordLinksTest.adr(s);
        String rule = RecordLinksTest.publishedRule(s);
        String purpose = RecordLinksTest.purpose(s, "Buyers pay");
        String retired = RecordLinksTest.purpose(s, "Buyers haggle");
        String observed = RecordLinksTest.observedCase(s);
        for (Map.Entry<String, String> record : Map.of("adr", adr, "rule", rule, "purpose", purpose, "issue_case", observed)
                .entrySet()) {
            link(s, record.getKey(), record.getValue(), one, null);
        }
        link(s, "purpose", retired, one, null);
        RecordLinksTest.ownerDecides(s, retired, "retire");

        RecordChecks.Coverage outside = s.bean(RecordChecks.class).project(s.projectId());
        assertThat(outside.milestoneId()).isNull();
        assertThat(outside.kinds()).extracting(RecordChecks.OfKind::kind).containsExactly(HistoryEntity.ADR, HistoryEntity.RULE,
                HistoryEntity.PURPOSE, HistoryEntity.ISSUE_CASE);
        assertThat(outside.kinds()).allSatisfy(k -> assertThat(k.rows()).singleElement().extracting(Row::standing)
                .isEqualTo(Standing.CONFIRMED_UNSPLIT));
        assertThat(kind(outside, HistoryEntity.PURPOSE).rows()).extracting(Row::id).containsExactly(purpose);
        assertThat(kind(outside, HistoryEntity.PURPOSE).leftOut()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10426")
    @Test
    @DisplayName("every record outside milestones is listed although no case is linked to it, with its title and state, and rejected "
            + "decisions, retired purposes and observed cases of what is not an issue are counted apart")
    void recordsOutsideMilestonesWithoutALink(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String adr = RecordLinksTest.adr(s);
        s.bean(AdrService.class).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null, s.projectId(),
                "Refused", "the context", "the decision", null, null, null, null, "REJECTED", null, null, null,
                Scenario.REASON));
        String rule = RecordLinksTest.publishedRule(s);
        String purpose = RecordLinksTest.purpose(s, "Buyers pay");
        RecordLinksTest.ownerDecides(s, RecordLinksTest.purpose(s, "Buyers haggle"), "retire");
        String observed = RecordLinksTest.observedCase(s);
        String notOne = s.newIssue("not one").id();
        s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), notOne, "seen once", Scenario.REASON, null, null, null, null)));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("issue", notOne, s.issue(notOne).version(), "NOT_AN_ISSUE", Scenario.EVIDENCE)));

        RecordChecks.Coverage outside = s.bean(RecordChecks.class).project(s.projectId());

        assertThat(outside.kinds()).allSatisfy(k -> assertThat(k.counts()).as(k.kind().name())
                .containsEntry(Standing.NO_CASE, 1));
        assertThat(kind(outside, HistoryEntity.ADR).rows()).extracting(Row::id, Row::title, Row::state)
                .containsExactly(tuple(adr, "Keep one link table", "PROPOSED"));
        assertThat(kind(outside, HistoryEntity.RULE).rows()).extracting(Row::id, Row::title)
                .containsExactly(tuple(rule, "Linked rule"));
        assertThat(kind(outside, HistoryEntity.PURPOSE).rows()).extracting(Row::id, Row::title, Row::state)
                .containsExactly(tuple(purpose, "Buyers pay", "CONFIRMED"));
        assertThat(kind(outside, HistoryEntity.ISSUE_CASE).rows()).extracting(Row::id, Row::title)
                .containsExactly(tuple(observed, "seen"));
        assertThat(outside.kinds()).extracting(RecordChecks.OfKind::kind, RecordChecks.OfKind::leftOut).containsExactly(
                tuple(HistoryEntity.ADR, 1), tuple(HistoryEntity.RULE, 0), tuple(HistoryEntity.PURPOSE, 1),
                tuple(HistoryEntity.ISSUE_CASE, 1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10427")
    @Test
    @DisplayName("a case names a record of another project that it checks indirectly only for a reader of that project")
    void indirectChecksNameOnlyReadableProjects(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "h::one");
        String one = TestRuns.caseId(s, "h::one");
        String spec = specIn(s, "shared", "Works");
        link(s, "spec", spec, one, null);
        String other = s.otherProject();
        // a link needs the write grant of its kind in the projects of both of its ends
        s.grant(Scenario.AUTHOR, other, "read", "task", "spec_update");
        String foreign = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
                Fields.of(Scenario.taskFieldsIn(other, "elsewhere")), Scenario.REASON)).id();
        s.link("spec_task", spec, foreign);
        String reader = s.actorWith("read");
        TestReadService.Query query = TestRuns.query(s.projectId(), null, null, "case", one);

        TestReadService.CaseRow hidden = Objects.requireNonNull(s.bean(McpCatalogReadService.class).tests(reader, query)
                .testCase());
        s.grant(reader, other, "read");
        TestReadService.CaseRow shown = Objects.requireNonNull(s.bean(McpCatalogReadService.class).tests(reader, query)
                .testCase());

        assertThat(hidden.indirect()).isEmpty();
        assertThat(shown.indirect()).containsExactly(new TestReadService.CheckRef("task", foreign));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10428")
    @Test
    @DisplayName("the page of a case lists every record that view=case names, one that picks it by a rule too, and apart from them "
            + "the records it checks only through another one")
    void thePageOfACaseListsWhatItChecks(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        String one = TestRuns.newCase(s, "c::one", MILESTONE).id();
        String spec = specIn(s, "traced", "Works");
        link(s, "spec", spec, one, null);
        String task = taskIn(s, "built", "Done when it works");
        s.link("spec_task", spec, task);
        String byRule = taskIn(s, "picked by kind", "Done when it works");
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", byRule, null, "KIND", "UNIT")));

        TestReadService.CaseRow read = Objects.requireNonNull(read(s, "case", one).testCase());
        Map<String, @Nullable Object> page = Objects.requireNonNull(s.bean(TestCaseScreens.class).caseDetail(one, 50, null).page())
                .attributes();

        assertThat(read.checks()).containsExactlyInAnyOrder(new TestReadService.CheckRef("spec", spec),
                new TestReadService.CheckRef("task", byRule));
        assertThat(read.indirect()).containsExactly(new TestReadService.CheckRef("task", task));
        assertThat(page).containsEntry("checkedRecords", read.checks()).containsEntry("indirectRecords", read.indirect());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10389")
    @Test
    @DisplayName("with the coverage gate on, a record that is not checked is not completed: a reason of the author lets through "
            + "only one that has no link to a case, not even by a rule, the owner lets the others through, both kept as waivers, "
            + "and a milestone with an "
            + "unchecked record does not close; with the gate off the author completes it")
    void theCoverageGateHoldsCompletions(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        // the test gate is off, so that only the coverage gate holds the completions
        TestRuns.attribute(s, "test_gate", "N");
        TestRuns.sync(s, MILESTONE, "g::one");
        TestRuns.publish(s, MILESTONE, "PASS", "g::one");
        String partial = taskIn(s, "partial", "1. Pays\n2. Ships\n");
        link(s, "task", partial, TestRuns.caseId(s, "g::one"), 1);
        String reason = "The second item is checked by hand.";

        assertThatThrownBy(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "task", partial, s.task(partial).version(), reason)))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.COVERAGE_INCOMPLETE);
                    assertThat(e.details()).containsEntry("standing", List.of("PARTIAL"))
                            .containsEntry("milestone", List.of(milestoneId(s)));
                });
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "task", partial, s.task(partial).version(),
                "COMPLETED", Scenario.REASON, null, reason);
        assertThat(row(s, partial)).extracting(Row::standing, Row::waiverReason).containsExactly(Standing.WAIVED, reason);
        String document = specIn(s, "document", "Works");
        String why = "A document; no test can check it.";
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, "spec", document, s.spec(document).version(),
                why));
        assertThat(row(s, document)).extracting(Row::standing, Row::waiverReason).containsExactly(Standing.WAIVED, why);
        String unreached = specIn(s, "unreached", "Works");
        link(s, "spec", unreached, TestRuns.newCase(s, "g::outside").id(), null);
        assertThat(row(s, unreached)).extracting(Row::standing, Row::cases, Row::casesLeftOut)
                .containsExactly(Standing.NOT_RUN, 0, 1);
        assertThatThrownBy(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "spec", unreached, s.spec(unreached).version(), why)))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.COVERAGE_INCOMPLETE);
                    assertThat(e.details()).containsEntry("standing", List.of("NOT_RUN"));
                });
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "spec", unreached, s.spec(unreached).version(),
                "COMPLETED", Scenario.REASON, null, why);
        assertThat(row(s, unreached).standing()).isEqualTo(Standing.WAIVED);

        String byRule = taskIn(s, "linked by a tag", "Done when it works");
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(TestRuns.rule(s, "task", byRule, null, "TAG",
                "unused")));
        assertThat(row(s, byRule)).extracting(Row::standing, Row::cases).containsExactly(Standing.NOT_RUN, 0);
        assertThatThrownBy(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "task", byRule, s.task(byRule).version(), why)))
                .isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.COVERAGE_INCOMPLETE);
                    assertThat(e.details()).containsEntry("standing", List.of("NOT_RUN"));
                });
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "task", byRule, s.task(byRule).version(),
                "COMPLETED", Scenario.REASON, null, why);
        assertThat(row(s, byRule).standing()).isEqualTo(Standing.WAIVED);

        String open = taskIn(s, "open", "Done when it works");
        assertThatThrownBy(() -> s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(milestoneId(s)),
                MilestoneStatus.CLOSED, TestOwners.OWNER)).isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_READY);
                    assertThat(e.args().get(2)).contains(open + " has no test case");
                    assertThat(e.details().get("records")).containsExactly("task:" + open + ":NO_CASE");
                });

        TestRuns.attribute(s, "coverage_gate", "N");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, "task", open, s.task(open).version(), null));
        assertThat(s.task(open).state().name()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10390")
    @Test
    @DisplayName("a code change shows the runs made on its commit with the results of the cases of its record, and a verification "
            + "record shows the last result of each case of its target up to the time it was made")
    void theEvidenceOfADeliverableAndAVerification(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "e::one", "e::other");
        String one = TestRuns.caseId(s, "e::one");
        String issue = in(s, "issue", s.issueFields("evidenced"));
        link(s, "issue", issue, one, null);
        String commit = "0123456789abcdef0123456789abcdef01234567";
        CiCaller ci = TestRuns.ci(s, commit);
        String runId = s.bean(TestSyncService.class).resultsAsCi(ci, TestResultsCommand.of(UUID.randomUUID().toString(),
                s.projectId(), milestoneId(s), null, "ci-1", "ci", List.of(TestRuns.result(s, "e::one", "PASS"),
                        TestRuns.result(s, "e::other", "FAIL")), Scenario.REASON)).runId();

        long deliverable = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                RecordDeliverableCommand.of(Scenario.uuid(), "issue", issue, "code_change", commit,
                        Scenario.REASON, "repo", "the fix", null, null, null, false))).deliverableId();
        assertThat(s.bean(DeliverableService.class).deliverable(Long.toString(deliverable)).evidenceRuns())
                .singleElement().satisfies(run -> {
                    assertThat(run.runId()).isEqualTo(runId);
                    assertThat(run.commit()).isEqualTo(commit);
                    assertThat(run.results()).containsExactly(new RecordEvidence.CaseOutcome(one, "PASS"));
                });
        assertThat(s.bean(RecordEvidence.class).runsOfCommit(s.projectId(), HistoryEntity.ISSUE, issue, "not a commit")).isEmpty();

        Instant before = s.ctx().clock().instant();
        s.ctx().clock().set(before.plusSeconds(60));
        TestRuns.publish(s, MILESTONE, "FAIL", "e::one");
        assertThat(s.bean(RecordEvidence.class).lastResultsUpTo(s.projectId(), HistoryEntity.ISSUE, issue, before))
                .singleElement().satisfies(last -> {
                    assertThat(last.outcome()).isEqualTo("PASS");
                    assertThat(last.runId()).isEqualTo(runId);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10429")
    @Test
    @DisplayName("view=case and view=links give each case its newest published result with the commit and the time, and the page "
            + "of the case and the list of the coverage page give the same")
    void theLastResultHasItsCommitAndTime(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "l::ran", "l::never");
        String ran = TestRuns.caseId(s, "l::ran");
        String never = TestRuns.caseId(s, "l::never");
        String spec = specIn(s, "traced", "Works");
        link(s, "spec", spec, ran, null);
        link(s, "spec", spec, never, null);
        TestRuns.publish(s, MILESTONE, "FAIL", "l::ran");
        String commit = "0123456789abcdef0123456789abcdef01234567";
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        String runId = s.bean(TestSyncService.class).resultsAsCi(TestRuns.ci(s, commit), TestResultsCommand.of(
                UUID.randomUUID().toString(), s.projectId(), milestoneId(s), null, "ci-last", "ci",
                List.of(TestRuns.result(s, "l::ran", "PASS")), Scenario.REASON)).runId();

        RecordEvidence.LastResult last = Objects.requireNonNull(Objects.requireNonNull(read(s, "case", ran).testCase())
                .lastResult());
        assertThat(last.outcome()).isEqualTo("PASS");
        assertThat(last.runId()).isEqualTo(runId);
        assertThat(last.commit()).isEqualTo(commit);
        assertThat(last.publishedAt()).isNotNull();
        assertThat(Objects.requireNonNull(read(s, "case", never).testCase()).lastResult()).isNull();
        assertThat(links(s, spec).lastResults()).containsExactly(last);
        assertThat(listed(s, "spec", "CASES", spec)).extracting(RecordCoverageScreens.Entry::caseId,
                RecordCoverageScreens.Entry::last).containsExactlyInAnyOrder(tuple(ran, last), tuple(never, null));
        assertThat(Objects.requireNonNull(s.bean(TestCaseScreens.class).caseDetail(ran, 50, null).page()).attributes())
                .containsEntry("lastResult", last);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10430")
    @Test
    @DisplayName("view=links tells where each item stands by its cases: met, failed, not run or without a case, the worst of the "
            + "milestones of the record deciding")
    void eachItemHasItsStanding(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "i::pays", "i::ships", "i::refunds");
        String items = "1. Pays\n2. Ships\n3. Refunds\n4. Audits\n";
        String task = taskIn(s, "itemized", items);
        String spec = specIn(s, "twice", "1. Pays\n");
        link(s, "task", task, TestRuns.caseId(s, "i::pays"), 1);
        link(s, "task", task, TestRuns.caseId(s, "i::ships"), 2);
        link(s, "task", task, TestRuns.caseId(s, "i::refunds"), 3);
        link(s, "spec", spec, TestRuns.caseId(s, "i::pays"), 1);
        TestRuns.publish(s, MILESTONE, "PASS", "i::pays");
        TestRuns.publish(s, MILESTONE, "FAIL", "i::ships");

        assertThat(links(s, task).items()).extracting(TestReadService.ItemRow::standing).containsExactly(
                RecordChecks.ItemStanding.MET, RecordChecks.ItemStanding.FAILED, RecordChecks.ItemStanding.NOT_RUN,
                RecordChecks.ItemStanding.NO_CASE);
        assertThat(links(s, spec).items()).extracting(TestReadService.ItemRow::standing)
                .containsExactly(RecordChecks.ItemStanding.MET);

        String other = "18.10.0";
        s.ensureMilestone(other);
        s.bean(MilestoneService.class).changeItemLink(s.projectId(),
                s.bean(MilestoneRepository.class).find(s.projectId(), other).orElseThrow().id(), HistoryEntity.SPEC, spec, true);
        assertThat(links(s, spec).items()).extracting(TestReadService.ItemRow::standing)
                .as("the case is not of the second milestone of the specification")
                .containsExactly(RecordChecks.ItemStanding.NOT_RUN);
    }
    private static void retire(Scenario s, String caseId) {
        TestCaseRepository.Case c = s.bean(TestCaseRepository.class).findCase(caseId).orElseThrow();
        s.bean(ConsoleTestService.class).editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), caseId, c.version(),
                c.title(), null, c.purpose(), null, null, null, null, null, null, null, List.of(), "RETIRED",
                "Retired by the owner in the console", Scenario.uuid()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10472")
    @Test
    @DisplayName("an item has a case only through a link to a case that counts: the item of a retired case is without a case, so "
            + "the record is partly checked and not confirmed")
    void anItemOfARetiredCaseHasNoCase(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "x::one", "x::two");
        TestRuns.publish(s, MILESTONE, "PASS", "x::one", "x::two");
        String spec = specIn(s, "two items", "1. Pays\n2. Ships\n");
        link(s, "spec", spec, TestRuns.caseId(s, "x::one"), 1);
        link(s, "spec", spec, TestRuns.caseId(s, "x::two"), 2);
        assertThat(row(s, spec).standing()).isEqualTo(Standing.CONFIRMED);

        retire(s, TestRuns.caseId(s, "x::two"));

        assertThat(row(s, spec)).extracting(Row::standing, Row::itemsWithoutCase, Row::casesLeftOut)
                .containsExactly(Standing.PARTIAL, 1, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10473")
    @Test
    @DisplayName("a waiver belongs to the completion it was given for: once the record was taken up again and completed without one, "
            + "its cases decide how it stands, and a failed case shows as failed, not waived")
    void aWaiverEndsWithItsCompletion(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        TestRuns.attribute(s, "test_gate", "N");
        String spec = specIn(s, "document first", "Works");
        String why = "A document; no test can check it.";
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion(s, "spec", spec, s.spec(spec).version(), why));
        assertThat(row(s, spec).standing()).isEqualTo(Standing.WAIVED);

        TestRuns.attribute(s, "coverage_gate", "N");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.move("spec", spec, s.spec(spec).version(), "ACTIVE", null));
        TestRuns.sync(s, MILESTONE, "w::one");
        TestRuns.publish(s, MILESTONE, "FAIL", "w::one");
        link(s, "spec", spec, TestRuns.caseId(s, "w::one"), null);
        completeSpec(s, spec);

        assertThat(row(s, spec)).extracting(Row::standing, Row::waiverReason).containsExactly(Standing.FAILED, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10492")
    @Test
    @DisplayName("a record whose links name only retired cases has no case, so the coverage gate takes the reason of the author")
    void aRecordOfRetiredCasesOnlyHasNoCase(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        TestRuns.sync(s, MILESTONE, "q::gone");
        String spec = specIn(s, "retired only", "Works");
        link(s, "spec", spec, TestRuns.caseId(s, "q::gone"), null);
        retire(s, TestRuns.caseId(s, "q::gone"));
        assertThat(row(s, spec).standing()).isEqualTo(Standing.NO_CASE);

        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "spec", spec, s.spec(spec).version(), "The only case was retired."));

        assertThat(row(s, spec).standing()).isEqualTo(Standing.WAIVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10493")
    @Test
    @DisplayName("a waiver counts in every milestone that the completion waived, also after the verdict on it, and "
            + "in none that the record joins later")
    void aWaiverCountsInEveryMilestoneItWaived(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        TestRuns.attribute(s, "test_gate", "N");
        String spec = specIn(s, "two milestones", "Works");
        String second = joinMilestone(s, spec, "18.9.1");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "spec", spec, s.spec(spec).version(), "A document; no test can check it."));
        String third = joinMilestone(s, spec, "18.9.2");

        assertThat(standingIn(s, milestoneId(s), spec)).isEqualTo(Standing.WAIVED);
        assertThat(standingIn(s, second, spec)).isEqualTo(Standing.WAIVED);
        assertThat(standingIn(s, third, spec)).isEqualTo(Standing.NO_CASE);

        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("spec", spec, s.spec(spec).version(), "VERIFIED", Scenario.EVIDENCE)));

        assertThat(standingIn(s, milestoneId(s), spec)).isEqualTo(Standing.WAIVED);
        assertThat(standingIn(s, second, spec)).isEqualTo(Standing.WAIVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10494")
    @Test
    @DisplayName("carrying a link to an item that was in the text before the save that took the old one out does not forget the "
            + "loss, also when no link named that item")
    void aCarryToAnItemThatWasThereKeepsTheLostItem(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "n::one");
        String spec = specIn(s, "unlinked item", "1. Pays\n2. Ships\n");
        int first = Objects.requireNonNull(link(s, "spec", spec, TestRuns.caseId(s, "n::one"), 1).linkNo());
        edit(s, spec, "1. Ships\n");

        carry(s, spec, first);

        assertThat(listed(s, "spec", "DROPPED_ITEMS", spec)).extracting(RecordCoverageScreens.Entry::text)
                .containsExactly("Pays");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10495")
    @Test
    @DisplayName("a skipped result does not take the place of the last result of a case")
    void aSkipIsNotTheLastResult(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "k::one");
        TestRuns.publish(s, MILESTONE, "PASS", "k::one");
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TestRuns.publish(s, MILESTONE, "SKIP", "k::one");
        String one = TestRuns.caseId(s, "k::one");

        assertThat(s.bean(RecordEvidence.class).lastResultsOf(s.projectId(), List.of(one)).get(one))
                .satisfies(last -> assertThat(Objects.requireNonNull(last).outcome()).isEqualTo("PASS"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10496")
    @Test
    @DisplayName("the results of a milestone that the task left do not meet an item asked back, also with the test gate off")
    void resultsOfALeftMilestoneMeetNoItemAskedBack(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_gate", "N");
        TestRuns.sync(s, MILESTONE, "m::one", "m::two");
        TestRuns.publish(s, MILESTONE, "PASS", "m::one", "m::two");
        String task = taskIn(s, "leaves", "1. Pays\n2. Ships\n");
        link(s, "task", task, TestRuns.caseId(s, "m::one"), 1);
        link(s, "task", task, TestRuns.caseId(s, "m::two"), 2);
        editTask(s, task, "1. Pays\n");
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "task", task, s.task(task).version(), null));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, List.of(keyOf("Ships"))));
        editTask(s, task, "1. Pays\n2. Ships\n");
        s.ensureMilestone("18.9.3");
        String next = s.bean(MilestoneRepository.class).find(s.projectId(), "18.9.3").orElseThrow().id();
        s.bean(MilestoneService.class).changeItemLink(s.projectId(), next, HistoryEntity.TASK, task, true);
        s.bean(MilestoneService.class).changeItemLink(s.projectId(), milestoneId(s), HistoryEntity.TASK, task, false);

        Expect.fails(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                completion(s, "task", task, s.task(task).version(), null)), TransitionCode.ITEMS_NOT_RETURNED);
    }

    private static void editTask(Scenario s, String task, String condition) {
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, s.task(task).version(),
                Map.of("success_condition", condition)));
    }

    private static String joinMilestone(Scenario s, String spec, String name) {
        s.ensureMilestone(name);
        String id = s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
        s.bean(MilestoneService.class).changeItemLink(s.projectId(), id, HistoryEntity.SPEC, spec, true);
        return id;
    }

    private static Standing standingIn(Scenario s, String milestone, String id) {
        return s.bean(RecordChecks.class).milestone(s.projectId(), milestone).kinds().stream().flatMap(k -> k.rows().stream())
                .filter(r -> r.id().equals(id)).findFirst().orElseThrow().standing();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10474")
    @Test
    @DisplayName("carrying a link to an item that another link names already does not forget an item taken out of the text: the "
            + "reviewer still sees it as lost")
    void aCarryToANamedItemKeepsTheLostItem(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "c::one", "c::two");
        TestRuns.publish(s, MILESTONE, "PASS", "c::one", "c::two");
        String spec = specIn(s, "lost item", "1. Pays\n2. Ships\n");
        int first = Objects.requireNonNull(link(s, "spec", spec, TestRuns.caseId(s, "c::one"), 1).linkNo());
        link(s, "spec", spec, TestRuns.caseId(s, "c::two"), 2);
        edit(s, spec, "1. Ships\n");
        assertThat(row(s, spec).droppedItems()).isEqualTo(1);

        carry(s, spec, first);

        assertThat(row(s, spec)).extracting(Row::standing, Row::droppedItems).containsExactly(Standing.PARTIAL, 1);
        assertThat(listed(s, "spec", "DROPPED_ITEMS", spec)).extracting(RecordCoverageScreens.Entry::text).containsExactly("Pays");
    }
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10653")
    @Test
    @DisplayName("in one batch, a completion after a save that takes an item out of the text is refused by the coverage gate, "
            + "for a transition of a specification and for a deliverable that completes a task, and nothing of the batch is kept")
    void aBatchCannotCompleteWhatItsOwnSaveCutShort(Scenario s) {
        coverageGated(s, "x::one");
        String one = TestRuns.caseId(s, "x::one");
        String spec = specIn(s, "cut", "1. Pays\n2. Ships\n");
        link(s, "spec", spec, one, 1);
        String task = taskIn(s, "cut task", "1. Pays\n2. Ships\n");
        link(s, "task", task, one, 1);
        long specVersion = s.spec(spec).version();
        long taskVersion = s.task(task).version();

        assertThatThrownBy(() -> batch(s, save(spec, "spec", specVersion, "acceptance_criteria", "1. Pays\n"),
                batchCompletion(s, spec, specVersion + 1))).satisfies(RecordCoverageTest::refusedAsPartial);
        assertThatThrownBy(() -> batch(s, save(task, "task", taskVersion, "success_condition", "1. Pays\n"),
                batchDelivery(s, "task", task, taskVersion + 1))).satisfies(RecordCoverageTest::refusedAsPartial);

        assertThat(s.spec(spec).version()).isEqualTo(specVersion);
        assertThat(s.task(task).state().name()).isNotEqualTo("COMPLETED");
        assertThat(dropped(s, spec)).isEmpty();

        batch(s, save(spec, "spec", specVersion, "acceptance_criteria", "1. Pays\n"));
        assertThat(dropped(s, spec)).containsExactly("Ships");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10654")
    @Test
    @DisplayName("in one batch, a completion after a save that brings a lost item back is allowed, also when an earlier save of "
            + "the batch took it out, and no loss of the item is kept")
    void aBatchCompletesWhatItsOwnSaveRestored(Scenario s) {
        coverageGated(s, "y::one");
        String one = TestRuns.caseId(s, "y::one");
        String earlier = specIn(s, "lost before", "1. Pays\n2. Ships\n");
        link(s, "spec", earlier, one, 1);
        link(s, "spec", earlier, one, 2);
        edit(s, earlier, "1. Pays\n");
        String within = specIn(s, "lost within", "1. Pays\n2. Ships\n");
        link(s, "spec", within, one, 1);
        link(s, "spec", within, one, 2);
        long earlierVersion = s.spec(earlier).version();
        long withinVersion = s.spec(within).version();

        batch(s, save(earlier, "spec", earlierVersion, "acceptance_criteria", "1. Pays\n2. Ships\n"),
                batchCompletion(s, earlier, earlierVersion + 1));
        batch(s, save(within, "spec", withinVersion, "acceptance_criteria", "1. Pays\n"),
                save(within, "spec", withinVersion + 1, "acceptance_criteria", "1. Pays\n2. Ships\n"),
                batchCompletion(s, within, withinVersion + 2));

        assertThat(s.spec(earlier).status().name()).isEqualTo("COMPLETED");
        assertThat(s.spec(within).status().name()).isEqualTo("COMPLETED");
        assertThat(dropped(s, earlier)).isEmpty();
        assertThat(dropped(s, within)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10655")
    @Test
    @DisplayName("in one batch, a link carried to a reworded item forgets the loss at once, so a deliverable that completes the "
            + "specification is allowed; so does a carry after a save of the same batch that rewords the item")
    void aBatchCompletesAfterItCarriesTheLinkOfARewordedItem(Scenario s) {
        coverageGated(s, "z::one");
        String one = TestRuns.caseId(s, "z::one");
        String before = specIn(s, "reworded before", "1. The total is summed\n");
        int beforeLink = Objects.requireNonNull(link(s, "spec", before, one, 1).linkNo());
        edit(s, before, "1. The total is summed with taxes\n");
        String within = specIn(s, "reworded within", "1. The total is summed\n");
        int withinLink = Objects.requireNonNull(link(s, "spec", within, one, 1).linkNo());
        long withinVersion = s.spec(within).version();

        batch(s, carryOp(s, before, beforeLink), batchDelivery(s, "spec", before, s.spec(before).version()));
        batch(s, save(within, "spec", withinVersion, "acceptance_criteria", "1. The total is summed with taxes\n"),
                carryOp(s, within, withinLink), batchCompletion(s, within, withinVersion + 1));

        assertThat(s.spec(before).status().name()).isEqualTo("COMPLETED");
        assertThat(s.spec(within).status().name()).isEqualTo("COMPLETED");
        assertThat(dropped(s, before)).isEmpty();
        assertThat(dropped(s, within)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10656")
    @Test
    @DisplayName("a batch save that takes an item out of a specification and moves it to another project keeps no loss of it")
    void aBatchMoveForgetsTheItemsItsSaveTookOut(Scenario s) {
        String target = s.otherProject();
        s.grant(Scenario.AUTHOR, target, "spec");
        Map<String, String> fields = s.specFields("moving");
        fields.put("acceptance_criteria", "1. Pays\n2. Ships\n");
        String spec = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", s.code() + ":MOVING", fields)).id();

        batch(s, BatchOpInput.Save.of("spec", Fields.of(Map.of("project_id", target, "acceptance_criteria", "1. Pays\n")),
                Scenario.REASON, spec, s.spec(spec).version()));

        assertThat(s.spec(spec).projectId().value()).isEqualTo(target);
        assertThat(dropped(s, spec)).isEmpty();
    }

    private static void coverageGated(Scenario s, String key) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        // the test gate is off, so that only the coverage gate holds the completions
        TestRuns.attribute(s, "test_gate", "N");
        TestRuns.sync(s, MILESTONE, key);
        TestRuns.publish(s, MILESTONE, "PASS", key);
    }

    private static void batch(Scenario s, BatchOpInput... ops) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(ops));
    }

    private static BatchOpInput save(String id, String entity, long version, String field, String text) {
        return BatchOpInput.Save.of(entity, Fields.of(field, text), Scenario.REASON, id, version);
    }

    private static BatchOpInput batchCompletion(Scenario s, String spec, long version) {
        return new BatchOpInput.Transition("spec", spec, version, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null);
    }

    private static BatchOpInput batchDelivery(Scenario s, String entity, String id, long version) {
        return new BatchOpInput.RecordDeliverable(entity, id, "code_change", Scenario.ref('b'), Scenario.REASON, "repo/e2e",
                "summary", null, null, null, true, s.archivedAttachment(Scenario.AUTHOR), null, version);
    }

    private static BatchOpInput carryOp(Scenario s, String spec, int linkNo) {
        return new BatchOpInput.TestLink(s.projectId(), "spec", spec, "carry", null, null, null, null, null, 1, linkNo,
                Scenario.REASON);
    }

    private static List<String> dropped(Scenario s, String specId) {
        return s.bean(TestItemRepository.class).dropsOf(new TestScopeRepository.Owner("SPEC", specId)).stream()
                .map(TestItemRepository.Change::text).toList();
    }

    private static void refusedAsPartial(Throwable thrown) {
        assertThat(thrown).isInstanceOfSatisfying(TransitionException.class, e -> {
            assertThat(e.code()).isEqualTo(TransitionCode.COVERAGE_INCOMPLETE);
            assertThat(e.details()).containsEntry("standing", List.of("PARTIAL"));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10475")
    @Test
    @DisplayName("with the coverage gate on, a completion pins the test summary of every milestone of the record before it reads "
            + "how the record stands, so no publication slips between the reading and the completion")
    void aCompletionPinsTheMilestonesItReads(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "coverage_gate", "Y");
        TestRuns.attribute(s, "test_gate", "N");
        String second = "18.9.1";
        s.ensureMilestone(second);
        TestRuns.sync(s, MILESTONE, "p::one");
        TestRuns.publish(s, MILESTONE, "PASS", "p::one");
        String spec = specIn(s, "in two milestones", "Works");
        String secondId = s.bean(MilestoneRepository.class).find(s.projectId(), second).orElseThrow().id();
        s.bean(MilestoneService.class).changeItemLink(s.projectId(), secondId, HistoryEntity.SPEC, spec, true);
        link(s, "spec", spec, TestRuns.caseId(s, "p::one"), null);
        s.ctx().spy().clear();

        assertThatThrownBy(() -> completeSpec(s, spec)).isInstanceOfSatisfying(TransitionException.class,
                e -> assertThat(e.code()).isEqualTo(TransitionCode.COVERAGE_INCOMPLETE));

        List<String> statements = List.copyOf(s.ctx().spy().statements());
        List<Integer> pins = IntStream.range(0, statements.size())
                .filter(i -> statements.get(i).startsWith("UPDATE test_ms_summary SET version = version")).boxed().toList();
        int firstRead = IntStream.range(0, statements.size())
                .filter(i -> statements.get(i).contains("test_case_state")).findFirst().orElseThrow();
        assertThat(pins).hasSizeGreaterThanOrEqualTo(2);
        assertThat(pins.get(1)).isLessThan(firstRead);
    }
}
