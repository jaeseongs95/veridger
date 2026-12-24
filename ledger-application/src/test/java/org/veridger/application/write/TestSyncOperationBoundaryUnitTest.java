// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.tests.ingest.TestNames;
import org.veridger.application.tests.ingest.TestNdjsonReader;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestSyncResult.CaseWithoutTest;
import org.veridger.application.write.WriteResult.TestSyncResult.UnnumberedTest;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.VisibleText;

@VeridgerKind("UNIT")
class TestSyncOperationBoundaryUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final String AUTHOR = "claude:a";
    private static final String C1 = "DEMO-TC-UNIT-0001";
    private static final String C2 = "DEMO-TC-UNIT-0002";
    private static final String C3 = "DEMO-TC-UNIT-0003";
    private static final TestMilestones.Milestone MS1 = new TestMilestones.Milestone("ms1", "1.0");

    private final Rows rows = mock(Rows.class);
    private final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    private final ProjectAttributeService attributes = mock(ProjectAttributeService.class);
    private final ProjectAttributes settings = mock(ProjectAttributes.class);
    private final TestMilestones milestones = mock(TestMilestones.class);
    private final TestCaseRepository caseRepo = mock(TestCaseRepository.class);
    private final LinkedTestRepository linkedTests = mock(LinkedTestRepository.class);
    private final TestRunRepository runs = mock(TestRunRepository.class);
    private final TestWaiverRepository waivers = mock(TestWaiverRepository.class);
    private final TestStandings standings = mock(TestStandings.class);
    private final TestScopes scopes = mock(TestScopes.class);
    private final HistoryWriter history = mock(HistoryWriter.class);
    private final TestIngestRepository ingests = mock(TestIngestRepository.class);
    private final TestIngestRoom room = mock(TestIngestRoom.class);
    private final CiCaller ci = mock(CiCaller.class);
    private final ObjectProvider<TestIngestStore> store = mock();

    private final TestSyncOperation op = new TestSyncOperation(mock(WriteGate.class), mock(ReceiptService.class), rows, codes,
            attributes, milestones, caseRepo, linkedTests, runs, waivers, mock(TestMilestonePin.class), standings, scopes,
            history, CLOCK, ingests, store, TestIngestProperties.defaults(), room);

    @BeforeEach
    void aProjectWithThreeActiveCases() {
        Project project = mock(Project.class);
        when(project.id()).thenReturn(ProjectId.of("p1"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(project);
        when(attributes.of("p1")).thenReturn(settings);
        CommonCode unit = new CommonCode(CodeGroup.TEST_CASE_KIND, CodeValue.of("UNIT"), "단위", "Unit", null, null, 1,
                CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(new CodeCatalog(CodeGroup.TEST_CASE_KIND, List.of(unit)));
        when(caseRepo.casesOfProject(eq("p1"), any())).thenReturn(TestCases.byId(TestCases.active(C1, "p1"),
                TestCases.active(C2, "p1"), TestCases.active(C3, "p1")));
        when(milestones.activeMilestones(eq("p1"), eq("ms1"), any(), any(), any())).thenReturn(List.of(MS1));
        when(runs.ensureSummary(eq("p1"), anyString())).thenAnswer(call ->
                new TestRunRepository.Summary("p1", call.getArgument(1), 0, 0, 0, 0, 0, 7L, 0L));
        when(scopes.checkMilestoneReduction(eq("p1"), anyString(), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(0, 0, 0, List.of()));
        when(ci.authorId()).thenReturn(AuthorId.of("ci:tok"));
        when(store.getIfAvailable()).thenReturn(mock(TestIngestStore.class));
    }

    private static TestInput test(String name, String... caseIds) {
        return new TestInput(name, "UNIT", List.of(caseIds), "junit5", "A.java", false);
    }

    private static TestInput disabled(String name, String... caseIds) {
        return new TestInput(name, "UNIT", List.of(caseIds), "junit5", "A.java", true);
    }

    private static LinkedTest linked(String caseId, String suite, String name) {
        return new LinkedTest(caseId, suite, name, "junit5", "A.java", false);
    }

    /** A call for the milestone {@code milestone}, or for none, with the tests of the suite {@code backend}. */
    private static TestSyncCommand inline(@Nullable String milestone, TestInput... tests) {
        return new TestSyncCommand("op", "p1", milestone, null, null, null, "backend", List.of(tests), null,
                "sync reason text");
    }

    private static TestSyncCommand fromFile(String ingestId, @Nullable String milestone, @Nullable String milestoneName,
            @Nullable List<String> ids, @Nullable List<String> names) {
        return new TestSyncCommand("op", "p1", milestone, milestoneName, ids, names, null, null, null, ingestId, null,
                "sync reason text").withFile(new TestSyncCommand.FileTests("backend", List.of(test("pkg.A.one()", C1))));
    }

    private static TestSyncCommand staged(@Nullable String milestone, @Nullable List<String> ids, @Nullable List<String> names) {
        return new TestSyncCommand("op", "p1", milestone, null, ids, names, null, null,
                new TestResultsCommand.UploadInput(128L, "a".repeat(64), "MANIFEST_NDJSON"), null, null, "sync reason text");
    }

    private static TestIngestRepository.Ingest manifest(String id, TestIngestState state, @Nullable String milestone,
            @Nullable String targets, Instant purgeAfter) {
        return new TestIngestRepository.Ingest(id, "p1", milestone, null, "b".repeat(64), 64L,
                TestIngestFormat.MANIFEST_NDJSON, "3", state, null, null, AUTHOR, T0.minusSeconds(60), purgeAfter, targets,
                false);
    }

    private static WriteContext author() {
        return context(new GateSession(AuthorId.of(AUTHOR), Channel.AUTHOR));
    }

    private static WriteContext context(GateSession session) {
        return new WriteContext(session, Reason.of("sync reason text"), OperationKey.parse(UUID.randomUUID().toString()));
    }

    private TestSyncResult sync(TestSyncCommand command) {
        return op.prepare(command).execute().apply(author());
    }

    private void refused(TestSyncCommand command, String path, ValidationReason reason, String... args) {
        assertThatThrownBy(() -> sync(command)).satisfies(refusal(path, reason, args));
        nothingIsWritten();
    }

    private void nothingIsWritten() {
        verify(linkedTests, never()).replaceSuite(anyString(), anyString(), any(), anyString(), any());
        verify(caseRepo, never()).linkCases(any());
        verify(caseRepo, never()).updateMilestoneLink(anyString(), anyString(), anyString(), anyBoolean(), anyLong(),
                anyString(), any());
        verify(ingests, never()).markParsed(anyString(), anyString(), any());
        verifyNoInteractions(history, waivers);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7791")
    @Test
    @DisplayName("a sync replaces the tests of its suite; the answer names the tests without a number and the cases that lost their test, and no case is written or taken out of a milestone")
    void aSyncReplacesTheTestsOfItsSuite() {
        when(linkedTests.ofSuite("p1", "backend")).thenReturn(List.of(linked(C1, "backend", "pkg.A.one()"),
                linked(C3, "backend", "pkg.A.gone()")));

        TestSyncResult result = sync(inline(null, test("pkg.A.one()", C1, C2), test("pkg.A.new()")));

        ArgumentCaptor<Collection<LinkedTest>> links = ArgumentCaptor.captor();
        verify(linkedTests).replaceSuite(eq("p1"), eq("backend"), links.capture(), eq(AUTHOR), eq(T0));
        assertThat(links.getValue()).containsExactly(linked(C1, "backend", "pkg.A.one()"),
                linked(C2, "backend", "pkg.A.one()"));
        assertThat(result.suite()).isEqualTo("backend");
        assertThat(result.tests()).isEqualTo(2);
        assertThat(result.linkedCases()).isEqualTo(2);
        assertThat(result.unnumbered()).isEqualTo(1);
        assertThat(result.unnumberedTests()).containsExactly(new UnnumberedTest("pkg.A.new()", "UNIT"));
        assertThat(result.unlinkedCases()).isEqualTo(1);
        assertThat(result.casesWithoutTest()).containsExactly(new CaseWithoutTest(C3, "pkg.A.gone()"));
        verify(history).append(any(), any());
        verify(caseRepo, never()).insertCases(any());
        verify(caseRepo, never()).updateCase(any(), anyLong());
        verify(caseRepo, never()).unlinkCases(anyString(), anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7792")
    @Test
    @DisplayName("the same suite sent again writes nothing and answers no change")
    void theSameSuiteAgainChangesNothing() {
        when(linkedTests.ofSuite("p1", "backend")).thenReturn(List.of(linked(C1, "backend", "pkg.A.one()")));
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(TestCases.links("p1", "ms1", List.of(C1)));

        TestSyncResult result = sync(inline("ms1", test("pkg.A.one()", C1)));

        assertThat(result.linkedCases()).isEqualTo(1);
        assertThat(result.milestoneLinked()).isZero();
        assertThat(result.historyId()).isNull();
        nothingIsWritten();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7793")
    @Test
    @DisplayName("only the first tests and cases are named in the answer, and all of them are counted")
    void theAnswerNamesTheFirstAndCountsAll() {
        int all = SuiteTests.SHOWN + 1;
        when(linkedTests.ofSuite("p1", "backend")).thenReturn(IntStream.rangeClosed(1, all)
                .mapToObj(i -> linked("DEMO-TC-UNIT-9%03d".formatted(i), "backend", "gone" + i)).toList());

        TestSyncResult result = sync(inline(null, IntStream.rangeClosed(1, all).mapToObj(i -> test("t" + i))
                .toArray(TestInput[]::new)));

        assertThat(result.unnumbered()).isEqualTo(all);
        assertThat(result.unnumberedTests()).hasSize(SuiteTests.SHOWN);
        assertThat(result.unlinkedCases()).isEqualTo(all);
        assertThat(result.casesWithoutTest()).hasSize(SuiteTests.SHOWN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7794")
    @Test
    @DisplayName("a call that names no suite or a wrong one, no tests or too many, or a suite beside a file is refused before anything is read")
    void aWrongCallIsRefused() {
        List<TestInput> one = List.of(test("pkg.A.one()", C1));
        for (String blank : Arrays.asList(null, " ")) {
            refused(new TestSyncCommand("op", "p1", null, null, null, null, blank, List.copyOf(one), null, "r"), "suite",
                    ValidationReason.REQUIRED);
        }
        refused(new TestSyncCommand("op", "p1", null, null, null, null, "-x", List.copyOf(one), null, "r"), "suite",
                ValidationReason.MUST_MATCH, TestNames.LABEL_FORMAT);
        refused(inline(null), "tests", ValidationReason.MUST_HOLD_ITEMS, "1", "200");
        refused(inline(null, IntStream.rangeClosed(0, TestSyncOperation.MAX_TESTS).mapToObj(i -> test("t" + i))
                .toArray(TestInput[]::new)), "tests", ValidationReason.MUST_HOLD_ITEMS, "1", "200");
        refused(new TestSyncCommand("op", "p1", null, null, null, null, "backend", null, null, "ing-1", null, "r"), "suite",
                ValidationReason.EXISTS_ONLY_FOR, "tests");
        refused(new TestSyncCommand("op", "p1", null, null, null, null, null, null, null, "r"), "tests",
                ValidationReason.MUST_BE_EXACTLY_ONE_OF, "tests, upload", "ingest_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7795")
    @Test
    @DisplayName("a test is refused at its place: no name, no kind or a wrong one, a name given twice, a number of a wrong form, one twice, of another kind, and more than a test may have")
    void aWrongTestIsRefusedAtItsPlace() {
        refused(inline(null, test(" ")), "tests[0].name", ValidationReason.REQUIRED);
        refused(inline(null, test("\u202E")), "tests[0].name", ValidationReason.REQUIRED);
        refused(inline(null, new TestInput("t", null, null, null, null, null)), "tests[0].case_kind",
                ValidationReason.REQUIRED);
        refused(inline(null, new TestInput("t", "unit", null, null, null, null)), "tests[0].case_kind",
                ValidationReason.TEST_CASE_KIND_FORMAT);
        refused(inline(null, test("t"), test("t")), "tests[1].name", ValidationReason.TEST_KEY_TWICE, "t");
        refused(inline(null, test("t", "DEMO-TC-UNIT-1")), "tests[0].case_ids", ValidationReason.TEST_ID_FORMAT,
                TestCaseId.FORM);
        refused(inline(null, test("t", C1, C1)), "tests[0].case_ids", ValidationReason.LISTED_TWICE, C1);
        refused(inline(null, test("t", "DEMO-TC-INT-0001")), "tests[0].case_ids", ValidationReason.TEST_KIND_DIFFERS,
                "DEMO-TC-INT-0001", "INT", "UNIT");
        refused(inline(null, test("t", IntStream.rangeClosed(0, TestNdjsonReader.MAX_CASE_IDS)
                .mapToObj("DEMO-TC-UNIT-1%03d"::formatted).toArray(String[]::new))), "tests[0].case_ids",
                ValidationReason.MUST_HOLD_ITEMS, "0", Integer.toString(TestNdjsonReader.MAX_CASE_IDS));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7796")
    @Test
    @DisplayName("a number on two tests of the suite, or on the test of another suite, is refused with both tests; the same test in another suite has moved and is taken")
    void aNumberStandsOnOneTest() {
        refused(inline(null, test("one", C1), test("two", C1)), "tests[1].case_ids",
                ValidationReason.TEST_NUMBER_ON_TWO_TESTS, C1, "one", "two", "backend");

        LinkedTestRepository.Conflict conflict = new LinkedTestRepository.Conflict(linked(C1, "backend", "one"),
                linked(C1, "frontend", "other"));
        when(linkedTests.conflicts(eq("p1"), eq("backend"), any())).thenReturn(List.of(conflict));
        refused(inline(null, test("one", C1)), "tests", ValidationReason.TEST_NUMBER_ON_TWO_TESTS, C1, "one", "other",
                "frontend");

        when(linkedTests.conflicts(eq("p1"), eq("backend"), any())).thenReturn(List.of());
        when(linkedTests.replaceSuite(anyString(), anyString(), any(), anyString(), any())).thenReturn(List.of(conflict));
        assertThatThrownBy(() -> sync(inline("ms1", test("one", C1)))).as("a sync that another one overtook")
                .satisfies(refusal("tests", ValidationReason.TEST_NUMBER_ON_TWO_TESTS, C1, "one", "other", "frontend"));
        verify(caseRepo, never()).linkCases(any());
        verifyNoInteractions(history);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7797")
    @Test
    @DisplayName("numbers that the project does not have, and those of retired cases, are refused with their tests; the first are named and the others counted")
    void numbersOfNoActiveCaseAreRefused() {
        String none = "DEMO-TC-UNIT-0008";
        refused(inline(null, test("one", C1), test("two", none)), "tests", ValidationReason.TEST_CASES_NOT_FOUND,
                none + " (two)", "0");
        String many = "DEMO-TC-UNIT-7%03d";
        refused(inline(null, IntStream.rangeClosed(1, 23).mapToObj(i -> test("t" + i, many.formatted(i)))
                .toArray(TestInput[]::new)), "tests", ValidationReason.TEST_CASES_NOT_FOUND,
                String.join(", ", IntStream.rangeClosed(1, 20).mapToObj(i -> many.formatted(i) + " (t" + i + ")").toList()),
                "3");

        when(caseRepo.casesOfProject(eq("p1"), any()))
                .thenReturn(TestCases.byId(TestCases.of(C2, "p1", TestCaseState.RETIRED)));
        refused(inline(null, test("two", C2)), "tests", ValidationReason.TEST_CASES_RETIRED, C2 + " (two)", "0");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7798")
    @Test
    @DisplayName("a test without a number is refused only where the project requires one")
    void aRequiredNumberIsAskedFor() {
        when(settings.testCaseIdRequired()).thenReturn(true);
        refused(inline(null, test("one", C1), test("two")), "tests", ValidationReason.TEST_CASE_ID_REQUIRED, "two", "0");

        when(settings.testCaseIdRequired()).thenReturn(false);
        assertThat(sync(inline(null, test("one", C1), test("two"))).unnumbered()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7799")
    @Test
    @DisplayName("the cases of the tests are linked to the milestone as their test is: a new link, one that is turned on again, and one that is turned off, whose waiver ends")
    void theMilestoneFollowsTheTests() {
        Map<String, TestCaseRepository.MilestoneLink> links = TestCases.links("p1", "ms1", List.of(C2));
        links.put(C3, new TestCaseRepository.MilestoneLink("p1", C3, "ms1", true, 2L, AUTHOR, T0));
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(links);

        TestSyncResult result = sync(inline("ms1", test("one", C1), disabled("two", C2), test("three", C3)));

        assertThat(result.milestoneLinked()).isEqualTo(1);
        assertThat(result.milestoneDisabled()).isEqualTo(1);
        verify(caseRepo).linkCases(List.of(new TestCaseRepository.MilestoneLink("p1", C1, "ms1", false, 7L, AUTHOR, T0)));
        verify(caseRepo).updateMilestoneLink("p1", C2, "ms1", true, 0L, AUTHOR, T0);
        verify(caseRepo).updateMilestoneLink("p1", C3, "ms1", false, 7L, AUTHOR, T0);
        verify(waivers).expireStandingOfCase("p1", "ms1", C2, AUTHOR, T0, "disabled in manifest");
        verify(standings).refreshSummary("p1", "ms1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7800")
    @Test
    @DisplayName("turning off a test that a gated milestone has not met, or that open work still needs, is refused for authors and for CI; the console may do it")
    void aNeededTestStaysOn() {
        when(settings.testGate()).thenReturn(true);
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(TestCases.links("p1", "ms1", List.of(C1)));
        when(standings.of("p1", "ms1")).thenReturn(Map.of(C1, TestStanding.FAIL));
        TestSyncCommand off = inline("ms1", disabled("one", C1));
        refused(off, "tests", ValidationReason.TEST_CASE_UNMET_PROTECTED, C1, "1.0");
        assertThatThrownBy(() -> op.prepare(off).execute().apply(context(GateSession.ci(ci))))
                .satisfies(refusal("tests", ValidationReason.TEST_CASE_UNMET_PROTECTED, C1, "1.0"));

        when(standings.of("p1", "ms1")).thenReturn(Map.of(C1, TestStanding.MET));
        when(scopes.unmetSinceReturn("p1", "ms1", List.of(C1))).thenReturn(Set.of(C1));
        refused(off, "tests", ValidationReason.TEST_CASE_UNMET_PROTECTED, C1, "1.0");

        when(scopes.unmetSinceReturn("p1", "ms1", List.of(C1))).thenReturn(Set.of());
        when(scopes.checkMilestoneReduction(eq("p1"), eq("ms1"), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(1, 2, 1, List.of("DEMO-T-0001")));
        refused(off, "tests", ValidationReason.TEST_SCOPE_REDUCED, "1", "2", "1");

        TestSyncResult console = op.prepare(off).execute().apply(context(GateSession.ownerConsole()));
        assertThat(console.milestoneDisabled()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7801")
    @Test
    @DisplayName("the scope of open work is judged on the cases as they are after the sync: without the one turned off, with those linked or turned on")
    void theScopeIsJudgedOnTheCasesAfterTheSync() {
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(TestCases.links("p1", "ms1", List.of(C1)));
        TestCaseRepository.Case unseen = TestCases.active("DEMO-TC-UNIT-0009", "p1");
        when(caseRepo.scopeCandidatesOfMilestone("p1", "ms1"))
                .thenReturn(TestCases.candidates(TestCases.active(C1, "p1"), unseen));

        sync(inline("ms1", disabled("one", C1), test("two", C2)));

        ArgumentCaptor<Collection<TestCaseRepository.ScopeCandidate>> after = ArgumentCaptor.captor();
        verify(scopes).checkMilestoneReduction(eq("p1"), eq("ms1"), after.capture(), any());
        assertThat(after.getValue())
                .containsExactlyElementsOf(TestCases.candidates(unseen, TestCases.active(C2, "p1")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7802")
    @Test
    @DisplayName("a CI caller syncs only the milestone it was given, whether it stages a file or sends the tests")
    void ciSyncsItsMilestoneOnly() {
        when(room.answer(any())).thenReturn(new WriteResult.TestResultsResult.Upload("ing-1", 128L, "a".repeat(64),
                "MANIFEST_NDJSON", 0L, "STAGED", null));
        IllegalStateException other = new IllegalStateException("another milestone");
        doThrow(other).when(ci).requireMilestone("ms1");
        for (TestSyncCommand command : List.of(staged("ms1", null, null), inline("ms1", test("one", C1)))) {
            assertThatThrownBy(() -> op.prepare(command).execute().apply(context(GateSession.ci(ci)))).isSameAs(other);
        }
        nothingIsWritten();
        verify(ingests, never()).insert(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7803")
    @Test
    @DisplayName("targets of 4000 encoded characters are kept with a staged manifest; one more is refused before any row is written, naming the argument that lists them")
    void targetsThatCannotBeKeptAreRefused() {
        when(milestones.activeMilestones(eq("p1"), any(), any(), eq(List.of("long")), any())).thenReturn(targets(136));
        when(milestones.activeMilestones(eq("p1"), any(), any(), any(), eq(List.of("long")))).thenReturn(targets(136));
        refused(staged(null, List.of("long"), null), "milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "1", "19");
        refused(staged(null, null, List.of("long")), "milestones", ValidationReason.MUST_HOLD_ITEMS, "1", "19");
        verify(ingests, never()).insert(any());

        when(milestones.activeMilestones(eq("p1"), any(), any(), eq(List.of("fits")), any())).thenReturn(targets(135));
        when(room.answer(any())).thenReturn(new WriteResult.TestResultsResult.Upload("ing-1", 128L, "a".repeat(64),
                "MANIFEST_NDJSON", 0L, "STAGED", null));
        assertThat(sync(staged(null, List.of("fits"), null)).milestoneIds()).hasSize(20);
        assertThat(stagedTargets()).hasSize(TestSyncOperation.MAX_ENCODED_TARGETS);
    }

    /** Twenty target milestones: 19 with ids of 198 characters (3860 characters encoded) and one of {@code lastId}. */
    private static List<TestMilestones.Milestone> targets(int lastId) {
        return IntStream.range(0, 20).mapToObj(i -> new TestMilestones.Milestone(
                "m".repeat((i < 19 ? 198 : lastId) - 2) + (10 + i), "v" + i)).toList();
    }

    private String stagedTargets() {
        ArgumentCaptor<TestIngestRepository.Ingest> kept = ArgumentCaptor.captor();
        verify(ingests).insert(kept.capture());
        return Objects.requireNonNull(kept.getValue().targetMilestones());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7804")
    @Test
    @DisplayName("a manifest is staged only where the server keeps files, and synced only after it was read")
    void aFileNeedsAStoreAndIsReadFirst() {
        when(store.getIfAvailable()).thenReturn(null);
        refused(staged("ms1", null, null), "upload", ValidationReason.TEST_INGEST_OFF);
        assertThatThrownBy(() -> op.prepare(new TestSyncCommand("op", "p1", null, null, null, null, null, null, null,
                "ing-1", null, "r"))).isInstanceOf(IllegalStateException.class)
                .hasMessage("the tests of a manifest file are read before sync");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7805")
    @Test
    @DisplayName("a manifest file is synced only while its author can read it: unknown, purged and due files are refused")
    void aFileThatCannotBeReadIsRefused() {
        when(ingests.find("missing")).thenReturn(Optional.empty());
        when(ingests.find("purged")).thenReturn(Optional.of(
                manifest("purged", TestIngestState.PURGED, "ms1", null, T0.plusSeconds(3600))));
        when(ingests.find("due")).thenReturn(Optional.of(manifest("due", TestIngestState.STAGED, "ms1", null, T0)));

        assertThatThrownBy(() -> sync(fromFile("missing", null, null, null, null)))
                .satisfies(failedWith(LookupCode.NOT_FOUND, "test_ingest", "missing"));
        refused(fromFile("purged", null, null, null, null), "ingest_id", ValidationReason.TEST_INGEST_STATE, "PURGED");
        assertThatThrownBy(() -> sync(fromFile("due", null, null, null, null)))
                .satisfies(failedWith(ConflictCode.ARTIFACT_EXPIRED, "due"));
        nothingIsWritten();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7806")
    @Test
    @DisplayName("a file goes to the milestones of the call, else to those it was staged for; it is marked read once")
    void theTargetsOfAFile() {
        Instant later = T0.plusSeconds(3600);
        List<String> kept = List.of("ms,1", "ms;2:3");
        when(ingests.find("one")).thenReturn(Optional.of(manifest("one", TestIngestState.STAGED, "ms1", "   ", later)));
        when(ingests.find("many")).thenReturn(Optional.of(
                manifest("many", TestIngestState.PARSED, null, TestSyncOperation.encodeList(kept), later)));
        when(milestones.activeMilestones("p1", null, null, kept, null)).thenReturn(
                kept.stream().map(id -> new TestMilestones.Milestone(id, id)).toList());
        when(milestones.activeMilestones("p1", " ", "1.0", List.of(), List.of())).thenReturn(List.of(MS1));
        when(milestones.activeMilestones("p1", " ", " ", List.of("ms1"), List.of())).thenReturn(List.of(MS1));
        when(milestones.activeMilestones("p1", " ", " ", List.of(), List.of("1.0"))).thenReturn(List.of(MS1));

        assertThat(sync(fromFile("one", " ", " ", List.of(), List.of())).milestoneIds()).containsExactly("ms1");
        verify(ingests).markParsed(eq("one"), anyString(), any());
        assertThat(sync(fromFile("many", null, null, null, null)).milestoneIds()).containsExactlyElementsOf(kept);
        assertThat(sync(fromFile("many", "ms1", null, null, null)).milestoneIds()).containsExactly("ms1");
        assertThat(sync(fromFile("many", " ", "1.0", List.of(), List.of())).milestoneIds()).containsExactly("ms1");
        assertThat(sync(fromFile("many", " ", " ", List.of("ms1"), List.of())).milestoneIds()).containsExactly("ms1");
        assertThat(sync(fromFile("many", " ", " ", List.of(), List.of("1.0"))).milestoneIds()).containsExactly("ms1");
        verify(ingests, never()).markParsed(eq("many"), anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7807")
    @Test
    @DisplayName("the encoded targets keep commas, colons, semicolons and line ends, and a malformed text is refused with what is wrong")
    void encodedListsAreLossless() {
        List<@Nullable String> special = Arrays.asList("ms,1", "ms;2:3", "ms\n4", null, "plain");
        assertThat(TestSyncOperation.decodeList(Objects.requireNonNull(TestSyncOperation.encodeList(special))))
                .isEqualTo(special);
        assertThat(TestSyncOperation.decodeList(Objects.requireNonNull(TestSyncOperation.encodeList(List.of())))).isEmpty();

        Map.of("ms1,ms2", "Malformed encoded list: missing item count",
                "-1:a;", "Malformed encoded list: invalid item count",
                "2:1:a;", "Malformed encoded list: missing item length",
                "1:5:ab;", "Malformed encoded list: truncated item",
                "1:2:abx", "Malformed encoded list: missing item terminator",
                "1:2:ab;extra", "Malformed encoded list: trailing content",
                "1:null;", "Malformed encoded target_milestones: blank item",
                "1:1: ;", "Malformed encoded target_milestones: blank item").forEach((malformed, message) -> {
                    when(ingests.find("bad")).thenReturn(Optional.of(
                            manifest("bad", TestIngestState.STAGED, null, malformed, T0.plusSeconds(3600))));
                    assertThatThrownBy(() -> sync(fromFile("bad", null, null, null, null)))
                            .isInstanceOf(IllegalStateException.class).hasMessage(message);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7808")
    @Test
    @DisplayName("a text of the call that the database cannot store is refused by name, and its length is counted in characters")
    void limitedRefusesWhatCannotBeStored() {
        assertThat(TestSyncOperation.limited("source_ref", null, 3)).isNull();
        assertThat(TestSyncOperation.limited("source_ref", "  ", 3)).isNull();
        assertThat(TestSyncOperation.limited("source_ref", " abc ", 3)).isEqualTo("abc");
        String faces = "\uD83D\uDE00".repeat(3);
        assertThat(TestSyncOperation.limited("source_ref", faces, 3)).isEqualTo(faces);
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", faces + "x", 3))
                .satisfies(refusal("source_ref", ValidationReason.MUST_BE_AT_MOST_CHARS, "3"));
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", "a\u0000b", 3))
                .satisfies(refusal("source_ref", ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(0)));
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", "a\uD800b", 3))
                .satisfies(refusal("source_ref", ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(0xD800)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7809")
    @Test
    @DisplayName("the digest of a suite does not depend on the order of its tests or of their numbers, and every field of it counts")
    void theDigestOfASuite() {
        String digest = digest("backend", test("one", C1, C2), test("two"));
        assertThat(digest("backend", test("two"), test("one", C2, C1))).isEqualTo(digest);
        assertThat(List.of(digest("frontend", test("one", C1, C2), test("two")),
                digest("backend", test("one", C1), test("two")),
                digest("backend", test("one", C1), test("two", C2)),
                digest("backend", disabled("one", C1, C2), test("two")),
                digest("backend", new TestInput("one", "UNIT", List.of(C1, C2), null, "A.java", false), test("two")),
                digest("backend", new TestInput("one", "UNIT", List.of(C1, C2), "junit5", null, false), test("two")),
                digest("backend", test("one", C1, C2), new TestInput("two", "INT", List.of(), "junit5", "A.java", false))))
                .doesNotContain(digest).doesNotHaveDuplicates();
    }

    private static String digest(String suite, TestInput... tests) {
        return SuiteTests.of(suite, List.of(tests), TestSyncOperation.MAX_TESTS).digest();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7810")
    @Test
    @DisplayName("a suite, a milestone, a source or a kind of a control character is refused for that character, not taken for one that was left out")
    void aControlCharacterIsNoMissingField() {
        List<TestInput> one = List.of(test("pkg.A.one()", C1));
        refused(new TestSyncCommand("op", "p1", null, null, null, null, "\t", one, null, "r"), "suite",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refused(inline("\t", one.getFirst()), "milestone_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refused(new TestSyncCommand("op", "p1", null, null, null, null, "backend", one, "a\nb", "r"), "source_ref",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+000A");
        refused(inline(null, new TestInput("t", "\t", null, null, null, null)), "tests[0].case_kind",
                ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        assertThatThrownBy(() -> TestSyncOperation.limited("reason", "\u001F", 3))
                .satisfies(refusal("reason", ValidationReason.CONTAINS_CONTROL_CHAR, "U+001F"));
        assertThatThrownBy(() -> TestSyncOperation.limited("reason", "a\u202Ebcdef", 3))
                .as("the character comes before the length")
                .satisfies(refusal("reason", ValidationReason.CONTAINS_CONTROL_CHAR, "U+202E"));
        assertThat(TestSyncOperation.limited("reason", "a\nb", 3)).as("a reason has lines").isEqualTo("a\nb");
    }
}
