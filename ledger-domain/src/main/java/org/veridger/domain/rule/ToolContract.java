// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The canonical snake_case tool names of the ledger MCP server, aligned with Sennard {@code ApiResult.v1} and
 * {@code artifact_*} contracts. Checked by both server tests and {@code ledger-cli mcp-check}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ToolContract {

    public static final List<String> WRITE = List.of(
            "ledger_issue_save", "ledger_spec_save", "ledger_task_save", "ledger_criterion_save",
            "ledger_transition", "ledger_record_deliverable", "ledger_record_case", "ledger_record_verification",
            "ledger_link",
            "ledger_correct", "ledger_batch", "ledger_review", "ledger_review_correct", "ledger_whoami",
            "ledger_adr_save", "ledger_test_case_save", "ledger_test_sync", "ledger_test_results",
            "ledger_rule_propose", "ledger_rules_ack", "ledger_rule_drafts", "ledger_rule_decide",
            "ledger_rules_publish");

    /**
     * Bundle attachment tools aligned 1:1 with Sennard {@code ArtifactTools}. The client hook signs exactly these with the
     * host attestation.
     */
    public static final List<String> ATTACHMENT = List.of(
            "artifact_begin", "artifact_chunk", "artifact_finish", "artifact_status", "artifact_read");

    /**
     * Attachment download tools authorized by the ticket that {@code artifact_read} issues, not by a host attestation, so
     * the client hook does not sign them.
     */
    public static final List<String> DOWNLOAD = List.of("artifact_download_chunk");

    public static final List<String> READ = List.of(
            "ledger_get", "ledger_issue", "ledger_spec", "ledger_task", "ledger_criterion",
            "ledger_history", "ledger_search", "ledger_issues", "ledger_specs", "ledger_tasks",
            "ledger_criteria", "ledger_attention", "ledger_stats", "ledger_projects", "ledger_codes", "ledger_adr",
            "ledger_adrs", "ledger_verifications", "ledger_verification", "ledger_tests", "ledger_rules");

    /** Every tool name: write tools, attachment tools, download tools, and read tools. */
    public static List<String> all() {
        return Stream.of(WRITE, ATTACHMENT, DOWNLOAD, READ).flatMap(List::stream).toList();
    }
}
