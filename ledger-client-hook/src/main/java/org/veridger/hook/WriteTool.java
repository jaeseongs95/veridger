// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The fifty-one tools that carry the host attestation (the external contract). Forty-nine are tools of the server: twenty-three
 * ledger write/signed tools, five snake_case attachment tools named {@code artifact_<operation>}, and twenty-one ledger read tools.
 * Only {@code artifact_download_chunk} (authorized by the short-lived {@code downloadTicket} issued by {@code artifact_read})
 * is deliberately absent. Two, {@code artifact_upload} and {@code artifact_download}, are tools of the resident program itself: it
 * checks the attestation of the hook and signs the calls to the server that follow ({@link CallAttestations}).
 *
 * <p>The twenty-one mutating ledger write tools carry the {@code operationKey} of the call in the claim. {@code ledger_whoami},
 * {@code ledger_rule_drafts}, the seven attachment tools, and the twenty-one read tools do not: their claim's operation
 * key is empty. A call of {@code artifact_begin} or {@code artifact_upload} is made idempotent by its own {@code operationKey},
 * which the digest of the arguments covers; the calls that send a chunk and finish are bound to the upload by {@code uploadId} / {@code attachmentId};
 * read tools take no {@code operationKey}.
 */
@RequiredArgsConstructor
public enum WriteTool {
    ISSUE_SAVE("ledger_issue_save", true),
    SPEC_SAVE("ledger_spec_save", true),
    TASK_SAVE("ledger_task_save", true),
    CRITERION_SAVE("ledger_criterion_save", true),
    TRANSITION("ledger_transition", true),
    RECORD_DELIVERABLE("ledger_record_deliverable", true),
    RECORD_CASE("ledger_record_case", true),
    RECORD_VERIFICATION("ledger_record_verification", true),
    LINK("ledger_link", true),
    CORRECT("ledger_correct", true),
    BATCH("ledger_batch", true),
    REVIEW("ledger_review", true),
    REVIEW_CORRECT("ledger_review_correct", true),
    WHOAMI("ledger_whoami", false),
    ADR_SAVE("ledger_adr_save", true),
    TEST_CASE_SAVE("ledger_test_case_save", true),
    TEST_SYNC("ledger_test_sync", true),
    TEST_RESULTS("ledger_test_results", true),
    RULE_PROPOSE("ledger_rule_propose", true),
    RULES_ACK("ledger_rules_ack", true),
    RULE_DRAFTS("ledger_rule_drafts", false),
    RULE_DECIDE("ledger_rule_decide", true),
    RULES_PUBLISH("ledger_rules_publish", true),
    ARTIFACT_BEGIN("artifact_begin", false),
    ARTIFACT_CHUNK("artifact_chunk", false),
    ARTIFACT_FINISH("artifact_finish", false),
    ARTIFACT_STATUS("artifact_status", false),
    ARTIFACT_READ("artifact_read", false),
    ARTIFACT_UPLOAD("artifact_upload", false),
    ARTIFACT_DOWNLOAD("artifact_download", false),
    GET("ledger_get", false),
    ISSUE("ledger_issue", false),
    SPEC("ledger_spec", false),
    TASK("ledger_task", false),
    CRITERION("ledger_criterion", false),
    HISTORY("ledger_history", false),
    SEARCH("ledger_search", false),
    ISSUES("ledger_issues", false),
    SPECS("ledger_specs", false),
    TASKS("ledger_tasks", false),
    CRITERIA("ledger_criteria", false),
    ATTENTION("ledger_attention", false),
    STATS("ledger_stats", false),
    PROJECTS("ledger_projects", false),
    CODES("ledger_codes", false),
    ADR("ledger_adr", false),
    ADRS("ledger_adrs", false),
    VERIFICATIONS("ledger_verifications", false),
    VERIFICATION("ledger_verification", false),
    TESTS("ledger_tests", false),
    RULES("ledger_rules", false);

    /**
     * The canonical tool name of the server, {@code ledger_<operation>} or {@code artifact_<operation>}: what the attestation
     * is issued for.
     */
    @Getter
    private final String canonicalName;
    /** Whether the claim of the call names the {@code operationKey} argument of the call (otherwise the claim's key is empty). */
    @Getter(AccessLevel.PACKAGE)
    private final boolean carriesOperationKey;

    /**
     * Regex alternation of all canonical names as ONE capturing group, for the tool name patterns of the host dialects:
     * the name is read from that group and checked again with {@link #ofName}.
     */
    static String alternation() {
        return Arrays.stream(values()).map(WriteTool::canonicalName).collect(Collectors.joining("|", "(", ")"));
    }

    /** The attested tool of the canonical name, if it is one. */
    static Optional<WriteTool> ofName(String found) {
        return Arrays.stream(values()).filter(tool -> Objects.equals(tool.canonicalName, found)).findFirst();
    }
}
