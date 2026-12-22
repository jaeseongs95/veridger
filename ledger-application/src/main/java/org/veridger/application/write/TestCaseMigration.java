// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseSpecRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseText;

/**
 * The server side of the move of a project from test names to case numbers: which number each earlier test name has, and new numbers
 * for the cases whose kind is not the one that their source states. The kind is a part of the number, so such a case gets a new
 * number and the old one is retired and kept as its earlier number.
 */
@Service
@Transactional
public class TestCaseMigration {

    static final String REASON = "Test case renumbered to the kind that its source states";

    private static final String FIELD = "cases";

    /** A case and the name that its test had in earlier releases. */
    public record MigrationCase(String caseId, String testRef) {
    }

    /** The kind that the source of a case states. */
    public record RenumberRequest(@Nullable String caseId, @Nullable String kind) {
    }

    /** A case that gets a new number, as it was and as it is from now on. */
    private record Renumbered(TestCaseRepository.Case before, TestCaseRepository.Case after) {
    }

    private final Rows rows;
    private final IdAllocator ids;
    private final CommonCodeRepository codes;
    private final TestMilestones testMilestones;
    private final MilestoneRepository milestones;
    private final TestCaseRepository cases;
    private final TestCaseSpecRepository specLinks;
    private final TestCaseSpecs specs;
    private final TestTagRepository tags;
    private final TestScopeRepository scopeRows;
    private final TestScopes scopes;
    private final TestWaiverRepository waivers;
    private final TestRunRepository runs;
    private final TestMilestonePin milestonePin;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    TestCaseMigration(Rows rows, IdAllocator ids, CommonCodeRepository codes, TestMilestones testMilestones,
            MilestoneRepository milestones, TestCaseRepository cases, TestCaseSpecRepository specLinks,
            TestCaseSpecs specs, TestTagRepository tags, TestScopeRepository scopeRows, TestScopes scopes,
            TestWaiverRepository waivers, TestRunRepository runs, TestMilestonePin milestonePin, TestStandings standings,
            HistoryWriter history, Clock clock) {
        this.rows = rows;
        this.ids = ids;
        this.codes = codes;
        this.testMilestones = testMilestones;
        this.milestones = milestones;
        this.cases = cases;
        this.specLinks = specLinks;
        this.specs = specs;
        this.tags = tags;
        this.scopeRows = scopeRows;
        this.scopes = scopes;
        this.waivers = waivers;
        this.runs = runs;
        this.milestonePin = milestonePin;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** The active cases of a project that still have the test name of an earlier release, in the order they were made. */
    @Transactional(readOnly = true)
    public List<MigrationCase> migrationCases(String projectId) {
        return withTestRef(rows.project(ProjectId.of(projectId)).id());
    }

    private List<MigrationCase> withTestRef(ProjectId project) {
        List<MigrationCase> out = new ArrayList<>();
        for (TestCaseRepository.Case c : cases.activeCasesOfProject(project.value())) {
            if (c.testRef() != null) {
                out.add(new MigrationCase(c.id(), c.testRef()));
            }
        }
        return out;
    }

    /**
     * Gives each requested case a number of the requested kind, all of them or none. The new case takes the content, the tags, the
     * test name and the specifications of the old one, and in the milestones that still accept work its link, the scopes that
     * name it and its standing waiver; a closed milestone keeps the number it was closed with. Results stay with the
     * number they were reported for, so the new case counts as not run until its next result.
     *
     * <p>A case that has the kind already, or was renumbered to it before, is left as it is, so the same request may be sent again.
     * The row of the project is held first: of two requests at the same time the second finds the cases of the first renumbered.
     *
     * @return the {@link #migrationCases} after the change
     */
    public List<MigrationCase> renumber(String projectId, List<RenumberRequest> requests, OwnerIdentity owner) {
        ProjectId project = ProjectId.of(projectId);
        rows.pinProject(project);
        testMilestones.requireEnabled(project.value());
        Map<TestCaseRepository.Case, String> wanted = wanted(project, requests);
        if (!wanted.isEmpty()) {
            WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(REASON),
                    OperationKey.parse(UUID.randomUUID().toString()));
            renumber(ctx, rows.project(project), wanted, Evidence.of(owner.value(), null));
        }
        return withTestRef(project);
    }

    /** The cases to renumber with their new kind; every request is checked before anything is written. */
    private Map<TestCaseRepository.Case, String> wanted(ProjectId project, List<RenumberRequest> requests) {
        CodeCatalog kinds = codes.catalog(CodeGroup.TEST_CASE_KIND);
        Set<String> seen = new HashSet<>();
        Map<TestCaseRepository.Case, String> out = new LinkedHashMap<>();
        for (int i = 0; i < requests.size(); i++) {
            RenumberRequest request = requests.get(i);
            String at = FIELD + "[" + i + "]";
            String kind = TestCaseText.requiredKindCode(request.kind(), at + ".kind");
            kinds.check(at + ".kind", CodeValue.of(kind), null);
            String caseId = TestCaseId.of(request.caseId()).value();
            if (!seen.add(caseId)) {
                throw ValidationException.invalid(FIELD, ValidationReason.LISTED_TWICE, caseId);
            }
            TestCaseRepository.Case current = cases.findCase(project.value(), caseId)
                    .orElseThrow(() -> Rows.notFound("test_case", caseId));
            if (Objects.equals(current.kindCode(), kind) || renumberedTo(project, caseId, kind)) {
                continue;
            }
            if (current.state() != TestCaseState.ACTIVE) {
                throw ValidationException.invalid(at + ".case_id", ValidationReason.TEST_CASES_RETIRED, caseId, "0");
            }
            out.put(current, kind);
        }
        return out;
    }

