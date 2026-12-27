// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestTagRepository;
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
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.VisibleText;

/**
 * Creates or updates a single project-owned test case ({@code ledger_test_case_save},
 * {@code ledger_batch(op="test_case_save")}, and owner console edits). Enforces required QA fields
 * ({@code title}, {@code purpose}), active {@code TEST_CASE_KIND} codes, immutable {@code kind} on edit, optimistic
 * locking ({@code expected_version}), and incremental scope updates; a case that an edit takes out of
 * open work or a milestone before it is met is recorded for the reviewer.
 */
@Component
public class TestCaseSaveOperation extends WriteOperation<TestCaseSaveCommand, TestCaseSaveResult> {

    private final IdAllocator ids;
    private final CommonCodeRepository codes;
    private final TestMilestones milestones;
    private final TestCaseRepository cases;
    private final TestCaseSpecs specs;
    private final TestTags testTags;
    private final CaseMilestones caseMilestones;

    TestCaseSaveOperation(WriteTools tools, IdAllocator ids, CommonCodeRepository codes, TestMilestones milestones,
            TestCaseRepository cases, TestCaseSpecs specs, TestTags testTags, CaseMilestones caseMilestones) {
        super(tools, ReceiptOperation.TEST_CASE_SAVE, TestCaseSaveResult.class);
        this.ids = ids;
        this.codes = codes;
        this.milestones = milestones;
        this.cases = cases;
        this.specs = specs;
        this.testTags = testTags;
        this.caseMilestones = caseMilestones;
    }

    @Override
    protected Resolution resolve(TestCaseSaveCommand c) {
        return Resolution.of(targets(ProjectId.of(c.projectId()), c).toArray(Target[]::new));
    }

    /** What the caller must hold: the test cases of the project, and its specifications when the case is linked to some. */
    static List<Target> targets(ProjectId project, TestCaseSaveCommand c) {
        Target cases = new Target(project, Scope.TEST_SYNC);
        return c.specIds() == null || c.specIds().isEmpty() ? List.of(cases)
                : List.of(cases, new Target(project, Scope.SPEC_UPDATE));
    }

