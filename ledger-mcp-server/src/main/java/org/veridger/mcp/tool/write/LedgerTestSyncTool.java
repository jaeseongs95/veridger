// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncFlow;
import org.veridger.mcp.tool.TestCaseInput;
import org.veridger.mcp.tool.TestManifestUploadInput;
import org.veridger.mcp.tool.TestRenameInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.upload.TestUploadAnswers;

/** MCP write tool {@code ledger_test_sync}. */
@Component
public class LedgerTestSyncTool implements ToolAdapter {

    private final TestSyncFlow tests;
    private final TestUploadAnswers answers;

    public LedgerTestSyncTool(TestSyncFlow tests, TestUploadAnswers answers) {
        this.tests = tests;
        this.answers = answers;
    }

    @Override
    public String toolName() {
        return "ledger_test_sync";
    }

    @McpTool(name = "ledger_test_sync", description = "tool.ledger_test_sync", generateOutputSchema = true)
    public WriteOutputs.TestSynced sync(
            @McpToolParam(description = "param.test_project_id", required = true) String project_id,
            @McpToolParam(description = "param.sync_milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "param.sync_milestone", required = false) String milestone,
            @McpToolParam(description = "param.sync_milestone_ids", required = false) List<String> milestone_ids,
            @McpToolParam(description = "param.sync_milestones", required = false) List<String> milestones,
            @McpToolParam(description = "param.test_unlink_missing", required = false) Boolean unlink_missing,
            @McpToolParam(description = "param.test_cases", required = false) List<TestCaseInput> cases,
            @McpToolParam(description = "param.test_renames", required = false) List<TestRenameInput> renames,
            @McpToolParam(description = "param.test_manifest_upload", required = false) TestManifestUploadInput upload,
            @McpToolParam(description = "param.test_manifest_ingest_id", required = false) String ingest_id,
            @McpToolParam(description = "param.test_source_ref", required = false) String source_ref,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return answers.answer(tests.sync(_hostAttestation, new TestSyncCommand(operationKey, project_id, milestone_id,
                milestone, milestone_ids, milestones, unlink_missing, TestCaseInput.inputs(cases),
                TestRenameInput.inputs(renames), TestManifestUploadInput.input(upload), ingest_id, source_ref,
                reason)));
    }
}
