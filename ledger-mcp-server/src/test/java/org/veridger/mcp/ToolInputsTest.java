// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.value.Patch;
import org.veridger.mcp.tool.AdrLink;
import org.veridger.mcp.tool.BeginFileInput;
import org.veridger.mcp.tool.BatchOp;
import org.veridger.mcp.tool.SaveFields;
import org.veridger.mcp.tool.SuiteTestInput;
import org.veridger.mcp.tool.TestManifestUploadInput;
import org.veridger.mcp.tool.TestUploadInput;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.tool.write.LedgerTestCaseSaveTool;

/**
 * what the tools hand the application is made by the wire types, not by a branch of the tool (ARC-021): the
 * operations of {@code ledger_batch} and the files of {@code artifact_begin}.
 */
@VeridgerKind("UNIT")
class ToolInputsTest {

    private static SaveFields titledFields() {
        return new SaveFields(Patch.set("p1"), null, Patch.set("t"), null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6641")
    @Test
    @DisplayName("the operations of a batch are each converted with the default reason where they have none, the reason "
            + "they have is kept, a missing entry and a missing fields object stay missing, an empty list is empty")
    void batchInputs() {
        SaveFields fields = titledFields();
        List<@Nullable BatchOp> ops = Arrays.asList(new BatchOp.Save("ISSUE", fields, null, "I-1", 3L, "1.0.0", "ms-1"), null,
                new BatchOp.Link("issue_task", "a", "b", "own reason", true), new BatchOp.Correct(9L, null, "att"),
                new BatchOp.Save("TASK", null, null, null, null, null, null),
                new BatchOp.TestWaiver("p1", "request", null, "M1", "P1-TC-UNIT-0001", "FAIL", null, null, null),
                new BatchOp.TestCaseSave("p1", null, null, "UNIT", "Title", "Purpose", null, null, null, null, null, null,
                        "P1", List.of("fast"), null, List.of("ms-1"), null, List.of("P1-S-0001"), null));

        List<@Nullable BatchOpInput> inputs = BatchOp.inputs(ops, "default");

        assertThat(inputs).containsExactly(
                new BatchOpInput.Save("ISSUE", fields.toInput(), "default", "I-1", 3L, "1.0.0", "ms-1"), null,
                new BatchOpInput.Link("issue_task", "a", "b", "own reason", true),
                new BatchOpInput.Correct(9L, "default", "att"),
                new BatchOpInput.Save("TASK", null, "default", null, null, null),
                new BatchOpInput.TestWaiver("p1", "request", null, "M1", "P1-TC-UNIT-0001", "FAIL", null, null, "default"),
                new BatchOpInput.TestCaseSave("p1", null, null, "UNIT", "Title", "Purpose", null, null, null, null, null,
                        null, "P1", List.of("fast"), null, List.of("ms-1"), null, List.of("P1-S-0001"), "default"));
        assertThat(Objects.requireNonNull(((BatchOpInput.Save) Objects.requireNonNull(inputs.getFirst())).fields())
                .title()).isEqualTo(Patch.set("t"));
        assertThat(BatchOp.inputs(List.of(), "default")).isEmpty();
        assertThat(BatchOp.inputs(List.of(new BatchOp.Correct(1L, null, null)), null))
                .containsExactly(new BatchOpInput.Correct(1L, null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6642")
    @Test
    @DisplayName("the files of artifact_begin are each converted, a missing list and a missing entry stay missing, "
            + "an empty list is empty, the operation key and the purpose are passed as given")
    void beginCommand() {
        BeginFileInput file = new BeginFileInput("a.txt", "text/plain", 5L, "ab".repeat(32));

        UploadCommands.Begin two = BeginFileInput.command("key-1", Arrays.asList(file, null), "evidence");

        assertThat(two.operationKey()).isEqualTo("key-1");
        assertThat(two.purpose()).isEqualTo("evidence");
        assertThat(two.files()).containsExactly(new UploadCommands.BeginFile("a.txt", "text/plain", 5L, "ab".repeat(32)),
                null);
        UploadCommands.Begin none = BeginFileInput.command("key-2", null, null);
        assertThat(none.files()).isNull();
        assertThat(none.purpose()).isNull();
        assertThat(BeginFileInput.command("key-3", List.of(), "x").files()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6883")
    @Test
    @DisplayName("every field of a test of ledger_test_sync reaches the application in its own place: no two fields of "
            + "the same type change places")
    void everyFieldOfASyncTestKeepsItsPlace() {
        SuiteTestInput wire = new SuiteTestInput("a.Test.name()", "SEC", List.of("P1-TC-SEC-0001", "P1-TC-SEC-0002"),
                "junit5", "src/A.java", Boolean.TRUE);

        List<TestSyncCommand.@Nullable TestInput> inputs = SuiteTestInput.inputs(Arrays.asList(wire, null));

        assertThat(inputs).hasSize(2).last().isNull();
        TestSyncCommand.TestInput input = Objects.requireNonNull(inputs.getFirst());
        assertThat(input.name()).isEqualTo("a.Test.name()");
        assertThat(input.caseKind()).isEqualTo("SEC");
        assertThat(input.caseIds()).containsExactly("P1-TC-SEC-0001", "P1-TC-SEC-0002");
        assertThat(input.framework()).isEqualTo("junit5");
        assertThat(input.path()).isEqualTo("src/A.java");
        assertThat(input.disabled()).isTrue();
        assertThat(SuiteTestInput.inputs(null)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6884")
    @Test
    @DisplayName("every field of a test_case_save operation of a batch reaches the application in its own place")
    void everyFieldOfABatchTestCaseSaveKeepsItsPlace() {
        BatchOp.TestCaseSave op = new BatchOp.TestCaseSave("p1", "P1-TC-SEC-0001", 4L, "SEC", "the title",
                "the purpose", "the preconditions", "the inputs", "the steps", "the expected result",
                "the postconditions", "the environment", "P3", List.of("t1"), "RETIRED", List.of("ms-1"), List.of("v1"),
                List.of("P1-S-0001"), "own reason");

        BatchOpInput.TestCaseSave input = (BatchOpInput.TestCaseSave) op.toInput("default");

        assertThat(input.projectId()).isEqualTo("p1");
        assertThat(input.id()).isEqualTo("P1-TC-SEC-0001");
        assertThat(input.expectedVersion()).isEqualTo(4L);
        assertThat(input.kind()).isEqualTo("SEC");
        assertThat(input.title()).isEqualTo("the title");
        assertThat(input.purpose()).isEqualTo("the purpose");
        assertThat(input.preconditions()).isEqualTo("the preconditions");
        assertThat(input.inputs()).isEqualTo("the inputs");
        assertThat(input.steps()).isEqualTo("the steps");
        assertThat(input.expectedResult()).isEqualTo("the expected result");
        assertThat(input.postconditions()).isEqualTo("the postconditions");
        assertThat(input.environment()).isEqualTo("the environment");
        assertThat(input.priority()).isEqualTo("P3");
        assertThat(input.tags()).containsExactly("t1");
        assertThat(input.state()).isEqualTo("RETIRED");
        assertThat(input.milestoneIds()).containsExactly("ms-1");
        assertThat(input.milestones()).containsExactly("v1");
        assertThat(input.specIds()).containsExactly("P1-S-0001");
        assertThat(input.reason()).isEqualTo("own reason");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6885")
    @Test
    @DisplayName("every field of a link of ledger_adr_save and of a file to send reaches the application in its own place; "
            + "a file of a manifest gets the format of a manifest, and a missing list or file stays missing")
    void everyFieldOfALinkAndOfAFileKeepsItsPlace() {
        assertThat(AdrLink.inputs(List.of(new AdrLink("TASK", "P1-T-0001", true))))
                .containsExactly(new AdrSaveCommand.LinkInput("TASK", "P1-T-0001", true));
        assertThat(AdrLink.inputs(null)).isNull();

        String sha256 = "ab".repeat(32);
        assertThat(TestUploadInput.input(new TestUploadInput(5L, sha256, "JUNIT_XML")))
                .isEqualTo(new TestResultsCommand.UploadInput(5L, sha256, "JUNIT_XML"));
        assertThat(TestUploadInput.input(null)).isNull();
        assertThat(TestManifestUploadInput.input(new TestManifestUploadInput(7L, sha256)))
                .isEqualTo(new TestResultsCommand.UploadInput(7L, sha256, "MANIFEST_NDJSON"));
        assertThat(TestManifestUploadInput.input(null)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6886")
    @Test
    @DisplayName("every argument of ledger_test_case_save reaches the command in its own place, and every field of the answer "
            + "is the field of the result")
    void everyArgumentOfTestCaseSaveKeepsItsPlace() {
        TestSyncService tests = mock(TestSyncService.class);
        ArgumentCaptor<TestCaseSaveCommand> command = ArgumentCaptor.forClass(TestCaseSaveCommand.class);
        when(tests.saveCase(eq("attested"), any())).thenReturn(new WriteResult.TestCaseSaveResult(WriteStatus.COMMITTED,
                "p1", "P1-TC-SEC-0002", "SEC", "stored title", "ACTIVE", 3L, List.of("ms-9"), 77L, "agent:a", "login-a"));

        WriteOutputs.TestCaseSaved saved = new LedgerTestCaseSaveTool(tests).saveTestCase("p1", "P1-TC-SEC-0002", 2L,
                "SEC", "the title", "the purpose", "the preconditions", "the inputs", "the steps", "the expected result",
                "the postconditions", "the environment", "P1", List.of("t1"), "ACTIVE", List.of("ms-1"), List.of("v1"),
                List.of("P1-S-0001"),
                "the reason", "op-key", "attested");

        verify(tests).saveCase(eq("attested"), command.capture());
        TestCaseSaveCommand sent = command.getValue();
        assertThat(sent.operationKey()).isEqualTo("op-key");
        assertThat(sent.projectId()).isEqualTo("p1");
        assertThat(sent.id()).isEqualTo("P1-TC-SEC-0002");
        assertThat(sent.expectedVersion()).isEqualTo(2L);
        assertThat(sent.kind()).isEqualTo("SEC");
        assertThat(sent.title()).isEqualTo("the title");
        assertThat(sent.purpose()).isEqualTo("the purpose");
        assertThat(sent.preconditions()).isEqualTo("the preconditions");
        assertThat(sent.inputs()).isEqualTo("the inputs");
        assertThat(sent.steps()).isEqualTo("the steps");
        assertThat(sent.expectedResult()).isEqualTo("the expected result");
        assertThat(sent.postconditions()).isEqualTo("the postconditions");
        assertThat(sent.environment()).isEqualTo("the environment");
        assertThat(sent.priority()).isEqualTo("P1");
        assertThat(sent.tags()).containsExactly("t1");
        assertThat(sent.state()).isEqualTo("ACTIVE");
        assertThat(sent.milestoneIds()).containsExactly("ms-1");
        assertThat(sent.milestones()).containsExactly("v1");
        assertThat(sent.specIds()).containsExactly("P1-S-0001");
        assertThat(sent.reason()).isEqualTo("the reason");
        assertThat(saved).isEqualTo(new WriteOutputs.TestCaseSaved(WriteStatus.COMMITTED, "p1", "P1-TC-SEC-0002", "SEC",
                "stored title", "ACTIVE", 3L, List.of("ms-9"), 77L, "agent:a", "login-a", null));
    }
}
