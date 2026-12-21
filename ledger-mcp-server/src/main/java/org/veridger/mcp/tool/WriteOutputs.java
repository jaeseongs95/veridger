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
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.WriteResult;
import org.veridger.application.write.WriteStatus;

/**
 * Payload records placed inside {@code data} of the {@code ApiResult.v1} envelope for the write tools.
 * Null fields are omitted to keep MCP tool responses concise; {@code Batched} hoists shared {@code status},
 * {@code author}, and {@code login} to the top level instead of repeating them on every result item.
 */
public final class WriteOutputs {

    private WriteOutputs() {
    }

    /** One result of a write; a batch lists one per operation. */
    public sealed interface Result permits Saved, Transitioned, DeliverableRecorded, CaseRecorded, Linked, Corrected,
            MilestoneChanged, VerificationRecorded, TestCaseSaved, TestSynced, TestResultsRecorded, TestScopeChanged,
            TestWaiverChanged {
    }

    /**
     * A selector added to or taken from the test scope of an issue or a task: its number, and the cases of the scope after the
     * change ({@code members}) and those it took ({@code left}).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestScopeChanged(@JsonProperty("project_id") String projectId, @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("action") String action, @JsonProperty("selector_no") int selectorNo,
            @JsonProperty("members") int members, @JsonProperty("left") int left,
            @JsonProperty("history_id") @Nullable Long historyId) implements Result {
    }

    /** A waiver of a test case asked for or taken back: its id, its state and its version for a later write. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestWaiverChanged(@JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("waiver_id") String waiverId,
            @JsonProperty("case_id") String caseId, @JsonProperty("state") String state,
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

        public TestCaseSaved(@Nullable WriteStatus status, String projectId, String id, String kind, String title,
                String state, long version, @Nullable List<String> milestoneIds, long historyId,
                @Nullable String author, @Nullable String login,
                @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice) {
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
            this.rulesNotice = rulesNotice;
        }

        @Override
        public TestCaseSaved withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestCaseSaved(status, projectId, id, kind, title, state, version, milestoneIds, historyId,
                    author, login, notices);
        }
    }

    /**
     * Automated test cases synced into a project catalog (and optionally linked to active milestones). A manifest sent as
     * a file names that file in {@code upload}: the call that stages it answers zero counts and the file with its ticket.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestSynced(@JsonProperty("status") @Nullable WriteStatus status,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("milestone_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> milestoneIds,
            @JsonProperty("total_cases") int totalCases, @JsonProperty("new_cases") int newCases,
            @JsonProperty("updated_cases") int updatedCases, @JsonProperty("linked") int linked,
            @JsonProperty("unlinked") int unlinked, @JsonProperty("renamed") int renamed,
            @JsonProperty("disabled") int disabled, @JsonProperty("history_id") @Nullable Long historyId,
            @JsonProperty("author") @Nullable String author, @JsonProperty("login") @Nullable String login,
            @JsonProperty("upload") @Nullable TestUpload upload,
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<TestSynced> {

        public TestSynced(@Nullable WriteStatus status, String projectId, @Nullable List<String> milestoneIds,
                int totalCases, int newCases, int updatedCases, int linked, int unlinked, int renamed, int disabled,
                @Nullable Long historyId, @Nullable String author, @Nullable String login, @Nullable TestUpload upload,
                @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice) {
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
            this.rulesNotice = rulesNotice;
        }

        @Override
        public TestSynced withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestSynced(status, projectId, milestoneIds, totalCases, newCases, updatedCases, linked,
                    unlinked, renamed, disabled, historyId, author, login, upload, notices);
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
            @JsonProperty("rules_notice") @JsonInclude(JsonInclude.Include.NON_EMPTY)
            @Nullable List<WorkRuleOutputs.RuleNotice> rulesNotice)
            implements Result, WorkRuleOutputs.Noticeable<TestResultsRecorded> {

        @Override
        public TestResultsRecorded withRulesNotice(List<WorkRuleOutputs.RuleNotice> notices) {
            return new TestResultsRecorded(status, projectId, milestoneId, runId, runKey, replayed, pass, fail, error,
                    skip, flaky, members, met, unmet, historyId, author, login, state, upload, notices);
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
            @JsonProperty("grants") List<ProjectGrant> grants) {

        public Whoami(String sessionUser, String author, boolean authorFormatOk, boolean canVerifyLogin,
                @Nullable List<ProjectGrant> grants) {
            this.sessionUser = sessionUser;
            this.author = author;
            this.authorFormatOk = authorFormatOk;
            this.canVerifyLogin = canVerifyLogin;
            this.grants = grants == null ? List.of() : List.copyOf(grants);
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

    public static TestSynced testSynced(WriteResult.TestSyncResult r) {
        return testSynced(r, null);
    }

    /** The answer with the file of the manifest as {@code upload} gives it (its ticket while it is staged), or none. */
    public static TestSynced testSynced(WriteResult.TestSyncResult r, @Nullable TestUpload upload) {
        return new TestSynced(r.status(), r.projectId(), r.milestoneIds(), r.totalCases(), r.newCases(),
                r.updatedCases(), r.linked(), r.unlinked(), r.renamed(), r.disabled(), r.historyId(), r.author(),
                r.login(), upload, null);
    }

