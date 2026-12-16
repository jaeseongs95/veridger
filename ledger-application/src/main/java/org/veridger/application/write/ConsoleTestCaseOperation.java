// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.TestCaseId;

/**
 * Owner console mutations for project-owned test cases and their multi-milestone links: single creation/editing,
 * individual milestone linking/unlinking, bulk linking of all active project cases to a milestone, and carrying over
 * active cases from one milestone to another.
 */
@Component
public class ConsoleTestCaseOperation {

    /** History reason recorded for console test case actions. */
    public static final String REASON_CREATE = "Test case created by the owner at the admin console";
    public static final String REASON_EDIT = "Test case updated by the owner at the admin console";
    public static final String REASON_LINK = "Test case milestone link updated by the owner at the admin console";
    public static final String REASON_BULK_LINK = "Bulk test case milestone link performed by the owner at the admin console";

    /** Input for creating a test case from {@code /tests/new}. */
    public record CreateCaseCommand(String projectId, String kind, String title, String purpose, String preconditions,
            String steps, String expectedResult, String priority, String testRef, String framework, String sourcePath,
            String tagsCsv, List<String> milestoneIds, String operationKey) {

        public CreateCaseCommand(String projectId, String kind, String title, String purpose, String preconditions,
                String steps, String expectedResult, String priority, String testRef, String framework,
                String sourcePath, String tagsCsv, List<String> milestoneIds) {
            this(projectId, kind, title, purpose, preconditions, steps, expectedResult, priority, testRef, framework,
                    sourcePath, tagsCsv, milestoneIds, null);
        }
    }

    /** Input for editing a test case from {@code /tests/{id}}. */
    public record EditCaseCommand(String projectId, String id, Long expectedVersion, String title, String purpose,
            String preconditions, String steps, String expectedResult, String priority, String testRef, String framework,
            String sourcePath, String tagsCsv, String state, String reason) {
    }

    /** Outcome of a bulk link or carry-over action. */
    public record BulkLinkResult(String projectId, String milestoneId, int linkedCount, int skippedCount) {
    }

