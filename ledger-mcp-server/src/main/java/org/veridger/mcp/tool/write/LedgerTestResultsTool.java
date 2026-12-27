// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.mcp.tool.TestResultInput;
import org.veridger.mcp.tool.TestUploadInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.upload.TestJobRunner;
import org.veridger.mcp.upload.TestUploadAnswers;

/**
 * MCP write tool {@code ledger_test_results}. Results come in one of three ways: written inline ({@code results}), begun as a
 * file sent over HTTP ({@code upload}; the answer carries the ticket of its transfer), or published once that file has arrived
 * ({@code ingest_id}).
 */
@Component
@RequiredArgsConstructor
public class LedgerTestResultsTool implements ToolAdapter {

    private final TestResultsFlow tests;
    private final TestUploadAnswers answers;
    private final TestJobRunner background;

    @Override
    public String toolName() {
        return "ledger_test_results";
    }

    @McpTool(name = "ledger_test_results", description = "tool.ledger_test_results", generateOutputSchema = true)
    public WriteOutputs.TestResultsRecorded results(
            @McpToolParam(description = "param.test_project_id") String project_id,
            @McpToolParam(description = "param.test_milestone_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.test_milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.test_run_key", required = false) @Nullable String run_key,
            @McpToolParam(description = "param.test_environment", required = false) @Nullable String environment,
            @McpToolParam(description = "param.test_results", required = false)
            @Nullable List<@Nullable TestResultInput> results,
            @McpToolParam(description = "param.test_upload", required = false) @Nullable TestUploadInput upload,
            @McpToolParam(description = "param.test_ingest_id", required = false) @Nullable String ingest_id,
            @McpToolParam(description = "param.test_background", required = false) @Nullable Boolean background,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        TestResultsCommand command = new TestResultsCommand(operationKey, project_id,
                milestone_id, milestone, run_key, environment, TestResultInput.inputs(results), TestUploadInput.input(upload),
                ingest_id, reason);
        if (!Boolean.TRUE.equals(background)) {
            return answers.answer(tests.record(_hostAttestation, command));
        }
        return this.background.publish(_hostAttestation, command).either(answers::answer, WriteOutputs::testResultsWaiting);
    }
}
