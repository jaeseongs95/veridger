// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Result of a write operation, persisted in {@code request_receipt} and replayed idempotently.
 */
public sealed interface WriteResult {

    record SaveResult(WriteStatus status, String entity, String id, long version, long historyId, String author,
            String login) implements WriteResult {
    }

    record TransitionResult(WriteStatus status, String entity, String id, String from, String to, long version,
            long historyId, String author, String login,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Boolean reviewReturn,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Boolean reviewReversal) implements WriteResult {

        /** A result of an ordinary transition or of a return (no reversal). */
        public TransitionResult(WriteStatus status, String entity, String id, String from, String to, long version,
                long historyId, String author, String login, @Nullable Boolean reviewReturn) {
            this(status, entity, id, from, to, version, historyId, author, login, reviewReturn, null);
        }
    }

    record RecordDeliverableResult(WriteStatus status, String targetEntity, String targetId, long deliverableId,
            String targetState, @Nullable String ownerActorId, long version, long historyId,
            @Nullable Long transitionHistoryId,
            String author, String login) implements WriteResult {
    }

    record RecordCaseResult(WriteStatus status, String entity, String id, long caseId, String issue,
            long historyId, String author, String login) implements WriteResult {
    }

    record LinkResult(WriteStatus status, String entity, String id, boolean removed, long historyId,
            String author, String login) implements WriteResult {
    }

    record CorrectResult(WriteStatus status, long corrects, long historyId, String author, String login)
            implements WriteResult {
    }

    /**
     * A record of the architecture decisions after a save: its status, version, and the records it superseded in the call.
     *
     * @param historyId the first history row of the call (the creation, the change of the text or of the status)
     */
    record AdrResult(WriteStatus status, String entity, String id, String projectId, long version, String adrStatus,
            List<String> superseded, long historyId, String author, String login) implements WriteResult {

        public AdrResult {
            superseded = List.copyOf(superseded);
        }
    }

    record RecordVerificationResult(WriteStatus status, String id, String projectId, String result,
            List<String> targets, long historyId, String author, String login) implements WriteResult {

        public RecordVerificationResult {
            targets = List.copyOf(targets);
        }
    }

    /**
     * A single test case created or updated via {@code ledger_test_case_save} or {@code ledger_batch(op="test_case_save")}.
     */
    record TestCaseSaveResult(WriteStatus status, String projectId, String id, String kind, String title, String state,
            long version, List<String> milestoneIds, long historyId, String author, String login)
            implements WriteResult {

        public TestCaseSaveResult(WriteStatus status, String projectId, String id, String kind, String title,
                String state, long version, @Nullable List<String> milestoneIds, long historyId, String author,
                String login) {
            this.status = status;
            this.projectId = projectId;
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.state = state;
            this.version = version;
            this.milestoneIds = milestoneIds == null ? List.of() : List.copyOf(milestoneIds);
            this.historyId = historyId;
            this.author = author;
            this.login = login;
        }
    }

    /**
     * A sync of automated test cases into a project's catalog (and optionally linked to one or more active milestones).
     * When the manifest comes as a file, staging answers zero counts and the file STAGED; reading it answers the sync
     * counts and the file PARSED. Every count but {@code totalCases} counts a change that this sync made ({@code disabled}:
     * the links of the target milestones that it made disabled), so a repeated sync of the same manifest answers zeros.
     */
    record TestSyncResult(WriteStatus status, String projectId, List<String> milestoneIds, int totalCases, int newCases,
            int updatedCases, int linked, int unlinked, int renamed, int disabled, @Nullable Long historyId,
            String author, String login, TestResultsResult.@Nullable Upload upload) implements WriteResult {

        public TestSyncResult(WriteStatus status, String projectId, @Nullable List<String> milestoneIds,
                int totalCases, int newCases, int updatedCases, int linked, int unlinked, int renamed, int disabled,
                @Nullable Long historyId, String author, String login, TestResultsResult.@Nullable Upload upload) {
            this.status = status;
            this.projectId = projectId;
            this.milestoneIds = milestoneIds == null ? List.of() : List.copyOf(milestoneIds);
            this.totalCases = totalCases;
            this.newCases = newCases;
            this.updatedCases = updatedCases;
            this.linked = linked;
            this.unlinked = unlinked;
            this.renamed = renamed;
            this.disabled = disabled;
            this.historyId = historyId;
            this.author = author;
            this.login = login;
            this.upload = upload;
        }

        /** The same sync with the file of its manifest. */
        public TestSyncResult withUpload(TestResultsResult.@Nullable Upload file) {
            return new TestSyncResult(status, projectId, milestoneIds, totalCases, newCases, updatedCases, linked,
                    unlinked, renamed, disabled, historyId, author, login, file);
        }
    }