    private final Rows rows;
    private final TestCaseSaveOperation saveOp;
    private final TestMilestones testMilestones;
    private final MilestoneRepository milestoneRepo;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final TestMilestonePin milestonePin;
    private final TestScopes scopes;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    public ConsoleTestCaseOperation(Rows rows, TestCaseSaveOperation saveOp, TestMilestones testMilestones,
            MilestoneRepository milestoneRepo, TestCaseRepository caseRepo, TestRunRepository runs,
            TestWaiverRepository waivers, TestMilestonePin milestonePin, TestScopes scopes, TestStandings standings,
            HistoryWriter history, Clock clock) {
        this.rows = rows;
        this.saveOp = saveOp;
        this.testMilestones = testMilestones;
        this.milestoneRepo = milestoneRepo;
        this.caseRepo = caseRepo;
        this.runs = runs;
        this.waivers = waivers;
        this.milestonePin = milestonePin;
        this.scopes = scopes;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** Creates a test case via the owner console (supports both manual and automated cases, 0..N milestones). */
    public TestCaseSaveResult create(OwnerIdentity owner, CreateCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        List<String> tags = splitTags(cmd.tagsCsv());
        List<String> msIds = cmd.milestoneIds() == null ? List.of()
                : cmd.milestoneIds().stream().filter(s -> s != null && !s.isBlank()).map(String::strip).distinct()
                        .toList();
        String opKey = cmd.operationKey() != null && !cmd.operationKey().isBlank()
                ? cmd.operationKey().strip() : UUID.randomUUID().toString();
        return saveOp.runAsConsole(new TestCaseSaveCommand(opKey, cmd.projectId(), null, null,
                cmd.kind(), cmd.title(), cmd.purpose(), blankToNull(cmd.preconditions()), blankToNull(cmd.steps()),
                blankToNull(cmd.expectedResult()), blankToNull(cmd.priority()), blankToNull(cmd.testRef()),
                blankToNull(cmd.framework()), blankToNull(cmd.sourcePath()), tags.isEmpty() ? null : tags, null,
                msIds.isEmpty() ? null : msIds, null, REASON_CREATE));
    }

    /** Updates a test case via the owner console edit modal with optimistic locking. */
    public TestCaseSaveResult edit(OwnerIdentity owner, EditCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        String reason = cmd.reason() == null || cmd.reason().isBlank() ? REASON_EDIT : cmd.reason().strip();
        List<String> tags = cmd.tagsCsv() == null ? List.of() : splitTags(cmd.tagsCsv());
        return saveOp.runAsConsole(new TestCaseSaveCommand(UUID.randomUUID().toString(), cmd.projectId(), cmd.id(),
                cmd.expectedVersion(), null, cmd.title(), cmd.purpose(),
                cmd.preconditions() == null ? "" : cmd.preconditions(),
                cmd.steps() == null ? "" : cmd.steps(),
                cmd.expectedResult() == null ? "" : cmd.expectedResult(),
                cmd.priority() == null ? "" : cmd.priority(),
                cmd.testRef() == null ? "" : cmd.testRef(),
                cmd.framework() == null ? "" : cmd.framework(),
                cmd.sourcePath() == null ? "" : cmd.sourcePath(),
                tags, cmd.state(), null, null, reason));
    }

    /** Links or unlinks a single case and milestone from the owner console. */
    public void changeMilestoneLink(OwnerIdentity owner, String rawCaseId, String rawMilestoneId, boolean remove) {
        Objects.requireNonNull(owner);
        String caseId = TestCaseId.of(rawCaseId == null ? null : rawCaseId.strip()).value();
        String milestoneId = MilestoneIds.required("milestoneId", rawMilestoneId);
        TestCaseRepository.Case initial = caseRepo.findCase(caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        ProjectId project = ProjectId.of(initial.projectId());
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestCaseRepository.Case kase = caseRepo.findCase(project.value(), caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        MilestoneRepository.Stored ms = milestoneRepo.findById(project.value(), milestoneId)
                .orElseThrow(() -> Rows.notFound("milestone", milestoneId));
        TestRunRepository.Summary summary = runs.ensureSummary(project.value(), ms.id());
        milestonePin.pin(project.value(), ms.id());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String actor = AuthorId.OWNER.value();
        WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(REASON_LINK),
                OperationKey.parse(UUID.randomUUID().toString()));
        Evidence evidence = Evidence.of(ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null);
        if (remove) {
            if (!caseRepo.unlinkCase(project.value(), kase.id(), ms.id())) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            runs.deleteCaseState(project.value(), ms.id(), kase.id());
            waivers.expireStandingOfCase(project.value(), ms.id(), kase.id(), actor, now, "unlinked at admin console");
            scopes.removeCaseFromMilestone(project.value(), ms.id(), kase.id());
            standings.refreshSummary(project.value(), ms.id());
        } else {
            if (!ms.status().acceptsWork()) {
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                        List.of(ms.name(), ms.status().name()));
            }
            if (kase.state() != TestCaseState.ACTIVE) {
                throw ValidationException.invalid("caseId", ValidationReason.TEST_CASE_NOT_IN_MILESTONE, kase.id());
            }
            if (caseRepo.findMilestoneLink(project.value(), kase.id(), ms.id()).isPresent()) {
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            caseRepo.linkCases(List.of(new TestCaseRepository.MilestoneLink(project.value(), kase.id(), ms.id(), false,
                    summary.publishSeq(), actor, now)));
            scopes.updateCaseInMilestone(project.value(), ms.id(), kase, true);
            standings.refreshSummary(project.value(), ms.id());
        }
        ChangeSet changes = ChangeSet.empty().with("milestone", remove ? ms.name() : null, remove ? null : ms.name());
        history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, kase.id(),
                remove ? HistoryOp.UNLINK : HistoryOp.LINK, changes)
                .withEvidence(evidence).withOwner(ms.id()).withProject(project.value()));
    }