    /** Whether the case was given a new number of the kind before. */
    private boolean renumberedTo(ProjectId project, String caseId, String kind) {
        String later = cases.aliasesOf(project.value(), List.of(caseId)).get(caseId);
        return later != null
                && cases.findCase(project.value(), later).filter(c -> Objects.equals(c.kindCode(), kind)).isPresent();
    }

    private void renumber(WriteContext ctx, Project project, Map<TestCaseRepository.Case, String> wanted,
            Evidence evidence) {
        String projectId = project.id().value();
        List<String> oldIds = TestCaseRepository.ids(wanted.keySet());
        Map<String, List<TestCaseSpecRepository.Link>> specsOf = specLinks.specsOfCases(projectId, oldIds);
        specs.pin(ctx, project.id(), specsOf.values().stream().flatMap(Collection::stream)
                .map(TestCaseSpecRepository.Link::specId).distinct().sorted().map(SpecId::of).toList());
        Map<String, List<TestCaseRepository.CaseMilestone>> linksOf = cases.milestonesByCases(projectId, oldIds);
        List<TestScopeRepository.Selector> selectors = scopeRows.selectorsOfCases(projectId, oldIds);
        Map<String, MilestoneRepository.Stored> open = pinOpenMilestones(projectId, linksOf.values(), selectors);

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<Renumbered> renumbered = new ArrayList<>(wanted.size());
        // the old case gives its test name away before the new one takes it: a name belongs to one case of a project
        wanted.forEach((old, kind) -> renumbered.add(new Renumbered(old, successor(project, old, kind, now))));
        for (Renumbered r : renumbered) {
            if (!cases.updateCase(retired(r.before(), now), r.before().version())) {
                throw Rows.versionConflict("test_case", r.before().id(), r.before().version(), r.before().version() + 1);
            }
        }
        cases.insertCases(renumbered.stream().map(Renumbered::after).toList());
        Map<String, List<TestTagRepository.Tag>> tagsOf = tags.tagsOfCases(projectId, oldIds);
        tags.attach(renumbered.stream().flatMap(r -> tagsOf.getOrDefault(r.before().id(), List.of()).stream()
                .map(tag -> new TestTagRepository.CaseTag(projectId, r.after().id(), tag.code()))).toList());
        cases.insertAliases(projectId, renumbered.stream()
                .map(r -> new TestCaseRepository.Alias(r.before().id(), r.after().id())).toList(),
                AuthorId.OWNER.value(), now);

        Map<String, String> newIds = new LinkedHashMap<>();
        for (Renumbered r : renumbered) {
            newIds.put(r.before().id(), r.after().id());
            recordCase(ctx, r, evidence);
            moveMilestones(ctx, r, linksOf.getOrDefault(r.before().id(), List.of()), open, now, evidence);
            for (TestCaseSpecRepository.Link link : specsOf.getOrDefault(r.before().id(), List.of())) {
                specs.unlink(ctx, project.id(), r.before().id(), SpecId.of(link.specId()), evidence);
                specs.link(ctx, project.id(), r.after().id(), SpecId.of(link.specId()), now, evidence);
            }
        }
        selectors.stream().filter(s -> open.containsKey(s.milestoneId()))
                .forEach(s -> renameInScope(ctx, s, Objects.requireNonNull(newIds.get(s.pattern())), evidence));
        for (String milestoneId : open.keySet()) {
            scopes.refreshMilestone(projectId, milestoneId);
            standings.refreshSummary(projectId, milestoneId);
        }
    }

    /** The milestones that accept work and link or select one of the cases, pinned in the order of their id. */
    private Map<String, MilestoneRepository.Stored> pinOpenMilestones(String project,
            Collection<List<TestCaseRepository.CaseMilestone>> links, List<TestScopeRepository.Selector> selectors) {
        Set<String> touched = new HashSet<>();
        links.forEach(of -> of.forEach(link -> touched.add(link.milestoneId())));
        selectors.forEach(s -> touched.add(s.milestoneId()));
        Map<String, MilestoneRepository.Stored> open = new TreeMap<>();
        for (String id : touched) {
            milestones.findById(project, id).filter(m -> m.status().acceptsWork()).ifPresent(m -> open.put(id, m));
        }
        for (String id : open.keySet()) {
            runs.ensureSummary(project, id);
            milestonePin.pin(project, id);
        }
        return open;
    }

