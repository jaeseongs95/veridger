// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.veridger.testing.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.support.TestBeans;
import org.veridger.application.workrule.WorkRuleAckGate;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.SpecId;

/**
 * The texts a caller gives with a write are judged by the one rule of human-entered text: a value of blank fillers is left out like
 * one of spaces, and a control character is refused and never taken for a blank or trimmed away.
 */
@VeridgerKind("UNIT")
class UserTextInputTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);
    private static final String FILLER = Character.toString(0x3164);
    private static final String REASON = "a reason of enough length";

    private final WriteGate gate = mock(WriteGate.class);
    private final ReceiptService receipts = mock(ReceiptService.class);
    private final Rows rows = mock(Rows.class);
    private final HistoryWriter history = mock(HistoryWriter.class);
    private final AttachmentLinks attachments = mock(AttachmentLinks.class);
    private final IdAllocator ids = mock(IdAllocator.class);

    private static SaveCommand save(@Nullable String id) {
        return new SaveCommand("op", "issue", id, 0L, null, REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7811")
    @Test
    @DisplayName("the id of a save is left out when it shows nothing, and an id with a control character is refused")
    void idOfASave() {
        assertThat(save(FILLER).explicitId()).isNull();
        assertThat(save(null).explicitId()).isNull();
        assertThat(save("P-I-0001").explicitId()).isEqualTo("P-I-0001");
        assertThatThrownBy(save(FILLER)::requireId).satisfies(refusal("id", ValidationReason.REQUIRED_TO_EDIT));
        assertThatThrownBy(save("\t")::explicitId).satisfies(refusal("id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7812")
    @Test
    @DisplayName("the record of a test link is named by a visible id: a blank filler is a missing id, a control character is refused")
    void theRecordOfALink() {
        assertThat(TestLinkOperation.owner("spec", "\u00A0P-S-0001 "))
                .isEqualTo(new TestScopeRepository.Owner("SPEC", SpecId.of("P-S-0001").value()));
        assertThatThrownBy(() -> TestLinkOperation.owner("spec", FILLER)).satisfies(refusal("id", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> TestLinkOperation.owner("spec", "P-S-0001\t"))
                .satisfies(refusal("id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7813")
    @Test
    @DisplayName("the merge target of a transition and the time of a case are left out when they show nothing and refused with a control character")
    void optionalFieldsOfATransitionAndACase() {
        TransitionOperation transition = TestBeans.assemble(TransitionOperation.class, List.of(gate, receipts, rows, history,
                CLOCK, mock(HistoryRepository.class), attachments, mock(ReviewReversals.class), mock(WorkParticipants.class),
                mock(CompletionGates.class), mock(CaseDemands.class), mock(ItemChecks.class)));
        assertThat(transition.prepare(transition(FILLER)).payload()).isEqualTo(transition.prepare(transition(null)).payload());
        assertThatThrownBy(() -> transition.prepare(transition("\t")))
                .satisfies(refusal("merged_into", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));

        RecordCaseOperation recordCase = TestBeans.assemble(RecordCaseOperation.class, List.of(gate, receipts, rows, history,
                CLOCK, mock(IssueRepository.class), mock(IssueCaseRepository.class), ids, attachments));
        assertThat(recordCase.prepare(caseAt(FILLER)).payload()).isEqualTo(recordCase.prepare(caseAt(null)).payload());
        assertThatThrownBy(() -> recordCase.prepare(caseAt("\t")))
                .satisfies(refusal("observed_at", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0009"));
    }

    private static TransitionCommand transition(@Nullable String mergedInto) {
        return new TransitionCommand("op", "issue", "P-I-0001", 1L, "RESOLVED", REASON, null, null, mergedInto, null, null, null,
                null, null, null);
    }

    private static RecordCaseCommand caseAt(@Nullable String observedAt) {
        return new RecordCaseCommand("op", "P-I-0001", "seen", REASON, null, null, observedAt);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7814")
    @Test
    @DisplayName("a control character at the edge of the rule id of a check item is refused and not trimmed away")
    void ruleIdOfACheckItem() {
        RecordVerificationOperation operation = verificationOperation();
        assertThatThrownBy(() -> operation.prepare(checked(
                new RecordVerificationCommand.ItemInput("what", null, null, "seen", "PASS", "S-R-0001\u0007"))))
                .satisfies(refusal("items[0].rule_id", ValidationReason.CONTAINS_CONTROL_CHAR, "U+0007"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7963")
    @ParameterizedTest
    @CsvSource({"what,0", "how,1", "expected,2", "actual,3"})
    @DisplayName("a character that does not show is refused in each text of a check item, under the path of that text")
    void textsOfACheckItem(String field, int position) {
        RecordVerificationOperation operation = verificationOperation();
        String[] texts = {"what", "how", "expected", "actual"};
        for (char hidden : new char[] {'\u202E', '\u000B', '\f', '\u001F', '\uD800'}) {
            texts[position] = "0 " + hidden + "deliaf";

            assertThatThrownBy(() -> operation.prepare(checked(
                    new RecordVerificationCommand.ItemInput(texts[0], texts[1], texts[2], texts[3], "PASS", null))))
                    .satisfies(refusal("items[0]." + field, ValidationReason.CONTAINS_CONTROL_CHAR,
                            String.format("U+%04X", (int) hidden)));
        }
    }

    private RecordVerificationOperation verificationOperation() {
        return TestBeans.assemble(RecordVerificationOperation.class, List.of(gate, receipts, rows, history, CLOCK, ids,
                mock(VerificationRepository.class), mock(WorkRuleReadRepository.class), mock(WorkRuleAckGate.class),
                attachments));
    }

    private static RecordVerificationCommand checked(RecordVerificationCommand.ItemInput item) {
        return new RecordVerificationCommand("op", "p", List.of(new RecordVerificationCommand.TargetInput("issue", "P-I-0001")),
                "read the code", List.of(item), "PASS", REASON, null, null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7815")
    @Test
    @DisplayName("the console hands the texts of a test case on as they were typed, so that the save refuses a control character at an edge; a reason that shows nothing is the reason of the console")
    void consoleKeepsTheTypedTexts() {
        TestCaseSaveOperation saves = mock(TestCaseSaveOperation.class);
        ConsoleTestCaseOperation console = TestBeans.assemble(ConsoleTestCaseOperation.class, List.of(rows, saves,
                mock(LinkOperation.class), mock(TestLinkOperation.class), mock(TestMilestones.class),
                mock(TestCaseRepository.class), mock(CaseMilestones.class), history, CLOCK));
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        console.create(owner, new CreateCaseCommand("P1", "FUN", "T", null, "Purpose", null, null, "\u001Fstep", null, null, null, null,
                Arrays.asList(FILLER, null, " UI ", "\u001FAPI"), null, "op-1"));
        console.edit(owner, edit(FILLER));

        ArgumentCaptor<TestCaseSaveCommand> sent = ArgumentCaptor.forClass(TestCaseSaveCommand.class);
        verify(saves, times(2)).runAsConsole(sent.capture());
        assertThat(sent.getAllValues().getFirst().steps()).isEqualTo("\u001Fstep");
        assertThat(sent.getAllValues().getFirst().tags()).containsExactly("UI", "\u001FAPI");
        assertThat(sent.getAllValues().getLast().reason()).isEqualTo(ConsoleTestCaseOperation.REASON_EDIT);
        assertThatThrownBy(() -> console.edit(owner, edit("\u001F" + REASON)))
                .satisfies(refusal("reason", ValidationReason.CONTAINS_CONTROL_CHAR, "U+001F"));
    }

    private static EditCaseCommand edit(String reason) {
        return new EditCaseCommand("P1", "P1-TC-FUN-0001", 1L, "T", null, "Purpose", null, null, null, null, null, null, null, null, null,
                reason, "op-2");
    }
}