    /** Links every ACTIVE case of {@code projectId} not yet linked to {@code milestoneId}. */
    public BulkLinkResult bulkLinkActiveCases(OwnerIdentity owner, String rawProjectId, String rawMilestoneId) {
        Objects.requireNonNull(owner);
        ProjectId project = ProjectId.of(rawProjectId);
        String milestoneId = MilestoneIds.required("milestoneId", rawMilestoneId);
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestMilestones.Milestone target = testMilestones.activeMilestone(project.value(), milestoneId, null);
        return bulkLinkCases(owner, project, target, caseRepo.activeCasesOfProject(project.value()), null);
    }

    /** Carries over every ACTIVE enabled case linked to {@code fromMilestoneId} onto {@code toMilestoneId}. */
    public BulkLinkResult carryOverCases(OwnerIdentity owner, String rawProjectId, String rawFromMilestoneId,
            String rawToMilestoneId) {
        Objects.requireNonNull(owner);
        ProjectId project = ProjectId.of(rawProjectId);
        String fromId = MilestoneIds.required("fromMilestoneId", rawFromMilestoneId);
        String toId = MilestoneIds.required("toMilestoneId", rawToMilestoneId);
        if (Objects.equals(fromId, toId)) {
            throw ValidationException.invalid("fromMilestoneId", ValidationReason.MUST_DIFFER_FROM, "toMilestoneId");
        }
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestMilestones.Milestone from = testMilestones.milestone(project.value(), fromId, null);
        TestMilestones.Milestone to = testMilestones.activeMilestone(project.value(), toId, null);
        return bulkLinkCases(owner, project, to, caseRepo.enabledCasesOfMilestone(project.value(), from.id()),
                from.name());
    }

    private BulkLinkResult bulkLinkCases(OwnerIdentity owner, ProjectId project, TestMilestones.Milestone target,
            List<TestCaseRepository.Case> sourceCases, String fromMilestoneName) {
        TestRunRepository.Summary summary = runs.ensureSummary(project.value(), target.id());
        milestonePin.pin(project.value(), target.id());
        Map<String, TestCaseRepository.MilestoneLink> existing = caseRepo.milestoneLinks(project.value(), target.id());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String actor = AuthorId.OWNER.value();
        List<TestCaseRepository.MilestoneLink> toAdd = new ArrayList<>();
        int skipped = 0;
        for (TestCaseRepository.Case c : sourceCases) {
            if (existing.containsKey(c.id())) {
                skipped++;
            } else {
                toAdd.add(new TestCaseRepository.MilestoneLink(project.value(), c.id(), target.id(), false,
                        summary.publishSeq(), actor, now));
            }
        }
        if (!toAdd.isEmpty()) {
            caseRepo.linkCases(toAdd);
            scopes.refreshMilestone(project.value(), target.id());
            standings.refreshSummary(project.value(), target.id());
            WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN),
                    Reason.of(REASON_BULK_LINK), OperationKey.parse(UUID.randomUUID().toString()));
            Evidence evidence = Evidence.of(ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null);
            ChangeSet changes = ChangeSet.empty()
                    .with("milestone", null, target.name())
                    .withIfChanged("from_milestone", null, fromMilestoneName);
            for (TestCaseRepository.MilestoneLink link : toAdd) {
                history.append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, link.caseId(), HistoryOp.LINK,
                        changes).withEvidence(evidence).withOwner(target.id()).withProject(project.value()));
            }
        }
        return new BulkLinkResult(project.value(), target.id(), toAdd.size(), skipped);
    }

    private static List<String> splitTags(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            if (!part.isBlank()) {
                out.add(part.strip());
            }
        }
        return List.copyOf(out);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
