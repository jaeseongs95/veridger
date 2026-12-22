// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;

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
    public static final String REASON_SPEC_LINK = "Test case specification link updated by the owner at the admin console";
    public static final String REASON_BULK_LINK = "Bulk test case milestone link performed by the owner at the admin console";

    /** Input for creating a test case from {@code /tests/new}. */
    public record CreateCaseCommand(@Nullable String projectId, @Nullable String kind, @Nullable String title,
            @Nullable String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable String tagsCsv, @Nullable List<@Nullable String> milestoneIds,
            @Nullable List<@Nullable String> specIds, String operationKey) {
    }

    /** Input for editing a test case from {@code /tests/{id}}. */
    public record EditCaseCommand(@Nullable String projectId, String id, @Nullable Long expectedVersion,
            @Nullable String title, @Nullable String purpose,
            @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable String tagsCsv, @Nullable String state, @Nullable String reason,
            String operationKey) {
    }

    /** Outcome of a bulk link or carry-over action. */
    public record BulkLinkResult(String projectId, String milestoneId, int linkedCount, int skippedCount) {
    }

    private final Rows rows;
    private final TestCaseSaveOperation saveOp;
    private final LinkOperation linkOp;
    private final TestMilestones testMilestones;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestMilestonePin milestonePin;
    private final TestScopes scopes;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    ConsoleTestCaseOperation(Rows rows, TestCaseSaveOperation saveOp, LinkOperation linkOp,
            TestMilestones testMilestones, TestCaseRepository caseRepo,
            TestRunRepository runs, TestMilestonePin milestonePin, TestScopes scopes,
            TestStandings standings, HistoryWriter history, Clock clock) {
        this.rows = rows;
        this.saveOp = saveOp;
        this.linkOp = linkOp;
        this.testMilestones = testMilestones;
        this.caseRepo = caseRepo;
        this.runs = runs;
        this.milestonePin = milestonePin;
        this.scopes = scopes;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** Creates a test case via the owner console, linked to 0..N milestones and specifications. */
    public TestCaseSaveResult create(OwnerIdentity owner, CreateCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        List<String> tags = splitTags(cmd.tagsCsv());
        List<String> msIds = given(cmd.milestoneIds());
        List<String> specIds = given(cmd.specIds());
        return saveOp.runAsConsole(new TestCaseSaveCommand(cmd.operationKey(), cmd.projectId(), null, null,
                cmd.kind(), cmd.title(), cmd.purpose(), blankToNull(cmd.preconditions()), blankToNull(cmd.inputs()),
                blankToNull(cmd.steps()), blankToNull(cmd.expectedResult()), blankToNull(cmd.postconditions()),
                blankToNull(cmd.environment()), blankToNull(cmd.priority()), tags.isEmpty() ? null : tags, null,
                msIds.isEmpty() ? null : msIds, null, specIds.isEmpty() ? null : specIds, REASON_CREATE));
    }

    /** The ids that a form sends, each once; an option left empty sends a blank one. */
    private static List<String> given(@Nullable List<@Nullable String> ids) {
        return ids == null ? List.of()
                : ids.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).distinct().toList();
    }

    /**
     * Updates a test case via the owner console edit modal with optimistic locking. The modal sends every field, and the web
     * binder turns an emptied field into {@code null}: an optional field that arrives {@code null}, the tags among them, is
     * cleared, the way the save clears a field given as empty.
     */
    public TestCaseSaveResult edit(OwnerIdentity owner, EditCaseCommand cmd) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(cmd);
        String reason = cmd.reason() == null || cmd.reason().isBlank() ? REASON_EDIT : cmd.reason().strip();
        List<String> tags = splitTags(cmd.tagsCsv());
        return saveOp.runAsConsole(new TestCaseSaveCommand(cmd.operationKey(), cmd.projectId(), cmd.id(),
                cmd.expectedVersion(), null, cmd.title(), cmd.purpose(),
                Objects.requireNonNullElse(cmd.preconditions(), ""), Objects.requireNonNullElse(cmd.inputs(), ""),
                Objects.requireNonNullElse(cmd.steps(), ""), Objects.requireNonNullElse(cmd.expectedResult(), ""),
                Objects.requireNonNullElse(cmd.postconditions(), ""), Objects.requireNonNullElse(cmd.environment(), ""),
                Objects.requireNonNullElse(cmd.priority(), ""), tags, cmd.state(), null, null, null, reason));
    }

    /** Links or unlinks a single case and milestone from the owner console via {@link LinkOperation#runAsConsole}. */
    public void changeMilestoneLink(OwnerIdentity owner, @Nullable String rawCaseId, @Nullable String rawMilestoneId,
            boolean remove, String operationKey) {
        Objects.requireNonNull(owner);
        linkOp.runAsConsole(owner, new LinkCommand(operationKey, "test_case_milestone",
                rawCaseId == null ? null : rawCaseId.strip(),
                rawMilestoneId == null ? null : rawMilestoneId.strip(),
                REASON_LINK, remove));
    }

    /** Links or unlinks a case and a specification it checks from the owner console, as {@link #changeMilestoneLink} does. */
    public void changeSpecLink(OwnerIdentity owner, @Nullable String rawCaseId, @Nullable String rawSpecId, boolean remove,
            String operationKey) {
        Objects.requireNonNull(owner);
        linkOp.runAsConsole(owner, new LinkCommand(operationKey, LinkKind.TEST_CASE_SPEC.token(),
                rawCaseId == null ? null : rawCaseId.strip(), rawSpecId == null ? null : rawSpecId.strip(),
                REASON_SPEC_LINK, remove));
    }

    /** Links every ACTIVE case of {@code projectId} not yet linked to {@code milestoneId}. */
    public BulkLinkResult bulkLinkActiveCases(OwnerIdentity owner, String rawProjectId, String rawMilestoneId,
            String rawOperationKey) {
        Objects.requireNonNull(owner);
        OperationKey operationKey = OperationKey.parse(rawOperationKey);
        ProjectId project = ProjectId.of(rawProjectId);
        String milestoneId = MilestoneIds.required("milestoneId", rawMilestoneId);
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        TestMilestones.Milestone target = testMilestones.activeMilestone(project.value(), milestoneId, null);
        return bulkLinkCases(owner, project, target, caseRepo.activeCasesOfProject(project.value()), null,
                operationKey);
    }

    /** Carries over every ACTIVE enabled case linked to {@code fromMilestoneId} onto {@code toMilestoneId}. */
    public BulkLinkResult carryOverCases(OwnerIdentity owner, String rawProjectId, String rawFromMilestoneId,
            String rawToMilestoneId, String rawOperationKey) {
        Objects.requireNonNull(owner);
        OperationKey operationKey = OperationKey.parse(rawOperationKey);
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
                from.name(), operationKey);
    }

    private BulkLinkResult bulkLinkCases(OwnerIdentity owner, ProjectId project, TestMilestones.Milestone target,
            List<TestCaseRepository.Case> sourceCases, @Nullable String fromMilestoneName, OperationKey operationKey) {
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
                    Reason.of(REASON_BULK_LINK), operationKey);
            Evidence evidence = Evidence.of(ConsoleTransitionService.EVIDENCE_PREFIX + owner.value(), null, null);
            ChangeSet changes = ChangeSet.empty()
                    .with("milestone", null, target.name())
                    .withIfChanged("from_milestone", null, fromMilestoneName);
            history.appendAll(toAdd.stream().map(link -> new HistoryWriter.BatchItem(ctx, HistoryWriter.Entry
                    .of(HistoryEntity.TEST_CASE, link.caseId(), HistoryOp.LINK, changes).withEvidence(evidence)
                    .withOwner(target.id()).withProject(project.value()).ofMilestone(target.id()))).toList());
        }
        return new BulkLinkResult(project.value(), target.id(), toAdd.size(), skipped);
    }

    private static List<String> splitTags(@Nullable String csv) {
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

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
