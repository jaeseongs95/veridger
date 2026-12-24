// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseSpecRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TestCaseText;

@VeridgerKind("UNIT")
class TestCaseSaveOperationBoundaryUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final ProjectId P1 = ProjectId.of("p1");
    private static final String CASE = "DEMO-TC-UNIT-0001";
    private static final SpecId S1 = SpecId.of("DEMO-S-0001");
    private static final SpecId S2 = SpecId.of("DEMO-S-0002");

    private final WriteGate gate = mock(WriteGate.class);
    private final Rows rows = mock(Rows.class);
    private final IdAllocator ids = mock(IdAllocator.class);
    private final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    private final ProjectAttributeService attributes = mock(ProjectAttributeService.class);
    private final MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
    private final TestCaseRepository cases = mock(TestCaseRepository.class);
    private final TestCaseSpecRepository specLinks = mock(TestCaseSpecRepository.class);
    private final TestRunRepository runs = mock(TestRunRepository.class);
    private final TestScopes scopes = mock(TestScopes.class);
    private final TestStandings standings = mock(TestStandings.class);
    private final HistoryWriter history = mock(HistoryWriter.class);
    private final TestCaseSpecs specs = new TestCaseSpecs(gate, rows, specLinks, history);

    private final TestCaseSaveOperation op = new TestCaseSaveOperation(gate, mock(ReceiptService.class), rows,
            ids, codes, attributes, new TestMilestones(attributes, milestoneRepo), milestoneRepo, cases, specs,
            new TestTags(mock(TestTagRepository.class)), runs, mock(TestWaiverRepository.class), mock(TestMilestonePin.class),
            scopes, standings, history, CLOCK);

    @BeforeEach
    void aProjectWithTests() {
        Project project = mock(Project.class);
        when(project.id()).thenReturn(P1);
        when(project.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(P1)).thenReturn(project);
        ProjectAttributes settings = mock(ProjectAttributes.class);
        when(settings.testGate()).thenReturn(true);
        when(settings.testsEnabled()).thenReturn(true);
        when(attributes.of("p1")).thenReturn(settings);
        CommonCode unit = new CommonCode(CodeGroup.TEST_CASE_KIND, CodeValue.of("UNIT"), "단위", "Unit", null, null, 1,
                CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(new CodeCatalog(CodeGroup.TEST_CASE_KIND, List.of(unit)));
        when(ids.nextTestCaseKindNos("p1", "UNIT", 1)).thenReturn(1L);
        when(ids.nextTestCaseNos(ProjectCode.of("DEMO"), 1)).thenReturn(9L);
        when(rows.pinSpec(any())).thenReturn(P1);
        when(specLinks.link(any())).thenReturn(true);
    }

    private static WriteContext author() {
        return new WriteContext(new GateSession(AuthorId.of("claude:a"), Channel.AUTHOR),
                Reason.of("save test case boundary reason"), OperationKey.parse(UUID.randomUUID().toString()));
    }

    /** A new case of the kind UNIT that checks {@code specIds}. */
    private static TestCaseSaveCommand create(@Nullable String inputs, @Nullable String postconditions,
            @Nullable String environment, @Nullable List<@Nullable String> specIds) {
        return new TestCaseSaveCommand("op", "p1", null, null, "UNIT", "T", "P", null, inputs, null, null, postconditions,
                environment, null, null, null, null, null, specIds, "r");
    }

    /** An edit of the case at version 1. */
    private static TestCaseSaveCommand edit(@Nullable String inputs, @Nullable String state,
            @Nullable List<@Nullable String> milestoneIds, @Nullable List<@Nullable String> milestones,
            @Nullable List<@Nullable String> specIds) {
        return new TestCaseSaveCommand("op", "p1", CASE, 1L, null, null, null, null, inputs, null, null, null, null, null,
                null, state, milestoneIds, milestones, specIds, "r");
    }

    private void refused(TestCaseSaveCommand command, String path, ValidationReason reason, String... args) {
        assertThatThrownBy(() -> op.prepare(command).execute().apply(author())).satisfies(refusal(path, reason, args));
        verify(cases, never()).insertCases(any());
        verify(cases, never()).updateCase(any(), anyLong());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7726")
    @Test
    @DisplayName("a new case keeps its inputs, postconditions and environment, names no test, and is linked to its specifications, each with a history row")
    void aNewCaseKeepsItsFieldsAndSpecifications() {
        op.prepare(create("1, 2", "nothing is left", "JDK 25", List.of(S2.value(), S1.value()))).execute().apply(author());

        ArgumentCaptor<List<TestCaseRepository.Case>> written = ArgumentCaptor.captor();
        verify(cases).insertCases(written.capture());
        assertThat(written.getValue()).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(CASE);
            assertThat(List.of(String.valueOf(row.inputs()), String.valueOf(row.postconditions()),
                    String.valueOf(row.environment()))).containsExactly("1, 2", "nothing is left", "JDK 25");
            assertThat(row.testRef()).isNull();
            assertThat(row.framework()).isNull();
            assertThat(row.sourcePath()).isNull();
        });
        InOrder order = inOrder(rows, specLinks);
        order.verify(rows).pinProject(P1);
        order.verify(rows).pinSpec(S1);
        order.verify(rows).pinSpec(S2);
        order.verify(specLinks).link(new TestCaseSpecRepository.Link("p1", CASE, S1.value(), "claude:a", T0));
        order.verify(specLinks).link(new TestCaseSpecRepository.Link("p1", CASE, S2.value(), "claude:a", T0));
        assertThat(historyOps(3)).containsExactly(HistoryOp.CREATE, HistoryOp.LINK, HistoryOp.LINK);
    }

    private List<HistoryOp> historyOps(int count) {
        ArgumentCaptor<HistoryWriter.Entry> entries = ArgumentCaptor.captor();
        verify(history, times(count)).append(any(), entries.capture());
        return entries.getAllValues().stream().map(HistoryWriter.Entry::op).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7727")
    @Test
    @DisplayName("the save asks for the grant of the specifications only when the case is linked to some")
    void theGrantsOfASave() {
        Target ofCases = new Target(P1, Scope.TEST_SYNC);
        assertThat(TestCaseSaveOperation.targets(P1, create(null, null, null, null))).containsExactly(ofCases);
        assertThat(TestCaseSaveOperation.targets(P1, create(null, null, null, List.of()))).containsExactly(ofCases);
        assertThat(TestCaseSaveOperation.targets(P1, create(null, null, null, List.of(S1.value()))))
                .containsExactly(ofCases, new Target(P1, Scope.SPEC_UPDATE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7728")
    @Test
    @DisplayName("a specification that is blank, given twice or of another project is refused before the case is written, and so is a text that is too long")
    void wrongFieldsOfANewCaseAreRefused() {
        refused(create(null, null, null, Arrays.asList(S1.value(), null)), "spec_ids[1]", ValidationReason.REQUIRED);
        refused(create(null, null, null, List.of(S1.value(), S1.value())), "spec_ids", ValidationReason.LISTED_TWICE,
                S1.value());
        refused(create("x".repeat(TestCaseText.MAX_INPUTS + 1), null, null, null), "inputs",
                ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(TestCaseText.MAX_INPUTS));
        refused(create(null, "x".repeat(TestCaseText.MAX_POSTCONDITIONS + 1), null, null), "postconditions",
                ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(TestCaseText.MAX_POSTCONDITIONS));
        refused(create(null, null, "x".repeat(TestCaseText.MAX_ENVIRONMENT + 1), null), "environment",
                ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(TestCaseText.MAX_ENVIRONMENT));
        when(rows.pinSpec(S2)).thenReturn(ProjectId.of("p2"));
        when(gate.elsewhere(any(), any(), any())).thenAnswer(call -> call.getArgument(2));
        refused(create(null, null, null, List.of(S2.value())), "spec_ids", ValidationReason.TARGET_IN_OTHER_PROJECT, "p1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7729")
    @Test
    @DisplayName("an edit refuses milestones and specifications, which have links of their own, and a new case refuses a state")
    void optionsOfTheOtherWayAreRefused() {
        refused(edit(null, null, List.of("ms1"), List.of(), null), "milestone_ids", ValidationReason.EXISTS_ONLY_FOR,
                "create");
        refused(edit(null, null, List.of(), List.of("1.0"), null), "milestones", ValidationReason.EXISTS_ONLY_FOR,
                "create");
        refused(edit(null, null, null, null, List.of(S1.value())), "spec_ids", ValidationReason.EXISTS_ONLY_FOR, "create");
        refused(new TestCaseSaveCommand("op", "p1", null, null, "UNIT", "T", "P", null, null, null, null, null, null, null,
                null, "RETIRED", null, null, null, "r"), "state", ValidationReason.EXISTS_ONLY_FOR, "edit");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7730")
    @Test
    @DisplayName("an edit keeps a text that it does not give and clears one that it gives blank")
    void anEditKeepsOrClearsAText() {
        TestCaseRepository.Case before = withInputs("1, 2");
        when(cases.findCase("p1", CASE)).thenReturn(Optional.of(before));
        when(cases.updateCase(any(), eq(1L))).thenReturn(true);

        op.prepare(edit(" ", null, null, null, null)).execute().apply(author());
        assertThatThrownBy(() -> op.prepare(edit(null, null, null, null, null)).execute().apply(author()))
                .satisfies(failedWith(TransitionCode.NOTHING_CHANGES));

        ArgumentCaptor<TestCaseRepository.Case> after = ArgumentCaptor.captor();
        verify(cases).updateCase(after.capture(), eq(1L));
        assertThat(after.getValue().inputs()).isNull();
        assertThat(after.getValue().postconditions()).isEqualTo("nothing is left");
    }

    /** The case at version 1 with these inputs and with postconditions. */
    private static TestCaseRepository.Case withInputs(String inputs) {
        TestCaseRepository.Case row = TestCases.active(CASE, "p1");
        return new TestCaseRepository.Case(row.id(), row.projectId(), row.kindCode(), row.kindSeq(), row.caseNo(),
                row.title(), row.purpose(), null, inputs, null, null, "nothing is left", null, row.priority(), null, null,
                row.testRefKey(), null, null, null, row.state(), 1L, row.createdBy(), row.createdAt(),
                row.updatedBy(), row.updatedAt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7731")
    @Test
    @DisplayName("retiring a case passes over milestones that are gone or where it is off, is a conflict when another edit came first, and is refused while an archived milestone counts it")
    void retiringLooksAtTheMilestonesThatCountTheCase() {
        when(cases.findCase("p1", CASE)).thenReturn(Optional.of(withInputs("1")));
        when(cases.caseMilestones("p1", CASE)).thenReturn(List.of(link("ms-dis", true), link("ms-gone", false),
                link("ms-act", false)));
        milestone("ms-dis", MilestoneStatus.ARCHIVED);
        milestone("ms-act", MilestoneStatus.ACTIVE);
        when(milestoneRepo.findById("p1", "ms-gone")).thenReturn(Optional.empty());
        when(runs.ensureSummary(eq("p1"), any()))
                .thenReturn(new TestRunRepository.Summary("p1", "ms-act", 1, 1, 0, 0, 0, 1L, 0L));
        when(standings.ofScope("p1", "ms-act", List.of(CASE), null)).thenReturn(Map.of(CASE, TestStanding.MET));
        when(scopes.checkSingleCaseReduction(eq("p1"), eq("ms-act"), any(), any(), eq(false),
                eq(TestStanding.MET)))
                .thenReturn(new TestScopes.ScopeReduction(0, 1, 0, List.of()));
        when(cases.updateCase(any(), eq(1L))).thenReturn(false);
        TestCaseSaveCommand retire = edit(null, "RETIRED", null, null, null);
        assertThatThrownBy(() -> op.prepare(retire).execute().apply(author()))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        when(cases.caseMilestones("p1", CASE)).thenReturn(List.of(link("ms-arch", false)));
        milestone("ms-arch", MilestoneStatus.ARCHIVED);
        assertThatThrownBy(() -> op.prepare(retire).execute().apply(author()))
                .isInstanceOfSatisfying(TransitionException.class,
                        e -> assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_ACTIVE));
    }

    private static TestCaseRepository.CaseMilestone link(String milestone, boolean disabled) {
        return new TestCaseRepository.CaseMilestone(milestone, disabled, 1L, "u", T0);
    }

    private void milestone(String id, MilestoneStatus status) {
        when(milestoneRepo.findById("p1", id))
                .thenReturn(Optional.of(new MilestoneRepository.Stored(id, "of " + id, null, status, 0)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7732")
    @Test
    @DisplayName("a link that is there already, or an unlink of none, changes nothing; a specification that moves away loses its links, each with a history row of its case")
    void linksChangeOnce() {
        when(specLinks.link(any())).thenReturn(false);
        assertThatThrownBy(() -> specs.link(author(), P1, CASE, S1, T0, null))
                .satisfies(failedWith(TransitionCode.NOTHING_CHANGES));
        assertThatThrownBy(() -> specs.unlink(author(), P1, CASE, S1, null))
                .satisfies(failedWith(TransitionCode.NOTHING_CHANGES));
        verify(history, never()).append(any(), any());

        when(specLinks.unlinkSpec(S1.value())).thenReturn(List.of(
                new TestCaseSpecRepository.Link("p1", CASE, S1.value(), "claude:a", T0),
                new TestCaseSpecRepository.Link("p1", "DEMO-TC-UNIT-0002", S1.value(), "claude:a", T0)));
        specs.unlinkMoved(author(), S1);
        assertThat(historyOps(2)).containsOnly(HistoryOp.UNLINK);
    }

    /** A new case that gives a version, a state or an id where none belongs. */
    private static TestCaseSaveCommand createWith(@Nullable String id, @Nullable Long version, String kind,
            @Nullable String state) {
        return new TestCaseSaveCommand("op", "p1", id, version, kind, "T", "P", null, null, null, null, null, null, null,
                null, state, null, null, null, "r");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7733")
    @Test
    @DisplayName("a new case may give version 0, which is the same call as one without a version; another version is refused")
    void aNewCaseMayGiveVersionZero() {
        TestCaseSaveCommand zero = createWith(null, 0L, "UNIT", null);
        assertThat(CanonicalPayload.digest("save", op.prepare(zero).payload()))
                .isEqualTo(CanonicalPayload.digest("save", op.prepare(createWith(null, null, "UNIT", null)).payload()));
        refused(createWith(null, 1L, "UNIT", null), "expected_version", ValidationReason.EXISTS_ONLY_FOR, "edit");

        assertThat(op.prepare(zero).execute().apply(author()).id()).isEqualTo(CASE);
        verify(cases).insertCases(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7734")
    @Test
    @DisplayName("an id, a kind or a state of a control character is refused for that character, not taken for one that was left out")
    void aControlCharacterIsNoMissingField() {
        refused(createWith("\t", null, "UNIT", null), "id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
        refused(createWith(null, null, "UNIT", "\u001F"), "state", ValidationReason.CONTAINS_CONTROL_CHAR, "U+001F");
        when(cases.findCase("p1", CASE)).thenReturn(Optional.of(withInputs("1")));
        refused(createWith(CASE, 1L, "\t", null), "kind", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009");
    }
}