    /**
     * A run of test cases: its counts and where the milestone stands after it, its state, and for a run whose results
     * come as a file, that file.
     */
    record TestResultsResult(WriteStatus status, String projectId, String milestoneId, String runId, String runKey,
            boolean replayed, int pass, int fail, int error, int skip, int flaky, int members, int met, int unmet,
            @Nullable Long historyId, String author, String login, String state, @Nullable Upload upload)
            implements WriteResult {

        /**
         * A test file that comes over HTTP, the results of a run or a manifest: its id, size and SHA-256, how many of its bytes are in, and whether it
         * waits for them ({@code STAGED}), was read ({@code PARSED}) or was refused ({@code FAILED}); while it is staged, when it
         * is given up if it is not sent and read by then ({@code stagedUntil}, otherwise null).
         */
        public record Upload(String ingestId, long size, String sha256, String format, long received, String state,
                @Nullable Instant stagedUntil) {
        }
    }

    /**
     * A change of the test scope of an issue or a task: the selector added or taken away, the milestone whose plan it picks from,
     * and how many cases of the head of that plan the scope holds after it.
     */
    record TestScopeResult(WriteStatus status, String projectId, String entity, String id, String milestoneId,
            String action, int selectorNo, int members, int left, long historyId, String author, String login)
            implements WriteResult {
    }

    /** A waiver of a test case asked or taken back: its id, the case, and its state and version after the call. */
    record TestWaiverResult(WriteStatus status, String projectId, String milestoneId, String waiverId, String caseId,
            String state, long version, long historyId, String author, String login) implements WriteResult {
    }

    /**
     * The answer of a milestone operation; {@code sortOrder} is the place of the milestone in its project after the operation
     * (absent in an answer stored before 15.0.0 and replayed).
     */
    record MilestoneResult(String projectId, String milestoneId, String name, boolean created, @Nullable Long sortOrder,
            int linked, int unlinked, String author, String reason) implements WriteResult {
    }

    record RuleProposeResult(WriteStatus status, String proposalId, String projectId, String setCode, String action,
            long historyId, String author, String login) implements WriteResult {
    }

    record RulesAckResult(WriteStatus status, String projectId, long ackedRev, @Nullable String rulesSha256,
            boolean newlyRecorded, @Nullable Long historyId, String author, String login) implements WriteResult {
    }

    record RuleDecideResult(WriteStatus status, String proposalId, String projectId, String setCode, String state,
            long draftRev, long historyId, String author, String login) implements WriteResult {
    }

    record RulesPublishResult(WriteStatus status, String projectId, String setCode, long setRevNo, String setSha256,
            long rulesRev, String rulesSha256,
            List<org.veridger.application.workrule.WorkRuleModels.PublishedRuleVer> newVersions,
            String author, String login) implements WriteResult {

        public RulesPublishResult(WriteStatus status, String projectId, String setCode, long setRevNo,
                String setSha256, long rulesRev, String rulesSha256,
                @Nullable List<org.veridger.application.workrule.WorkRuleModels.PublishedRuleVer> newVersions,
                String author, String login) {
            this.status = status;
            this.projectId = projectId;
            this.setCode = setCode;
            this.setRevNo = setRevNo;
            this.setSha256 = setSha256;
            this.rulesRev = rulesRev;
            this.rulesSha256 = rulesSha256;
            this.newVersions = newVersions == null ? List.of() : List.copyOf(newVersions);
            this.author = author;
            this.login = login;
        }
    }
}
