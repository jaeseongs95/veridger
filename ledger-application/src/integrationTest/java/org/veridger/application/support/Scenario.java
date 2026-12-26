// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.ReadMilestone;
import org.veridger.application.admin.ProjectGrantTerms;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.VerificationCommand;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRuleModels.DraftItemView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.ArchivedAttachment;

/**
 * Isolated project fixture with granted actors and universal 2.0 scopes ({@code issue}, {@code spec}, {@code task},
 * {@code deliverable}, {@code verify}). Any author is a session of the test host, whose key signs for every author.
 */
public final class Scenario {

    public static final String AUTHOR = "claude:e2e-author";
    public static final String REVIEWER = "codex:e2e-reviewer";
    public static final String ISSUE_ONLY = "codex:issue-only";
    public static final String NOGRANT = "gemini:e2e-nogrant";
    public static final String REASON = "a reason that is long enough";
    public static final String EVIDENCE = "https://evidence.example/1";

    private static final List<Permissions> PERMISSIONS = List.of(
            Permissions.of(AUTHOR, "issue", "spec", "task", "deliverable", "verify"),
            Permissions.of(REVIEWER, "deliverable", "issue_update", "verify"),
            Permissions.of(ISSUE_ONLY, "issue"));

    @Getter
    private final LedgerAppContext ctx;
    @Getter
    private final String projectId;
    @Getter
    private final String code;
    private final Map<String, String> archivedAttachments = new ConcurrentHashMap<>();

    public Scenario(LedgerAppContext ctx) {
        this.ctx = ctx;
        int number = ctx.nextProjectNumber();
        this.projectId = "p" + number;
        this.code = "E2E" + number;
        ctx.ready();
        ProjectService.ProjectCommand project = new ProjectCommand(projectId, code, "Project " + number);
        ctx.bean(ProjectService.class).add(project, TestOwners.OWNER);
        // the tests of the other rules complete issues and tasks without verification records: the rule of is on for
        // the projects of the tests that are about it ({@link #requireVerification})
        ctx.txVoid(() -> ctx.bean(VerificationRepository.class).setVerifyRequired(projectId, false));
        give(PERMISSIONS);
    }

    /** What the session of {@code author} may do on the project of a scenario. */
    private record Permissions(String author, List<Scope> scopes) {

        /** The scopes that {@code names} stand for ({@link GrantSets}). */
        static Permissions of(String author, String... names) {
            return new Permissions(author,
                    GrantSets.tokens(names).stream().map(token -> Tokens.parse("scopes", token, Scope.values())).toList());
        }
    }

    /**
     * Gives permissions on the project of the scenario to sessions that have none there: the rows that {@link GrantService#grant}
     * writes, sent together. The service takes several statements for each permission, and nearly every test would wait for them.
     * The audit rows of the owner are left out; a test of granting calls the service.
     */
    private void give(List<Permissions> given) {
        ProjectId project = ProjectId.of(projectId);
        Instant now = ctx.clock().instant();
        int count = given.stream().mapToInt(permissions -> permissions.scopes().size()).sum();
        ctx.tx(() -> {
            Map<String, Long> sessions = openSessions(given.stream().map(Permissions::author).toList());
            long id = bean(IdAllocator.class).reserveRange(Counter.SESSION_GRANT, count);
            List<SessionGrant> grants = new ArrayList<>(count);
            for (Permissions permissions : given) {
                long session = Objects.requireNonNull(sessions.get(permissions.author()));
                for (Scope scope : permissions.scopes()) {
                    grants.add(SessionGrant.issue(id++, AuthorId.of(permissions.author()), project, scope, AuthorId.OWNER, now, null,
                            null, session));
                }
            }
            bean(SessionGrantRepository.class).insertAll(grants);
            return count;
        });
    }

    /** The number of the session of each author, which is opened when the author has none yet. */
    private Map<String, Long> openSessions(List<String> authors) {
        LedgerSessionRepository sessions = bean(LedgerSessionRepository.class);
        Map<String, Long> open = new HashMap<>();
        for (LedgerSession session : sessions.findByAuthors(authors)) {
            if (!session.enabled()) {
                throw new IllegalStateException("a session of " + session.author() + " was closed: grant through the service");
            }
            open.put(session.author(), session.number());
        }
        for (String author : authors) {
            if (open.putIfAbsent(author, 1L) == null) {
                sessions.insert(AuthorId.of(author), 1, null, true, null);
            }
        }
        return open;
    }

