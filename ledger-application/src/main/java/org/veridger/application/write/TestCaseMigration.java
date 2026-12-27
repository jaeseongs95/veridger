// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.GateSession;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseDemandRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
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
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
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

    private final WriteTools tools;
    private final IdAllocator ids;
    private final CommonCodeRepository codes;
    private final TestMilestones testMilestones;
    private final TestCaseRepository cases;
    private final TestTagRepository tags;
    private final TestScopeRepository scopeRows;
    private final CaseMilestones caseMilestones;
    private final TestCaseDemandRepository demands;
    private final TestScopeDropRepository drops;

    /** The active cases of a project that still have the test name of an earlier release, in the order they were made. */
    @Transactional(readOnly = true)
    public List<MigrationCase> migrationCases(String projectId) {
        return withTestRef(tools.rows().project(ProjectId.of(projectId)).id());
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
     * name it, the drops from their scopes and how it stands there; a closed milestone keeps the number it was closed with. A
     * reviewer's request to have the old case back asks for the new one, as the old one is retired. The results themselves
     * stay with the number they were reported for, from where they go on deciding whether the case is unstable.
     *
     * <p>A case that has the kind already, or was renumbered to it before, is left as it is, so the same request may be sent again.
     * The row of the project is held first: of two requests at the same time the second finds the cases of the first renumbered.
     *
     * @return the {@link #migrationCases} after the change
     */
    public List<MigrationCase> renumber(String projectId, List<RenumberRequest> requests, OwnerIdentity owner) {
        ProjectId project = ProjectId.of(projectId);
        tools.rows().pinProject(project);
        testMilestones.requireEnabled(project.value());
        Map<TestCaseRepository.Case, String> wanted = wanted(project, requests);
        if (!wanted.isEmpty()) {
            WriteContext ctx = new WriteContext(new GateSession(AuthorId.OWNER, Channel.ADMIN), Reason.of(REASON),
                    OperationKey.parse(UUID.randomUUID().toString()));
            renumber(ctx, tools.rows().project(project), wanted, Evidence.of(owner.value(), null));
        }
        return withTestRef(project);
    }

    /** The cases to renumber with their new kind; every request is checked before anything is written. */
    private Map<TestCaseRepository.Case, String> wanted(ProjectId project, List<RenumberRequest> requests) {
        CodeCatalog kinds = codes.catalog(CodeGroup.TEST_CASE_KIND);
        Set<String> seen = new HashSet<>();
        Map<TestCaseRepository.Case, String> out = new LinkedHashMap<>();
        List<String> asked = requests.stream().map(RenumberRequest::caseId).filter(Objects::nonNull).toList();
        Map<String, TestCaseRepository.Case> found = cases.casesOfProject(project.value(), asked);
        Map<String, String> laterIds = cases.aliasesOf(project.value(), asked);
        Map<String, TestCaseRepository.Case> later = cases.casesOfProject(project.value(), laterIds.values());
        for (int i = 0; i < requests.size(); i++) {
            RenumberRequest request = requests.get(i);
            String at = FIELD + "[" + i + "]";
            String kind = TestCaseText.requiredKindCode(request.kind(), at + ".kind");
            kinds.check(at + ".kind", CodeValue.of(kind), null);
            String caseId = TestCaseId.of(request.caseId()).value();
            if (!seen.add(caseId)) {
                throw ValidationException.invalid(FIELD, ValidationReason.LISTED_TWICE, caseId);
            }
            TestCaseRepository.Case current = found.get(caseId);
            if (current == null) {
                throw Rows.notFound("test_case", caseId);
            }
            // a case that was renumbered to the kind before has its new number already
            TestCaseRepository.Case renumbered = later.get(laterIds.get(caseId));
            if (Objects.equals(current.kindCode(), kind)
                    || (renumbered != null && Objects.equals(renumbered.kindCode(), kind))) {
                continue;
            }
            if (current.state() != TestCaseState.ACTIVE) {
                throw ValidationException.invalid(at + ".case_id", ValidationReason.TEST_CASES_RETIRED, caseId, "0");
            }
            out.put(current, kind);
        }
        return out;
    }

    private void renumber(WriteContext ctx, Project project, Map<TestCaseRepository.Case, String> wanted,
            Evidence evidence) {
        String projectId = project.id().value();
        List<String> oldIds = TestCaseRepository.ids(wanted.keySet());
        Map<String, List<TestCaseRepository.CaseMilestone>> linksOf = cases.milestonesByCases(projectId, oldIds);
        List<TestScopeRepository.Link> named = scopeRows.linksOfCases(projectId, oldIds);
        // a specification that is linked to one of the cases stays in the project until its links name the new numbers
        named.stream().filter(l -> Objects.equals(l.ownerEntity(), HistoryEntity.SPEC.name()))
                .map(TestScopeRepository.Link::ownerId).distinct().sorted()
                .forEach(spec -> requireSameProject(ctx, project.id(), SpecId.of(spec)));
        List<TestScopeDropRepository.Lost> lost = drops.ofCases(projectId, oldIds);
        Map<String, MilestoneRepository.Stored> open = pinOpenMilestones(projectId, linksOf.values(), named, lost);

        Instant now = tools.now();
        List<Renumbered> renumbered = numbered(project, wanted, now);
        // the old case gives its test name away before the new one takes it: a name belongs to one case of a project
        List<TestCaseRepository.Case> changed = cases.updateCases(renumbered.stream()
                .map(r -> retired(r.before(), now)).toList());
        if (!changed.isEmpty()) {
            TestCaseRepository.Case first = changed.getFirst();
            throw Rows.versionConflict("test_case", first.id(), first.version() - 1, first.version());
        }
        cases.insertCases(renumbered.stream().map(Renumbered::after).toList());
        Map<String, List<TestTagRepository.Tag>> tagsOf = tags.tagsOfCases(projectId, oldIds);
        tags.attach(renumbered.stream().flatMap(r -> tagsOf.getOrDefault(r.before().id(), List.of()).stream()
                .map(tag -> new TestTagRepository.CaseTag(projectId, r.after().id(), tag.code()))).toList());
        cases.insertAliases(projectId, renumbered.stream()
                .map(r -> new TestCaseRepository.Alias(r.before().id(), r.after().id())).toList(),
                AuthorId.OWNER.value(), now);

        moveMilestones(projectId, renumbered, linksOf, open.keySet(), now);

        Map<String, String> newIds = new LinkedHashMap<>();
        BatchBuffer rowsOfHistory = BatchBuffer.ofHistory();
        for (Renumbered r : renumbered) {
            newIds.put(r.before().id(), r.after().id());
            // the rows of the case are of the milestones it had before they are moved, so the move is an operation of its own
            recordCase(operation(ctx, rowsOfHistory), r, evidence);
            WriteContext move = operation(ctx, rowsOfHistory);
            recordMove(move, r, linksOf.getOrDefault(r.before().id(), List.of()), open, evidence);
        }
        WriteContext scoped = operation(ctx, rowsOfHistory);
        // a link of a record without a test scope reads no milestone; one of a test scope is renamed while its milestone takes work
        renameInLinks(scoped, named.stream().filter(l -> l.milestoneId() == null || open.containsKey(l.milestoneId())).toList(),
                newIds, evidence);
        // before the scopes are computed again, which forgets the drops of the cases that they have again
        moveDrops(scoped, projectId, lost.stream().filter(d -> open.containsKey(d.milestoneId())).toList(), newIds, evidence);
        moveDemands(scoped, projectId, demands.ofCases(projectId, oldIds), newIds, evidence);
        for (String milestoneId : open.keySet()) {
            caseMilestones.refresh(projectId, milestoneId);
        }
        rowsOfHistory.appendHistory(tools.history());
    }

    /** One operation of the renumbering, whose history rows wait in {@code rowsOfHistory} for those of the others. */
    private static WriteContext operation(WriteContext ctx, BatchBuffer rowsOfHistory) {
        return new WriteContext(ctx.session(), ctx.reason(), ctx.operationKey(), rowsOfHistory);
    }

    /** The milestones that accept work and link, select or lost one of the cases, pinned in the order of their id. */
    private Map<String, MilestoneRepository.Stored> pinOpenMilestones(String project,
            Collection<List<TestCaseRepository.CaseMilestone>> links, List<TestScopeRepository.Link> selectors,
            List<TestScopeDropRepository.Lost> lost) {
        Set<String> touched = new HashSet<>();
        links.forEach(of -> of.forEach(link -> touched.add(link.milestoneId())));
        selectors.stream().map(TestScopeRepository.Link::milestoneId).filter(Objects::nonNull).forEach(touched::add);
        lost.forEach(d -> touched.add(d.milestoneId()));
        return caseMilestones.holdOpen(project, touched);
    }

    /** The cases with their new numbers, which are taken at once for all cases of a kind and follow the order of the cases. */
    private List<Renumbered> numbered(Project project, Map<TestCaseRepository.Case, String> wanted, Instant now) {
        Map<String, Integer> casesOfKind = new LinkedHashMap<>();
        wanted.values().forEach(kind -> casesOfKind.merge(kind, 1, Integer::sum));
        Map<String, Long> nextOfKind = new HashMap<>();
        casesOfKind.forEach((kind, count) ->
                nextOfKind.put(kind, ids.nextTestCaseKindNos(project.id().value(), kind, count)));
        long caseNo = ids.nextTestCaseNos(project.code(), wanted.size());
        List<Renumbered> out = new ArrayList<>(wanted.size());
        for (Map.Entry<TestCaseRepository.Case, String> e : wanted.entrySet()) {
            long kindSeq = nextOfKind.merge(e.getValue(), 1L, Long::sum) - 1;
            out.add(new Renumbered(e.getKey(), successor(project, e.getKey(), e.getValue(), kindSeq, caseNo, now)));
            caseNo++;
        }
        return out;
    }

    /** The case under its new number: the same content and test name, made by the owner now. */
    private TestCaseRepository.Case successor(Project project, TestCaseRepository.Case old, String kind, long kindSeq,
            long caseNo, Instant now) {
        String id = TestCaseId.of(project.code(), kind, kindSeq).value();
        String owner = AuthorId.OWNER.value();
        return new TestCaseRepository.Case(id, old.projectId(), kind, kindSeq, caseNo, old.title(), old.summary(), old.purpose(),
                old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), old.testRef(), old.testRefHash(),
                old.testRef() == null ? TestCaseText.manualRefKey(id) : old.testRefKey(), old.framework(),
                old.sourcePath(), null, TestCaseState.ACTIVE, 0L, owner, now, owner, now);
    }

    /** The old case retired and without its test name. */
    private static TestCaseRepository.Case retired(TestCaseRepository.Case old, Instant now) {
        return new TestCaseRepository.Case(old.id(), old.projectId(), old.kindCode(), old.kindSeq(), old.caseNo(),
                old.title(), old.summary(), old.purpose(), old.preconditions(), old.inputs(), old.steps(), old.expectedResult(),
                old.postconditions(), old.environment(), old.priority(), null, null, TestCaseText.manualRefKey(old.id()),
                null, null, old.priorId(), TestCaseState.RETIRED, old.version() + 1L, old.createdBy(),
                old.createdAt(), AuthorId.OWNER.value(), now);
    }

    private void recordCase(WriteContext ctx, Renumbered r, Evidence evidence) {
        String project = r.after().projectId();
        tools.append(ctx, entry(project, HistoryEntity.TEST_CASE, r.before().id(), HistoryOp.EDIT, r.before().id(), ChangeSet.empty()
                .with("state", r.before().state().name(), TestCaseState.RETIRED.name())
                .with("renumbered_to", null, r.after().id()), evidence));
        tools.append(ctx, entry(project, HistoryEntity.TEST_CASE, r.after().id(), HistoryOp.CREATE, r.after().id(), ChangeSet.empty()
                .with("renumbered_from", null, r.before().id())
                .with("kind", null, r.after().kindCode())
                .with("title", null, r.after().title())
                .with("purpose", null, r.after().purpose()), evidence));
    }

    /** Puts the new cases in the place of the old ones in the open milestones. */
    private void moveMilestones(String project, List<Renumbered> renumbered,
            Map<String, List<TestCaseRepository.CaseMilestone>> linksOf, Set<String> open, Instant now) {
        List<TestCaseRepository.MilestoneLink> links = new ArrayList<>();
        Map<String, Map<String, String>> newIdsOf = new TreeMap<>();
        for (Renumbered r : renumbered) {
            for (TestCaseRepository.CaseMilestone link : linksOf.getOrDefault(r.before().id(), List.of())) {
                if (open.contains(link.milestoneId())) {
                    links.add(new TestCaseRepository.MilestoneLink(project, r.after().id(), link.milestoneId(), link.disabled(),
                            link.linkedSeq(), AuthorId.OWNER.value(), now));
                    newIdsOf.computeIfAbsent(link.milestoneId(), _ -> new HashMap<>()).put(r.before().id(), r.after().id());
                }
            }
        }
        caseMilestones.replaceCases(project, links, newIdsOf);
    }

    /** Writes down that the case left its open milestones and that the new one is in them. */
    private void recordMove(WriteContext ctx, Renumbered r, List<TestCaseRepository.CaseMilestone> links,
            Map<String, MilestoneRepository.Stored> open, Evidence evidence) {
        String project = r.after().projectId();
        String from = r.before().id();
        String to = r.after().id();
        for (TestCaseRepository.CaseMilestone link : links) {
            MilestoneRepository.Stored milestone = open.get(link.milestoneId());
            if (milestone == null) {
                continue;
            }
            tools.append(ctx, entry(project, HistoryEntity.TEST_CASE, from, HistoryOp.UNLINK, milestone.id(),
                    ChangeSet.empty().with("milestone", milestone.name(), null), evidence).ofMilestone(milestone.id())
                    .unlinking(project, HistoryEntity.TEST_CASE, from, milestone.id()));
            tools.append(ctx, entry(project, HistoryEntity.TEST_CASE, to, HistoryOp.LINK, milestone.id(),
                    ChangeSet.empty().with("milestone", null, milestone.name()), evidence).ofMilestone(milestone.id())
                    .linking(project, HistoryEntity.TEST_CASE, to, milestone.id()));
        }
    }

    /** Puts the new numbers in the place of the old ones in links, which are written once and so are replaced. */
    private void renameInLinks(WriteContext ctx, List<TestScopeRepository.Link> named, Map<String, String> newIds,
            Evidence evidence) {
        List<TestScopeRepository.Link> replaced = new ArrayList<>(named.size());
        for (TestScopeRepository.Link old : named) {
            TestScopeRepository.Link renamed = new TestScopeRepository.Link(old.projectId(), old.ownerEntity(),
                    old.ownerId(), old.linkNo(), old.milestoneId(), old.mode(), old.kind(),
                    Objects.requireNonNull(newIds.get(old.pattern())), old.itemKey(), old.itemText(), old.carriedFrom(),
                    old.ruleVerNo(), old.linkedBy(), old.linkedAt());
            replaced.add(renamed);
            HistoryWriter.Entry entry = entry(old.projectId(), HistoryEntity.TEST_SCOPE, old.ownerId(), HistoryOp.EDIT,
                    old.ownerId(), ChangeSet.empty().with("link", TestLinkOperation.describe(old),
                            TestLinkOperation.describe(renamed)), evidence);
            tools.append(ctx, old.milestoneId() == null ? entry : entry.ofMilestone(old.milestoneId()));
        }
        scopeRows.replaceLinks(replaced);
    }

    /**
     * Records under the new number what an owner lost under the old one. The case itself tells the history of a milestone's own
     * drop; that of an issue or a task is written to its test scope.
     */
    private void moveDrops(WriteContext ctx, String project, List<TestScopeDropRepository.Lost> lost, Map<String, String> newIds,
            Evidence evidence) {
        drops.renumber(project, lost, newIds);
        for (TestScopeDropRepository.Lost d : lost) {
            if (!Objects.equals(d.owner().entity(), HistoryEntity.MILESTONE.name())) {
                tools.append(ctx, entry(project, HistoryEntity.TEST_SCOPE, d.owner().id(), HistoryOp.EDIT, d.owner().id(),
                        ChangeSet.empty().with("dropped_case", d.caseId(), newIds.get(d.caseId())), evidence)
                        .ofMilestone(d.milestoneId()));
            }
        }
    }

    /** Asks for the new numbers where a reviewer asked for the old ones: a retired case would never be met. */
    private void moveDemands(WriteContext ctx, String project, List<TestCaseDemandRepository.Asked> asked,
            Map<String, String> newIds, Evidence evidence) {
        demands.renumber(project, asked, newIds);
        for (TestCaseDemandRepository.Asked a : asked) {
            tools.append(ctx, entry(project, HistoryEntity.TEST_SCOPE, a.owner().id(), HistoryOp.EDIT, a.owner().id(),
                    ChangeSet.empty().with(TransitionOperation.CASES_TO_RETURN, a.caseId(), newIds.get(a.caseId())), evidence));
        }
    }

    /** Holds a specification, which must still be of the project of the cases. */
    private void requireSameProject(WriteContext ctx, ProjectId project, SpecId spec) {
        ProjectId of = ctx.pinSpec(tools.rows(), spec);
        if (!Objects.equals(project, of)) {
            throw ValidationException.invalid("spec", ValidationReason.TARGET_IN_OTHER_PROJECT, project.value());
        }
    }

    private static HistoryWriter.Entry entry(String project, HistoryEntity entity, String id, HistoryOp op, String ownerKey,
            ChangeSet changes, Evidence evidence) {
        return HistoryWriter.Entry.of(entity, id, op, changes).withEvidence(evidence).withOwner(ownerKey).withProject(project);
    }
}
