// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPlanChange;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestPlanRevId;
import org.veridger.domain.value.Tokens;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Syncs the plan of test cases of a milestone from a manifest written inline. The keys are normalized ({@link TestCaseKey}),
 * the catalog of the project learns the keys it has not seen, and the manifest is compared with the head revision of the plan:
 * cases added, removed, turned off or on, and renamed only where the author declares the rename. The same manifest again answers
 * the revision it made before and writes nothing. A revision that removes or turns off more cases than the limit (10 percent
 * of the head, at most {@value #REMOVAL_CAP}), that turns off any case in the source, that removes a case the head does not
 * count as met, or that takes cases from the test scope of an open issue or task, is held for a reviewer and the head stays; any other revision is published at once and becomes the head, after which only results published
 * for it count ({@link TestStandings}), the scopes are counted again and the waivers of cases that left it end.
 *
 * <p>A manifest too large to write inline comes as a file. With {@code upload} the file is STAGED and the answer names it,
 * so its bytes come over HTTP; the same file staged again by the same author for the same milestone, while it still takes
 * chunks, answers the staged file again. With {@code ingestId} the cases that {@code TestManifestService} read from the file are
 * synced as a manifest written inline would be, and the file is PARSED in the same transaction; a file that is PARSED already is
 * read again and answers the revision it made, as the same manifest does.
 *
 * <p>Locks: the row of the project (its counters and the head of each of its plans are written under it), then the grant
 * {@code test_sync} of the project, then, when a file is staged, the row of the upload quota gate. One history row of entity {@code test_plan} records the revision; the new cases of the catalog
 * are counted in it rather than written one row each.
 */
@Component
public class TestSyncOperation extends WriteOperation<TestSyncCommand, TestSyncResult> {

    /** The most cases of a manifest written inline; a larger suite is sent in bulk by the command line client. */
    public static final int MAX_CASES = 200;
    /** The most renames of one manifest. */
    public static final int MAX_RENAMES = 200;
    /** The most removals that a revision may make without a reviewer, whatever the size of the plan. */
    public static final int REMOVAL_CAP = 100;
    /** The share of the head, in percent, that a revision may remove without a reviewer. */
    public static final int REMOVAL_PERCENT = 10;

    /** The most characters of the framework of a case. */
    public static final int MAX_FRAMEWORK = 32;
    /** The most characters of the name of a case. */
    public static final int MAX_NAME = 500;
    /** The most characters of the source path of a case. */
    public static final int MAX_PATH = 1000;
    /** The most characters of the tags of a case, joined with commas. */
    public static final int MAX_TAGS = 1000;
    private static final int MAX_SOURCE_REF = 200;

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestStandings standings;
    private final TestScopes scopes;
    private final HistoryWriter history;
    private final Clock clock;
    private final TestIngestRepository ingests;
    private final ObjectProvider<TestIngestStore> store;
    private final TestIngestProperties limits;
    private final TestIngestRoom room;

    public TestSyncOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids, TestMilestones milestones,
            TestPlanRepository plans, TestStandings standings, TestScopes scopes, HistoryWriter history, Clock clock,
            TestIngestRepository ingests, ObjectProvider<TestIngestStore> store, TestIngestProperties limits,
            TestIngestRoom room) {
        super(gate, receipts, ReceiptOperation.TEST_SYNC, TestSyncResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.milestones = milestones;
        this.plans = plans;
        this.standings = standings;
        this.scopes = scopes;
        this.history = history;
        this.clock = clock;
        this.ingests = ingests;
        this.store = store;
        this.limits = limits;
        this.room = room;
    }

    /** One case of the manifest as normalized. */
    record ManifestCase(TestCaseKey key, String framework, String name, String path, String tags, boolean disabled) {
    }

    /** A declared rename as normalized. */
    record Rename(TestCaseKey from, TestCaseKey to) {
    }

    @Override
    protected Lookup resolve(TestSyncCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(), Scope.TEST_SYNC)));
    }

    @Override
    protected Prepared<TestSyncResult> prepare(TestSyncCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        int ways = (c.cases() != null ? 1 : 0) + (c.upload() != null ? 1 : 0) + (c.ingestId() != null ? 1 : 0);
        if (ways != 1) {
            throw ValidationException.invalid("cases", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "cases, upload", "ingest_id");
        }
        String sourceRef = limited("source_ref", c.sourceRef(), MAX_SOURCE_REF);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("milestone_id", c.milestoneId()).text("milestone", c.milestone());
        if (c.upload() != null) {
            if (c.renames() != null && !c.renames().isEmpty()) {
                throw ValidationException.invalid("renames", ValidationReason.EXISTS_ONLY_FOR, "cases, ingest_id");
            }
            TestResultsOperation.Upload upload = upload(c.upload());
            return new Prepared<>(payload.text("upload_sha256", upload.sha256().hex())
                    .text("upload_size", Long.toString(upload.size())), ctx -> stage(ctx, project, c, upload));
        }
        if (c.ingestId() != null) {
            if (c.fileCases() == null) {
                throw new IllegalStateException("the cases of a manifest file are read before the plan is synced from it");
            }
            String ingestId = c.ingestId().strip();
            List<ManifestCase> cases = cases(c.fileCases(), IngestLimits.MAX_CASES);
            List<Rename> renames = renames(c.renames(), cases);
            String digest = manifestDigest(cases, renames);
            return new Prepared<>(payload.text("ingest_id", ingestId).text("manifest_sha256", digest)
                    .text("source_ref", sourceRef), ctx -> fromFile(ctx, project, ingestId, cases, renames, sourceRef, digest));
        }
        List<ManifestCase> cases = cases(c.cases(), MAX_CASES);
        List<Rename> renames = renames(c.renames(), cases);
        String digest = manifestDigest(cases, renames);
        return new Prepared<>(payload.text("manifest_sha256", digest).text("source_ref", sourceRef),
                ctx -> execute(ctx, project, c, cases, renames, sourceRef, digest));
    }

    private TestSyncResult execute(WriteContext ctx, ProjectId project, TestSyncCommand c, List<ManifestCase> cases,
            List<Rename> renames, String sourceRef, String digest) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        return sync(ctx, project, row, milestone, cases, renames, sourceRef, digest);
    }

    /**
     * Stages a file of a manifest: the answer names it and its bytes come over HTTP. The same file staged by the same author for
     * the same milestone, while it still takes chunks, is answered again, so a client that lost the answer goes on where the
     * transfer stands.
     */
    private TestSyncResult stage(WriteContext ctx, ProjectId project, TestSyncCommand c, TestResultsOperation.Upload upload) {
        ctx.pinProject(rows, project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
        if (store.getIfAvailable() == null) {
            throw ValidationException.invalid("upload", ValidationReason.TEST_INGEST_OFF);
        }
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var staged = ingests.stagedManifest(project.value(), milestone.id(), ctx.author().value(), upload.sha256().hex(),
                upload.size()).filter(f -> f.purgeAfter().isAfter(now));
        if (staged.isPresent()) {
            return staged(ctx, project, milestone, room.answer(staged.orElseThrow()));
        }
        room.require(project.value(), ctx.author().value(), upload.size());
        TestIngestRepository.Ingest file = new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.value(),
                milestone.id(), null, upload.sha256().hex(), upload.size(), TestIngestFormat.MANIFEST_NDJSON,
                IngestLimits.PARSER_VERSION, TestIngestState.STAGED, null, null, ctx.author().value(), now,
                now.plus(limits.abandonAfter()));
        ingests.insert(file);
        return staged(ctx, project, milestone, room.answer(file));
    }

    private TestSyncResult staged(WriteContext ctx, ProjectId project, TestMilestones.Milestone milestone,
            WriteResult.TestResultsResult.Upload file) {
        Optional<TestPlanRepository.Head> current = plans.head(project.value(), milestone.id());
        String head = current.isPresent() ? current.orElseThrow().headRevId() : null;
        return new TestSyncResult(WriteStatus.COMMITTED, project.value(), milestone.id(), null, null, null, false, 0, 0, 0,
                0, 0, 0, head, null, ctx.author().value(), ctx.login(), file);
    }

    /**
     * Syncs the plan of the milestone of a staged file from the cases read from it, and marks the file PARSED. A file that is
     * PARSED already was read again: the same cases answer the revision they made.
     */
    private TestSyncResult fromFile(WriteContext ctx, ProjectId project, String ingestId, List<ManifestCase> cases,
            List<Rename> renames, String sourceRef, String digest) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
        TestIngestRepository.Ingest file = ingests.find(ingestId)
                .filter(i -> Objects.equals(i.projectId(), project.value())
                        && Objects.equals(i.createdBy(), ctx.author().value()) && i.runId() == null)
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("test_ingest", ingestId)));
        if (file.state() != TestIngestState.STAGED && file.state() != TestIngestState.PARSED) {
            throw ValidationException.invalid("ingest_id", ValidationReason.TEST_INGEST_STATE, file.state().name());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!file.purgeAfter().isAfter(now)) {
            throw new ConflictException(ConflictCode.ARTIFACT_EXPIRED, List.of(file.id()));
        }
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), file.milestoneId(), null);
        TestSyncResult synced = sync(ctx, project, row, milestone, cases, renames, sourceRef, digest);
        if (file.state() == TestIngestState.STAGED) {
            ingests.markParsed(file.id(), IngestLimits.PARSER_VERSION, now.plus(limits.retention()));
        }
        return synced.withUpload(new WriteResult.TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(),
                file.format().name(), file.byteSize(), TestIngestState.PARSED.name(), null));
    }

    /**
     * The file of a manifest as {@code upload} declares it: 1 byte to the largest file and a SHA-256. Its format, when given, is
     * {@code MANIFEST_NDJSON}.
     */
    static TestResultsOperation.Upload upload(TestResultsCommand.UploadInput input) {
        if (input.format() != null) {
            Tokens.parse("upload.format", input.format(), new TestIngestFormat[] {TestIngestFormat.MANIFEST_NDJSON});
        }
        TestResultsOperation.Upload declared = TestResultsOperation.upload(new TestResultsCommand.UploadInput(input.size(),
                input.sha256(), TestIngestFormat.TEST_NDJSON.name()));
        return new TestResultsOperation.Upload(declared.size(), declared.sha256(), TestIngestFormat.MANIFEST_NDJSON);
    }

    private TestSyncResult sync(WriteContext ctx, ProjectId project, Project row, TestMilestones.Milestone milestone,
            List<ManifestCase> cases, List<Rename> renames, String sourceRef, String digest) {
        TestPlanRepository.Head head = plans.headOrCreate(project.value(), milestone.id());
        var known = plans.revisionToReuse(project.value(), milestone.id(), digest, head.headRevId());
        if (known.isPresent()) {
            TestPlanRepository.Revision r = known.orElseThrow();
            return new TestSyncResult(WriteStatus.COMMITTED, project.value(), milestone.id(), r.id(), r.state().name(),
                    r.heldReason(), true, r.members(), r.added(), r.removed(), r.renamed(), r.disabled(), 0,
                    head.headRevId(), null, ctx.author().value(), ctx.login(), null);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long revNo = ids.nextTestPlanRevNo(row.code());
        String revId = TestPlanRevId.of(row.code(), revNo).value();

        // the catalog: the cases it knows by the hash of their key, and the ones it learns now
        Map<String, ManifestCase> byHash = new LinkedHashMap<>();
        cases.forEach(m -> byHash.put(m.key().hash(), m));
        Set<String> renameHashes = new HashSet<>();
        renames.forEach(r -> renameHashes.add(r.from().hash()));
        Set<String> wanted = new HashSet<>(byHash.keySet());
        wanted.addAll(renameHashes);
        Map<String, TestPlanRepository.Case> catalog = new HashMap<>(plans.casesByHash(project.value(), wanted));
        List<ManifestCase> unseen = cases.stream().filter(m -> !catalog.containsKey(m.key().hash())).toList();
        if (!unseen.isEmpty()) {
            long first = ids.nextTestCaseNos(row.code(), unseen.size());
            List<TestPlanRepository.Case> added = new ArrayList<>(unseen.size());
            for (int i = 0; i < unseen.size(); i++) {
                ManifestCase m = unseen.get(i);
                added.add(new TestPlanRepository.Case(TestCaseId.of(row.code(), first + i).value(), project.value(),
                        first + i, m.key().value(), m.key().hash(), m.framework(), m.name(), m.path(), m.tags(), revId,
                        TestCaseState.ACTIVE, ctx.author().value(), now));
            }
            plans.insertCases(added);
            added.forEach(k -> catalog.put(k.keyHash(), k));
        }

        // the members of the revision and how they differ from the head
        Map<String, TestPlanRepository.Member> members = new LinkedHashMap<>();
        for (ManifestCase m : cases) {
            String id = catalog.get(m.key().hash()).id();
            members.put(id, new TestPlanRepository.Member(id, m.disabled()));
        }
        Map<String, TestPlanRepository.Member> before = head.headRevId() == null ? Map.of() : plans.members(head.headRevId());
        List<TestPlanRepository.Diff> diffs = new ArrayList<>();
        List<TestPlanRepository.Alias> aliases = new ArrayList<>();
        Set<String> renamedFrom = new HashSet<>();
        Map<String, String> renamedFromByTo = new HashMap<>();
        for (Rename r : renames) {
            TestPlanRepository.Case from = catalog.get(r.from().hash());
            TestPlanRepository.Case to = catalog.get(r.to().hash());
            // a rename counts only when the old case was in the head and has left it, and the new one is new to it
            if (from != null && before.containsKey(from.id()) && !members.containsKey(from.id())
                    && !before.containsKey(to.id())) {
                renamedFrom.add(from.id());
                renamedFromByTo.put(to.id(), from.id());
                diffs.add(new TestPlanRepository.Diff(from.id(), TestPlanChange.RENAMED_FROM));
                diffs.add(new TestPlanRepository.Diff(to.id(), TestPlanChange.RENAMED_TO));
                aliases.add(new TestPlanRepository.Alias(from.id(), to.id()));
            }
        }
        int addedCount = 0;
        int removedCount = 0;
        int disabledCount = 0;
        int newlyOff = 0;
        for (TestPlanRepository.Member m : members.values()) {
            TestPlanRepository.Member was = before.get(m.caseId());
            if (m.disabled()) {
                disabledCount++;
            }
            if (was == null) {
                String fromId = renamedFromByTo.get(m.caseId());
                if (fromId == null) {
                    addedCount++;
                    diffs.add(new TestPlanRepository.Diff(m.caseId(), TestPlanChange.ADDED));
                } else {
                    TestPlanRepository.Member prev = before.get(fromId);
                    if (m.disabled() && !prev.disabled()) {
                        newlyOff++;
                    }
                }
            } else if (m.disabled() && !was.disabled()) {
                newlyOff++;
                diffs.add(new TestPlanRepository.Diff(m.caseId(), TestPlanChange.DISABLED));
            } else if (!m.disabled() && was.disabled()) {
                diffs.add(new TestPlanRepository.Diff(m.caseId(), TestPlanChange.ENABLED));
            }
        }
        for (String id : before.keySet()) {
            if (!members.containsKey(id) && !renamedFrom.contains(id)) {
                removedCount++;
                diffs.add(new TestPlanRepository.Diff(id, TestPlanChange.REMOVED));
            }
        }
        diffs.sort(Comparator.comparing(TestPlanRepository.Diff::caseId));
        String heldReason = heldReason(before.size(), removedCount + newlyOff);
        if (heldReason == null) {
            // a case turned off in the source leaves what the milestone counts only when a reviewer says so
            heldReason = offReason(newlyOff);
        }
        if (heldReason == null && head.headRevId() != null) {
            heldReason = scopeReason(scopes.losses(project.value(), milestone.id(), members));
        }
        if (heldReason == null && removedCount > 0) {
            // the milestone's own plan is open work too: a case it does not count as met leaves it only by review
            heldReason = unmetReason(unmetRemoved(project.value(), milestone.id(), before.keySet(), members.keySet(),
                    renamedFrom));
        }
        TestPlanState state = heldReason == null ? TestPlanState.PUBLISHED : TestPlanState.HELD;
        TestPlanRepository.Revision revision = new TestPlanRepository.Revision(revId, project.value(), milestone.id(), revNo,
                head.headRevId(), digest, sourceRef, members.size(), addedCount, removedCount, aliases.size(),
                disabledCount, state, heldReason, ctx.author().value(), now);
        plans.insertRevision(revision);
        plans.insertMembers(revId, List.copyOf(members.values()));
        plans.insertDiffs(revId, diffs);
        plans.insertAliases(project.value(), revId, aliases);
        TestPlanRepository.Head after = head;
        if (state == TestPlanState.PUBLISHED) {
            after = plans.moveHead(head, revId);
            scopes.followHead(project.value(), milestone.id(), revId, ctx.author().value(), now);
            standings.refreshSummary(project.value(), milestone.id());
        }
        ChangeSet changes = ChangeSet.empty()
                .with("milestone", null, milestone.name())
                .with("state", null, state.name())
                .with("held_reason", null, heldReason)
                .with("members", null, Integer.toString(members.size()))
                .with("added", null, Integer.toString(addedCount))
                .with("removed", null, Integer.toString(removedCount))
                .with("renamed", null, Integer.toString(aliases.size()))
                .with("disabled", null, Integer.toString(disabledCount))
                .with("new_cases", null, Integer.toString(unseen.size()))
                .with("parent", null, head.headRevId())
                .with("manifest_sha256", null, digest)
                .with("source_ref", null, sourceRef);
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN, revId, HistoryOp.CREATE,
                changes).withOwner(revId).withProject(project.value()));
        return new TestSyncResult(WriteStatus.COMMITTED, project.value(), milestone.id(), revId, state.name(), heldReason,
                false, members.size(), addedCount, removedCount, aliases.size(), disabledCount, unseen.size(),
                after.headRevId(), historyId, ctx.author().value(), ctx.login(), null);
    }

    /**
     * Why a revision waits for a reviewer, or null: it removes or turns off more of the {@code headMembers} cases of the head
     * than {@link #removalLimit} allows. The first revision of a plan removes nothing.
     */
    static String heldReason(int headMembers, int reductions) {
        int limit = removalLimit(headMembers);
        if (headMembers > 0 && reductions > limit) {
            return "removes or turns off " + reductions + " of the " + headMembers + " cases of the head (limit " + limit + ")";
        }
        return null;
    }

    /** Why a revision waits for a reviewer because it turns off {@code newlyOff} cases in the source, or null when none. */
    static String offReason(int newlyOff) {
        return newlyOff > 0 ? "turns off " + cases(newlyOff) + " in the source" : null;
    }

    /** Why a revision waits for a reviewer because it removes {@code unmet} cases the head does not count as met, or null. */
    static String unmetReason(int unmet) {
        return unmet > 0 ? "removes " + cases(unmet) + " not met at the head" : null;
    }

    private static String cases(int count) {
        return count + (count == 1 ? " case" : " cases");
    }

    /** How many cases that leave the plan (not renamed) were counted at the head and are not met there. */
    private int unmetRemoved(String project, String milestoneId, Set<String> before, Set<String> after,
            Set<String> renamedFrom) {
        Map<String, TestStanding> now = standings.of(project, milestoneId);
        int unmet = 0;
        for (String id : before) {
            TestStanding s = now.get(id);
            if (!after.contains(id) && !renamedFrom.contains(id) && s != null && !s.satisfied()) {
                unmet++;
            }
        }
        return unmet;
    }

    /**
     * Why a revision waits for a reviewer because it takes cases from the scope of open issues or tasks ({@code losses}: owner
     * id to the cases it would lose), or null when it takes none.
     */
    static String scopeReason(Map<String, Integer> losses) {
        if (losses.isEmpty()) {
            return null;
        }
        StringBuilder text = new StringBuilder("takes cases from the scope of open work: ");
        int shown = 0;
        for (Map.Entry<String, Integer> e : losses.entrySet()) {
            if (shown == 5) {
                text.append(", and ").append(losses.size() - shown).append(" more");
                break;
            }
            text.append(shown == 0 ? "" : ", ").append(e.getKey()).append(" (").append(e.getValue()).append(')');
            shown++;
        }
        return text.toString();
    }

    /** The most cases a revision may remove or turn off without a reviewer: 10 percent of the head, at most 100. */
    static int removalLimit(int headMembers) {
        return Math.min(REMOVAL_CAP, headMembers * REMOVAL_PERCENT / 100);
    }

    /** The digest of a manifest: its cases in the order of their keys, then its renames, so the order given does not matter. */
    static String manifestDigest(List<ManifestCase> cases, List<Rename> renames) {
        StringBuilder text = new StringBuilder();
        cases.stream().sorted(Comparator.comparing(m -> m.key().value())).forEach(m -> text.append("case\u0000")
                .append(m.key().value()).append('\u0000').append(m.disabled() ? '1' : '0').append('\u0000')
                .append(Objects.toString(m.framework(), "")).append('\u0000').append(Objects.toString(m.name(), ""))
                .append('\u0000').append(Objects.toString(m.path(), "")).append('\u0000')
                .append(Objects.toString(m.tags(), "")).append('\n'));
        renames.stream().sorted(Comparator.comparing((Rename r) -> r.from().value()).thenComparing(r -> r.to().value()))
                .forEach(r -> text.append("rename\u0000").append(r.from().value()).append('\u0000').append(r.to().value())
                        .append('\n'));
        return Sha256.ofText(text.toString()).hex();
    }

    private static List<ManifestCase> cases(List<TestSyncCommand.CaseInput> input, int max) {
        if (input == null || input.isEmpty() || input.size() > max) {
            throw ValidationException.invalid("cases", ValidationReason.MUST_HOLD_ITEMS, "1", Integer.toString(max));
        }
        List<ManifestCase> out = new ArrayList<>(input.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < input.size(); i++) {
            TestSyncCommand.CaseInput c = input.get(i);
            String path = "cases[" + i + "]";
            if (c == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            TestCaseKey key = TestCaseKey.of(c.key(), path + ".key");
            if (!seen.add(key.value())) {
                throw ValidationException.invalid(path + ".key", ValidationReason.TEST_KEY_TWICE, key.value());
            }
            out.add(new ManifestCase(key, limited(path + ".framework", c.framework(), MAX_FRAMEWORK),
                    limited(path + ".name", c.name(), MAX_NAME), limited(path + ".path", c.path(), MAX_PATH),
                    tags(path + ".tags", c.tags()), Boolean.TRUE.equals(c.disabled())));
        }
        return List.copyOf(out);
    }

    private static List<Rename> renames(List<TestSyncCommand.RenameInput> input, List<ManifestCase> cases) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        if (input.size() > MAX_RENAMES) {
            throw ValidationException.invalid("renames", ValidationReason.MUST_HOLD_ITEMS, "0", Integer.toString(MAX_RENAMES));
        }
        Set<String> keys = new HashSet<>();
        cases.forEach(m -> keys.add(m.key().value()));
        List<Rename> out = new ArrayList<>(input.size());
        Set<String> from = new HashSet<>();
        Set<String> to = new HashSet<>();
        for (int i = 0; i < input.size(); i++) {
            TestSyncCommand.RenameInput r = input.get(i);
            String path = "renames[" + i + "]";
            if (r == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            TestCaseKey old = TestCaseKey.of(r.from(), path + ".from");
            TestCaseKey now = TestCaseKey.of(r.to(), path + ".to");
            if (!keys.contains(now.value())) {
                throw ValidationException.invalid(path + ".to", ValidationReason.EXISTS_ONLY_FOR, "cases");
            }
            if (!from.add(old.value())) {
                throw ValidationException.invalid(path + ".from", ValidationReason.LISTED_TWICE, old.value());
            }
            if (!to.add(now.value())) {
                throw ValidationException.invalid(path + ".to", ValidationReason.LISTED_TWICE, now.value());
            }
            out.add(new Rename(old, now));
        }
        return List.copyOf(out);
    }

    private static String tags(String path, List<String> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        TreeSet<String> tags = new TreeSet<>();
        for (int i = 0; i < input.size(); i++) {
            String tag = TestCaseKey.check(input.get(i), path + "[" + i + "]");
            if (tag.indexOf(',') >= 0) {
                throw ValidationException.invalid(path + "[" + i + "]", ValidationReason.MUST_MATCH, "[^,]+");
            }
            tags.add(tag);
        }
        String joined = String.join(",", tags);
        if (joined.length() > MAX_TAGS) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(MAX_TAGS));
        }
        return joined;
    }

    /** An optional text, trimmed, refused when it is longer than {@code max} characters. */
    static String limited(String path, String raw, int max) {
        String value = raw == null || raw.isBlank() ? null : raw.strip();
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return value;
    }
}
