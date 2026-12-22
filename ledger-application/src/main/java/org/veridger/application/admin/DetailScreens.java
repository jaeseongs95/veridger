// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.DetailService.ChangeSummary;
import org.veridger.application.read.DetailService.DeliverableView;
import org.veridger.application.read.DetailService.MilestoneRef;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.application.workrule.WorkRuleModels.RuleCheckStatus;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The detail screens of the console: the page of one issue, specification, task or milestone criterion with the panel that moves
 * it to another state, the change of that state, and the attaching of an issue, specification or task to a milestone.
 * A refusal shows the page again with the reason and, for a change of the state, the form as it was sent.
 */
@Service
@Transactional
public class DetailScreens {

    /** What the owner sent to change a state; kept so that a refusal shows the page again with the choice and the reason. */
    public record StatusForm(HistoryEntity entity, String id, @Nullable Long version, @Nullable String to,
            @Nullable String reason, @Nullable String operationKey, @Nullable String verificationWaivedReason,
            @Nullable String testsWaivedReason) {

        public StatusForm(HistoryEntity entity, String id, @Nullable Long version, @Nullable String to,
                @Nullable String reason, @Nullable String operationKey) {
            this(entity, id, version, to, reason, operationKey, null, null);
        }

        public StatusForm(HistoryEntity entity, String id, @Nullable Long version, @Nullable String to,
                @Nullable String reason, @Nullable String operationKey, @Nullable String verificationWaivedReason) {
            this(entity, id, version, to, reason, operationKey, verificationWaivedReason, null);
        }
    }

    /** One scope selector shown on the tests card of an issue or task. */
    public record ScopeSelectorView(int selectorNo, String mode, String kind, String pattern) {
    }

    /** One unmet case shown in the preview list of the tests card. */
    public record UnmetScopeCaseView(String caseId, String title, @Nullable String testRef, String standing) {
    }

    /** One recorded test gate completion waiver shown on the tests card. */
    public record TestCompletionWaiverView(long historyId, String toState, int members, int unmet,
            String reason, String waivedBy, Instant waivedAt) {
    }

    /** Test scope, standings tally, and completion waivers rendered in the detail page tests-card. */
    public record TestsCardView(boolean enabled, boolean supported, boolean gateEnabled, boolean hasScope,
            String projectId, @Nullable String milestoneId, @Nullable String milestoneName, int members, int met,
            int waived, int unmet, boolean blocks, List<ScopeSelectorView> selectors,
            List<UnmetScopeCaseView> unmetPreview, boolean hasMoreUnmet,
            List<TestCompletionWaiverView> completionWaivers) {
    }

    /** How many verification records of a record the card of its page shows: the latest and three before it. */
    private static final int VERIFICATIONS_SHOWN = 4;
    private static final int TESTS_UNMET_PREVIEW = 5;

    private final DetailService details;
    private final MilestoneService milestones;
    private final ItemStatusService transitions;
    private final PageSessions pageSessions;
    private final AttachmentPanels attachmentPanels;
    private final VerificationReadService verifications;
    private final ProjectAttributeService attributes;
    private final TestScopeRepository testScopes;
    private final TestCaseRepository testCases;
    private final TestStandings testStandings;
    private final TestCompletionWaiverRepository testCompletionWaivers;
    private final TestGate testGate;
    private final MilestoneRepository milestoneRepo;

    public DetailScreens(DetailService details, MilestoneService milestones, ItemStatusService transitions,
            PageSessions pageSessions, AttachmentPanels attachmentPanels, VerificationReadService verifications,
            ProjectAttributeService attributes, TestScopeRepository testScopes, TestCaseRepository testCases,
            TestStandings testStandings, TestCompletionWaiverRepository testCompletionWaivers, TestGate testGate,
            MilestoneRepository milestoneRepo) {
        this.details = details;
        this.milestones = milestones;
        this.transitions = transitions;
        this.pageSessions = pageSessions;
        this.attachmentPanels = attachmentPanels;
        this.verifications = verifications;
        this.attributes = attributes;
        this.testScopes = testScopes;
        this.testCases = testCases;
        this.testStandings = testStandings;
        this.testCompletionWaivers = testCompletionWaivers;
        this.testGate = testGate;
        this.milestoneRepo = milestoneRepo;
    }

