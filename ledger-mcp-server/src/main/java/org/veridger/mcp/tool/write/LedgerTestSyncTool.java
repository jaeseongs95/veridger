// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncFlow;
import org.veridger.mcp.tool.SuiteTestInput;
import org.veridger.mcp.tool.TestManifestUploadInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.upload.TestJobRunner;
import org.veridger.mcp.upload.TestUploadAnswers;

/**
 * MCP write tool {@code ledger_test_sync}. The tests of a suite come in one of three ways: written inline ({@code suite} and
 * {@code tests}), begun as a manifest file sent over HTTP ({@code upload}; the answer carries the ticket of its transfer), or
 * synced once that file has arrived ({@code ingest_id}).
 */
@Component
@RequiredArgsConstructor
public class LedgerTestSyncTool implements ToolAdapter {

    private final TestSyncFlow flow;
    private final TestUploadAnswers answers;
    private final TestJobRunner background;

    @Override
    public String toolName() {
        return "ledger_test_sync";
    }

    @McpTool(name = "ledger_test_sync", description = "tool.ledger_test_sync", generateOutputSchema = true)
    public WriteOutputs.TestSynced sync(
            @McpToolParam(description = "param.test_project_id") String project_id,
            @McpToolParam(description = "param.sync_milestone_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.sync_milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.sync_milestone_ids", required = false) @Nullable List<String> milestone_ids,
            @McpToolParam(description = "param.sync_milestones", required = false) @Nullable List<String> milestones,
            @McpToolParam(description = "param.sync_suite", required = false) @Nullable String suite,
            @McpToolParam(description = "param.sync_tests", required = false) @Nullable List<@Nullable SuiteTestInput> tests,
            @McpToolParam(description = "param.test_manifest_upload", required = false)
            @Nullable TestManifestUploadInput upload,
            @McpToolParam(description = "param.test_manifest_ingest_id", required = false) @Nullable String ingest_id,
            @McpToolParam(description = "param.test_source_ref", required = false) @Nullable String source_ref,
            @McpToolParam(description = "param.test_background", required = false) @Nullable Boolean background,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        TestSyncCommand command = new TestSyncCommand(operationKey, project_id, milestone_id,
                milestone, milestone_ids, milestones, suite, SuiteTestInput.inputs(tests),
                TestManifestUploadInput.input(upload), ingest_id, source_ref, reason);
        if (!Boolean.TRUE.equals(background)) {
            return answers.answer(flow.sync(_hostAttestation, command));
        }
        return this.background.sync(_hostAttestation, command).either(answers::answer, WriteOutputs::testSyncing);
    }
}