    /** Turns on the rule that a completion needs a passing verification record (the default of a real project). */
    public void requireVerification() {
        setVerificationRequired(projectId, true);
    }

    /** Turns that rule of a project on or off as the owner whose page shows the project as it is now. */
    public void setVerificationRequired(String project, boolean required) {
        long version = bean(ProjectRepository.class).findById(ProjectId.of(project)).orElseThrow().version();
        bean(ProjectService.class).setVerificationRequired(new VerificationCommand(project, required, version), TestOwners.OWNER);
    }

    public <T> T bean(Class<T> type) {
        return ctx.bean(type);
    }

    public String issueId(int number) {
        return code + "-I-" + "0".repeat(Math.max(0, 4 - Integer.toString(number).length())) + number;
    }

    public String specId(int number) {
        return code + "-S-" + "0".repeat(Math.max(0, 4 - Integer.toString(number).length())) + number;
    }

    public String taskId(int number) {
        return code + "-T-" + "0".repeat(Math.max(0, 4 - Integer.toString(number).length())) + number;
    }

    public String criterionId(String suffix) {
        return code + "-C-" + suffix;
    }

    public static String uuid() {
        return UUID.randomUUID().toString();
    }

    public static String ref(char ch) {
        return String.valueOf(ch).repeat(40);
    }

