// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdrScreens;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.TestScreens;
import org.veridger.application.admin.TestScreens.EditCaseForm;
import org.veridger.application.admin.TestScreens.ListView;
import org.veridger.application.admin.TestScreens.NewCaseForm;
import org.veridger.application.admin.TestScreens.WaiverDecisionForm;
import org.veridger.application.admin.TestScreens.WaiverItemView;
import org.veridger.application.admin.VerificationScreens;
import org.veridger.application.admin.VerificationScreens.RetractForm;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.WriteResult.AdrResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.OperationKey;
import org.veridger.testing.TestOwners;

/**
 * The operation key of every console form that writes: the page issues it, the form sends it back, and the write takes it as
 * sent. A form that sends no key or a blank one is refused (VALIDATION_FAILED on {@code operationKey}: REQUIRED without a key,
 * MUST_BE_CHARS_RANGE for a blank one, the rule of every write) before anything is written, and the page of the refusal carries a fresh key so that the form can be sent again; the same form sent
 * twice with its key replays the receipt of the first write instead of writing again.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ConsoleFormOperationKeyTest {

    private static final String OWNER_REASON = "Decided by the owner at the admin console";
    private static final String MILESTONE = "16.0.0";

    /** The console's side of {@link FailurePage}: it keeps the page the service registered. */
    private static final class Registered<T> implements FailurePage<T> {

        private @Nullable Supplier<T> page;

        @Override
        public void show(Supplier<T> page) {
            this.page = page;
        }

        T read() {
            assertThat(page).as("the page of a refusal was registered before the write").isNotNull();
            return Objects.requireNonNull(page).get();
        }
    }

    private static void assertKeyRequired(@Nullable String key, ThrowingCallable call) {
        ValidationException thrown = catchThrowableOfType(ValidationException.class, call);
        assertThat(thrown).as("the form without a key is refused").isNotNull();
        assertThat(thrown.issues().getFirst().path()).isEqualTo(OperationKey.WIRE_NAME);
        assertThat(thrown.issues().getFirst().reason())
                .isEqualTo(key == null ? ValidationReason.REQUIRED : ValidationReason.MUST_BE_CHARS_RANGE);
    }

    /** The key the page of a refusal puts in the form: a key the write would take. */
    private static void assertFreshKey(@Nullable Object shown) {
        assertThat(shown).isInstanceOf(String.class);
        assertThat(OperationKey.find((String) shown)).as("the page of the refusal issues a usable key").isPresent();
    }

    // ---- architecture decision records ----

    private static AdrResult acceptedAdr(Scenario s) {
        return s.bean(AdrService.class).save(Scenario.AUTHOR, new AdrSaveCommand(Scenario.uuid(), null, null,
                s.projectId(), "console key", null, null, null, null, null, null, "ACCEPTED", null, null, null,
                Scenario.REASON));
    }

    private static long adrVersion(Scenario s, String id) {
        return s.bean(AdrRepository.class).findById(AdrId.of(id)).orElseThrow().version();
    }

    private static AdrStatus adrStatus(Scenario s, String id) {
        return s.bean(AdrRepository.class).findById(AdrId.of(id)).orElseThrow().status();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9574")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a decision on a record without a key is refused, writes nothing, and its page carries a fresh key")
    void adrWithoutKey(String key, Scenario s) {
        AdrResult adr = acceptedAdr(s);
        int rows = s.history(HistoryEntity.ADR, adr.id()).size();
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(AdrScreens.class).changeStatus(TestOwners.OWNER,
                new StatusForm(HistoryEntity.ADR, adr.id(), adrVersion(s, adr.id()), "DEPRECATED", Scenario.REASON,
                        key), failure));

        assertThat(adrStatus(s, adr.id())).isEqualTo(AdrStatus.ACCEPTED);
        assertThat(s.history(HistoryEntity.ADR, adr.id())).hasSize(rows);
        assertThat(failure.read().attributes()).containsEntry("statusFormFailed", true);
        assertFreshKey(failure.read().attributes().get("statusOperationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9575")
    @Test
    @DisplayName("a decision on a record sent twice with its key is written once and replayed the second time")
    void adrResubmissionReplays(Scenario s) {
        AdrResult adr = acceptedAdr(s);
        int rows = s.history(HistoryEntity.ADR, adr.id()).size();
        StatusForm form = new StatusForm(HistoryEntity.ADR, adr.id(), adrVersion(s, adr.id()), "DEPRECATED",
                Scenario.REASON, Scenario.uuid());
        AdrScreens screens = s.bean(AdrScreens.class);

        screens.changeStatus(TestOwners.OWNER, form, new Registered<>());
        screens.changeStatus(TestOwners.OWNER, form, new Registered<>());

        assertThat(adrStatus(s, adr.id())).isEqualTo(AdrStatus.DEPRECATED);
        assertThat(s.history(HistoryEntity.ADR, adr.id())).hasSize(rows + 1);
    }

    // ---- the state of an issue, specification, task or release gate ----

    private static StatusForm taskMove(Scenario s, SaveResult task, String key) {
        ItemStatusService.Choices choices = s.bean(ItemStatusService.class).choices("task", task.id());
        return new StatusForm(HistoryEntity.TASK, task.id(), choices.version(), choices.targets().getFirst(),
                Scenario.REASON, key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9576")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a change of the state without a key is refused, writes nothing, and its page carries a fresh key")
    void stateWithoutKey(String key, Scenario s) {
        SaveResult task = s.newTask("console key task");
        String state = s.bean(DetailService.class).task(task.id()).state();
        int rows = s.history(HistoryEntity.TASK, task.id()).size();
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(DetailScreens.class).changeTaskStatus(TestOwners.OWNER, taskMove(s, task, key),
                failure));

        assertThat(s.bean(DetailService.class).task(task.id()).state()).isEqualTo(state);
        assertThat(s.history(HistoryEntity.TASK, task.id())).hasSize(rows);
        assertThat(failure.read().attributes()).containsEntry("statusFormFailed", true);
        assertFreshKey(failure.read().attributes().get("statusOperationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9577")
    @Test
    @DisplayName("a change of the state sent twice with its key is written once and replayed the second time")
    void stateResubmissionReplays(Scenario s) {
        SaveResult task = s.newTask("console key task");
        int rows = s.history(HistoryEntity.TASK, task.id()).size();
        StatusForm form = taskMove(s, task, Scenario.uuid());
        DetailScreens screens = s.bean(DetailScreens.class);

        screens.changeTaskStatus(TestOwners.OWNER, form, new Registered<>());
        screens.changeTaskStatus(TestOwners.OWNER, form, new Registered<>());

        assertThat(s.bean(DetailService.class).task(task.id()).state()).isEqualTo(form.to());
        assertThat(s.history(HistoryEntity.TASK, task.id())).hasSize(rows + 1);
    }

    // ---- the retraction of a verification record ----

    private static String verification(Scenario s) {
        String task = s.newTask("verified task").id();
        return s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", task)),
                        "Ran the checks of the change.",
                        List.of(new ItemInput("the change", "ran it", "it works", "it works", "PASS")), "PASS",
                        Scenario.REASON, null, "local workstation", null))
                .id();
    }

    private static VerificationReadService.@Nullable RetractionView retraction(Scenario s, String id) {
        return s.bean(VerificationReadService.class).detail(id).retraction();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9578")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a retraction without a key is refused, retracts nothing, and its page carries a fresh key")
    void retractionWithoutKey(String key, Scenario s) {
        String id = verification(s);
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(VerificationScreens.class).retract(TestOwners.OWNER,
                new RetractForm(id, "Recorded against the wrong task by mistake.", key), failure));

        assertThat(retraction(s, id)).isNull();
        assertThat(failure.read().attributes()).containsEntry("retractFailed", true);
        assertFreshKey(failure.read().attributes().get("retractOperationKey"));
        assertThat(failure.read().attributes().get("retractOperationKey")).isNotEqualTo(key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9579")
    @Test
    @DisplayName("a refused retraction that sent a key shows its page with that key, so sending it again is still one operation")
    void refusedRetractionKeepsItsKey(Scenario s) {
        String id = verification(s);
        VerificationScreens screens = s.bean(VerificationScreens.class);
        screens.retract(TestOwners.OWNER, new RetractForm(id, "Recorded against the wrong task by mistake.",
                Scenario.uuid()), new Registered<>());
        String key = Scenario.uuid();
        Registered<PageModel> failure = new Registered<>();

        // the record is retracted already: a retraction with another key is refused
        Throwable refused = catchThrowable(() -> screens.retract(TestOwners.OWNER,
                new RetractForm(id, "Retracted a second time.", key), failure));

        assertThat(refused).as("the second retraction is refused").isNotNull();
        assertThat(failure.read().attributes()).containsEntry("retractFailed", true)
                .containsEntry("retractReason", "Retracted a second time.")
                .containsEntry("retractOperationKey", key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9580")
    @Test
    @DisplayName("a retraction sent twice with its key retracts once and is replayed the second time")
    void retractionResubmissionReplays(Scenario s) {
        String id = verification(s);
        RetractForm form = new RetractForm(id, "Recorded against the wrong task by mistake.", Scenario.uuid());
        VerificationScreens screens = s.bean(VerificationScreens.class);

        screens.retract(TestOwners.OWNER, form, new Registered<>());
        // a second retraction that is written again is refused as NOTHING_CHANGES; a replay answers as the first did
        screens.retract(TestOwners.OWNER, form, new Registered<>());

        assertThat(retraction(s, id)).isNotNull();
    }

    // ---- test cases ----

    private static void enableTests(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
    }

    private static long cases(Scenario s) {
        return s.testCaseCountInProject();
    }

    private static NewCaseForm newCase(Scenario s, String key) {
        return new NewCaseForm(s.projectId(), "MANUAL", "Console key case", "Verify the key of the form", "", "", "",
                "", "", "", "", List.of(), List.of(), key);
    }

    private static TestCaseSaveResult storedCase(Scenario s) {
        return s.bean(ConsoleTestService.class).createCase(TestOwners.OWNER, new CreateCaseCommand(s.projectId(),
                "MANUAL", "Console key case", "Verify the key of the form", null, null, null, null, null, null, null,
                null, List.of(), null, Scenario.uuid()));
    }

    private static EditCaseForm editCase(Scenario s, TestCaseSaveResult stored, String key) {
        return new EditCaseForm(s.projectId(), stored.id(), stored.version(), "Edited title", "Edited purpose", null,
                null, null, null, null, null, null, null, "ACTIVE", OWNER_REASON, key);
    }

    private static String milestoneId(Scenario s) {
        s.ensureMilestone(MILESTONE);
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> MILESTONE.equals(m.name())).findFirst().orElseThrow().id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9581")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a new test case without a key is refused, creates nothing, and its form comes back with a fresh key")
    void newCaseWithoutKey(String key, Scenario s) {
        enableTests(s);
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).createCase(TestOwners.OWNER, newCase(s, key), failure));

        assertThat(cases(s)).isZero();
        NewCaseForm shown = (NewCaseForm) Objects.requireNonNull(failure.read().attributes().get("caseForm"));
        assertThat(shown.title()).isEqualTo("Console key case");
        assertFreshKey(shown.operationKey());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9582")
    @Test
    @DisplayName("a new test case sent twice with its key is created once and replayed the second time")
    void newCaseResubmissionReplays(Scenario s) {
        enableTests(s);
        NewCaseForm form = newCase(s, Scenario.uuid());
        TestScreens screens = s.bean(TestScreens.class);

        String first = screens.createCase(TestOwners.OWNER, form, new Registered<>());
        String second = screens.createCase(TestOwners.OWNER, form, new Registered<>());

        assertThat(second).isEqualTo(first);
        assertThat(cases(s)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9583")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("an edit of a test case without a key is refused, changes nothing, and its form comes back with a fresh key")
    void caseEditWithoutKey(String key, Scenario s) {
        enableTests(s);
        TestCaseSaveResult stored = storedCase(s);
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).editCase(TestOwners.OWNER, editCase(s, stored, key),
                failure));

        TestCaseRepository.Case after = s.bean(TestCaseRepository.class).findCase(stored.id()).orElseThrow();
        assertThat(after.version()).isEqualTo(stored.version());
        assertThat(after.title()).isEqualTo("Console key case");
        assertThat(failure.read().attributes()).containsEntry("editFormFailed", true);
        assertFreshKey(((EditCaseForm) Objects.requireNonNull(failure.read().attributes().get("editForm")))
                .operationKey());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9584")
    @Test
    @DisplayName("an edit of a test case sent twice with its key is written once and replayed the second time")
    void caseEditResubmissionReplays(Scenario s) {
        enableTests(s);
        TestCaseSaveResult stored = storedCase(s);
        EditCaseForm form = editCase(s, stored, Scenario.uuid());
        TestScreens screens = s.bean(TestScreens.class);

        screens.editCase(TestOwners.OWNER, form, new Registered<>());
        // written again, the second edit would be refused as VERSION_CONFLICT: it names the version before the first
        screens.editCase(TestOwners.OWNER, form, new Registered<>());

        TestCaseRepository.Case after = s.bean(TestCaseRepository.class).findCase(stored.id()).orElseThrow();
        assertThat(after.version()).isEqualTo(stored.version() + 1);
        assertThat(after.title()).isEqualTo("Edited title");
    }

    /** A stored case, the milestone it is not linked to yet, and the number of the case's history rows. */
    private record CaseToLink(TestCaseSaveResult stored, String milestone, int rows) {

        static CaseToLink of(Scenario s, TestCaseSaveResult stored, String milestone) {
            return new CaseToLink(stored, milestone, s.history(HistoryEntity.TEST_CASE, stored.id()).size());
        }

        static CaseToLink create(Scenario s) {
            enableTests(s);
            String milestone = milestoneId(s);
            return of(s, storedCase(s), milestone);
        }

        void assertNothingLinked(Scenario s) {
            assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), stored.id(), milestone)).isEmpty();
            assertThat(s.history(HistoryEntity.TEST_CASE, stored.id())).hasSize(rows);
        }

        void assertLinkedOnceUnder(Scenario s, String key) {
            var entries = s.history(HistoryEntity.TEST_CASE, stored.id());
            assertThat(entries).hasSize(rows + 1);
            assertThat(Objects.requireNonNull(entries.getLast().operationKey()).value()).isEqualTo(key);
        }
    }

    /** A case linked to the milestone {@code from}, to be carried over to the milestone of {@code target}. */
    private record CarryOver(String from, CaseToLink target) {

        static CarryOver create(Scenario s) {
            enableTests(s);
            String from = milestoneId(s);
            s.ensureMilestone("16.1.0");
            String to = s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                    .filter(m -> "16.1.0".equals(m.name())).findFirst().orElseThrow().id();
            TestCaseSaveResult stored = storedCase(s);
            s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, stored.id(), from, false,
                    Scenario.uuid());
            return new CarryOver(from, CaseToLink.of(s, stored, to));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9585")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a link of a test case to a milestone without a key is refused, links nothing, and its page carries fresh keys")
    void caseLinkWithoutKey(String key, Scenario s) {
        CaseToLink link = CaseToLink.create(s);
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).changeCaseMilestone(TestOwners.OWNER, link.stored().id(),
                link.milestone(), false, key, failure));

        link.assertNothingLinked(s);
        assertFreshKey(failure.read().attributes().get("milestoneLinkOperationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9586")
    @Test
    @DisplayName("a link of a test case to a milestone sent twice with its key is written once and replayed the second time")
    void caseLinkResubmissionReplays(Scenario s) {
        CaseToLink link = CaseToLink.create(s);
        String caseId = link.stored().id();
        String key = Scenario.uuid();
        TestScreens screens = s.bean(TestScreens.class);

        screens.changeCaseMilestone(TestOwners.OWNER, caseId, link.milestone(), false, key, new Registered<>());
        screens.changeCaseMilestone(TestOwners.OWNER, caseId, link.milestone(), false, key, new Registered<>());

        assertThat(s.bean(TestCaseRepository.class).findMilestoneLink(s.projectId(), caseId, link.milestone()))
                .isPresent();
        assertThat(s.history(HistoryEntity.TEST_CASE, caseId)).hasSize(link.rows() + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9587")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a bulk link without a key is refused, links nothing, and its page carries a fresh key")
    void bulkLinkWithoutKey(String key, Scenario s) {
        CaseToLink link = CaseToLink.create(s);
        Registered<ListView<WaiverItemView>> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).bulkLinkActiveCases(TestOwners.OWNER, s.projectId(),
                link.milestone(), key, 50, failure));

        link.assertNothingLinked(s);
        assertFreshKey(failure.read().data().get("bulkLinkOperationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9588")
    @Test
    @DisplayName("a bulk link records the client operation key and leaves no duplicate links or history when sent again")
    void bulkLinkRecordsClientOperationKey(Scenario s) {
        CaseToLink link = CaseToLink.create(s);
        String key = Scenario.uuid();
        TestScreens screens = s.bean(TestScreens.class);

        assertThat(screens.bulkLinkActiveCases(TestOwners.OWNER, s.projectId(), link.milestone(), key, 50,
                new Registered<>()).linkedCount()).isEqualTo(1);
        assertThat(screens.bulkLinkActiveCases(TestOwners.OWNER, s.projectId(), link.milestone(), key, 50,
                new Registered<>()).linkedCount()).isZero();

        link.assertLinkedOnceUnder(s, key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9589")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a carry-over without a key is refused, links nothing, and its page carries a fresh key")
    void carryOverWithoutKey(String key, Scenario s) {
        CarryOver carried = CarryOver.create(s);
        Registered<ListView<WaiverItemView>> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).carryOverCases(TestOwners.OWNER, s.projectId(),
                carried.from(), carried.target().milestone(), key, 50, failure));

        carried.target().assertNothingLinked(s);
        assertFreshKey(failure.read().data().get("carryOverOperationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9590")
    @Test
    @DisplayName("a carry-over records the client operation key and leaves no duplicate links or history when sent again")
    void carryOverRecordsClientOperationKey(Scenario s) {
        CarryOver carried = CarryOver.create(s);
        String toMs = carried.target().milestone();
        String key = Scenario.uuid();
        TestScreens screens = s.bean(TestScreens.class);

        assertThat(screens.carryOverCases(TestOwners.OWNER, s.projectId(), carried.from(), toMs, key, 50, new Registered<>())
                .linkedCount()).isEqualTo(1);
        assertThat(screens.carryOverCases(TestOwners.OWNER, s.projectId(), carried.from(), toMs, key, 50, new Registered<>())
                .linkedCount()).isZero();

        carried.target().assertLinkedOnceUnder(s, key);
    }

    // ---- test case waivers ----

    private static TestWaiverResult requestedWaiver(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.sync(s, MILESTONE, "k::a");
        return (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE,
                        TestRuns.caseId(s, "k::a"), "NOT_RUN", null, null, "waive k::a for now")))
                .results().getFirst();
    }

    private static WaiverDecisionForm decision(Scenario s, TestWaiverResult waiver, String key) {
        return new WaiverDecisionForm(waiver.waiverId(), "APPROVED", waiver.version(), OWNER_REASON, key,
                s.projectId(), null);
    }

    private static TestWaiverState waiverState(Scenario s, TestWaiverResult waiver) {
        return s.bean(TestWaiverRepository.class).find(waiver.waiverId()).orElseThrow().state();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9591")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("a waiver decision without a key is refused, decides nothing, and its dialog comes back with a fresh key")
    void waiverDecisionWithoutKey(String key, Scenario s) {
        TestWaiverResult waiver = requestedWaiver(s);
        Registered<ListView<WaiverItemView>> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(TestScreens.class).decideWaiver(TestOwners.OWNER, decision(s, waiver, key), 50,
                failure));

        assertThat(waiverState(s, waiver)).isEqualTo(TestWaiverState.REQUESTED);
        ListView<WaiverItemView> shown = failure.read();
        assertThat(shown.data()).containsEntry("failedWaiverId", waiver.waiverId());
        assertFreshKey(((WaiverDecisionForm) Objects.requireNonNull(shown.data().get("failedWaiverForm")))
                .operationKey());
        assertThat(shown.page().items()).filteredOn(item -> waiver.waiverId().equals(item.id()))
                .singleElement().satisfies(item -> assertFreshKey(item.operationKey()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9592")
    @Test
    @DisplayName("a waiver decision sent twice with its key is written once and replayed the second time")
    void waiverDecisionResubmissionReplays(Scenario s) {
        TestWaiverResult waiver = requestedWaiver(s);
        WaiverDecisionForm form = decision(s, waiver, Scenario.uuid());
        TestScreens screens = s.bean(TestScreens.class);

        screens.decideWaiver(TestOwners.OWNER, form, 50, new Registered<>());
        // written again, the second decision would be refused: the waiver is no longer REQUESTED at its version
        screens.decideWaiver(TestOwners.OWNER, form, 50, new Registered<>());

        assertThat(waiverState(s, waiver)).isEqualTo(TestWaiverState.APPROVED);
    }

    // ---- an item created inside a milestone ----

    private static ItemForm newIssue(String key) {
        return new ItemForm(key, null, "Console key issue", "ARC", "P2", "symptom of the issue", "cause of the issue",
                null, null, null, null, null, null, null, Scenario.REASON);
    }

    private static long issues(Scenario s) {
        return s.issueCountInProject();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9593")
    @ParameterizedTest(name = "key [{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("an item created in a milestone without a key is refused, creates nothing, and its form comes back with a fresh key")
    void milestoneItemWithoutKey(String key, Scenario s) {
        String milestone = milestoneId(s);
        long before = issues(s);
        Registered<PageModel> failure = new Registered<>();

        assertKeyRequired(key, () -> s.bean(MilestoneScreens.class).createItem(TestOwners.OWNER, s.projectId(), milestone,
                HistoryEntity.ISSUE, newIssue(key), failure));

        assertThat(issues(s)).isEqualTo(before);
        assertThat(failure.read().attributes()).containsEntry("creating", true);
        assertFreshKey(failure.read().attributes().get("operationKey"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9594")
    @Test
    @DisplayName("an item created in a milestone sent twice with its key is created once and replayed the second time")
    void milestoneItemResubmissionReplays(Scenario s) {
        String milestone = milestoneId(s);
        long before = issues(s);
        ItemForm form = newIssue(Scenario.uuid());
        MilestoneScreens screens = s.bean(MilestoneScreens.class);

        screens.createItem(TestOwners.OWNER, s.projectId(), milestone, HistoryEntity.ISSUE, form, new Registered<>());
        screens.createItem(TestOwners.OWNER, s.projectId(), milestone, HistoryEntity.ISSUE, form, new Registered<>());

        assertThat(issues(s)).isEqualTo(before + 1);
    }
}