    public static TestResultsRecorded testResultsRecorded(WriteResult.TestResultsResult r) {
        return testResultsRecorded(r, null);
    }

    /** The answer with the file of the run as {@code upload} gives it (its ticket while it is staged), or none. */
    public static TestResultsRecorded testResultsRecorded(WriteResult.TestResultsResult r,
            @Nullable TestUpload upload) {
        return new TestResultsRecorded(r.status(), r.projectId(), r.milestoneId(), r.runId(), r.runKey(),
                r.replayed(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(), r.members(), r.met(), r.unmet(),
                r.historyId(), r.author(), r.login(), r.state(), upload, null);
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
                    r.created(), r.sortOrder(), r.linked(), r.unlinked());
            case WriteResult.AdrResult r -> new Saved(null, r.entity(), r.id(), r.version(), r.historyId(), null, null,
                    null);
            case WriteResult.RecordVerificationResult r -> new VerificationRecorded(null, r.id(), r.projectId(), r.result(),
                    r.targets(), r.historyId(), null, null, null);
            case WriteResult.TestCaseSaveResult r -> new TestCaseSaved(null, r.projectId(), r.id(), r.kind(), r.title(),
                    r.state(), r.version(), r.milestoneIds(), r.historyId(), null, null, null);
            case WriteResult.TestSyncResult r -> new TestSynced(null, r.projectId(), r.milestoneIds(), r.totalCases(),
                    r.newCases(), r.updatedCases(), r.linked(), r.unlinked(), r.renamed(), r.disabled(), r.historyId(),
                    null, null, null, null);
            case WriteResult.TestResultsResult r -> new TestResultsRecorded(null, r.projectId(), r.milestoneId(),
                    r.runId(), r.runKey(), r.replayed(), r.pass(), r.fail(), r.error(), r.skip(), r.flaky(),
                    r.members(), r.met(), r.unmet(), r.historyId(), null, null, r.state(), null, null);
            case WriteResult.TestScopeResult r -> new TestScopeChanged(r.projectId(), r.entity(), r.id(), r.milestoneId(),
                    r.action(), r.selectorNo(), r.members(), r.left(), r.historyId());
            case WriteResult.TestWaiverResult r -> new TestWaiverChanged(r.projectId(), r.milestoneId(), r.waiverId(),
                    r.caseId(), r.state(), r.version(), r.historyId());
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

    private static String authorOf(WriteResult result) {
        return switch (result) {
            case WriteResult.SaveResult r -> r.author();
            case WriteResult.TransitionResult r -> r.author();
            case WriteResult.RecordDeliverableResult r -> r.author();
            case WriteResult.RecordCaseResult r -> r.author();
            case WriteResult.LinkResult r -> r.author();
            case WriteResult.CorrectResult r -> r.author();
            case WriteResult.MilestoneResult r -> r.author();
            case WriteResult.AdrResult r -> r.author();
            case WriteResult.RecordVerificationResult r -> r.author();
            case WriteResult.TestCaseSaveResult r -> r.author();
            case WriteResult.TestSyncResult r -> r.author();
            case WriteResult.TestResultsResult r -> r.author();
            case WriteResult.TestScopeResult r -> r.author();
            case WriteResult.TestWaiverResult r -> r.author();
            case WriteResult.RuleProposeResult r -> r.author();
            case WriteResult.RulesAckResult r -> r.author();
            case WriteResult.RuleDecideResult r -> r.author();
            case WriteResult.RulesPublishResult r -> r.author();
        };
    }

    private static @Nullable String loginOf(WriteResult result) {
        return switch (result) {
            case WriteResult.SaveResult r -> r.login();
            case WriteResult.TransitionResult r -> r.login();
            case WriteResult.RecordDeliverableResult r -> r.login();
            case WriteResult.RecordCaseResult r -> r.login();
            case WriteResult.LinkResult r -> r.login();
            case WriteResult.CorrectResult r -> r.login();
            case WriteResult.MilestoneResult ignored -> null;
            case WriteResult.AdrResult r -> r.login();
            case WriteResult.RecordVerificationResult r -> r.login();
            case WriteResult.TestCaseSaveResult r -> r.login();
            case WriteResult.TestSyncResult r -> r.login();
            case WriteResult.TestResultsResult r -> r.login();
            case WriteResult.TestScopeResult r -> r.login();
            case WriteResult.TestWaiverResult r -> r.login();
            case WriteResult.RuleProposeResult r -> r.login();
            case WriteResult.RulesAckResult r -> r.login();
            case WriteResult.RuleDecideResult r -> r.login();
            case WriteResult.RulesPublishResult r -> r.login();
        };
    }

    public static Batched of(BatchResult result) {
        String author = result.results().isEmpty() ? null : authorOf(result.results().getFirst());
        String login = null;
        for (WriteResult item : result.results()) {
            login = loginOf(item);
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
        return new Whoami(whoami.login(), whoami.author(), whoami.authorFormatOk(), whoami.canVerifyLogin(), grouped);
    }
}