    /** The case under its new number: the same content and test name, made by the owner now. */
    private TestCaseRepository.Case successor(Project project, TestCaseRepository.Case old, String kind, Instant now) {
        long kindSeq = ids.nextTestCaseKindNos(project.id().value(), kind, 1);
        String id = TestCaseId.of(project.code(), kind, kindSeq).value();
        String owner = AuthorId.OWNER.value();
        return new TestCaseRepository.Case(id, old.projectId(), kind, kindSeq, ids.nextTestCaseNos(project.code(), 1),
                old.title(), old.purpose(), old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), old.testRef(), old.testRefHash(),
                old.testRef() == null ? TestCaseText.manualRefKey(id) : old.testRefKey(), old.framework(),
                old.sourcePath(), null, TestCaseState.ACTIVE, 0L, owner, now, owner, now);
    }

    /** The old case retired and without its test name. */
    private static TestCaseRepository.Case retired(TestCaseRepository.Case old, Instant now) {
        return new TestCaseRepository.Case(old.id(), old.projectId(), old.kindCode(), old.kindSeq(), old.caseNo(),
                old.title(), old.purpose(), old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), null, null, TestCaseText.manualRefKey(old.id()),
                null, null, old.priorId(), TestCaseState.RETIRED, old.version() + 1L, old.createdBy(),
                old.createdAt(), AuthorId.OWNER.value(), now);
    }

    private void recordCase(WriteContext ctx, Renumbered r, Evidence evidence) {
        String project = r.after().projectId();
        ctx.appendHistory(history, entry(project, HistoryEntity.TEST_CASE, r.before().id(), HistoryOp.EDIT, r.before().id(), ChangeSet.empty()
                .with("state", r.before().state().name(), TestCaseState.RETIRED.name())
                .with("renumbered_to", null, r.after().id()), evidence));
        ctx.appendHistory(history, entry(project, HistoryEntity.TEST_CASE, r.after().id(), HistoryOp.CREATE, r.after().id(), ChangeSet.empty()
                .with("renumbered_from", null, r.before().id())
                .with("kind", null, r.after().kindCode())
                .with("title", null, r.after().title())
                .with("purpose", null, r.after().purpose()), evidence));
    }

    private void moveMilestones(WriteContext ctx, Renumbered r, List<TestCaseRepository.CaseMilestone> links,
            Map<String, MilestoneRepository.Stored> open, Instant now, Evidence evidence) {
        String project = r.after().projectId();
        String from = r.before().id();
        String to = r.after().id();
        for (TestCaseRepository.CaseMilestone link : links) {
            MilestoneRepository.Stored milestone = open.get(link.milestoneId());
            if (milestone == null) {
                continue;
            }
            cases.linkCases(List.of(new TestCaseRepository.MilestoneLink(project, to, milestone.id(), link.disabled(),
                    link.linkedSeq(), AuthorId.OWNER.value(), now)));
            waivers.moveStanding(project, milestone.id(), from, to);
            runs.deleteCaseState(project, milestone.id(), from);
            cases.unlinkCase(project, from, milestone.id());
            ctx.appendHistory(history, entry(project, HistoryEntity.TEST_CASE, from, HistoryOp.UNLINK, milestone.id(),
                    ChangeSet.empty().with("milestone", milestone.name(), null), evidence).ofMilestone(milestone.id())
                    .unlinking(project, HistoryEntity.TEST_CASE, from, milestone.id()));
            ctx.appendHistory(history, entry(project, HistoryEntity.TEST_CASE, to, HistoryOp.LINK, milestone.id(),
                    ChangeSet.empty().with("milestone", null, milestone.name()), evidence).ofMilestone(milestone.id())
                    .linking(project, HistoryEntity.TEST_CASE, to, milestone.id()));
        }
    }

    /** Puts the new number in the place of the old one in a selector, which is written once and so is replaced. */
    private void renameInScope(WriteContext ctx, TestScopeRepository.Selector old, String newId, Evidence evidence) {
        TestScopeRepository.Selector renamed = new TestScopeRepository.Selector(old.projectId(), old.ownerEntity(),
                old.ownerId(), old.selectorNo(), old.milestoneId(), old.mode(), old.kind(), newId, old.createdBy(),
                old.createdAt());
        scopeRows.deleteSelector(new TestScopeRepository.Owner(old.ownerEntity(), old.ownerId()), old.selectorNo());
        scopeRows.insertSelector(renamed);
        ctx.appendHistory(history, entry(old.projectId(), HistoryEntity.TEST_SCOPE, old.ownerId(), HistoryOp.EDIT, old.ownerId(),
                ChangeSet.empty().with("selector", TestScopeOperation.describe(old), TestScopeOperation.describe(renamed)),
                evidence).ofMilestone(old.milestoneId()));
    }

    private static HistoryWriter.Entry entry(String project, HistoryEntity entity, String id, HistoryOp op, String ownerKey,
            ChangeSet changes, Evidence evidence) {
        return HistoryWriter.Entry.of(entity, id, op, changes).withEvidence(evidence).withOwner(ownerKey).withProject(project);
    }
}