    @Override
    protected Prepared<TestCaseSaveResult> prepare(TestCaseSaveCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        String id = VisibleText.text("id", c.id(), false, true);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", project.value())
                .text("id", id)
                .text("expected_version", TestCaseSaveCommand.digestVersion(id, c.expectedVersion()))
                .text("kind", c.kind())
                .text("title", c.title())
                .text("summary", c.summary())
                .text("purpose", c.purpose())
                .text("preconditions", c.preconditions())
                .text("inputs", c.inputs())
                .text("steps", c.steps())
                .text("expected_result", c.expectedResult())
                .text("postconditions", c.postconditions())
                .text("environment", c.environment())
                .text("priority", c.priority())
                .text("tags", TestSyncOperation.encodeList(c.tags()))
                .text("state", c.state())
                .text("milestone_ids", TestSyncOperation.encodeList(c.milestoneIds()))
                .text("milestones", TestSyncOperation.encodeList(c.milestones()))
                .text("spec_ids", TestSyncOperation.encodeList(c.specIds()))
                .text("reason", c.reason());
        if (id == null) {
            return new Prepared<>(payload, ctx -> create(ctx, project, c));
        }
        String caseId = TestCaseId.of(id).value();
        if (c.expectedVersion() == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        if (c.expectedVersion() < 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.MUST_NOT_BE_NEGATIVE);
        }
        if (c.milestoneIds() != null && !c.milestoneIds().isEmpty()) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        if (c.milestones() != null && !c.milestones().isEmpty()) {
            throw ValidationException.invalid("milestones", ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        if (c.specIds() != null && !c.specIds().isEmpty()) {
            throw ValidationException.invalid("spec_ids", ValidationReason.EXISTS_ONLY_FOR, "create");
        }
        return new Prepared<>(payload, ctx -> edit(ctx, project, caseId, c));
    }

    private TestCaseSaveResult create(WriteContext ctx, ProjectId project, TestCaseSaveCommand c) {
        if (c.expectedVersion() != null && c.expectedVersion() != 0) {
            throw ValidationException.invalid("expected_version", ValidationReason.EXISTS_ONLY_FOR, "edit");
        }
        if (!VisibleText.isBlank("state", c.state())) {
            throw ValidationException.invalid("state", ValidationReason.EXISTS_ONLY_FOR, "edit");
        }
        String kind = requireActiveKind(c.kind());
        String title = TestCaseText.requiredTitle(c.title(), "title");
        String summary = TestCaseText.optionalSingleLine(c.summary(), "summary", TestCaseText.MAX_SUMMARY);
        String purpose = TestCaseText.requiredPurpose(c.purpose(), "purpose");
        String preconditions = TestCaseText.optionalMultiLine(c.preconditions(), "preconditions",
                TestCaseText.MAX_PRECONDITIONS);
        String inputs = TestCaseText.optionalMultiLine(c.inputs(), "inputs", TestCaseText.MAX_INPUTS);
        String steps = TestCaseText.optionalMultiLine(c.steps(), "steps", TestCaseText.MAX_STEPS);
        String expectedResult = TestCaseText.optionalMultiLine(c.expectedResult(), "expected_result",
                TestCaseText.MAX_EXPECTED_RESULT);
        String postconditions = TestCaseText.optionalMultiLine(c.postconditions(), "postconditions",
                TestCaseText.MAX_POSTCONDITIONS);
        String environment = TestCaseText.optionalMultiLine(c.environment(), "environment", TestCaseText.MAX_ENVIRONMENT);
        TestCasePriority priority = TestCaseText.optionalPriority(c.priority(), "priority");
        Set<String> tagCodes = Objects.requireNonNullElse(TestCaseText.tagCodes("tags", c.tags()), Set.of());
        int msTotal = (c.milestoneIds() == null ? 0 : c.milestoneIds().size())
                + (c.milestones() == null ? 0 : c.milestones().size());
        if (msTotal > TestCaseSaveCommand.MAX_MILESTONES) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestCaseSaveCommand.MAX_MILESTONES));
        }

        List<SpecId> specIds = TestCaseSpecs.ids(c.specIds());

