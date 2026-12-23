// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The forty-nine tools of the server that carry the host attestation (the external contract): twenty-three ledger write/signed
 * tools, five snake_case attachment tools named {@code artifact_<operation>}, and twenty-one ledger read tools. Only
 * {@code artifact_download_chunk} (authorized by the short-lived {@code downloadTicket} issued by {@code artifact_read})
 * is deliberately absent.
 *
 * <p>The twenty-one mutating ledger write tools carry the {@code operationKey} of the call in the claim. {@code ledger_whoami},
 * {@code ledger_rule_drafts}, the five attachment tools, and the twenty-one read tools do not: their claim's operation
 * key is empty. A call of {@code artifact_begin} is made idempotent by its own {@code operationKey}, which the digest of the
 * arguments covers; the calls that send a chunk and finish are bound to the upload by {@code uploadId} / {@code attachmentId};
 * read tools take no {@code operationKey}.
 *
 * <p>Each tool also says who signs its call when a subagent makes it ({@link SubagentAuthor}). That is stated for every tool
 * that differs from the rule and never derived from the operation key: {@code ledger_whoami} and {@code ledger_rule_drafts}
 * answer about the caller itself, and {@code artifact_status} looks an upload up by its owner, so they carry no key and are
 * still the subagent's own calls.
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
    ARTIFACT_READ("artifact_read", false, SubagentAuthor.ROOT),
    GET("ledger_get", false, SubagentAuthor.ROOT),
    ISSUE("ledger_issue", false, SubagentAuthor.ROOT),
    SPEC("ledger_spec", false, SubagentAuthor.ROOT),
    TASK("ledger_task", false, SubagentAuthor.ROOT),
    CRITERION("ledger_criterion", false, SubagentAuthor.ROOT),
    HISTORY("ledger_history", false, SubagentAuthor.ROOT),
    SEARCH("ledger_search", false, SubagentAuthor.ROOT),
    ISSUES("ledger_issues", false, SubagentAuthor.ROOT),
    SPECS("ledger_specs", false, SubagentAuthor.ROOT),
    TASKS("ledger_tasks", false, SubagentAuthor.ROOT),
    CRITERIA("ledger_criteria", false, SubagentAuthor.ROOT),
    ATTENTION("ledger_attention", false, SubagentAuthor.ROOT),
    STATS("ledger_stats", false, SubagentAuthor.ROOT),
    PROJECTS("ledger_projects", false, SubagentAuthor.ROOT),
    CODES("ledger_codes", false, SubagentAuthor.ROOT),
    ADR("ledger_adr", false, SubagentAuthor.ROOT),
    ADRS("ledger_adrs", false, SubagentAuthor.ROOT),
    VERIFICATIONS("ledger_verifications", false, SubagentAuthor.ROOT),
    VERIFICATION("ledger_verification", false, SubagentAuthor.ROOT),
    TESTS("ledger_tests", false, SubagentAuthor.ROOT),
    RULES("ledger_rules", false, SubagentAuthor.ROOT);

    /** The conversation that a call of a subagent is signed for, on a host that names both. */
    enum SubagentAuthor {
        /** The subagent itself: the call writes, reviews or uploads, or its answer is about the caller. */
        OWN,
        /** The conversation at the root of the subagent: the call only reads what the grants of that conversation allow. */
        ROOT
    }

    private final String canonicalName;
    private final boolean carriesOperationKey;
    private final SubagentAuthor subagentAuthor;

    /** A tool that a subagent calls as itself, which is the rule for every tool that does not say otherwise. */
    WriteTool(String canonicalName, boolean carriesOperationKey) {
        this(canonicalName, carriesOperationKey, SubagentAuthor.OWN);
    }

    WriteTool(String canonicalName, boolean carriesOperationKey, SubagentAuthor subagentAuthor) {
        this.canonicalName = canonicalName;
        this.carriesOperationKey = carriesOperationKey;
        this.subagentAuthor = subagentAuthor;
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

    /** Whom the call is signed for when a subagent makes it. */
    SubagentAuthor subagentAuthor() {
        return subagentAuthor;
    }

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
