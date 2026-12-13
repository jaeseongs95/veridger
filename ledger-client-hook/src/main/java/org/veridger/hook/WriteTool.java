// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The twenty-seven tools of the server that carry the host attestation (the external contract): twenty-two ledger tools
 * named {@code ledger_<operation>} and the five snake_case attachment tools named {@code artifact_<operation>}. Read
 * tools ({@code ledger_get}, {@code ledger_history}, {@code ledger_search}, {@code ledger_issues}, {@code ledger_rules},
 * ...) are deliberately absent.
 *
 * <p>The twenty mutating ledger write tools carry the {@code operationKey} of the call in the claim. {@code ledger_whoami},
 * {@code ledger_rule_drafts}, and the five attachment tools do not: their claim's operation key is empty (the begin is
 * made idempotent by its own {@code operationKey}, which the digest of the arguments covers, and chunk and finish are
 * bound to the upload by {@code uploadId} / {@code attachmentId}, taking no {@code operationKey}).
 */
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
    ARTIFACT_READ("artifact_read", false);

    private final String canonicalName;
    private final boolean carriesOperationKey;

    WriteTool(String canonicalName, boolean carriesOperationKey) {
        this.canonicalName = canonicalName;
        this.carriesOperationKey = carriesOperationKey;
    }

    /**
     * The canonical tool name of the server, {@code ledger_<operation>} or {@code artifact_<operation>}: what the
     * attestation is issued for.
     */
    public String canonicalName() {
        return canonicalName;
    }

    /** Whether the claim of the call names the {@code operationKey} argument of the call (otherwise the claim's key is empty). */
    boolean carriesOperationKey() {
        return carriesOperationKey;
    }

    /**
     * Regex alternation of all canonical names as ONE capturing group, for the tool name patterns of the host dialects:
     * the name is read from that group and checked again with {@link #ofName}.
     */
    static String alternation() {
        return Arrays.stream(values()).map(WriteTool::canonicalName).collect(Collectors.joining("|", "(", ")"));
    }

    /** The write tool of the canonical name (exactly one of the twenty), if it is one. */
    static Optional<WriteTool> ofName(String found) {
        return Arrays.stream(values()).filter(tool -> Objects.equals(tool.canonicalName, found)).findFirst();
    }
}