        ctx.pinProject(rows(), project);
        Project row = rows().project(project);
        specs.pin(ctx, project, specIds);
        openForTestWrites(ctx, project, c);
        List<TestTagRepository.Tag> tags = testTags.forCase(project.value(), tagCodes, List.of());
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), null, null,
                c.milestoneIds(), c.milestones());

        Instant now = now();
        long kindSeq = ids.nextTestCaseKindNos(project.value(), kind, 1);
        long caseNo = ids.nextTestCaseNos(row.code(), 1);
        String caseId = TestCaseId.of(row.code(), kind, kindSeq).value();
        TestCaseRepository.Case created = new TestCaseRepository.Case(caseId, project.value(), kind, kindSeq, caseNo,
                title, summary, purpose, preconditions, inputs, steps, expectedResult, postconditions, environment, priority,
                null, null, TestCaseText.manualRefKey(caseId), null, null, null,
                TestCaseState.ACTIVE, 0L, ctx.author().value(), now, ctx.author().value(), now);
        cases.insertCases(List.of(created));
        testTags.change(project.value(), caseId, List.of(), tags);

        List<String> linkedMilestoneIds = new ArrayList<>(targets.size());
        List<String> linkedMilestoneNames = new ArrayList<>(targets.size());
        for (TestMilestones.Milestone m : targets) {
            caseMilestones.link(caseMilestones.hold(project.value(), m.id()), created, tagCodes, ctx.author().value(), now);
            linkedMilestoneIds.add(m.id());
            linkedMilestoneNames.add(m.name());
        }

        ChangeSet changes = ChangeSet.empty()
                .with("kind", null, kind)
                .with("title", null, title)
                .withIfChanged("summary", null, summary)
                .with("purpose", null, purpose)
                .withIfChanged("preconditions", null, preconditions)
                .withIfChanged("inputs", null, inputs)
                .withIfChanged("steps", null, steps)
                .withIfChanged("expected_result", null, expectedResult)
                .withIfChanged("postconditions", null, postconditions)
                .withIfChanged("environment", null, environment)
                .withIfChanged("priority", null, priority == null ? null : priority.token())
                .withIfChanged("tags", null, TestTags.names(tags))
                .withIfChanged("milestones", null,
                        linkedMilestoneNames.isEmpty() ? null : String.join(", ", linkedMilestoneNames));
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId,
                HistoryOp.CREATE, changes).withOwner(caseId).withProject(project.value()));
        // each link is a row of its milestone, as a later link is (the milestone is its owner)
        for (TestMilestones.Milestone m : targets) {
            append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId, HistoryOp.LINK,
                    ChangeSet.empty().with("milestone", null, m.name())).withOwner(m.id()).withProject(project.value())
                    .ofMilestone(m.id()).linking(project.value(), HistoryEntity.TEST_CASE, caseId, m.id()));
        }
        for (SpecId spec : specIds) {
            specs.link(ctx, project, caseId, spec, now, null);
        }
        return new TestCaseSaveResult(WriteStatus.COMMITTED, project.value(), caseId, kind, title,
                TestCaseState.ACTIVE.name(), 0L, linkedMilestoneIds, historyId, ctx.author().value(), ctx.login());
    }

    /** Authorizes a caller outside the console for the save and requires tests to be enabled; the project is pinned already. */
    private void openForTestWrites(WriteContext ctx, ProjectId project, TestCaseSaveCommand c) {
        if (!ctx.session().console()) {
            authorize(ctx, targets(project, c));
        }
        milestones.requireEnabled(project.value());
    }

    private TestCaseSaveResult edit(WriteContext ctx, ProjectId project, String caseId, TestCaseSaveCommand c) {
        ctx.pinProject(rows(), project);
        openForTestWrites(ctx, project, c);

        TestCaseRepository.Case existing = cases.findCase(project.value(), caseId)
                .orElseThrow(() -> Rows.notFound("test_case", caseId));
        long expectedVersion = Objects.requireNonNull(c.expectedVersion());
        if (!VisibleText.isBlank("kind", c.kind())
                && !Objects.equals(existing.kindCode(), TestCaseText.requiredKindCode(c.kind(), "kind"))) {
            throw ValidationException.invalid("kind", ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case");
        }
        if (existing.version() != expectedVersion) {
            throw Rows.versionConflict("test_case", caseId, expectedVersion, existing.version());
        }

        String title = c.title() == null ? existing.title() : TestCaseText.requiredTitle(c.title(), "title");
        String summary = c.summary() == null ? existing.summary()
                : TestCaseText.optionalSingleLine(c.summary(), "summary", TestCaseText.MAX_SUMMARY);
        String purpose = c.purpose() == null ? existing.purpose() : TestCaseText.requiredPurpose(c.purpose(), "purpose");
        String preconditions = edited(existing.preconditions(), c.preconditions(), "preconditions",
                TestCaseText.MAX_PRECONDITIONS);
        String inputs = edited(existing.inputs(), c.inputs(), "inputs", TestCaseText.MAX_INPUTS);
        String steps = edited(existing.steps(), c.steps(), "steps", TestCaseText.MAX_STEPS);
        String expectedResult = edited(existing.expectedResult(), c.expectedResult(), "expected_result",
                TestCaseText.MAX_EXPECTED_RESULT);
        String postconditions = edited(existing.postconditions(), c.postconditions(), "postconditions",
                TestCaseText.MAX_POSTCONDITIONS);
        String environment = edited(existing.environment(), c.environment(), "environment",
                TestCaseText.MAX_ENVIRONMENT);
        TestCasePriority priority = c.priority() == null ? existing.priority()
                : TestCaseText.optionalPriority(c.priority(), "priority");
        Set<String> tagCodes = TestCaseText.tagCodes("tags", c.tags());
        List<TestTagRepository.Tag> tagsBefore = testTags.tagsOf(project.value(), caseId);
        List<TestTagRepository.Tag> tags = tagCodes == null ? tagsBefore
                : testTags.forCase(project.value(), tagCodes, tagsBefore);
        boolean tagsChanged = !Objects.equals(TestTags.codes(tagsBefore), TestTags.codes(tags));
        TestCaseState state = VisibleText.isBlank("state", c.state()) ? existing.state()
                : TestCaseState.parse("state", c.state());

        Instant now = now();
        TestCaseRepository.Case updated = new TestCaseRepository.Case(existing.id(), existing.projectId(),
                existing.kindCode(), existing.kindSeq(), existing.caseNo(), title, summary, purpose, preconditions, inputs, steps,
                expectedResult, postconditions, environment, priority, existing.testRef(), existing.testRefHash(),
                existing.testRefKey(), existing.framework(), existing.sourcePath(),
                existing.priorId(), state, existing.version() + 1L, existing.createdBy(), existing.createdAt(),
                ctx.author().value(), now);

        ChangeSet changes = ChangeSet.empty()
                .withIfChanged("title", existing.title(), title)
                .withIfChanged("summary", existing.summary(), summary)
                .withIfChanged("purpose", existing.purpose(), purpose)
                .withIfChanged("preconditions", existing.preconditions(), preconditions)
                .withIfChanged("inputs", existing.inputs(), inputs)
                .withIfChanged("steps", existing.steps(), steps)
                .withIfChanged("expected_result", existing.expectedResult(), expectedResult)
                .withIfChanged("postconditions", existing.postconditions(), postconditions)
                .withIfChanged("environment", existing.environment(), environment)
                .withIfChanged("priority", existing.priority() == null ? null : existing.priority().token(),
                        priority == null ? null : priority.token())
                .withIfChanged("tags", TestTags.names(tagsBefore), TestTags.names(tags))
                .withIfChanged("state", existing.state().name(), state.name());
        if (changes.isEmpty()) {
            throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
        }

        boolean stateChanges = existing.state() != state;
        boolean selectorFieldsChanged = tagsChanged || stateChanges;
        CaseMilestones.Before before = caseMilestones.beforeEdit(existing, stateChanges, selectorFieldsChanged);

        if (!ctx.session().console() && selectorFieldsChanged) {
            milestones.requireAccepting(project.value(), TestMilestones.recordsTouched(before.linked(),
                    stateChanges && state == TestCaseState.ACTIVE));
        }

        if (!cases.updateCase(updated, expectedVersion)) {
            long current = cases.findCase(project.value(), caseId).map(TestCaseRepository.Case::version).orElse(-1L);
            throw Rows.versionConflict("test_case", caseId, expectedVersion, current);
        }
        testTags.change(project.value(), caseId, tagsBefore, tags);

        caseMilestones.afterEdit(before, updated, TestTags.codes(tags), selectorFieldsChanged, ctx.author().value(), now);

        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, caseId,
                HistoryOp.EDIT, changes).withOwner(caseId).withProject(project.value()));
        before.owed().forEach(owed -> caseMilestones.recordDropped(ctx, owed, historyId));
        List<String> milestoneIds = before.linked().stream().map(TestCaseRepository.CaseMilestone::milestoneId).toList();
        return new TestCaseSaveResult(WriteStatus.COMMITTED, project.value(), caseId, updated.kindCode(), title,
                state.name(), updated.version(), milestoneIds, historyId, ctx.author().value(), ctx.login());
    }

    /** The text of an optional field after an edit: as it is when the edit does not give it, cleared when it gives a blank one. */
    private static @Nullable String edited(@Nullable String existing, @Nullable String given, String field, int max) {
        return given == null ? existing : TestCaseText.optionalMultiLine(given, field, max);
    }

    private String requireActiveKind(@Nullable String raw) {
        String code = TestCaseText.requiredKindCode(raw, "kind");
        CodeCatalog catalog = codes.catalog(CodeGroup.TEST_CASE_KIND);
        catalog.check("kind", CodeValue.of(code), null);
        return code;
    }
}