    /** A new record of this kind by the author, at version 1. */
    public SaveResult created(HistoryEntity kind) {
        return switch (kind) {
            case ISSUE -> newIssue("issue");
            case SPEC -> newSpec("spec");
            case TASK -> newTask("task");
            case CRITERION -> newCriterion("1", "milestone", "criterion");
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    /** A record in the state its author reports it in, at version 2: an issue with a deliverable, any other completed. */
    public SaveResult reported(HistoryEntity kind) {
        SaveResult record = created(kind);
        if (kind == HistoryEntity.ISSUE) {
            deliver(AUTHOR, record.id(), ref('a'));
        } else {
            bean(TransitionService.class).transition(AUTHOR,
                    withEvidence(AUTHOR, move(kind.token(), record.id(), 1, "COMPLETED", EVIDENCE)));
        }
        return record;
    }

    /** An open record that a transition can complete: an issue with a deliverable that left it open, or a new task. */
    public String completable(HistoryEntity kind) {
        String id = created(kind).id();
        if (kind == HistoryEntity.ISSUE) {
            deliverOpen(id);
        }
        return id;
    }

    /** Records a deliverable of the author on an issue and leaves the issue open. */
    public void deliverOpen(String issueId) {
        bean(RecordDeliverableService.class).recordDeliverable(AUTHOR, withEvidence(AUTHOR, new RecordDeliverableCommand(uuid(),
                "issue", issueId, "code_change", ref('a'), REASON, "repo/e2e", "Deliverable for " + issueId, null, null, null,
                false)));
    }

    /** Writes {@code text} as the title of a record, or as the text of a criterion, which has no title. */
    public SaveResult reword(String actor, HistoryEntity kind, String id, long version, String text) {
        return bean(SaveService.class).save(actor, edit(kind.token(), id, version,
                Map.of(kind == HistoryEntity.CRITERION ? "criterion_text" : "title", text)));
    }

    /** What {@link #reword} writes, as the record has it now. */
    public @Nullable String wordingOf(HistoryEntity kind, String id) {
        return switch (kind) {
            case ISSUE -> issue(id).title();
            case SPEC -> spec(id).title();
            case TASK -> task(id).title();
            case CRITERION -> criterion(id).criterionText();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    /** The name of the state that a record is in. */
    public String stateOf(HistoryEntity kind, String id) {
        return switch (kind) {
            case ISSUE -> issue(id).status().name();
            case SPEC -> spec(id).status().name();
            case TASK -> task(id).state().name();
            case CRITERION -> criterion(id).state().name();
            default -> throw new IllegalArgumentException(kind.name());
        };
    }

    /** The revision of the drafts of a set that its page sends when it is opened now. */
    public long shownDraftRev(String setCode) {
        return bean(WorkRuleReadService.class).findSet(setCode).draftRev();
    }

    /** Saves a draft of a set as the owner whose page shows the drafts as they are now. */
    public DraftItemView stageDraft(String setCode, DraftInput input) {
        return bean(WorkRuleDraftService.class).saveDraftAsOwner(setCode, input, shownDraftRev(setCode), TestOwners.OWNER);
    }

    /** Discards a draft of a set as the owner whose page shows the drafts as they are now. */
    public void discardDraft(String setCode, String ruleId) {
        bean(WorkRuleDraftService.class).deleteDraftAsOwner(setCode, ruleId, shownDraftRev(setCode), TestOwners.OWNER);
    }

    /** Links two records as the author. */
    public void link(String kind, String a, String b) {
        bean(LinkService.class).link(AUTHOR, new LinkCommand(uuid(), kind, a, b, REASON, false));
    }

    public Map<String, String> issueFields(String title) {
        return issueFieldsIn(projectId, title);
    }

    public static Map<String, String> issueFieldsIn(String projectId, String title) {
        Map<String, String> fields = titled(projectId, title);
        fields.put("category", "ARC");
        fields.put("severity", "P2");
        fields.put("symptom", "symptom of " + title);
        fields.put("root_cause", "cause of " + title);
        return fields;
    }

    public Map<String, String> specFields(String title) {
        Map<String, String> fields = titled(projectId, title);
        fields.put("summary", "summary of " + title);
        fields.put("acceptance_criteria", "acceptance of " + title);
        return fields;
    }

    public Map<String, String> taskFields(String title) {
        return taskFieldsIn(projectId, title);
    }

    public static Map<String, String> taskFieldsIn(String projectId, String title) {
        Map<String, String> fields = titled(projectId, title);
        fields.put("purpose", "purpose of " + title);
        fields.put("success_condition", "success of " + title);
        return fields;
    }

    private static Map<String, String> titled(String projectId, String title) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", projectId);
        fields.put("title", title);
        return fields;
    }

    public Map<String, String> criterionFields(@Nullable String milestone, String criterionCode) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("project_id", projectId);
        if (milestone != null) {
            fields.put("milestone", milestone);
        }
        fields.put("code", criterionCode);
        fields.put("criterion_text", "criterion " + criterionCode);
        return fields;
    }

    public SaveCommand create(String entity, @Nullable String id, Map<String, ? extends @Nullable String> fields) {
        return new SaveCommand(uuid(), entity, id, 0L, Fields.of(fields), REASON);
    }

    public SaveCommand edit(String entity, @Nullable String id, long version,
            Map<String, ? extends @Nullable String> fields) {
        return new SaveCommand(uuid(), entity, id, version, Fields.of(fields), REASON);
    }

    public TransitionCommand move(String entity, String id, long version, String to, @Nullable String evidence) {
        return new TransitionCommand(uuid(), entity, id, version, to, REASON, evidence, null, null);
    }

    public String archivedAttachment(String actor) {
        return archivedAttachments.computeIfAbsent(actor,
                key -> ctx.tx(() -> ArchivedAttachment.seed(bean(AttachmentRepository.class), key)));
    }

    public TransitionCommand withEvidence(@Nullable String actor, TransitionCommand c) {
        if (actor == null || !AuthorId.matches(actor) || c.attachmentId() != null
                || (missing(c.evidenceUri()) && missing(c.evidenceSha256()))) {
            return c;
        }
        return new TransitionCommand(c.operationKey(), c.entity(), c.id(), c.expectedVersion(), c.to(), c.reason(),
                c.evidenceUri(), c.evidenceSha256(), c.mergedInto(), archivedAttachment(actor), c.verificationWaivedReason(),
                c.testsWaivedReason(), c.rulesWaivedReason());
    }

    public RecordDeliverableCommand withEvidence(@Nullable String actor, RecordDeliverableCommand c) {
        if (actor == null || !AuthorId.matches(actor) || c.attachmentId() != null) {
            return c;
        }
        return new RecordDeliverableCommand(c.operationKey(), c.targetEntity(), c.targetId(), c.kind(),
                c.deliverableRef(), c.reason(), c.location(), c.summary(), c.checkRef(), c.checkResult(), c.checkedAt(),
                c.markDone(), archivedAttachment(actor), c.testsWaivedReason(), c.expectedVersion());
    }

    public RecordCaseCommand withEvidence(@Nullable String actor, RecordCaseCommand c) {
        if (actor == null || !AuthorId.matches(actor) || c.attachmentId() != null || missing(c.evidence())) {
            return c;
        }
        return new RecordCaseCommand(c.operationKey(), c.issueId(), c.observation(), c.reason(), c.evidence(),
                c.sourceQuote(), c.observedAt(), archivedAttachment(actor));
    }

    private static boolean missing(@Nullable String text) {
        return text == null || text.isBlank();
    }

    /** The same command from an author who has just read the target, as an amendment and a completion need it. */
    public RecordDeliverableCommand justRead(RecordDeliverableCommand c) {
        return new RecordDeliverableCommand(c.operationKey(), c.targetEntity(), c.targetId(), c.kind(),
                c.deliverableRef(), c.reason(), c.location(), c.summary(), c.checkRef(), c.checkResult(), c.checkedAt(),
                c.markDone(), c.attachmentId(), c.testsWaivedReason(), versionOf(c.targetEntity(), c.targetId()));
    }

    /** The version of an issue, a specification or a task as a read gives it now; null when there is no such record. */
    public @Nullable Long versionOf(String entity, String id) {
        return bean(EntityLookupRepository.class).findAny(Set.of(id)).stream()
                .filter(row -> row.entity().token().equals(entity)).map(row -> row.row().version()).findFirst().orElse(null);
    }

    /** A milestone of the project of this scenario as somebody who reads it now names it for a change. */
    public ReadMilestone readMilestone(String milestoneId) {
        return readMilestone(projectId, milestoneId);
    }

    /** A milestone of a project as somebody who reads it now names it for a change; an unknown one is named with version 0. */
    public ReadMilestone readMilestone(String project, String milestoneId) {
        return new ReadMilestone(milestoneId, bean(MilestoneService.class).readiness(project, true).stream()
                .filter(row -> row.id().equals(milestoneId)).map(MilestoneService.Readiness::version).findFirst().orElse(0L));
    }

    /** A new deliverable that completes its target, by an author who has just read the target. */
    public RecordDeliverableCommand deliverableCommand(String targetEntity, String targetId, String deliverableRef) {
        return new RecordDeliverableCommand(uuid(), targetEntity, targetId, "code_change", deliverableRef, REASON,
                "repo/e2e", "Deliverable for " + targetId, null, null, null, true, null, null, versionOf(targetEntity, targetId));
    }

    public SaveResult newIssue(String title) {
        return bean(SaveService.class).save(AUTHOR, create("issue", null, issueFields(title)));
    }

    public SaveResult newSpec(String title) {
        return bean(SaveService.class).save(AUTHOR, create("spec", null, specFields(title)));
    }

    public SaveResult newTask(String title) {
        return bean(SaveService.class).save(AUTHOR, create("task", null, taskFields(title)));
    }

    public void ensureMilestone(String milestone) {
        if (bean(MilestoneRepository.class).find(projectId, milestone).isEmpty()) {
            bean(MilestoneService.class).add(projectId, milestone, null);
        }
    }

    public SaveResult newCriterion(String suffix, String milestone, String criterionCode) {
        ensureMilestone(milestone);
        return bean(SaveService.class).save(AUTHOR,
                create("criterion", criterionId(suffix), criterionFields(milestone, criterionCode)));
    }

    public RecordDeliverableResult deliver(String actor, String issueId, String deliverableRef) {
        return bean(RecordDeliverableService.class).recordDeliverable(actor,
                this.withEvidence(actor, deliverableCommand("issue", issueId, deliverableRef)));
    }

    public SaveResult resolvedIssue(String title) {
        SaveResult issue = newIssue(title);
        deliver(AUTHOR, issue.id(), ref('a'));
        return issue;
    }

    public SaveResult verifiedIssue(String title) {
        SaveResult issue = resolvedIssue(title);
        bean(ReviewService.class).review(REVIEWER, this.withEvidence(REVIEWER, move("issue", issue.id(), 2, "VERIFIED", EVIDENCE)));
        return issue;
    }

    public String actorWith(String... scopes) {
        String actor = "claude:t" + UUID.randomUUID().toString().substring(0, 8);
        give(List.of(Permissions.of(actor, scopes)));
        return actor;
    }

    public String actorWithoutGrants() {
        return "claude:n" + UUID.randomUUID().toString().substring(0, 8);
    }

    public void grant(String actor, String project, String... scopes) {
        bean(GrantService.class).grant(new GrantCommand(actor, project, GrantSets.tokens(scopes), null, null), TestOwners.OWNER);
    }

    /** What the edit form of the permissions of {@code actor} on the project names as shown when it is opened now. */
    public String shownGrants(String actor) {
        return ProjectGrantTerms.of(bean(GrantService.class).live(actor).stream()
                .filter(grant -> projectId.equals(grant.projectId().value())).toList()).grantIds();
    }

    public String otherProject() {
        int number = ctx.nextProjectNumber();
        bean(ProjectService.class).add(new ProjectCommand("p" + number, "E2E" + number, "Project " + number),
                TestOwners.OWNER);
        ctx.txVoid(() -> bean(VerificationRepository.class).setVerifyRequired("p" + number, false));
        return "p" + number;
    }

    public Issue issue(String id) {
        return bean(IssueRepository.class).findById(IssueId.of(id)).orElseThrow();
    }

    public Spec spec(String id) {
        return bean(SpecRepository.class).findById(SpecId.of(id)).orElseThrow();
    }

    public Task task(String id) {
        return bean(TaskRepository.class).findById(TaskId.of(id)).orElseThrow();
    }

    public Criterion criterion(String id) {
        return bean(CriterionRepository.class).findById(CriterionId.of(id)).orElseThrow();
    }

    /** The current name of the milestone of the criterion (the criterion keeps the milestone id only). */
    public String criterionMilestone(String id) {
        Criterion criterion = criterion(id);
        return bean(org.veridger.database.repository.MilestoneRepository.class)
                .findById(criterion.projectId().value(), criterion.milestoneId()).orElseThrow().name();
    }

    public List<HistoryEntry> history(HistoryEntity entity, String entityId) {
        return bean(HistoryRepository.class).findByEntityAndEntityIdOrderById(entity, entityId);
    }

    public HistoryEntry historyRow(long id) {
        return bean(HistoryRepository.class).findById(id).orElseThrow();
    }

    public ChangeSet changes(long historyId) {
        return bean(LedgerJson.class).read(historyRow(historyId).changes(), ChangeSet.class);
    }

    public <T> T before(long historyId, Class<T> type) {
        return bean(LedgerJson.class).read(
                Objects.requireNonNull(historyRow(historyId).beforeData(), "history row has no beforeData"), type);
    }

    /** The history rows of this scenario's project. */
    public long historyCount() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM history WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long historyIssuedNo() {
        return ctx.jdbc().sql("SELECT issued_no FROM id_counter WHERE name = 'HISTORY'")
                .query(Long.class).single();
    }

    public long issueCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM issue WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long specCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM spec WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long taskCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM task WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    /** Every project of the ledger: what a read that spans all projects (the project list, the whole-ledger stats) must answer. */
    public long projectCount() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM project").query(Long.class).single();
    }

    /** The receipts of the authors that hold a grant on this scenario's project; a receipt names its author, not a project. */
    public long requestReceiptCount() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE author_id IN "
                + "(SELECT author_id FROM session_grant WHERE project_id = ?)")
                .param(projectId).query(Long.class).single();
    }

    public long requestReceiptCountForKey(String operationKey) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM request_receipt WHERE operation_key = ?")
                .param(operationKey).query(Long.class).single();
    }

    /** The audit rows whose detail names this scenario's project. */
    public long ownerAuditCount() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE detail LIKE ?")
                .param("project=" + projectId + " %").query(Long.class).single();
    }

    public long ownerAuditCountForSubject(String subject) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ?")
                .param(subject).query(Long.class).single();
    }

    public long verificationCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM verification WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long testCaseCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM test_case WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long testCaseMilestoneCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long testRunCountInProject() {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM test_run WHERE project_id = ?")
                .param(projectId).query(Long.class).single();
    }

    public long testResultCountForRun(String runId) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM test_result WHERE run_id = ?")
                .param(runId).query(Long.class).single();
    }

    public long uploadStagingCountForOwner(String owner) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM upload_staging WHERE owner = ?")
                .param(owner).query(Long.class).single();
    }

    public long issueDeliverableCount(String issueId) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_entity = 'ISSUE' AND target_id = ?")
                .param(issueId).query(Long.class).single();
    }
}
