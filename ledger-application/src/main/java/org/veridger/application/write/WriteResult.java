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
        public static TransitionResult of(WriteStatus status, String entity, String id, String from, String to, long version,
                long historyId, String author, String login, @Nullable Boolean reviewReturn) {
            return new TransitionResult(status, entity, id, from, to, version, historyId, author, login, reviewReturn, null);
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
     * A sync of the tests of a suite (and optionally of the cases they check into one or more active milestones). When the
     * manifest comes as a file, staging answers zero counts, no suite and the file STAGED; reading it answers the counts and the
     * file PARSED. {@code tests}, {@code linkedCases} and {@code unnumbered} tell what the suite holds; {@code unlinkedCases},
     * {@code milestoneLinked} and {@code milestoneDisabled} count what this sync changed, so a repeated sync answers zeros.
     *
     * @param unnumbered        how many tests carry no case number
     * @param unnumberedTests   the first of them
     * @param unlinkedCases     how many cases had a test before this sync and have none after it
     * @param casesWithoutTest  the first of them, each with the test it had
     * @param milestoneLinked   how many cases were linked to a target milestone
     * @param milestoneDisabled how many links to a target milestone were made disabled, as their test is
     */
    record TestSyncResult(WriteStatus status, String projectId, @Nullable String suite, List<String> milestoneIds,
            int tests, int linkedCases, int unnumbered, List<UnnumberedTest> unnumberedTests, int unlinkedCases,
            List<CaseWithoutTest> casesWithoutTest, int milestoneLinked, int milestoneDisabled, @Nullable Long historyId,
            String author, String login, TestResultsResult.@Nullable Upload upload, @Nullable String manifestSha256)
            implements WriteResult {

        /** A test without a case number, with the kind its class declares. */
        public record UnnumberedTest(String name, String kind) {
        }

        /** A case that lost its test, with the name of that test. */
        public record CaseWithoutTest(String caseId, String testName) {
        }

        public TestSyncResult {
            milestoneIds = List.copyOf(milestoneIds);
            unnumberedTests = List.copyOf(unnumberedTests);
            casesWithoutTest = List.copyOf(casesWithoutTest);
        }

        /** The answer to a manifest that is staged and not read yet. */
        static TestSyncResult staged(String projectId, List<String> milestoneIds, String author, String login,
                TestResultsResult.Upload upload) {
            return new TestSyncResult(WriteStatus.COMMITTED, projectId, null, milestoneIds, 0, 0, 0, List.of(), 0, List.of(),
                    0, 0, null, author, login, upload, null);
        }

        /**
         * The same sync of the tests of a file, with that file and the digest of its tests: what a replay of the call compares
         * without the file, which is deleted after a while.
         */
        TestSyncResult ofFile(String digest, TestResultsResult.@Nullable Upload file) {
            return new TestSyncResult(status, projectId, suite, milestoneIds, tests, linkedCases, unnumbered, unnumberedTests,
                    unlinkedCases, casesWithoutTest, milestoneLinked, milestoneDisabled, historyId, author, login, file, digest);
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
         * A test file that comes over HTTP, the results of a run or a manifest: its id, size and SHA-256, how many of its bytes
         * are in, and whether it
         * waits for them ({@code STAGED}), was read ({@code PARSED}) or was refused ({@code FAILED}); while it is staged, when it
         * is given up if it is not sent and read by then ({@code stagedUntil}, otherwise null).
         */
        public record Upload(String ingestId, long size, String sha256, String format, long received, String state,
                @Nullable Instant stagedUntil) {
        }
    }

    /**
     * A change of the links of a record to the test cases that check it: the link added, taken away or carried, the milestone that
     * judges an issue or a task (null for the other records), and for an issue or a task how many cases its test scope holds after
     * the change and how many it lost (0 for the other records). A move changes all links, so it has no {@code linkNo}; it has
     * the milestone it moved from, how many links it moved, and the cases that the new milestone does not have, those that were
     * retired apart.
     */
    record TestLinkResult(WriteStatus status, String projectId, String entity, String id, @Nullable String milestoneId,
            String action, @Nullable Integer linkNo, int members, int left, @Nullable String fromMilestoneId,
            @Nullable Integer links, @Nullable List<String> dropped, @Nullable List<String> retired, long historyId,
            String author, String login) implements WriteResult {
    }

    /** A purpose of a project proposed or changed: its id, and its state and version after the call. */
    record PurposeResult(WriteStatus status, String projectId, String id, String state, long version, long historyId,
            String author, String login) implements WriteResult {
    }

    /** A tag of the test cases of a project made or changed: its code, and its name, state and version after the call. */
    record TestTagResult(WriteStatus status, String projectId, String code, String name, String state, long version,
            long historyId, String author, String login) implements WriteResult {
    }

    /**
     * The answer of a milestone operation; {@code sortOrder} is the place of the milestone in its project after the operation
     * (absent in an answer stored before 15.0.0 and replayed), and {@code version} its version (absent in one stored before
     * 18.1.0).
     */
    record MilestoneResult(String projectId, String milestoneId, String name, boolean created, @Nullable Long sortOrder,
            @Nullable Long version, int linked, int unlinked, String author, String reason) implements WriteResult {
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
