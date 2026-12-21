// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;

/**
 * Creates or updates a single project-owned test case ({@code ledger_test_case_save},
 * {@code ledger_batch(op="test_case_save")}, and owner console edits). Enforces required QA fields
 * ({@code title}, {@code purpose}), active {@code TEST_CASE_KIND} codes, immutable {@code kind} on edit, optimistic
 * locking ({@code expected_version}), incremental scope updates, waiver expiry on retirement, and Anti-Gaming hard
 * refusals for author/CI channels on gated active milestones.
 */
@Component
public class TestCaseSaveOperation extends WriteOperation<TestCaseSaveCommand, TestCaseSaveResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final CommonCodeRepository codes;
    private final ProjectAttributeService attributes;
    private final TestMilestones milestones;
    private final MilestoneRepository milestoneRepo;
    private final TestCaseRepository cases;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final TestMilestonePin milestonePin;
    private final TestScopes scopes;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    TestCaseSaveOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids,
            CommonCodeRepository codes, ProjectAttributeService attributes, TestMilestones milestones,
            MilestoneRepository milestoneRepo, TestCaseRepository cases, TestRunRepository runs,
            TestWaiverRepository waivers, TestMilestonePin milestonePin, TestScopes scopes, TestStandings standings,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.TEST_CASE_SAVE, TestCaseSaveResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.codes = codes;
        this.attributes = attributes;
        this.milestones = milestones;
        this.milestoneRepo = milestoneRepo;
        this.cases = cases;
        this.runs = runs;
        this.waivers = waivers;
        this.milestonePin = milestonePin;
        this.scopes = scopes;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    @Override
    protected Lookup resolve(TestCaseSaveCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(), Scope.TEST_SYNC)));
    }

    @Override
    protected Prepared<TestCaseSaveResult> prepare(TestCaseSaveCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", project.value())
                .text("id", c.isCreate() ? null : c.id().strip())
                .text("expected_version", c.expectedVersion() == null ? null : c.expectedVersion().toString())
                .text("kind", c.kind())
                .text("title", c.title())
                .text("purpose", c.purpose())
                .text("preconditions", c.preconditions())
                .text("steps", c.steps())
                .text("expected_result", c.expectedResult())
                .text("priority", c.priority())
                .text("test_ref", c.testRef())
                .text("framework", c.framework())
                .text("source_path", c.sourcePath())
                .text("tags", TestSyncOperation.encodeList(c.tags()))
                .text("state", c.state())
                .text("milestone_ids", TestSyncOperation.encodeList(c.milestoneIds()))
                .text("milestones", TestSyncOperation.encodeList(c.milestones()))
                .text("reason", c.reason());
        if (c.isCreate()) {
            return new Prepared<>(payload, ctx -> create(ctx, project, c));
        }
        String caseId = TestCaseId.of(c.id().strip()).value();
        if (c.expectedVersion() == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        if (c.expectedVersion() < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        if ((c.milestoneIds() != null && !c.milestoneIds().isEmpty())
                || (c.milestones() != null && !c.milestones().isEmpty())) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        return new Prepared<>(payload, ctx -> edit(ctx, project, caseId, c));
    }

    private TestCaseSaveResult create(WriteContext ctx, ProjectId project, TestCaseSaveCommand c) {
        if (c.expectedVersion() != null) {
            throw ValidationException.invalid("expected_version", ValidationReason.EXISTS_ONLY_FOR, "edit");
        }
        if (c.state() != null && !c.state().isBlank()) {
            throw ValidationException.invalid("state", ValidationReason.EXISTS_ONLY_FOR, "edit");
        }
        String kind = requireActiveKind(c.kind());
        String title = TestCaseText.requiredTitle(c.title(), "title");
        String purpose = TestCaseText.requiredPurpose(c.purpose(), "purpose");
        String preconditions = TestCaseText.optionalMultiLine(c.preconditions(), "preconditions",
                TestCaseText.MAX_PRECONDITIONS);
        String steps = TestCaseText.optionalMultiLine(c.steps(), "steps", TestCaseText.MAX_STEPS);
        String expectedResult = TestCaseText.optionalMultiLine(c.expectedResult(), "expected_result",
                TestCaseText.MAX_EXPECTED_RESULT);
        TestCasePriority priority = TestCaseText.optionalPriority(c.priority(), "priority");
        TestCaseKey ref = TestCaseText.optionalTestRef(c.testRef(), "test_ref");
        String framework = TestCaseText.optionalSingleLine(c.framework(), "framework", TestCaseText.MAX_FRAMEWORK);
        String sourcePath = TestCaseText.optionalSingleLine(c.sourcePath(), "source_path", TestCaseText.MAX_PATH);
        String tags = parseTags(c.tags());
        int msTotal = (c.milestoneIds() == null ? 0 : c.milestoneIds().size())
                + (c.milestones() == null ? 0 : c.milestones().size());
        if (msTotal > TestCaseSaveCommand.MAX_MILESTONES) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestCaseSaveCommand.MAX_MILESTONES));
        }

        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        }
        milestones.requireEnabled(project.value());

        if (ref != null && cases.findByRefHash(project.value(), ref.hash()).isPresent()) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(ref.value()));
        }
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), null, null,
                c.milestoneIds(), c.milestones());

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long kindSeq = ids.nextTestCaseKindNos(project.value(), kind, 1);
        long caseNo = ids.nextTestCaseNos(row.code(), 1);
        String caseId = TestCaseId.of(row.code(), kind, kindSeq).value();
        String refKey = TestCaseText.refKey(caseId, ref == null ? null : ref.hash());

        TestCaseRepository.Case created = new TestCaseRepository.Case(caseId, project.value(), kind, kindSeq, caseNo,
                title, purpose, preconditions, steps, expectedResult, priority,
                ref == null ? null : ref.value(), ref == null ? null : ref.hash(), refKey, framework, sourcePath, tags,
                null, TestCaseState.ACTIVE, 0L, ctx.author().value(), now, ctx.author().value(), now);
        cases.insertCases(List.of(created));

        List<String> linkedMilestoneIds = new ArrayList<>(targets.size());
        List<String> linkedMilestoneNames = new ArrayList<>(targets.size());
        for (TestMilestones.Milestone m : targets) {
            TestRunRepository.Summary summary = runs.ensureSummary(project.value(), m.id());
            milestonePin.pin(project.value(), m.id());
            cases.linkCases(List.of(new TestCaseRepository.MilestoneLink(project.value(), caseId, m.id(), false,
                    summary.publishSeq(), ctx.author().value(), now)));
            scopes.updateCaseInMilestone(project.value(), m.id(), created, true);
            standings.refreshSummary(project.value(), m.id());
            linkedMilestoneIds.add(m.id());
            linkedMilestoneNames.add(m.name());
        }

        ChangeSet changes = ChangeSet.empty()
                .with("kind", null, kind)
                .with("title", null, title)
                .with("purpose", null, purpose)
                .withIfChanged("preconditions", null, preconditions)
                .withIfChanged("steps", null, steps)
                .withIfChanged("expected_result", null, expectedResult)
                .withIfChanged("priority", null, priority == null ? null : priority.token())
                .withIfChanged("test_ref", null, ref == null ? null : ref.value())
                .withIfChanged("framework", null, framework)
                .withIfChanged("source_path", null, sourcePath)
                .withIfChanged("tags", null, tags)
                .withIfChanged("milestones", null,
                        linkedMilestoneNames.isEmpty() ? null : String.join(", ", linkedMilestoneNames));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId,
                HistoryOp.CREATE, changes).withOwner(caseId).withProject(project.value()));
        // each link is a row of its milestone, as a later link is (the milestone is its owner)
        for (TestMilestones.Milestone m : targets) {
            ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId, HistoryOp.LINK,
                    ChangeSet.empty().with("milestone", null, m.name())).withOwner(m.id()).withProject(project.value()));
        }
        return new TestCaseSaveResult(WriteStatus.COMMITTED, project.value(), caseId, kind, title,
                TestCaseState.ACTIVE.name(), 0L, linkedMilestoneIds, historyId, ctx.author().value(), ctx.login());
    }

    /** Pins the project, authorizes a caller outside the console for test writes and requires tests to be enabled. */
    private void openForTestWrites(WriteContext ctx, ProjectId project) {
        ctx.pinProject(rows, project);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        }
        milestones.requireEnabled(project.value());
    }

    private TestCaseSaveResult edit(WriteContext ctx, ProjectId project, String caseId, TestCaseSaveCommand c) {
        openForTestWrites(ctx, project);

        TestCaseRepository.Case existing = cases.findCase(project.value(), caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        if (c.kind() != null && !c.kind().isBlank() && !Objects.equals(existing.kindCode(), c.kind().strip())) {
            throw ValidationException.invalid("kind", ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case");
        }
        if (existing.version() != c.expectedVersion()) {
            throw Rows.versionConflict("test_case", caseId, c.expectedVersion(), existing.version());
        }

        String title = c.title() == null ? existing.title() : TestCaseText.requiredTitle(c.title(), "title");
        String purpose = c.purpose() == null ? existing.purpose() : TestCaseText.requiredPurpose(c.purpose(), "purpose");
        String preconditions = c.preconditions() == null ? existing.preconditions()
                : TestCaseText.optionalMultiLine(c.preconditions(), "preconditions", TestCaseText.MAX_PRECONDITIONS);
        String steps = c.steps() == null ? existing.steps()
                : TestCaseText.optionalMultiLine(c.steps(), "steps", TestCaseText.MAX_STEPS);
        String expectedResult = c.expectedResult() == null ? existing.expectedResult()
                : TestCaseText.optionalMultiLine(c.expectedResult(), "expected_result",
                        TestCaseText.MAX_EXPECTED_RESULT);
        TestCasePriority priority = c.priority() == null ? existing.priority()
                : TestCaseText.optionalPriority(c.priority(), "priority");
        String testRef;
        String testRefHash;
        String testRefKey;
        if (c.testRef() == null) {
            testRef = existing.testRef();
            testRefHash = existing.testRefHash();
            testRefKey = existing.testRefKey();
        } else {
            TestCaseKey parsed = TestCaseText.optionalTestRef(c.testRef(), "test_ref");
            if (parsed == null) {
                testRef = null;
                testRefHash = null;
                testRefKey = TestCaseText.manualRefKey(caseId);
            } else {
                testRef = parsed.value();
                testRefHash = parsed.hash();
                testRefKey = TestCaseText.refKey(caseId, parsed.hash());
                Optional<TestCaseRepository.Case> clash = cases.findByRefHash(project.value(), testRefHash);
                if (clash.isPresent() && !Objects.equals(clash.orElseThrow().id(), caseId)) {
                    throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(testRef));
                }
            }
        }
        String framework = c.framework() == null ? existing.framework()
                : TestCaseText.optionalSingleLine(c.framework(), "framework", TestCaseText.MAX_FRAMEWORK);
        String sourcePath = c.sourcePath() == null ? existing.sourcePath()
                : TestCaseText.optionalSingleLine(c.sourcePath(), "source_path", TestCaseText.MAX_PATH);
        String tags = c.tags() == null ? existing.tags() : parseTags(c.tags());
        TestCaseState state = c.state() == null || c.state().isBlank() ? existing.state()
                : TestCaseState.parse("state", c.state());

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TestCaseRepository.Case updated = new TestCaseRepository.Case(existing.id(), existing.projectId(),
                existing.kindCode(), existing.kindSeq(), existing.caseNo(), title, purpose, preconditions, steps,
                expectedResult, priority, testRef, testRefHash, testRefKey, framework, sourcePath, tags,
                existing.priorId(), state, existing.version() + 1L, existing.createdBy(), existing.createdAt(),
                ctx.author().value(), now);

        ChangeSet changes = ChangeSet.empty()
                .withIfChanged("title", existing.title(), title)
                .withIfChanged("purpose", existing.purpose(), purpose)
                .withIfChanged("preconditions", existing.preconditions(), preconditions)
                .withIfChanged("steps", existing.steps(), steps)
                .withIfChanged("expected_result", existing.expectedResult(), expectedResult)
                .withIfChanged("priority", existing.priority() == null ? null : existing.priority().token(),
                        priority == null ? null : priority.token())
                .withIfChanged("test_ref", existing.testRef(), testRef)
                .withIfChanged("framework", existing.framework(), framework)
                .withIfChanged("source_path", existing.sourcePath(), sourcePath)
                .withIfChanged("tags", existing.tags(), tags)
                .withIfChanged("state", existing.state().name(), state.name());
        if (changes.isEmpty()) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }

        boolean retiring = existing.state() == TestCaseState.ACTIVE && state == TestCaseState.RETIRED;
        boolean reactivating = existing.state() == TestCaseState.RETIRED && state == TestCaseState.ACTIVE;
        boolean refChanged = !Objects.equals(existing.testRef(), testRef);
        boolean selectorFieldsChanged = refChanged || !Objects.equals(existing.sourcePath(), sourcePath)
                || !Objects.equals(existing.tags(), tags) || existing.state() != state;

        List<TestCaseRepository.CaseMilestone> linked = cases.caseMilestones(project.value(), caseId);
        Map<String, MilestoneRepository.Stored> msById = new LinkedHashMap<>(linked.size());
        List<TestCaseRepository.CaseMilestone> activeLinked = new ArrayList<>(linked.size());
        Map<String, TestRunRepository.Summary> summaries = new LinkedHashMap<>(linked.size());
        // Pin all linked milestones in canonical ascending id order (Tier 9)
        for (TestCaseRepository.CaseMilestone lm : linked) {
            milestoneRepo.findById(project.value(), lm.milestoneId()).ifPresent(ms -> {
                msById.put(lm.milestoneId(), ms);
                if (ms.status().acceptsWork()) {
                    activeLinked.add(lm);
                }
            });
            summaries.put(lm.milestoneId(), runs.ensureSummary(project.value(), lm.milestoneId()));
            milestonePin.pin(project.value(), lm.milestoneId());
        }

        // Anti-Gaming hard refuse for non-console channels (Channel.AUTHOR / CI)
        if (!ctx.session().console() && (retiring || selectorFieldsChanged)) {
            enforceAntiGaming(project.value(), existing, updated, linked, msById, retiring, refChanged);
        }

        if (!cases.updateCase(updated, c.expectedVersion())) {
            long current = cases.findCase(project.value(), caseId).map(TestCaseRepository.Case::version).orElse(-1L);
            throw Rows.versionConflict("test_case", caseId, c.expectedVersion(), current);
        }

        if (retiring) {
            for (TestCaseRepository.CaseMilestone lm : activeLinked) {
                waivers.expireStandingOfCase(project.value(), lm.milestoneId(), caseId, ctx.author().value(), now,
                        "test case retired");
                scopes.removeCaseFromMilestone(project.value(), lm.milestoneId(), caseId);
            }
        } else {
            // a case that comes back into the count or runs another automated test counts only results published from now on;
            // a new source_path or new tags name the same test, so its results and waivers stay (docs/mcp.md, test gates)
            if (reactivating || refChanged) {
                String expireReason = reactivating ? "test case reactivated" : "test_ref changed";
                for (TestCaseRepository.CaseMilestone lm : activeLinked) {
                    long seq = summaries.get(lm.milestoneId()).publishSeq();
                    cases.updateMilestoneLink(project.value(), caseId, lm.milestoneId(), lm.disabled(), seq,
                            ctx.author().value(), now);
                    runs.deleteCaseState(project.value(), lm.milestoneId(), caseId);
                    waivers.expireStandingOfCase(project.value(), lm.milestoneId(), caseId, ctx.author().value(), now,
                            expireReason);
                }
            }
            if (selectorFieldsChanged) {
                for (TestCaseRepository.CaseMilestone lm : activeLinked) {
                    scopes.updateCaseInMilestone(project.value(), lm.milestoneId(), updated, !lm.disabled());
                }
            }
        }
        if (existing.state() != state || refChanged) {
            for (TestCaseRepository.CaseMilestone lm : activeLinked) {
                standings.refreshSummary(project.value(), lm.milestoneId());
            }
        }

        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId,
                HistoryOp.EDIT, changes).withOwner(caseId).withProject(project.value()));
        List<String> milestoneIds = linked.stream().map(TestCaseRepository.CaseMilestone::milestoneId).toList();
        return new TestCaseSaveResult(WriteStatus.COMMITTED, project.value(), caseId, updated.kindCode(), title,
                state.name(), updated.version(), milestoneIds, historyId, ctx.author().value(), ctx.login());
    }

    private void enforceAntiGaming(String project, TestCaseRepository.Case existing, TestCaseRepository.Case updated,
            List<TestCaseRepository.CaseMilestone> linked, Map<String, MilestoneRepository.Stored> msById,
            boolean retiring, boolean refChanged) {
        if (linked.isEmpty()) {
            return;
        }
        for (TestCaseRepository.CaseMilestone lm : linked) {
            if (lm.disabled()) {
                continue;
            }
            MilestoneRepository.Stored ms = msById.get(lm.milestoneId());
            if (ms != null && !ms.status().acceptsWork()) {
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                        List.of(ms.name(), ms.status().name()));
            }
        }
        if (existing.state() == TestCaseState.RETIRED) {
            return;
        }
        boolean gateOn = attributes.of(project).testGate();
        String scopeField = retiring ? "state"
                : refChanged ? "test_ref"
                : !Objects.equals(existing.sourcePath(), updated.sourcePath()) ? "source_path" : "tags";
        for (TestCaseRepository.CaseMilestone lm : linked) {
            if (lm.disabled()) {
                continue;
            }
            MilestoneRepository.Stored ms = msById.get(lm.milestoneId());
            if (ms == null) {
                continue;
            }
            Map<String, TestStanding> cur = standings.ofScope(project, lm.milestoneId(), List.of(existing.id()), null);
            TestStanding standing = cur.getOrDefault(existing.id(), TestStanding.NOT_RUN);
            if ((retiring || refChanged) && gateOn && !standing.satisfied()) {
                throw ValidationException.invalid(retiring ? "state" : "test_ref",
                        ValidationReason.TEST_CASE_UNMET_PROTECTED, existing.id(), ms.name());
            }
            TestScopes.ScopeReduction reduction = scopes.checkSingleCaseReduction(project, lm.milestoneId(), updated,
                    updated.state() == TestCaseState.ACTIVE, standing);
            if (reduction.blocks()) {
                throw ValidationException.invalid(scopeField,
                        ValidationReason.TEST_SCOPE_REDUCED, Integer.toString(reduction.unmetLost()),
                        Integer.toString(reduction.beforeSize()), Integer.toString(reduction.afterSize()));
            }
        }
    }

    private String requireActiveKind(String raw) {
        String code = TestCaseText.requiredKindCode(raw, "kind");
        CodeCatalog catalog = codes.catalog(CodeGroup.TEST_CASE_KIND);
        catalog.check("kind", CodeValue.of(code), null);
        return code;
    }

    private static String parseTags(List<String> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        TreeSet<String> tags = new TreeSet<>();
        for (int i = 0; i < input.size(); i++) {
            String raw = input.get(i);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String tag = TestCaseKey.check(raw, "tags[" + i + "]");
            if (tag.indexOf(',') >= 0) {
                throw ValidationException.invalid("tags[" + i + "]", ValidationReason.MUST_MATCH, "[^,]+");
            }
            tags.add(tag);
        }
        if (tags.isEmpty()) {
            return null;
        }
        String joined = String.join(",", tags);
        if (joined.length() > TestCaseText.MAX_TAGS) {
            throw ValidationException.invalid("tags", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(TestCaseText.MAX_TAGS));
        }
        return joined;
    }
}
