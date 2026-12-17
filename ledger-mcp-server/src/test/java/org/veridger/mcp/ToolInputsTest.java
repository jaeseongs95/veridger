// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.UploadCommands;
import org.veridger.application.write.BatchOpInput;
import org.veridger.domain.value.Patch;
import org.veridger.mcp.tool.BeginFileInput;
import org.veridger.mcp.tool.BatchOp;
import org.veridger.mcp.tool.SaveFields;

/**
 * what the tools hand the application is made by the wire types, not by a branch of the tool (ARC-021): the
 * operations of {@code ledger_batch} and the files of {@code artifact_begin}.
 */
class ToolInputsTest {

    private static SaveFields titled(String title) {
        return new SaveFields(Patch.set("p1"), null, Patch.set(title), null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    @Test
    @DisplayName("the operations of a batch are each converted with the default reason where they have none, the reason "
            + "they have is kept, a missing entry and a missing fields object stay missing, an empty list is empty")
    void batchInputs() {
        SaveFields fields = titled("t");
        List<BatchOp> ops = Arrays.asList(new BatchOp.Save("ISSUE", fields, null, "I-1", 3L, "1.0.0", "ms-1"), null,
                new BatchOp.Link("issue_task", "a", "b", "own reason", true), new BatchOp.Correct(9L, null, "att"),
                new BatchOp.Save("TASK", null, null, null, null, null, null),
                new BatchOp.TestWaiver("p1", "request", null, "M1", null, "a.Test#one", "FAIL", null, null, null),
                new BatchOp.TestCaseSave("p1", null, null, "UNIT", "Title", "Purpose", null, null, null, "P1",
                        "a.Test#one", "junit", "src/T.java", List.of("fast"), null, List.of("ms-1"), null, null));

        List<BatchOpInput> inputs = BatchOp.inputs(ops, "default");

        assertThat(inputs).containsExactly(
                new BatchOpInput.Save("ISSUE", fields.toInput(), "default", "I-1", 3L, "1.0.0", "ms-1"), null,
                new BatchOpInput.Link("issue_task", "a", "b", "own reason", true),
                new BatchOpInput.Correct(9L, "default", "att"),
                new BatchOpInput.Save("TASK", null, "default", null, null, null),
                new BatchOpInput.TestWaiver("p1", "request", null, "M1", null, "a.Test#one", "FAIL", null, null,
                        "default"),
                new BatchOpInput.TestCaseSave("p1", null, null, "UNIT", "Title", "Purpose", null, null, null, "P1",
                        "a.Test#one", "junit", "src/T.java", List.of("fast"), null, List.of("ms-1"), null, "default"));
        assertThat(((BatchOpInput.Save) inputs.getFirst()).fields().title()).isEqualTo(Patch.set("t"));
        assertThat(BatchOp.inputs(List.of(), "default")).isEmpty();
        assertThat(BatchOp.inputs(List.of(new BatchOp.Correct(1L, null, null)), null))
                .containsExactly(new BatchOpInput.Correct(1L, null, null));
    }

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
}
