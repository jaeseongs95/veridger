// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.junit.jupiter.params.provider.Arguments;

/** The three hosts and the case sources built on them; one case is one invocation of a parameterized test. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Hosts {

    /** The twenty-three write/signed tools of the external contract, written out here and not taken from the product. */
    static final List<String> WRITE_OPS = List.of(
            "issue_save", "spec_save", "task_save", "criterion_save", "transition", "record_deliverable",
            "record_case", "record_verification", "link", "correct", "batch", "review", "review_correct", "whoami",
            "adr_save", "test_case_save", "test_sync", "test_results",
            "rule_propose", "rules_ack", "rule_drafts", "rule_decide", "rules_publish");

    /** The twenty-one read tools of the external contract, all signed with an empty operationKey. */
    static final List<String> READ_OPS = List.of(
            "get", "issue", "spec", "task", "criterion", "history", "search", "issues", "specs", "tasks",
            "criteria", "attention", "stats", "projects", "codes", "adr", "adrs", "verifications", "verification",
            "tests", "rules");

    /**
     * The five attachment tools (ATA-021) and the two file tools of the resident program, written out here and not taken from the product. Their operation is the whole
     * canonical snake_case name, which has no {@code ledger_} prefix; their claim carries no operation key, like whoami.
     */
    static final List<String> ARTIFACT_OPS = List.of(
            "artifact_begin", "artifact_chunk", "artifact_finish", "artifact_status", "artifact_read",
            "artifact_upload", "artifact_download");

    static final List<HostScenario> ALL = List.of(new ClaudeHost(), new CodexHost(), AntigravityHost.INSTANCE);

    /**
     * The canonical tool name an attestation is issued for: {@code ledger_<op>}, or the attachment tool's own name (an
     * operation that starts with {@code artifact} is a whole tool name, also the look-alikes the negative tests use).
     */
    static String canonical(String op) {
        return op.startsWith("artifact") ? op : "ledger_" + op;
    }

    /** Whether the claim of the tool names the operationKey argument: keyed writes only (not whoami, rule_drafts, attachments, or reads). */
    static boolean carriesOperationKey(String op) {
        return !"whoami".equals(op) && !"rule_drafts".equals(op) && !ARTIFACT_OPS.contains(op) && !READ_OPS.contains(op);
    }

    static List<String> readOps() {
        return READ_OPS;
    }

    static List<String> artifactOps() {
        return ARTIFACT_OPS;
    }

    static List<String> writeOps() {
        return WRITE_OPS;
    }

    static Stream<HostScenario> all() {
        return ALL.stream();
    }

    /**
     * Every value on the first host, and the first value on the others: what decides the value is one for all hosts, and each host
     * has a reading or an answer of its own that one value shows.
     */
    static <T> Stream<Arguments> firstOnEach(List<? extends T> values) {
        HostScenario first = ALL.getFirst();
        return Stream.concat(cross(values.subList(0, 1)),
                values.stream().skip(1).map(value -> Arguments.argumentSet(first + " " + value, first, value)));
    }

    /** Every host with every given value: one case per pair. */
    static <T> Stream<Arguments> cross(Collection<? extends T> values) {
        return ALL.stream().flatMap(host -> values.stream()
                .map(value -> Arguments.argumentSet(host + " " + value, host, value)));
    }
}