    @Transactional(readOnly = true)
    public PageModel issue(String id) {
        return withStatusPanel(issueModel(id), HistoryEntity.ISSUE, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel spec(String id) {
        return withStatusPanel(specModel(id), HistoryEntity.SPEC, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel task(String id) {
        return withStatusPanel(taskModel(id), HistoryEntity.TASK, id, null);
    }

    @Transactional(readOnly = true)
    public PageModel criterion(String id) {
        return withStatusPanel(criterionModel(id), HistoryEntity.CRITERION, id, null);
    }

    /** Attaches the issue to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the issue page. */
    public void changeIssueMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(issueModel(id), HistoryEntity.ISSUE, id, null));
        milestones.changeItemMilestone(HistoryEntity.ISSUE, id, name, !remove);
    }

    /** Attaches the spec to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the spec page. */
    public void changeSpecMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(specModel(id), HistoryEntity.SPEC, id, null));
        milestones.changeItemMilestone(HistoryEntity.SPEC, id, name, !remove);
    }

    /** Attaches the task to the milestone of the name, or detaches it ({@code remove}); {@code failure} gets the task page. */
    public void changeTaskMilestone(String id, String name, boolean remove, FailurePage<PageModel> failure) {
        failure.show(() -> withStatusPanel(taskModel(id), HistoryEntity.TASK, id, null));
        milestones.changeItemMilestone(HistoryEntity.TASK, id, name, !remove);
    }

