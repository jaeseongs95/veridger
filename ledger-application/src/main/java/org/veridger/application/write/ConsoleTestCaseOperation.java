// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestPlanRevId;

/**
 * Adds a single manual test case from the owner console ({@code /tests/new}). Runs inside the transaction of
 * {@link ConsoleTestService} under the Tier-1 lock of the project. When an active milestone is chosen, publishes a new
 * revision of that milestone's plan adding the new case, updates scopes and summary, and sets {@code first_rev_id} to
 * that revision; when no milestone is chosen, records the case in the project catalog with {@link #MANUAL_FIRST_REV}.
 */
@Component
public class ConsoleTestCaseOperation {

    /** Stored in {@code test_case.first_rev_id} when a manual case is registered without a milestone plan. */
    public static final String MANUAL_FIRST_REV = "MANUAL";

    /** History reason recorded for a manual case registration at the admin console. */
    public static final String REASON = "Manual test case added by the owner at the admin console";

    /** Input of a manual case addition from the console form. */
    public record ManualCaseCommand(String projectId, String caseKey, String framework, String displayName,
            String sourcePath, String tagsCsv, String milestoneId) {
    }

    /** Result of adding a manual case: its id, project, and (when included in a plan) milestone and revision ids. */
    public record ManualCaseResult(String caseId, String projectId, String milestoneId, String revId) {
    }

    private final Rows rows;
    private final IdAllocator ids;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestScopes scopes;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    public ConsoleTestCaseOperation(Rows rows, IdAllocator ids, TestMilestones milestones, TestPlanRepository plans,
            TestScopes scopes, TestStandings standings, HistoryWriter history, Clock clock) {
        this.rows = rows;
        this.ids = ids;
        this.milestones = milestones;
        this.plans = plans;
        this.scopes = scopes;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** Registers a manual test case under the project lock and appends its history row(s). */
    public ManualCaseResult add(OwnerIdentity owner, ManualCaseCommand command) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(command);
        ProjectId project = ProjectId.of(command.projectId());
        TestCaseKey key = TestCaseKey.of(command.caseKey(), "caseKey");
        String framework = TestSyncOperation.limited("framework", command.framework(), TestSyncOperation.MAX_FRAMEWORK);
        String displayName = TestSyncOperation.limited("displayName", command.displayName(), TestSyncOperation.MAX_NAME);
        String sourcePath = TestSyncOperation.limited("sourcePath", command.sourcePath(), TestSyncOperation.MAX_PATH);
        String tags = parseTags(command.tagsCsv());
        String milestoneId = command.milestoneId() == null || command.milestoneId().isBlank()
                ? null : command.milestoneId().strip();

        rows.pinProject(project);
        Project row = rows.project(project);
        milestones.requireEnabled(project.value());
        if (plans.casesByHash(project.value(), List.of(key.hash())).containsKey(key.hash())) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(key.value()));
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String actor = AuthorId.OWNER.value();
        WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(REASON),
                OperationKey.parse(UUID.randomUUID().toString()));
        Evidence evidence = Evidence.of(ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null);

        if (milestoneId != null) {
            TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), milestoneId, null);
            TestPlanRepository.Head head = plans.headOrCreate(project.value(), milestone.id());
            long revNo = ids.nextTestPlanRevNo(row.code());
            String revId = TestPlanRevId.of(row.code(), revNo).value();
            long caseNo = ids.nextTestCaseNos(row.code(), 1);
            String caseId = TestCaseId.of(row.code(), caseNo).value();

            TestPlanRepository.Case created = new TestPlanRepository.Case(caseId, project.value(), caseNo, key.value(),
                    key.hash(), framework, displayName, sourcePath, tags, revId, TestCaseState.ACTIVE, actor, now);
            plans.insertCases(List.of(created));

            Map<String, TestPlanRepository.Member> members = new LinkedHashMap<>(
                    head.headRevId() == null ? Map.of() : plans.members(head.headRevId()));
            members.put(caseId, new TestPlanRepository.Member(caseId, false));
            int disabledCount = (int) members.values().stream().filter(TestPlanRepository.Member::disabled).count();
            String digest = Sha256.ofText("manual\u0000" + revId + "\u0000" + key.value()).hex();

            TestPlanRepository.Revision revision = new TestPlanRepository.Revision(revId, project.value(),
                    milestone.id(), revNo, head.headRevId(), digest, "manual", members.size(), 1, 0, 0, disabledCount,
                    TestPlanState.PUBLISHED, null, actor, now);
            plans.insertRevision(revision);
            plans.insertMembers(revId, List.copyOf(members.values()));
            plans.insertDiffs(revId, List.of(new TestPlanRepository.Diff(caseId, TestPlanChange.ADDED)));
            plans.moveHead(head, revId);
            scopes.followHead(project.value(), milestone.id(), revId, actor, now);
            standings.refreshSummary(project.value(), milestone.id());

            ChangeSet caseChanges = caseChanges(key.value(), framework, displayName, sourcePath, tags, revId);
            history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId, HistoryOp.CREATE, caseChanges)
                    .withEvidence(evidence).withOwner(caseId).withProject(project.value()));
            ChangeSet planChanges = ChangeSet.empty()
                    .with("milestone", null, milestone.name())
                    .with("state", null, TestPlanState.PUBLISHED.name())
                    .with("members", null, Integer.toString(members.size()))
                    .with("added", null, "1")
                    .with("new_cases", null, "1")
                    .with("parent", null, head.headRevId())
                    .with("source_ref", null, "manual");
            history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN, revId, HistoryOp.CREATE, planChanges)
                    .withEvidence(evidence).withOwner(revId).withProject(project.value()));
            return new ManualCaseResult(caseId, project.value(), milestone.id(), revId);
        }

        long caseNo = ids.nextTestCaseNos(row.code(), 1);
        String caseId = TestCaseId.of(row.code(), caseNo).value();
        TestPlanRepository.Case created = new TestPlanRepository.Case(caseId, project.value(), caseNo, key.value(),
                key.hash(), framework, displayName, sourcePath, tags, MANUAL_FIRST_REV, TestCaseState.ACTIVE, actor, now);
        plans.insertCases(List.of(created));
        ChangeSet caseChanges = caseChanges(key.value(), framework, displayName, sourcePath, tags, MANUAL_FIRST_REV);
        history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId, HistoryOp.CREATE, caseChanges)
                .withEvidence(evidence).withOwner(caseId).withProject(project.value()));
        return new ManualCaseResult(caseId, project.value(), null, null);
    }

    private static ChangeSet caseChanges(String key, String framework, String displayName, String sourcePath,
            String tags, String firstRev) {
        return ChangeSet.empty()
                .with("case_key", null, key)
                .withIfChanged("framework", null, framework)
                .withIfChanged("display_name", null, displayName)
                .withIfChanged("source_path", null, sourcePath)
                .withIfChanged("tags", null, tags)
                .with("first_rev_id", null, firstRev);
    }

    private static String parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        TreeSet<String> tags = new TreeSet<>();
        for (String part : raw.split(",")) {
            if (part.isBlank()) {
                continue;
            }
            tags.add(TestCaseKey.check(part, "tags"));
        }
        if (tags.isEmpty()) {
            return null;
        }
        String joined = String.join(",", tags);
        if (joined.length() > TestSyncOperation.MAX_TAGS) {
            throw ValidationException.invalid("tags", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(TestSyncOperation.MAX_TAGS));
        }
        return joined;
    }
}
