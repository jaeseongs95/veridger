// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.TestJobProgress;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;

/**
 * Payload records placed inside {@code data} of the {@code ApiResult.v1} envelope for the write tools.
 * Null fields are omitted to keep MCP tool responses concise; {@code Batched} hoists shared {@code status},
 * {@code author}, and {@code login} to the top level instead of repeating them on every result item.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WriteOutputs {

    /** What one write operation did; a batch lists one of these per operation. */
    public sealed interface Result permits Saved, Transitioned, DeliverableRecorded, CaseRecorded, Linked, Corrected,
            MilestoneChanged, VerificationRecorded, TestCaseSaved, TestSynced, TestResultsRecorded, TestLinkChanged,
            TestTagChanged, PurposeChanged {
    }

    /**
     * A link of a record to the test cases that check it, added, taken away or carried: the number of the link, the milestone that
     * judges an issue or a task, and for those the count of cases in the test scope after the change ({@code members}) and the
     * count of cases the change took out ({@code left}); both are 0 for the other records. A move of a whole scope has no
     * {@code link_no} and tells the milestone it moved from, the count of links it moved, and the cases that the new milestone
     * does not have ({@code dropped}) or that were retired ({@code retired}).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestLinkChanged(@JsonProperty("project_id") String projectId, @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("action") String action, @JsonProperty("link_no") @Nullable Integer linkNo,
            @JsonProperty("members") int members, @JsonProperty("left") int left,
            @JsonProperty("from_milestone_id") @Nullable String fromMilestoneId,
            @JsonProperty("links") @Nullable Integer links, @JsonProperty("dropped") @Nullable List<String> dropped,
            @JsonProperty("retired") @Nullable List<String> retired,
            @JsonProperty("history_id") @Nullable Long historyId) implements Result {
    }

    /** A purpose proposed or changed: its id, and its state and version for a later write. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PurposeChanged(@JsonProperty("project_id") String projectId, @JsonProperty("id") String id,
            @JsonProperty("state") String state, @JsonProperty("version") long version,
            @JsonProperty("history_id") @Nullable Long historyId) implements Result {
    }

    /** A tag made or changed: its code, and its name, state and version for a later write. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestTagChanged(@JsonProperty("project_id") String projectId, @JsonProperty("code") String code,
            @JsonProperty("name") String name, @JsonProperty("state") String state,
            @JsonProperty("version") long version, @JsonProperty("history_id") @Nullable Long historyId)
            implements Result {
    }

    /** A single test case created or updated via {@code ledger_test_case_save} or {@code ledger_batch}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestCaseSaved(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("id") String id, @JsonProperty("kind") String kind, @JsonProperty("title") String title,
            @JsonProperty("state") String state, @JsonProperty("version") long version,
            @JsonProperty("milestone_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> milestoneIds,
            @JsonProperty("history_id") long historyId, @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<TestCaseSaved> {

        public TestCaseSaved {
            milestoneIds = OmittedLists.orEmpty(milestoneIds);
        }

        @Override
        public TestCaseSaved withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestCaseSaved(status, projectId, id, kind, title, state, version, milestoneIds, historyId,
                    author, login, notices);
        }
    }

    /**
     * The tests of a suite replaced by a sync, and the cases they check linked to milestones. {@code tests},
     * {@code linked_cases} and {@code unnumbered} tell what the suite holds; {@code unlinked_cases}, {@code milestone_linked} and
     * {@code milestone_disabled} count what this sync changed. A manifest sent as a file names that file in {@code upload}: the
     * call that stages it answers zero counts, no suite and the file with its ticket.
     *
     * @param unnumberedTests  the first tests without a case number
     * @param casesWithoutTest the first cases that this sync left without a test, each with the test it had
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestSynced(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("project_id") String projectId, @JsonProperty("suite") @Nullable String suite,
            @JsonProperty("milestone_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> milestoneIds,
            @JsonProperty("tests") int tests, @JsonProperty("linked_cases") int linkedCases,
            @JsonProperty("unnumbered") int unnumbered,
            @JsonProperty("unnumbered_tests") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<UnnumberedTest> unnumberedTests,
            @JsonProperty("unlinked_cases") int unlinkedCases,
            @JsonProperty("cases_without_test") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            List<CaseWithoutTest> casesWithoutTest,
            @JsonProperty("milestone_linked") int milestoneLinked,
            @JsonProperty("milestone_disabled") int milestoneDisabled,
            @JsonProperty("history_id") @Nullable Long historyId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("upload") @Nullable TestUpload upload,
            @JsonProperty("background") @Nullable Background background,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<TestSynced> {

        public TestSynced {
            milestoneIds = OmittedLists.orEmpty(milestoneIds);
            unnumberedTests = OmittedLists.orEmpty(unnumberedTests);
            casesWithoutTest = OmittedLists.orEmpty(casesWithoutTest);
        }

        @Override
        public TestSynced withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestSynced(status, projectId, suite, milestoneIds, tests, linkedCases, unnumbered, unnumberedTests,
                    unlinkedCases, casesWithoutTest, milestoneLinked, milestoneDisabled, historyId, author, login, upload,
                    background, notices);
        }
    }

    /** A test that carries no case number, with the kind its class declares: the kind of the case to create for it. */
    public record UnnumberedTest(@JsonProperty("name") String name, @JsonProperty("kind") String kind) {

        public static List<UnnumberedTest> of(WriteResult.TestSyncResult synced) {
            return synced.unnumberedTests().stream().map(t -> new UnnumberedTest(t.name(), t.kind())).toList();
        }
    }

    /** A case that a sync left without a test, with the name of the test it had. */
    public record CaseWithoutTest(@JsonProperty("case_id") String caseId, @JsonProperty("test_name") String testName) {

        public static List<CaseWithoutTest> of(WriteResult.TestSyncResult synced) {
            return synced.casesWithoutTest().stream().map(c -> new CaseWithoutTest(c.caseId(), c.testName())).toList();
        }
    }

    /**
     * Work that the server carries out by itself after the call: {@code WAITING} for its turn or {@code RUNNING}. The same call
     * sent again gets the next state, and the answer or the refusal once the work is over.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Background(@JsonProperty("state") String state, @JsonProperty("accepted_at") Instant acceptedAt,
            @JsonProperty("started_at") @Nullable Instant startedAt) {

        static Background of(TestJobProgress p) {
            return new Background(p.state().token(), p.acceptedAt(), p.startedAt());
        }
    }

    /**
     * A run of test cases recorded and published (or the same run answered again, {@code replayed}): its counts and where
     * the milestone stands after it ({@code met} of {@code members} enabled linked cases count).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestResultsRecorded(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("project_id") String projectId, @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("run_id") String runId, @JsonProperty("run_key") String runKey,
            @JsonProperty("replayed") boolean replayed, @JsonProperty("pass") int pass, @JsonProperty("fail") int fail,
            @JsonProperty("error") int error, @JsonProperty("skip") int skip, @JsonProperty("flaky") int flaky,
            @JsonProperty("members") int members, @JsonProperty("met") int met, @JsonProperty("unmet") int unmet,
            @JsonProperty("history_id") @Nullable Long historyId, @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login, @JsonProperty("state") String state,
            @JsonProperty("upload") @Nullable TestUpload upload,
            @JsonProperty("background") @Nullable Background background,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<TestResultsRecorded> {

        @Override
        public TestResultsRecorded withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestResultsRecorded(status, projectId, milestoneId, runId, runKey, replayed, pass, fail, error,
                    skip, flaky, members, met, unmet, historyId, author, login, state, upload, background, notices);
        }
    }

    /**
     * A file of test results sent over HTTP: its id, declared size, SHA-256 and format, the bytes the server holds and its state.
     * While the file is staged the answer carries the ticket of its transfer, the address of this server for
     * {@code ledger-cli tests-upload send} ({@code ledger.attachments.transfer.url}; null when the server does not know its
     * address, and then the client gives {@code --url} or uses the local server) and the size of a chunk.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestUpload(@JsonProperty("ingest_id") String ingestId, @JsonProperty("size") long size,
            @JsonProperty("sha256") String sha256, @JsonProperty("format") String format,
            @JsonProperty("received") long received, @JsonProperty("state") String state,
            @JsonProperty("ticket") @Nullable String ticket,
            @JsonProperty("ticket_expires_at") @Nullable Instant ticketExpiresAt,
            @JsonProperty("transfer_url") @Nullable String transferUrl,
            @JsonProperty("chunk_bytes") @Nullable Integer chunkBytes) {

        @Override
        public String toString() {
            return "TestUpload[ingestId=" + ingestId + ", state=" + state + ", received=" + received + "]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record VerificationRecorded(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("id") String id,
            @JsonProperty("project_id") String projectId, @JsonProperty("result") String result,
            @JsonProperty("targets") List<String> targets, @JsonProperty("history_id") long historyId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<VerificationRecorded> {

        public VerificationRecorded {
            targets = List.copyOf(targets);
        }

        @Override
        public VerificationRecorded withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new VerificationRecorded(status, id, projectId, result, targets, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Saved(@JsonProperty("status") @Nullable WriteStatus status, @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("version") long version,
            @JsonProperty("history_id") long historyId, @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<Saved> {

        @Override
        public Saved withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new Saved(status, entity, id, version, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Transitioned(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("from") String from, @JsonProperty("to") String to,
            @JsonProperty("version") long version, @JsonProperty("history_id") long historyId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<Transitioned> {

        @Override
        public Transitioned withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new Transitioned(status, entity, id, from, to, version, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DeliverableRecorded(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("target_entity") String targetEntity, @JsonProperty("target_id") String targetId,
            @JsonProperty("deliverable_id") long deliverableId, @JsonProperty("target_state") String targetState,
            @JsonProperty("owner_actor_id") @Nullable String ownerActorId, @JsonProperty("version") long version,
            @JsonProperty("history_id") long historyId,
            @JsonProperty("transition_history_id") @Nullable Long transitionHistoryId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<DeliverableRecorded> {

        @Override
        public DeliverableRecorded withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new DeliverableRecorded(status, targetEntity, targetId, deliverableId, targetState, ownerActorId,
                    version, historyId, transitionHistoryId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CaseRecorded(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("case_id") long caseId,
            @JsonProperty("issue") String issue, @JsonProperty("history_id") long historyId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<CaseRecorded> {

        @Override
        public CaseRecorded withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new CaseRecorded(status, entity, id, caseId, issue, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Linked(@JsonProperty("status") @Nullable WriteStatus status, @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("removed") boolean removed,
            @JsonProperty("history_id") long historyId, @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<Linked> {

        @Override
        public Linked withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new Linked(status, entity, id, removed, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Corrected(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("corrects") long corrects,
            @JsonProperty("history_id") long historyId, @JsonProperty("author") @Nullable String author,
            @JsonProperty("login") @Nullable String login,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<Corrected> {

        @Override
        public Corrected withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new Corrected(status, corrects, historyId, author, login, notices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MilestoneChanged(@JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("name") String name,
            @JsonProperty("created") boolean created, @JsonProperty("sort_order") @Nullable Long sortOrder,
            @JsonProperty("version") @Nullable Long version,
            @JsonProperty("linked") int linked, @JsonProperty("unlinked") int unlinked) implements Result {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Batched(@JsonProperty("status") WriteStatus status, @JsonProperty("count") int count,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("results") List<Result> results,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements WorkRuleOutputs.Noticeable<Batched> {

        public Batched(WriteStatus status, int count, @Nullable String author, @Nullable String login,
                @Nullable List<Result> results, @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice) {
            this.status = status;
            this.count = count;
            this.author = author;
            this.login = login;
            this.results = results == null ? List.of() : List.copyOf(results);
            this.rulesNotice = rulesNotice;
        }

        @Override
        public Batched withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new Batched(status, count, author, login, results, notices);
        }
    }

    /**
     * Live grants of {@code ledger_whoami} grouped by project. {@code scopes} lists every active scope for the project;
     * {@code expiring} is included only when one or more scopes carry a finite expiration timestamp.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProjectGrant(@JsonProperty("project") String project, @JsonProperty("scopes") List<String> scopes,
            @JsonProperty("expiring") @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Instant> expiring) {

        public ProjectGrant(String project, @Nullable List<String> scopes,
                @Nullable Map<String, Instant> expiring) {
            this.project = project;
            this.scopes = scopes == null ? List.of() : List.copyOf(scopes);
            this.expiring = expiring == null ? Map.of() : Map.copyOf(expiring);
        }
    }

    /** The answer of {@code ledger_whoami}; {@code session_user} is the login of the channel. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Whoami(@JsonProperty("session_user") String sessionUser, @JsonProperty("author") String author,
            @JsonProperty("author_format_ok") boolean authorFormatOk,
            @JsonProperty("can_verify_login") boolean canVerifyLogin,
            @JsonProperty("grants") List<ProjectGrant> grants,
            @JsonProperty("review_notice") @Nullable String reviewNotice) {

        public Whoami(String sessionUser, String author, boolean authorFormatOk, boolean canVerifyLogin,
                @Nullable List<ProjectGrant> grants, @Nullable String reviewNotice) {
            this.sessionUser = sessionUser;
            this.author = author;
            this.authorFormatOk = authorFormatOk;
            this.canVerifyLogin = canVerifyLogin;
            this.grants = grants == null ? List.of() : List.copyOf(grants);
            this.reviewNotice = reviewNotice;
        }
    }

    public static Saved saved(WriteResult.SaveResult r) {
        return new Saved(r.status(), r.entity(), r.id(), r.version(), r.historyId(), r.author(), r.login(), null);
    }

    public static Transitioned transitioned(WriteResult.TransitionResult r) {
        return new Transitioned(r.status(), r.entity(), r.id(), r.from(), r.to(), r.version(), r.historyId(),
                r.author(), r.login(), null);
    }

    public static DeliverableRecorded deliverableRecorded(WriteResult.RecordDeliverableResult r) {
        return new DeliverableRecorded(r.status(), r.targetEntity(), r.targetId(), r.deliverableId(), r.targetState(),
                r.ownerActorId(), r.version(), r.historyId(), r.transitionHistoryId(), r.author(), r.login(), null);
    }

    public static CaseRecorded caseRecorded(WriteResult.RecordCaseResult r) {
        return new CaseRecorded(r.status(), r.entity(), r.id(), r.caseId(), r.issue(), r.historyId(), r.author(),
                r.login(), null);
    }

    public static Linked linked(WriteResult.LinkResult r) {
        return new Linked(r.status(), r.entity(), r.id(), r.removed(), r.historyId(), r.author(), r.login(), null);
    }

    public static VerificationRecorded verificationRecorded(WriteResult.RecordVerificationResult r) {
        return new VerificationRecorded(r.status(), r.id(), r.projectId(), r.result(), r.targets(), r.historyId(),
                r.author(), r.login(), null);
    }

    public static TestCaseSaved testCaseSaved(WriteResult.TestCaseSaveResult r) {
        return new TestCaseSaved(r.status(), r.projectId(), r.id(), r.kind(), r.title(), r.state(), r.version(),
                r.milestoneIds(), r.historyId(), r.author(), r.login(), null);
    }

    /** The answer with the file of the manifest as {@code upload} gives it (its ticket while it is staged), or none. */
    public static TestSynced testSynced(WriteResult.TestSyncResult r, @Nullable TestUpload upload) {
        return testSynced(r, r.status(), new Attribution(r.author(), r.login()), upload);
    }

    /** The sync with its status and who made it, both left out ({@code null}) inside a batch, which names them once. */
    private static TestSynced testSynced(WriteResult.TestSyncResult r, @Nullable WriteStatus status,
            @Nullable Attribution by, @Nullable TestUpload upload) {
        return new TestSynced(status, r.projectId(), r.suite(), r.milestoneIds(), r.tests(), r.linkedCases(),
                r.unnumbered(), UnnumberedTest.of(r), r.unlinkedCases(), CaseWithoutTest.of(r), r.milestoneLinked(),
                r.milestoneDisabled(), r.historyId(), by == null ? null : by.author(), by == null ? null : by.login(),
                upload, null, null);
    }

    /** The sync of a manifest that the server carries out by itself: every count is 0 until it is over. */
    public static TestSynced testSyncing(TestJobProgress p) {
        return new TestSynced(null, p.projectId(), null, List.of(), 0, 0, 0, List.of(), 0, List.of(), 0, 0, null, p.author(),
                p.login(), null, Background.of(p), null);
    }

    /** The publication of results that the server carries out by itself: every count is 0 until it is over. */
    public static TestResultsRecorded testResultsWaiting(TestJobProgress p) {
        TestJobProgress.Run run = Objects.requireNonNull(p.run());
        return new TestResultsRecorded(null, p.projectId(), run.milestoneId(), run.id(), run.key(), false, 0, 0, 0, 0, 0, 0, 0,
                0, null, p.author(), p.login(), run.state(), null, Background.of(p), null);
    }

    /** The answer with the file of the run as {@code upload} gives it (its ticket while it is staged), or none. */
    public static TestResultsRecorded testResultsRecorded(WriteResult.TestResultsResult r,
            @Nullable TestUpload upload) {
        return new TestResultsRecorded(r.status(), r.projectId(), r.milestoneId(), r.runId(), r.runKey(),
                r.replayed(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.members(), r.met(), r.unmet(),
                r.historyId(), r.author(), r.login(), r.state(), upload, null, null);
    }

    public static Corrected corrected(WriteResult.CorrectResult r) {
        return new Corrected(r.status(), r.corrects(), r.historyId(), r.author(), r.login(), null);
    }

    /** Compact per-operation item inside {@link Batched}: shared status, author, and login live at batch top level. */
    private static Result ofBatchItem(WriteResult result) {
        return switch (result) {
            case WriteResult.SaveResult r -> new Saved(null, r.entity(), r.id(), r.version(), r.historyId(), null, null,
                    null);
            case WriteResult.TransitionResult r -> new Transitioned(null, r.entity(), r.id(), r.from(), r.to(),
                    r.version(), r.historyId(), null, null, null);
            case WriteResult.RecordDeliverableResult r -> new DeliverableRecorded(null, r.targetEntity(), r.targetId(),
                    r.deliverableId(), r.targetState(), r.ownerActorId(), r.version(), r.historyId(),
                    r.transitionHistoryId(), null, null, null);
            case WriteResult.RecordCaseResult r -> new CaseRecorded(null, r.entity(), r.id(), r.caseId(), r.issue(),
                    r.historyId(), null, null, null);
            case WriteResult.LinkResult r -> new Linked(null, r.entity(), r.id(), r.removed(), r.historyId(), null, null,
                    null);
            case WriteResult.CorrectResult r -> new Corrected(null, r.corrects(), r.historyId(), null, null, null);
            case WriteResult.MilestoneResult r -> new MilestoneChanged(r.projectId(), r.milestoneId(), r.name(),
                    r.created(), r.sortOrder(), r.version(), r.linked(), r.unlinked());
            case WriteResult.AdrResult r -> new Saved(null, r.entity(), r.id(), r.version(), r.historyId(), null, null,
                    null);
            case WriteResult.RecordVerificationResult r -> new VerificationRecorded(null, r.id(), r.projectId(), r.result(),
                    r.targets(), r.historyId(), null, null, null);
            case WriteResult.TestCaseSaveResult r -> new TestCaseSaved(null, r.projectId(), r.id(), r.kind(), r.title(),
                    r.state(), r.version(), r.milestoneIds(), r.historyId(), null, null, null);
            case WriteResult.TestSyncResult r -> testSynced(r, null, null, null);
            case WriteResult.TestResultsResult r -> new TestResultsRecorded(null, r.projectId(), r.milestoneId(),
                    r.runId(), r.runKey(), r.replayed(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(),
                    r.members(), r.met(), r.unmet(), r.historyId(), null, null, r.state(), null, null, null);
            case WriteResult.TestLinkResult r -> new TestLinkChanged(r.projectId(), r.entity(), r.id(), r.milestoneId(),
                    r.action(), r.linkNo(), r.members(), r.left(), r.fromMilestoneId(), r.links(), r.dropped(),
                    r.retired(), r.historyId());
            case WriteResult.PurposeResult r -> new PurposeChanged(r.projectId(), r.id(), r.state(), r.version(),
                    r.historyId());
            case WriteResult.TestTagResult r -> new TestTagChanged(r.projectId(), r.code(), r.name(), r.state(),
                    r.version(), r.historyId());
            case WriteResult.RuleProposeResult r -> new Saved(null, "rule_proposal", r.proposalId(), 0L, r.historyId(),
                    null, null, null);
            case WriteResult.RulesAckResult r -> new Saved(null, "rule_ack", r.projectId(), r.ackedRev(),
                    r.historyId() == null ? 0L : r.historyId(), null, null, null);
            case WriteResult.RuleDecideResult r -> new Saved(null, "rule_proposal", r.proposalId(), 0L, r.historyId(),
                    null, null, null);
            case WriteResult.RulesPublishResult r -> new Saved(null, "rule", r.setCode(), r.setRevNo(), 0L, null, null,
                    null);
        };
    }

    /** Who made a write: its author, and the login of the channel where the result names one. */
    private record Attribution(String author, @Nullable String login) {
    }

    private static Attribution attributionOf(WriteResult result) {
        return switch (result) {
            case WriteResult.SaveResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TransitionResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RecordDeliverableResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RecordCaseResult r -> new Attribution(r.author(), r.login());
            case WriteResult.LinkResult r -> new Attribution(r.author(), r.login());
            case WriteResult.CorrectResult r -> new Attribution(r.author(), r.login());
            case WriteResult.MilestoneResult r -> new Attribution(r.author(), null);
            case WriteResult.AdrResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RecordVerificationResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TestCaseSaveResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TestSyncResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TestResultsResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TestLinkResult r -> new Attribution(r.author(), r.login());
            case WriteResult.TestTagResult r -> new Attribution(r.author(), r.login());
            case WriteResult.PurposeResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RuleProposeResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RulesAckResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RuleDecideResult r -> new Attribution(r.author(), r.login());
            case WriteResult.RulesPublishResult r -> new Attribution(r.author(), r.login());
        };
    }

    public static Batched of(BatchResult result) {
        String author = result.results().isEmpty() ? null : attributionOf(result.results().getFirst()).author();
        String login = null;
        for (WriteResult item : result.results()) {
            login = attributionOf(item).login();
            if (login != null) {
                break;
            }
        }
        return new Batched(result.status(), result.count(), author, login,
                result.results().stream().map(WriteOutputs::ofBatchItem).toList(), null);
    }

    public static Whoami of(WhoamiService.Whoami whoami) {
        Map<String, Set<String>> scopesByProject = new LinkedHashMap<>();
        Map<String, Set<String>> permanentByProject = new HashMap<>();
        Map<String, Map<String, Instant>> expiringByProject = new LinkedHashMap<>();
        for (WhoamiService.GrantView g : whoami.grants()) {
            scopesByProject.computeIfAbsent(g.project(), ignored -> new LinkedHashSet<>()).add(g.scope());
            Set<String> permanent = permanentByProject.computeIfAbsent(g.project(), ignored -> new HashSet<>());
            Instant expiresAt = g.expiresAt();
            if (expiresAt == null) {
                permanent.add(g.scope());
                Map<String, Instant> exp = expiringByProject.get(g.project());
                if (exp != null) {
                    exp.remove(g.scope());
                }
            } else if (!permanent.contains(g.scope())) {
                expiringByProject.computeIfAbsent(g.project(), ignored -> new LinkedHashMap<>())
                        .merge(g.scope(), expiresAt, (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        List<ProjectGrant> grouped = scopesByProject.entrySet().stream()
                .map(entry -> new ProjectGrant(entry.getKey(), List.copyOf(entry.getValue()),
                        expiringByProject.getOrDefault(entry.getKey(), Map.of())))
                .toList();
        return new Whoami(whoami.login(), whoami.author(), whoami.authorFormatOk(), whoami.canVerifyLogin(), grouped,
                whoami.reviewNotice());
    }
}