    /** Moves the issue to another state as the owner; returns any unchecked CHECK-mode rules for non-blocking warning. */
    public List<MissingRule> changeIssueStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::issueModel);
    }

    /** Moves the specification to another state as the owner. */
    public void changeSpecStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::specModel);
    }

    /** Moves the task to another state as the owner; returns any unchecked CHECK-mode rules for non-blocking warning. */
    public List<MissingRule> changeTaskStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        return change(owner, form, failure, this::taskModel);
    }

    /** Moves the release gate (milestone criterion) to another state as the owner. */
    public void changeCriterionStatus(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure) {
        change(owner, form, failure, this::criterionModel);
    }

    private List<MissingRule> change(OwnerIdentity owner, StatusForm form, FailurePage<PageModel> failure,
            Function<String, PageModel> page) {
        failure.show(() -> withStatusPanel(page.apply(form.id()), form.entity(), form.id(), form));
        return transitions.changeWithRuleWarning(owner, FormOperationKey.required(form.operationKey()),
                form.entity().token(), form.id(), form.version(), form.to(), form.reason(),
                form.verificationWaivedReason(), form.testsWaivedReason());
    }

    /**
     * The page with the panel that changes the state of the record: its choices, a fresh operation key for the form, and (after a
     * refusal) the form as it was sent.
     */
    private PageModel withStatusPanel(PageModel page, HistoryEntity entity, String id, @Nullable StatusForm refused) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        ItemStatusService.Choices choices = statusChoices(page, entity, id);
        String completion = entity == HistoryEntity.ISSUE
                ? IssueStatus.RESOLVED.name()
                : TaskState.COMPLETED.name();
        if (page.attributes().get("verification") instanceof VerificationReadService.ForTarget state) {
            boolean blocks = state.enforced() && state.required() && !state.isPassed();
            choices = choices.withVerification(completion, blocks ? state.status() : null);
        }
        if (page.attributes().get("testsCard") instanceof TestsCardView tc && tc.blocks()) {
            choices = choices.withTests(completion, true, tc.unmet(), tc.members(), tc.milestoneId());
        }
        model.put("statusChoices", choices);
        if (entity == HistoryEntity.ISSUE || entity == HistoryEntity.TASK) {
            RuleCheckStatus ruleStatus = transitions.rulesCheckStatus(entity.token(), id);
            if (ruleStatus.hasMissing()) {
                model.put("ruleCheckWarning", ruleStatus);
                model.put("ruleCheckCompletion", completion);
            }
        }
        model.put("statusOperationKey", refused == null ? FormOperationKey.fresh()
                : FormOperationKey.forForm(refused.operationKey()));
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
        return new PageModel(model, page.sessions());
    }

    private ItemStatusService.Choices statusChoices(PageModel page, HistoryEntity entity, String id) {
        Object attr = page.attributes().get(entity.token());
        return switch (attr) {
            case DetailService.IssueDetail d -> transitions.choices(HistoryEntity.ISSUE.token(), d.id(), d.status(),
                    d.version(), !d.deliverables().isEmpty());
            case DetailService.SpecDetail d -> transitions.choices(HistoryEntity.SPEC.token(), d.id(), d.status(),
                    d.version(), false);
            case DetailService.TaskDetail d -> transitions.choices(HistoryEntity.TASK.token(), d.id(), d.state(),
                    d.version(), false);
            case DetailService.CriterionDetail d -> transitions.choices(HistoryEntity.CRITERION.token(), d.id(),
                    d.state(), d.version(), false);
            case null, default -> transitions.choices(entity.token(), id);
        };
    }

    private PageModel issueModel(String id) {
        var issue = details.issue(id);
        TestsCardView testsCard = testsCard(HistoryEntity.ISSUE, issue.id(), issue.projectId());
        var sessions = pageSessions.of(Stream.of(Stream.of(issue.ownerActorId(), issue.createdBy()),
                issue.deliverables().stream().map(DeliverableView::by),
                issue.cases().stream().map(DetailService.CaseView::by),
                issue.recentChanges().stream().map(ChangeSummary::author),
                waiverAuthors(testsCard)).flatMap(authors -> authors));
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("issue", issue);
        model.put("verification", verifications.forTarget(HistoryEntity.ISSUE, issue.id(), issue.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, issue.projectId(), MilestoneRef.names(issue.milestones()));
        model.put("attachedFiles", attachedFiles(Stream.concat(
                issue.deliverables().stream().map(DeliverableView::attachmentId),
                issue.cases().stream().map(DetailService.CaseView::attachmentId))));
        return new PageModel(model, sessions);
    }

    private PageModel specModel(String id) {
        var spec = details.spec(id);
        TestsCardView testsCard = testsCard(HistoryEntity.SPEC, spec.id(), spec.projectId());
        var sessions = pageSessions.of(Stream.of(Stream.of(spec.ownerActorId(), spec.createdBy(), spec.completedBy()),
                spec.deliverables().stream().map(DeliverableView::by),
                spec.recentChanges().stream().map(ChangeSummary::author)).flatMap(authors -> authors));
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("spec", spec);
        model.put("verification", verifications.forTarget(HistoryEntity.SPEC, spec.id(), spec.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, spec.projectId(), MilestoneRef.names(spec.milestones()));
        model.put("attachedFiles", attachedFiles(spec.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
    }

    private PageModel taskModel(String id) {
        var task = details.task(id);
        TestsCardView testsCard = testsCard(HistoryEntity.TASK, task.id(), task.projectId());
        List<ChangeSummary> recentChanges = details.recentChanges(HistoryEntity.TASK, task.id());
        var sessions = pageSessions.of(Stream.of(Stream.of(task.ownerActorId(), task.createdBy(), task.completedBy()),
                task.deliverables().stream().map(DeliverableView::by),
                recentChanges.stream().map(ChangeSummary::author),
                waiverAuthors(testsCard)).flatMap(authors -> authors));
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("task", task);
        model.put("recentChanges", recentChanges);
        model.put("verification", verifications.forTarget(HistoryEntity.TASK, task.id(), task.projectId(),
                VERIFICATIONS_SHOWN));
        model.put("testsCard", testsCard);
        putMilestones(model, task.projectId(), MilestoneRef.names(task.milestones()));
        model.put("attachedFiles", attachedFiles(task.deliverables().stream().map(DeliverableView::attachmentId)));
        return new PageModel(model, sessions);
    }

    private static Stream<String> waiverAuthors(@Nullable TestsCardView card) {
        return card == null ? Stream.empty() : card.completionWaivers().stream().map(TestCompletionWaiverView::waivedBy);
    }

    private @Nullable TestsCardView testsCard(HistoryEntity entity, String id, String projectId) {
        ProjectAttributes attrs = attributes.of(projectId);
        if (!attrs.testsEnabled()) {
            return null;
        }
        if (entity == HistoryEntity.SPEC) {
            return new TestsCardView(true, false, attrs.testGate(), false, projectId, null, null, 0, 0, 0, 0,
                    false, List.of(), List.of(), false, List.of());
        }
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.name(), id);
        List<TestScopeRepository.Selector> selectors = testScopes.selectors(owner);
        List<TestCompletionWaiverView> completionWaivers = testCompletionWaivers
                .ofTarget(DeliverableTarget.of(entity), id).stream()
                .map(w -> new TestCompletionWaiverView(w.historyId(), w.toState(), w.members(),
                        w.unmet(), w.reason(), w.waivedBy(), w.waivedAt()))
                .toList();
        if (selectors.isEmpty()) {
            return new TestsCardView(true, true, attrs.testGate(), false, projectId, null, null, 0, 0, 0, 0,
                    attrs.testGate(), List.of(), List.of(), false, completionWaivers);
        }
        List<ScopeSelectorView> selectorViews = selectors.stream()
                .map(s -> new ScopeSelectorView(s.selectorNo(), s.mode().name(), s.kind().name(), s.pattern())).toList();
        String milestoneId = selectors.getFirst().milestoneId();
        String milestoneName = milestoneRepo.findById(projectId, milestoneId)
                .map(MilestoneRepository.Stored::name).orElse(milestoneId);
        Set<String> members = testScopes.members(owner);
        if (members.isEmpty()) {
            return new TestsCardView(true, true, attrs.testGate(), true, projectId, milestoneId, milestoneName,
                    0, 0, 0, 0, attrs.testGate(), selectorViews, List.of(), false, completionWaivers);
        }
        Optional<Instant> returned = testGate.returnedAt(entity, id);
        Map<String, TestStanding> scoped = testStandings.ofScope(projectId, milestoneId, members,
                returned.isPresent() ? returned.orElseThrow() : null);
        TestTally tally = TestTally.of(scoped.values());
        List<Map.Entry<String, TestStanding>> unmetEntries = new ArrayList<>();
        boolean hasMore = false;
        for (Map.Entry<String, TestStanding> entry : scoped.entrySet()) {
            if (!entry.getValue().satisfied()) {
                if (unmetEntries.size() < TESTS_UNMET_PREVIEW) {
                    unmetEntries.add(entry);
                } else {
                    hasMore = true;
                    break;
                }
            }
        }
        Map<String, TestCaseRepository.Case> cases = unmetEntries.isEmpty() ? Map.of()
                : testCases.cases(unmetEntries.stream().map(Map.Entry::getKey).toList());
        List<UnmetScopeCaseView> preview = unmetEntries.stream().map(e -> {
            TestCaseRepository.Case found = cases.get(e.getKey());
            return new UnmetScopeCaseView(e.getKey(), found == null ? e.getKey() : found.title(),
                    found == null ? null : found.testRef(), e.getValue().name());
        }).toList();
        boolean blocks = attrs.testGate() && !tally.satisfied();
        return new TestsCardView(true, true, attrs.testGate(), true, projectId, milestoneId, milestoneName,
                tally.members(), tally.met(), tally.waived(), tally.unmet(), blocks, selectorViews, preview, hasMore,
                completionWaivers);
    }

    private void putMilestones(Map<String, @Nullable Object> model, String projectId, List<String> linkedNames) {
        // the linked and the selectable milestones are listed by name, whatever the order of the project
        List<MilestoneService.Milestone> all = milestones.list(projectId, true).stream()
                .sorted(Comparator.comparing(MilestoneService.Milestone::name)).toList();
        model.put("linkedMilestones", all.stream().filter(m -> linkedNames.contains(m.name())).toList());
        model.put("availableMilestones",
                all.stream().filter(m -> m.status().acceptsWork() && !linkedNames.contains(m.name())).toList());
    }

    private Map<String, List<AttachmentFile>> attachedFiles(Stream<@Nullable String> attachmentIds) {
        List<String> ids = attachmentIds.filter(Objects::nonNull).distinct().toList();
        return attachmentPanels.downloadableFilesByAttachment(ids);
    }

    private PageModel criterionModel(String id) {
        var criterion = details.criterion(id);
        var sessions = pageSessions.of(Stream.concat(Stream.of(criterion.createdBy()),
                criterion.recentChanges().stream().map(ChangeSummary::author)));
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("criterion", criterion);
        return new PageModel(model, sessions);
    }
}
