// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.tests.ingest.IngestLimits;
import org.veridger.application.tests.ingest.ResultMessage;
import org.veridger.application.tests.ingest.TestIngestProperties;
import org.veridger.application.tests.ingest.TestIngestStore;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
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
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Syncs automated test cases into a project's {@code test_case} catalog and optionally links them to 0..N active
 * milestones via {@code test_case_milestone}. Enforces Anti-Gaming hard refusals for authors and CI callers whenever
 * disabling or unlinking would drop unmet cases or empty open work scopes.
 */
@Component
public class TestSyncOperation extends WriteOperation<TestSyncCommand, TestSyncResult> {

    /** The most cases of a manifest written inline; a larger suite is sent in bulk by the command line client. */
    public static final int MAX_CASES = 200;
    /** The most renames of one manifest. */
    public static final int MAX_RENAMES = 200;
    private static final int MAX_SOURCE_REF = 200;
    /**
     * The most characters of the encoded target milestones that a staged manifest keeps: the width of
     * {@code test_ingest.target_milestones}.
     */
    static final int MAX_ENCODED_TARGETS = 4000;

    private final WriteGate gate;
    private final Rows rows;
    private final IdAllocator ids;
    private final CommonCodeRepository codes;
    private final ProjectAttributeService attributes;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final TestRunRepository runs;
    private final TestWaiverRepository waivers;
    private final TestMilestonePin milestonePin;
    private final TestStandings standings;
    private final TestScopes scopes;
    private final HistoryWriter history;
    private final Clock clock;
    private final TestIngestRepository ingests;
    private final ObjectProvider<TestIngestStore> store;
    private final TestIngestProperties limits;
    private final TestIngestRoom room;

    TestSyncOperation(WriteGate gate, ReceiptService receipts, Rows rows, IdAllocator ids,
            CommonCodeRepository codes, ProjectAttributeService attributes, TestMilestones milestones,
            TestCaseRepository caseRepo, TestRunRepository runs, TestWaiverRepository waivers,
            TestMilestonePin milestonePin, TestStandings standings, TestScopes scopes, HistoryWriter history,
            Clock clock, TestIngestRepository ingests, ObjectProvider<TestIngestStore> store,
            TestIngestProperties limits, TestIngestRoom room) {
        super(gate, receipts, ReceiptOperation.TEST_SYNC, TestSyncResult.class);
        this.gate = gate;
        this.rows = rows;
        this.ids = ids;
        this.codes = codes;
        this.attributes = attributes;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
        this.runs = runs;
        this.waivers = waivers;
        this.milestonePin = milestonePin;
        this.standings = standings;
        this.scopes = scopes;
        this.history = history;
        this.clock = clock;
        this.ingests = ingests;
        this.store = store;
        this.limits = limits;
        this.room = room;
    }

    /**
     * One case of the manifest as validated and normalized. An optional field that is null was not given, so an existing case
     * keeps its own; empty {@code tags} clear the tags of the case.
     */
    record ManifestCase(String kind, TestCaseKey testRef, String title, String purpose, @Nullable String preconditions,
            @Nullable String steps, @Nullable String expectedResult, @Nullable TestCasePriority priority,
            @Nullable String framework, @Nullable String path, @Nullable List<String> tags, boolean disabled) {
    }

    /** A declared rename as normalized. */
    record Rename(TestCaseKey from, TestCaseKey to) {
    }

    private record PendingUpdate(TestCaseRepository.Case existing, TestCaseRepository.Case merged,
            boolean selectorChanged, boolean reactivated) {
    }

    private record MilestoneSyncPlan(TestMilestones.Milestone milestone, boolean target,
            TestRunRepository.Summary summary, Map<String, TestCaseRepository.MilestoneLink> beforeLinks,
            List<String> toUnlink, boolean hasReactivated, boolean hasSelectorChange) {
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
        int requestedMilestones = (c.milestoneId() != null && !c.milestoneId().isBlank() ? 1 : 0)
                + (c.milestone() != null && !c.milestone().isBlank() ? 1 : 0)
                + (c.milestoneIds() == null ? 0 : c.milestoneIds().size())
                + (c.milestones() == null ? 0 : c.milestones().size());
        if (requestedMilestones > TestCaseSaveCommand.MAX_MILESTONES) {
            throw ValidationException.invalid("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(TestCaseSaveCommand.MAX_MILESTONES));
        }
        boolean unlinkMissing = Boolean.TRUE.equals(c.unlinkMissing());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("project_id", project.value())
                .text("milestone_id", c.milestoneId())
                .text("milestone", c.milestone())
                .text("milestone_ids", encodeList(c.milestoneIds()))
                .text("milestones", encodeList(c.milestones()))
                .text("unlink_missing", c.unlinkMissing() == null ? null : Boolean.toString(c.unlinkMissing()));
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
                throw new IllegalStateException("the cases of a manifest file are read before sync");
            }
            String ingestId = c.ingestId().strip();
            List<ManifestCase> cases = cases(c.fileCases(), IngestLimits.MAX_CASES);
            List<Rename> renames = renames(c.renames(), cases);
            String digest = manifestDigest(cases, renames);
            return new Prepared<>(payload.text("ingest_id", ingestId).text("manifest_sha256", digest)
                    .text("source_ref", sourceRef),
                    ctx -> fromFile(ctx, project, c, ingestId, cases, renames, unlinkMissing, sourceRef, digest));
        }
        List<ManifestCase> cases = cases(c.cases(), MAX_CASES);
        List<Rename> renames = renames(c.renames(), cases);
        String digest = manifestDigest(cases, renames);
        return new Prepared<>(payload.text("manifest_sha256", digest).text("source_ref", sourceRef),
                ctx -> execute(ctx, project, c, cases, renames, unlinkMissing, sourceRef, digest));
    }

    private TestSyncResult execute(WriteContext ctx, ProjectId project, TestSyncCommand c, List<ManifestCase> cases,
            List<Rename> renames, boolean unlinkMissing, @Nullable String sourceRef, String digest) {
        ctx.pinProject(rows, project);
        Project row = rows.project(project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), c.milestoneId(),
                c.milestone(), c.milestoneIds(), c.milestones());
        return sync(ctx, project, row, targets, cases, renames, unlinkMissing, sourceRef, digest);
    }

    private TestSyncResult stage(WriteContext ctx, ProjectId project, TestSyncCommand c,
            TestResultsOperation.Upload upload) {
        ctx.pinProject(rows, project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SYNC)));
        milestones.requireEnabled(project.value());
        if (store.getIfAvailable() == null) {
            throw ValidationException.invalid("upload", ValidationReason.TEST_INGEST_OFF);
        }
        List<TestMilestones.Milestone> targets = milestones.activeMilestones(project.value(), c.milestoneId(),
                c.milestone(), c.milestoneIds(), c.milestones());
        boolean unlinkMissing = Boolean.TRUE.equals(c.unlinkMissing());
        requireTargetsAllowed(ctx, targets, unlinkMissing);
        String stagedMilestone = targets.size() == 1 ? targets.getFirst().id() : null;
        List<String> msIds = targets.stream().map(TestMilestones.Milestone::id).toList();
        String encodedTargets = msIds.isEmpty() ? null : encodedTargets(c, msIds);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var staged = ingests.stagedManifest(project.value(), stagedMilestone, encodedTargets, unlinkMissing,
                ctx.author().value(), upload.sha256().hex(), upload.size()).filter(f -> f.purgeAfter().isAfter(now));
        if (staged.isPresent()) {
            return new TestSyncResult(WriteStatus.COMMITTED, project.value(), msIds, 0, 0, 0, 0, 0, 0, 0, null,
                    ctx.author().value(), ctx.login(), room.answer(staged.orElseThrow()));
        }
        room.require(project.value(), ctx.author().value(), upload.size());
        TestIngestRepository.Ingest file = new TestIngestRepository.Ingest(UUID.randomUUID().toString(), project.value(),
                stagedMilestone, null, upload.sha256().hex(), upload.size(), TestIngestFormat.MANIFEST_NDJSON,
                IngestLimits.PARSER_VERSION, TestIngestState.STAGED, null, null, ctx.author().value(), now,
                now.plus(limits.abandonAfter()), encodedTargets, unlinkMissing);
        ingests.insert(file);
        return new TestSyncResult(WriteStatus.COMMITTED, project.value(), msIds, 0, 0, 0, 0, 0, 0, 0, null,
                ctx.author().value(), ctx.login(), room.answer(file));
    }

    /**
     * The target milestones as a staged manifest keeps them. When they are too long to be kept, the refusal names the argument
     * that lists them and how many of these milestones one manifest can take, whichever of them are left out.
     */
    private static String encodedTargets(TestSyncCommand c, List<String> msIds) {
        String encoded = Objects.requireNonNull(encodeList(msIds));
        if (fitsStagedTargets(encoded)) {
            return encoded;
        }
        List<String> longestFirst = msIds.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        int most = msIds.size() - 1;
        while (most > 1 && !fitsStagedTargets(Objects.requireNonNull(encodeList(longestFirst.subList(0, most))))) {
            most--;
        }
        boolean byName = c.milestoneIds() == null || c.milestoneIds().isEmpty();
        throw ValidationException.invalid(byName ? "milestones" : "milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                Integer.toString(most));
    }

    private static boolean fitsStagedTargets(String encoded) {
        return encoded.codePointCount(0, encoded.length()) <= MAX_ENCODED_TARGETS;
    }

    private TestSyncResult fromFile(WriteContext ctx, ProjectId project, TestSyncCommand c, String ingestId,
            List<ManifestCase> cases, List<Rename> renames, boolean unlinkMissing, @Nullable String sourceRef,
            String digest) {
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
        boolean callerSuppliedTargets = (c.milestoneId() != null && !c.milestoneId().isBlank())
                || (c.milestone() != null && !c.milestone().isBlank())
                || (c.milestoneIds() != null && !c.milestoneIds().isEmpty())
                || (c.milestones() != null && !c.milestones().isEmpty());
        List<TestMilestones.Milestone> targets;
        if (callerSuppliedTargets) {
            targets = milestones.activeMilestones(project.value(), c.milestoneId(), c.milestone(), c.milestoneIds(),
                    c.milestones());
        } else if (file.targetMilestones() != null && !file.targetMilestones().isBlank()) {
            List<String> storedIds = decodeTargetMilestones(file.targetMilestones());
            targets = milestones.activeMilestones(project.value(), null, null, storedIds, null);
        } else {
            targets = milestones.activeMilestones(project.value(), file.milestoneId(), null, null, null);
        }
        boolean effectiveUnlinkMissing = c.unlinkMissing() != null ? unlinkMissing : file.unlinkMissing();
        TestSyncResult synced = sync(ctx, project, row, targets, cases, renames, effectiveUnlinkMissing, sourceRef, digest);
        if (file.state() == TestIngestState.STAGED) {
            ingests.markParsed(file.id(), IngestLimits.PARSER_VERSION, now.plus(limits.retention()));
        }
        return synced.withUpload(new WriteResult.TestResultsResult.Upload(file.id(), file.byteSize(), file.fileSha256(),
                file.format().name(), file.byteSize(), TestIngestState.PARSED.name(), null));
    }

    /**
     * The file of a manifest as {@code upload} declares it: 1 byte to the largest file and a SHA-256. Its format, when
     * given, is {@code MANIFEST_NDJSON}.
     */
    static TestResultsOperation.Upload upload(TestResultsCommand.UploadInput input) {
        if (input.format() != null) {
            Tokens.parse("upload.format", input.format(), new TestIngestFormat[] {TestIngestFormat.MANIFEST_NDJSON});
        }
        TestResultsOperation.Upload declared = TestResultsOperation.upload(new TestResultsCommand.UploadInput(
                input.size(), input.sha256(), TestIngestFormat.TEST_NDJSON.name()));
        return new TestResultsOperation.Upload(declared.size(), declared.sha256(), TestIngestFormat.MANIFEST_NDJSON);
    }

    /**
     * Refuses unlinking missing cases without a milestone or from CI, and milestones a CI caller may not write; shared by
     * staging an upload and by applying a sync.
     */
    private static void requireTargetsAllowed(WriteContext ctx, List<TestMilestones.Milestone> targets,
            boolean unlinkMissing) {
        if (unlinkMissing && targets.isEmpty()) {
            throw ValidationException.invalid("unlink_missing", ValidationReason.EXISTS_ONLY_FOR, "milestone_id");
        }
        if (unlinkMissing && ctx.ci() != null) {
            throw ValidationException.invalid("unlink_missing", ValidationReason.TEST_CASE_UNMET_PROTECTED,
                    "unlink_missing", "CI");
        }
        if (ctx.ci() != null) {
            for (TestMilestones.Milestone m : targets) {
                ctx.ci().requireMilestone(m.id());
            }
        }
    }

    private TestSyncResult sync(WriteContext ctx, ProjectId project, Project row,
            List<TestMilestones.Milestone> targets, List<ManifestCase> cases, List<Rename> renames,
            boolean unlinkMissing, @Nullable String sourceRef, String digest) {
        requireTargetsAllowed(ctx, targets, unlinkMissing);
        requireActiveKinds(cases);

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Map<String, ManifestCase> byHash = new LinkedHashMap<>();
        cases.forEach(m -> byHash.put(m.testRef().hash(), m));
        Set<String> wanted = new HashSet<>(byHash.keySet());
        renames.forEach(r -> wanted.add(r.from().hash()));
        Map<String, TestCaseRepository.Case> catalog = new HashMap<>(caseRepo.casesByRefHash(project.value(), wanted));

        // Compute catalog changes in memory first so Anti-Gaming checks run before any database mutation.
        CatalogDiff diff = diffCatalog(ctx, cases, catalog, now);
        Sync sync = new Sync(ctx, project, now, byHash, catalog, diff, renameSources(renames, catalog), unlinkMissing);
        List<MilestoneSyncPlan> plans = planMilestones(sync, targets);

        // Write phase: apply catalog updates, new cases, aliases, and milestone links after all checks pass.
        int updatedCases = applyUpdates(project, diff.pendingUpdatesById().values(), catalog);
        insertUnseen(ctx, project, row, diff.unseen(), catalog, now);
        int renamedCount = recordRenames(ctx, project, renames, catalog, now);

        // Sync target milestones and refresh scopes/standings across all affected active milestones.
        Map<String, ManifestCase> syncedByCaseId = new LinkedHashMap<>(cases.size());
        for (ManifestCase m : cases) {
            syncedByCaseId.put(catalog.get(m.testRef().hash()).id(), m);
        }
        LinkTally tally = new LinkTally();
        for (MilestoneSyncPlan plan : plans) {
            applyPlan(sync, plan, syncedByCaseId, tally);
        }
        int disabledCount = tally.disabled;

        List<String> msIds = targets.stream().map(TestMilestones.Milestone::id).toList();
        boolean anyChanged = !diff.unseen().isEmpty() || updatedCases > 0 || tally.linked > 0 || tally.unlinked > 0
                || renamedCount > 0 || tally.mutations > 0;
        Long historyId = null;
        if (anyChanged) {
            List<String> msNames = targets.stream().map(TestMilestones.Milestone::name).toList();
            ChangeSet changes = ChangeSet.empty()
                    .with("total_cases", null, Integer.toString(cases.size()))
                    .with("new_cases", null, Integer.toString(diff.unseen().size()))
                    .with("updated_cases", null, Integer.toString(updatedCases))
                    .with("linked", null, Integer.toString(tally.linked))
                    .with("unlinked", null, Integer.toString(tally.unlinked))
                    .with("renamed", null, Integer.toString(renamedCount))
                    .with("disabled", null, Integer.toString(disabledCount))
                    .withIfChanged("milestones", null, msNames.isEmpty() ? null : String.join(", ", msNames))
                    .with("manifest_sha256", null, digest)
                    .withIfChanged("source_ref", null, sourceRef);
            historyId = appendSyncHistory(ctx, project, targets, changes);
        }
        return new TestSyncResult(WriteStatus.COMMITTED, project.value(), msIds, cases.size(), diff.unseen().size(),
                updatedCases, tally.linked, tally.unlinked, renamedCount, disabledCount, historyId,
                ctx.author().value(), ctx.login(), null);
    }

    /** The state one sync carries from its in-memory checks into its writes. */
    private record Sync(WriteContext ctx, ProjectId project, Instant now, Map<String, ManifestCase> byHash,
            Map<String, TestCaseRepository.Case> catalog, CatalogDiff diff, Map<String, String> renamedFromToHash,
            boolean unlinkMissing) {
    }

    /** How the manifest changes the catalog, computed before anything is written. */
    private record CatalogDiff(List<ManifestCase> unseen, Map<String, PendingUpdate> pendingUpdatesById,
            Set<String> selectorChangedIds, Set<String> reactivatedIds,
            Map<String, ManifestCase> syncedExistingByCaseId) {
    }

    /** The link changes the sync made, counted across all milestones. */
    private static final class LinkTally {
        private int linked;
        private int unlinked;
        private int mutations;
        /** The links of the target milestones that this sync made disabled: new disabled links and enabled ones disabled. */
        private int disabled;
    }

    /** Validates every kind code against active TEST_CASE_KIND catalog before allocating counters. */
    private void requireActiveKinds(List<ManifestCase> cases) {
        CodeCatalog kindCatalog = codes.catalog(CodeGroup.TEST_CASE_KIND);
        for (int i = 0; i < cases.size(); i++) {
            kindCatalog.check("cases[" + i + "].kind", CodeValue.of(cases.get(i).kind()), null);
        }
    }

    /** Splits the manifest into new cases and metadata updates of existing ones, refusing a kind change. */
    private static CatalogDiff diffCatalog(WriteContext ctx, List<ManifestCase> cases,
            Map<String, TestCaseRepository.Case> catalog, Instant now) {
        CatalogDiff diff = new CatalogDiff(new ArrayList<>(), new LinkedHashMap<>(), new HashSet<>(), new HashSet<>(),
                new LinkedHashMap<>());
        for (int i = 0; i < cases.size(); i++) {
            ManifestCase m = cases.get(i);
            TestCaseRepository.Case existing = catalog.get(m.testRef().hash());
            if (existing == null) {
                diff.unseen().add(m);
            } else if (!Objects.equals(existing.testRef(), m.testRef().value())) {
                throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of(m.testRef().value()));
            } else {
                if (!Objects.equals(existing.kindCode(), m.kind())) {
                    throw ValidationException.invalid("cases[" + i + "].kind",
                            ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case");
                }
                diff.syncedExistingByCaseId().put(existing.id(), m);
                TestCaseRepository.Case merged = mergeMetadata(existing, m, ctx.author().value(), now);
                if (metadataChanged(existing, merged)) {
                    addUpdate(diff, existing, merged);
                }
            }
        }
        return diff;
    }

    private static void addUpdate(CatalogDiff diff, TestCaseRepository.Case existing, TestCaseRepository.Case merged) {
        boolean selectorChanged = !Objects.equals(existing.sourcePath(), merged.sourcePath())
                || !Objects.equals(existing.tags(), merged.tags())
                || existing.state() != merged.state();
        boolean reactivated = existing.state() != TestCaseState.ACTIVE
                && merged.state() == TestCaseState.ACTIVE;
        diff.pendingUpdatesById().put(existing.id(), new PendingUpdate(existing, merged, selectorChanged, reactivated));
        if (selectorChanged) {
            diff.selectorChangedIds().add(existing.id());
        }
        if (reactivated) {
            diff.reactivatedIds().add(existing.id());
        }
    }

    /** Maps explicit renames from existing catalog rows to their declared target test_ref hash. */
    private static Map<String, String> renameSources(List<Rename> renames,
            Map<String, TestCaseRepository.Case> catalog) {
        Map<String, String> renamedFromToHash = new LinkedHashMap<>();
        for (Rename r : renames) {
            TestCaseRepository.Case from = catalog.get(r.from().hash());
            if (from == null) {
                continue;
            }
            TestCaseRepository.Case existingTo = catalog.get(r.to().hash());
            if (existingTo != null && Objects.equals(from.id(), existingTo.id())) {
                continue;
            }
            renamedFromToHash.put(from.id(), r.to().hash());
        }
        return renamedFromToHash;
    }

    /**
     * Pins and checks every affected active milestone (target milestones + active milestones linked to selector-changed
     * cases) in canonical ascending milestone id order (Tier 9 lock order).
     */
    private List<MilestoneSyncPlan> planMilestones(Sync sync, List<TestMilestones.Milestone> targets) {
        Map<String, TestMilestones.Milestone> affectedById = new TreeMap<>();
        Set<String> targetMilestoneIds = new HashSet<>();
        for (TestMilestones.Milestone m : targets) {
            affectedById.put(m.id(), m);
            targetMilestoneIds.add(m.id());
        }
        Set<String> selectorChangedIds = sync.diff().selectorChangedIds();
        if (!selectorChangedIds.isEmpty()) {
            Set<String> extraIds = new HashSet<>();
            Set<String> guardedIds = new HashSet<>();
            for (Map.Entry<String, List<TestCaseRepository.CaseMilestone>> links : caseRepo.milestonesByCases(
                    sync.project().value(), selectorChangedIds).entrySet()) {
                boolean reactivated = sync.diff().reactivatedIds().contains(links.getKey());
                guardedIds.addAll(TestMilestones.recordsTouched(links.getValue(), reactivated));
                for (TestCaseRepository.CaseMilestone lm : links.getValue()) {
                    if (!targetMilestoneIds.contains(lm.milestoneId())) {
                        extraIds.add(lm.milestoneId());
                    }
                }
            }
            if (!sync.ctx().session().console()) {
                milestones.requireAccepting(sync.project().value(), guardedIds);
            }
            for (TestMilestones.Milestone extra : milestones.activeMilestonesByIds(sync.project().value(), extraIds)) {
                affectedById.putIfAbsent(extra.id(), extra);
            }
        }

        boolean gateOn = attributes.of(sync.project().value()).testGate();
        List<MilestoneSyncPlan> plans = new ArrayList<>(affectedById.size());
        for (TestMilestones.Milestone m : affectedById.values()) {
            plans.add(planMilestone(sync, m, targetMilestoneIds.contains(m.id()), gateOn));
        }
        return plans;
    }

    private MilestoneSyncPlan planMilestone(Sync sync, TestMilestones.Milestone m, boolean isTarget, boolean gateOn) {
        String project = sync.project().value();
        CatalogDiff diff = sync.diff();
        TestRunRepository.Summary summary = runs.ensureSummary(project, m.id());
        milestonePin.pin(project, m.id());
        Map<String, TestCaseRepository.MilestoneLink> beforeLinks = caseRepo.milestoneLinks(project, m.id());
        List<String> toUnlink = new ArrayList<>();
        List<String> newlyDisabled = new ArrayList<>();
        boolean hasSelectorChangeInM = false;
        boolean hasReactivatedInM = false;
        for (Map.Entry<String, TestCaseRepository.MilestoneLink> e : beforeLinks.entrySet()) {
            String cid = e.getKey();
            if (!e.getValue().disabled() && diff.selectorChangedIds().contains(cid)) {
                hasSelectorChangeInM = true;
            }
            if (diff.reactivatedIds().contains(cid)) {
                hasReactivatedInM = true;
            }
            if (isTarget) {
                ManifestCase incoming = diff.syncedExistingByCaseId().get(cid);
                if (incoming == null) {
                    if (sync.unlinkMissing() || sync.renamedFromToHash().containsKey(cid)) {
                        toUnlink.add(cid);
                    }
                } else if (incoming.disabled() && !e.getValue().disabled()) {
                    newlyDisabled.add(cid);
                }
            }
        }

        // Anti-Gaming checks for non-console channels (authors and CI) run before any DB mutation.
        if (!sync.ctx().session().console()
                && (!toUnlink.isEmpty() || !newlyDisabled.isEmpty() || hasSelectorChangeInM)) {
            Map<String, TestStanding> curStandings = standings.of(project, m.id());
            if (isTarget) {
                requireNoUnmetLoss(sync, m, gateOn, toUnlink, newlyDisabled, curStandings);
            }
            List<TestCaseRepository.Case> afterEnabled = simulateEnabledAfter(project, m.id(), isTarget,
                    beforeLinks, diff.syncedExistingByCaseId(), diff.pendingUpdatesById(), sync.catalog(),
                    diff.unseen(), toUnlink, sync.now(), sync.ctx().author().value());
            TestScopes.ScopeReduction reduction = scopes.checkMilestoneReduction(project, m.id(),
                    afterEnabled, curStandings);
            if (reduction.blocks()) {
                throw ValidationException.invalid(toUnlink.isEmpty() ? "cases" : unlinkingOption(sync),
                        ValidationReason.TEST_SCOPE_REDUCED,
                        Integer.toString(reduction.unmetLost()), Integer.toString(reduction.beforeSize()),
                        Integer.toString(reduction.afterSize()));
            }
        }
        return new MilestoneSyncPlan(m, isTarget, summary, beforeLinks, List.copyOf(toUnlink),
                hasReactivatedInM, hasSelectorChangeInM);
    }

    /** The option of the call that unlinks cases the manifest does not hold: {@code unlink_missing}, or else {@code renames}. */
    private static String unlinkingOption(Sync sync) {
        return sync.unlinkMissing() ? "unlink_missing" : "renames";
    }

    /**
     * Refuses disabling or unlinking (renaming included) a case of a target milestone that is unmet: by its standing, or for an
     * open issue or task that a reviewer returned after its last result ({@link TestScopes#unmetSinceReturn}). The path of the
     * refusal tells the file from the call: {@code cases} for what the manifest says, the option for what the call asked.
     */
    private void requireNoUnmetLoss(Sync sync, TestMilestones.Milestone m, boolean gateOn,
            List<String> toUnlink, List<String> newlyDisabled, Map<String, TestStanding> curStandings) {
        Set<String> unmet = gateOn ? unmetOf(sync, m, toUnlink, newlyDisabled, curStandings) : Set.of();
        for (String cid : newlyDisabled) {
            if (unmet.contains(cid)) {
                throw ValidationException.invalid("cases", ValidationReason.TEST_CASE_UNMET_PROTECTED,
                        cid, m.name());
            }
        }
        for (String cid : toUnlink) {
            String toHash = sync.renamedFromToHash().get(cid);
            if (toHash != null) {
                boolean safeRename = isSafeRenameTarget(toHash, sync.byHash(), sync.catalog(), curStandings);
                if (!safeRename && (sync.ctx().ci() != null || unmet.contains(cid))) {
                    throw ValidationException.invalid("renames",
                            ValidationReason.TEST_CASE_UNMET_PROTECTED, cid, m.name());
                }
            } else if (unmet.contains(cid)) {
                throw ValidationException.invalid("unlink_missing", ValidationReason.TEST_CASE_UNMET_PROTECTED,
                        cid, m.name());
            }
        }
    }

    private Set<String> unmetOf(Sync sync, TestMilestones.Milestone m, List<String> toUnlink,
            List<String> newlyDisabled, Map<String, TestStanding> curStandings) {
        Set<String> leaving = new HashSet<>(toUnlink);
        leaving.addAll(newlyDisabled);
        Set<String> unmet = new HashSet<>(scopes.unmetSinceReturn(sync.project().value(), m.id(), leaving));
        leaving.stream().filter(cid -> !curStandings.getOrDefault(cid, TestStanding.NOT_RUN).satisfied())
                .forEach(unmet::add);
        return unmet;
    }

    /** Writes the metadata updates of existing cases; returns how many. */
    private int applyUpdates(ProjectId project, Collection<PendingUpdate> pendingUpdates,
            Map<String, TestCaseRepository.Case> catalog) {
        int updatedCases = 0;
        for (PendingUpdate pending : pendingUpdates) {
            if (!caseRepo.updateCase(pending.merged(), pending.existing().version())) {
                long currentVersion = caseRepo.findCase(project.value(), pending.existing().id())
                        .map(TestCaseRepository.Case::version).orElse(-1L);
                throw Rows.versionConflict("test_case", pending.existing().id(),
                        pending.existing().version(), currentVersion);
            }
            catalog.put(Objects.requireNonNull(pending.merged().testRefHash()), pending.merged());
            updatedCases++;
        }
        return updatedCases;
    }

    /** Allocates numbers for the new cases, per kind in kind order, and inserts them. */
    private void insertUnseen(WriteContext ctx, ProjectId project, Project row, List<ManifestCase> unseen,
            Map<String, TestCaseRepository.Case> catalog, Instant now) {
        if (unseen.isEmpty()) {
            return;
        }
        long firstCaseNo = ids.nextTestCaseNos(row.code(), unseen.size());
        Map<String, Integer> kindCounts = new TreeMap<>();
        for (ManifestCase m : unseen) {
            kindCounts.merge(m.kind(), 1, Integer::sum);
        }
        Map<String, Long> kindCursor = new HashMap<>();
        for (Map.Entry<String, Integer> entry : kindCounts.entrySet()) {
            kindCursor.put(entry.getKey(),
                    ids.nextTestCaseKindNos(project.value(), entry.getKey(), entry.getValue()));
        }
        List<TestCaseRepository.Case> added = new ArrayList<>(unseen.size());
        for (int i = 0; i < unseen.size(); i++) {
            ManifestCase m = unseen.get(i);
            long kindSeq = kindCursor.get(m.kind());
            kindCursor.put(m.kind(), kindSeq + 1L);
            long caseNo = firstCaseNo + i;
            String id = TestCaseId.of(row.code(), m.kind(), kindSeq).value();
            added.add(new TestCaseRepository.Case(id, project.value(), m.kind(), kindSeq, caseNo, m.title(),
                    m.purpose(), m.preconditions(), m.steps(), m.expectedResult(), m.priority(),
                    m.testRef().value(), m.testRef().hash(), m.testRef().hash(), m.framework(), m.path(),
                    TestCaseText.joinedTags(m.tags()), null, TestCaseState.ACTIVE, 0L, ctx.author().value(), now,
                    ctx.author().value(), now));
        }
        caseRepo.insertCases(added);
        added.forEach(c -> catalog.put(Objects.requireNonNull(c.testRefHash()), c));
    }

    /** Records explicit renames as aliases; returns how many were recorded. */
    private int recordRenames(WriteContext ctx, ProjectId project, List<Rename> renames,
            Map<String, TestCaseRepository.Case> catalog, Instant now) {
        List<TestCaseRepository.Alias> aliases = new ArrayList<>();
        for (Rename r : renames) {
            TestCaseRepository.Case from = catalog.get(r.from().hash());
            TestCaseRepository.Case to = catalog.get(r.to().hash());
            if (from != null && to != null && !Objects.equals(from.id(), to.id())) {
                aliases.add(new TestCaseRepository.Alias(from.id(), to.id()));
            }
        }
        return aliases.isEmpty() ? 0 : caseRepo.insertAliases(project.value(), aliases, ctx.author().value(), now);
    }

    /** Writes the links of one planned milestone and refreshes its scope and standings when it changed. */
    private void applyPlan(Sync sync, MilestoneSyncPlan plan, Map<String, ManifestCase> syncedByCaseId,
            LinkTally tally) {
        String milestoneId = plan.milestone().id();
        boolean milestoneChanged = plan.hasReactivated() || plan.hasSelectorChange();
        if (plan.target()) {
            milestoneChanged |= syncTargetLinks(sync, plan, syncedByCaseId, tally);
        }
        if (plan.hasReactivated()) {
            relinkReactivated(sync, plan, syncedByCaseId);
        }
        if (milestoneChanged) {
            scopes.refreshMilestone(sync.project().value(), milestoneId);
            standings.refreshSummary(sync.project().value(), milestoneId);
        }
    }

    /** Links, re-enables, disables and unlinks the cases of a target milestone; true when any link changed. */
    private boolean syncTargetLinks(Sync sync, MilestoneSyncPlan plan, Map<String, ManifestCase> syncedByCaseId,
            LinkTally tally) {
        String project = sync.project().value();
        String milestoneId = plan.milestone().id();
        String author = sync.ctx().author().value();
        Instant now = sync.now();
        boolean changed = false;
        List<TestCaseRepository.MilestoneLink> toInsert = new ArrayList<>();
        for (Map.Entry<String, ManifestCase> e : syncedByCaseId.entrySet()) {
            String cid = e.getKey();
            boolean disabled = e.getValue().disabled();
            TestCaseRepository.MilestoneLink prev = plan.beforeLinks().get(cid);
            if (prev == null) {
                toInsert.add(new TestCaseRepository.MilestoneLink(project, cid, milestoneId, disabled,
                        plan.summary().publishSeq(), author, now));
                tally.linked++;
                if (disabled) {
                    tally.disabled++;
                }
                changed = true;
            } else if (prev.disabled() != disabled) {
                long nextLinkedSeq = !disabled ? plan.summary().publishSeq() : prev.linkedSeq();
                caseRepo.updateMilestoneLink(project, cid, milestoneId, disabled, nextLinkedSeq, author, now);
                tally.mutations++;
                changed = true;
                if (disabled) {
                    tally.disabled++;
                    waivers.expireStandingOfCase(project, milestoneId, cid, author, now, "disabled in manifest");
                }
            }
        }
        if (!toInsert.isEmpty()) {
            caseRepo.linkCases(toInsert);
        }
        if (!plan.toUnlink().isEmpty()) {
            tally.unlinked += caseRepo.unlinkCases(project, milestoneId, plan.toUnlink());
            runs.deleteCaseStates(project, milestoneId, plan.toUnlink());
            for (String cid : plan.toUnlink()) {
                waivers.expireStandingOfCase(project, milestoneId, cid, author, now,
                        sync.renamedFromToHash().containsKey(cid) ? "renamed in manifest" : "unlinked in sync");
            }
            changed = true;
        }
        return changed;
    }

    /** Re-links each reactivated case of the milestone at the current publish sequence with a fresh state. */
    private void relinkReactivated(Sync sync, MilestoneSyncPlan plan, Map<String, ManifestCase> syncedByCaseId) {
        String project = sync.project().value();
        String milestoneId = plan.milestone().id();
        String author = sync.ctx().author().value();
        for (String cid : sync.diff().reactivatedIds()) {
            TestCaseRepository.MilestoneLink prev = plan.beforeLinks().get(cid);
            if (prev != null) {
                boolean effectiveDisabled = plan.target() && syncedByCaseId.containsKey(cid)
                        ? syncedByCaseId.get(cid).disabled() : prev.disabled();
                caseRepo.updateMilestoneLink(project, cid, milestoneId, effectiveDisabled,
                        plan.summary().publishSeq(), author, sync.now());
                runs.deleteCaseState(project, milestoneId, cid);
                waivers.expireStandingOfCase(project, milestoneId, cid, author, sync.now(), "test case reactivated");
            }
        }
    }

    /**
     * Appends the sync to the history of the plan of each target milestone (the milestone is the row's id and owner, so the
     * row stays a row of that milestone whatever links change later), or of the catalog of the project without one; the
     * first id. A sync changes many cases at once, so its row is of the plan and not of one case.
     */
    private long appendSyncHistory(WriteContext ctx, ProjectId project, List<TestMilestones.Milestone> targets,
            ChangeSet changes) {
        if (targets.isEmpty()) {
            return ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN, project.value(),
                    HistoryOp.EDIT, changes).withOwner(project.value()).withProject(project.value()));
        }
        long historyId = 0L;
        for (int i = 0; i < targets.size(); i++) {
            TestMilestones.Milestone target = targets.get(i);
            long hid = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN,
                    target.id(), HistoryOp.EDIT, changes).withOwner(target.id())
                    .withProject(project.value()));
            if (i == 0) {
                historyId = hid;
            }
        }
        return historyId;
    }

    /**
     * Whether the case a rename names takes over what the renamed case still owes the milestone: the target is in the
     * manifest and active, and it has not met the milestone, so the milestone stays unmet until the target passes. A target
     * that the milestone already holds unmet is such a case too; one that has passed or is waived would turn the unmet
     * renamed case into a met one.
     */
    private static boolean isSafeRenameTarget(String toHash, Map<String, ManifestCase> byHash,
            Map<String, TestCaseRepository.Case> catalog, Map<String, TestStanding> curStandings) {
        ManifestCase targetIncoming = byHash.get(toHash);
        if (targetIncoming == null || targetIncoming.disabled()) {
            return false;
        }
        TestCaseRepository.Case targetExisting = catalog.get(toHash);
        return targetExisting == null
                || !curStandings.getOrDefault(targetExisting.id(), TestStanding.NOT_RUN).satisfied();
    }

    private List<TestCaseRepository.Case> simulateEnabledAfter(String project, String milestoneId, boolean isTarget,
            Map<String, TestCaseRepository.MilestoneLink> beforeLinks,
            Map<String, ManifestCase> syncedExistingByCaseId, Map<String, PendingUpdate> pendingUpdatesById,
            Map<String, TestCaseRepository.Case> catalogByHash, List<ManifestCase> unseen, List<String> toUnlink,
            Instant now, String actor) {
        Set<String> unlinked = new HashSet<>(toUnlink);
        Map<String, TestCaseRepository.Case> byId = new LinkedHashMap<>();
        for (TestCaseRepository.Case c : caseRepo.enabledCasesOfMilestone(project, milestoneId)) {
            if (isTarget && unlinked.contains(c.id())) {
                continue;
            }
            if (isTarget) {
                ManifestCase incoming = syncedExistingByCaseId.get(c.id());
                if (incoming != null && incoming.disabled()) {
                    continue;
                }
            }
            PendingUpdate pending = pendingUpdatesById.get(c.id());
            byId.put(c.id(), pending != null ? pending.merged() : c);
        }
        for (PendingUpdate pending : pendingUpdatesById.values()) {
            if (!pending.reactivated()) {
                continue;
            }
            String cid = pending.merged().id();
            if (isTarget && unlinked.contains(cid)) {
                continue;
            }
            TestCaseRepository.MilestoneLink link = beforeLinks.get(cid);
            ManifestCase incoming = isTarget ? syncedExistingByCaseId.get(cid) : null;
            boolean enabledAfter = incoming != null ? !incoming.disabled() : (link != null && !link.disabled());
            if (enabledAfter) {
                byId.put(cid, pending.merged());
            }
        }
        if (isTarget) {
            for (Map.Entry<String, ManifestCase> e : syncedExistingByCaseId.entrySet()) {
                String cid = e.getKey();
                if (!e.getValue().disabled() && !unlinked.contains(cid) && !byId.containsKey(cid)) {
                    PendingUpdate pending = pendingUpdatesById.get(cid);
                    TestCaseRepository.Case candidate = pending != null ? pending.merged()
                            : catalogByHash.get(e.getValue().testRef().hash());
                    if (candidate != null && candidate.state() == TestCaseState.ACTIVE) {
                        byId.put(cid, candidate);
                    }
                }
            }
            for (ManifestCase m : unseen) {
                if (!m.disabled()) {
                    String tempId = "__unseen:" + m.testRef().hash();
                    byId.put(tempId, new TestCaseRepository.Case(tempId, project, m.kind(), 0L, 0L, m.title(),
                            m.purpose(), m.preconditions(), m.steps(), m.expectedResult(), m.priority(),
                            m.testRef().value(), m.testRef().hash(), m.testRef().hash(), m.framework(), m.path(),
                            TestCaseText.joinedTags(m.tags()), null, TestCaseState.ACTIVE, 0L, actor, now, actor, now));
                }
            }
        }
        return List.copyOf(byId.values());
    }

    private static TestCaseRepository.Case mergeMetadata(TestCaseRepository.Case existing, ManifestCase m,
            String actor, Instant now) {
        return new TestCaseRepository.Case(existing.id(), existing.projectId(), existing.kindCode(), existing.kindSeq(),
                existing.caseNo(), m.title(), m.purpose(),
                m.preconditions() != null ? m.preconditions() : existing.preconditions(),
                m.steps() != null ? m.steps() : existing.steps(),
                m.expectedResult() != null ? m.expectedResult() : existing.expectedResult(),
                m.priority() != null ? m.priority() : existing.priority(),
                existing.testRef(), existing.testRefHash(), existing.testRefKey(),
                m.framework() != null ? m.framework() : existing.framework(),
                m.path() != null ? m.path() : existing.sourcePath(),
                m.tags() != null ? TestCaseText.joinedTags(m.tags()) : existing.tags(),
                existing.priorId(), TestCaseState.ACTIVE, existing.version() + 1L, existing.createdBy(),
                existing.createdAt(), actor, now);
    }

    private static boolean metadataChanged(TestCaseRepository.Case a, TestCaseRepository.Case b) {
        return !Objects.equals(a.title(), b.title())
                || !Objects.equals(a.purpose(), b.purpose())
                || !Objects.equals(a.preconditions(), b.preconditions())
                || !Objects.equals(a.steps(), b.steps())
                || !Objects.equals(a.expectedResult(), b.expectedResult())
                || a.priority() != b.priority()
                || !Objects.equals(a.framework(), b.framework())
                || !Objects.equals(a.sourcePath(), b.sourcePath())
                || !Objects.equals(a.tags(), b.tags())
                || a.state() != b.state();
    }

    /**
     * Deterministic digest of a v2 manifest, independent of input order. Tags that were not given and tags given empty sync
     * differently, so they digest differently.
     */
    static String manifestDigest(List<ManifestCase> cases, List<Rename> renames) {
        StringBuilder text = new StringBuilder();
        TestResultRows.appendField(text, Integer.toString(cases.size()));
        cases.stream().sorted(Comparator.comparing(m -> m.testRef().value())).forEach(m -> {
            TestResultRows.appendField(text, "case");
            TestResultRows.appendField(text, m.kind());
            TestResultRows.appendField(text, m.testRef().value());
            TestResultRows.appendField(text, m.disabled() ? "1" : "0");
            TestResultRows.appendField(text, m.title());
            TestResultRows.appendField(text, m.purpose());
            TestResultRows.appendField(text, m.preconditions());
            TestResultRows.appendField(text, m.steps());
            TestResultRows.appendField(text, m.expectedResult());
            TestResultRows.appendField(text, m.priority() == null ? null : m.priority().token());
            TestResultRows.appendField(text, m.framework());
            TestResultRows.appendField(text, m.path());
            TestResultRows.appendField(text, encodeList(m.tags()));
        });
        TestResultRows.appendField(text, Integer.toString(renames.size()));
        renames.stream().sorted(Comparator.comparing((Rename r) -> r.from().value()).thenComparing(r -> r.to().value()))
                .forEach(r -> {
                    TestResultRows.appendField(text, "rename");
                    TestResultRows.appendField(text, r.from().value());
                    TestResultRows.appendField(text, r.to().value());
                });
        return TestResultRows.digest(text);
    }

    private static List<ManifestCase> cases(@Nullable List<TestSyncCommand.@Nullable CaseInput> input, int max) {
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
            String kind = TestCaseText.requiredKindCode(c.kind(), path + ".kind");
            TestCaseKey ref = TestCaseKey.of(c.testRef(), path + ".test_ref");
            if (!seen.add(ref.value())) {
                throw ValidationException.invalid(path + ".test_ref", ValidationReason.TEST_KEY_TWICE, ref.value());
            }
            String title = TestCaseText.requiredTitle(c.title(), path + ".title");
            String purpose = TestCaseText.requiredPurpose(c.purpose(), path + ".purpose");
            String preconditions = TestCaseText.optionalMultiLine(c.preconditions(), path + ".preconditions",
                    TestCaseText.MAX_PRECONDITIONS);
            String steps = TestCaseText.optionalMultiLine(c.steps(), path + ".steps", TestCaseText.MAX_STEPS);
            String expectedResult = TestCaseText.optionalMultiLine(c.expectedResult(), path + ".expected_result",
                    TestCaseText.MAX_EXPECTED_RESULT);
            TestCasePriority priority = TestCaseText.optionalPriority(c.priority(), path + ".priority");
            out.add(new ManifestCase(kind, ref, title, purpose, preconditions, steps, expectedResult, priority,
                    TestCaseText.optionalSingleLine(c.framework(), path + ".framework", TestCaseText.MAX_FRAMEWORK),
                    TestCaseText.optionalSingleLine(c.path(), path + ".path", TestCaseText.MAX_PATH),
                    TestCaseText.tags(path + ".tags", c.tags()), Boolean.TRUE.equals(c.disabled())));
        }
        return List.copyOf(out);
    }

    private static List<Rename> renames(@Nullable List<TestSyncCommand.@Nullable RenameInput> input,
            List<ManifestCase> cases) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        if (input.size() > MAX_RENAMES) {
            throw ValidationException.invalid("renames", ValidationReason.MUST_HOLD_ITEMS, "0",
                    Integer.toString(MAX_RENAMES));
        }
        Set<String> refs = new HashSet<>();
        cases.forEach(m -> refs.add(m.testRef().value()));
        List<Rename> out = new ArrayList<>(input.size());
        // Several old keys may name one new key: the runs of a parameterized test folded into one case. Each old case keeps
        // one alias (the key of test_case_alias is the old case), so only a repeated old key is refused.
        Set<String> from = new HashSet<>();
        for (int i = 0; i < input.size(); i++) {
            TestSyncCommand.RenameInput r = input.get(i);
            String path = "renames[" + i + "]";
            if (r == null) {
                throw ValidationException.invalid(path, ValidationReason.REQUIRED);
            }
            TestCaseKey old = TestCaseKey.of(r.from(), path + ".from");
            TestCaseKey now = TestCaseKey.of(r.to(), path + ".to");
            if (Objects.equals(old.value(), now.value())) {
                throw ValidationException.invalid(path + ".from", ValidationReason.MUST_DIFFER_FROM, path + ".to");
            }
            if (refs.contains(old.value())) {
                throw ValidationException.invalid(path + ".from", ValidationReason.TEST_KEY_TWICE, old.value());
            }
            if (!refs.contains(now.value())) {
                throw ValidationException.invalid(path + ".to", ValidationReason.EXISTS_ONLY_FOR, "cases");
            }
            if (!from.add(old.value())) {
                throw ValidationException.invalid(path + ".from", ValidationReason.LISTED_TWICE, old.value());
            }
            out.add(new Rename(old, now));
        }
        return List.copyOf(out);
    }

    /** Encodes a list unambiguously with length prefixes so ["a,b"] and ["a","b"] never collide in receipt digests. */
    static @Nullable String encodeList(@Nullable List<? extends @Nullable String> items) {
        if (items == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(items.size()).append(':');
        for (String item : items) {
            if (item == null) {
                sb.append("null;");
            } else {
                sb.append(item.length()).append(':').append(item).append(';');
            }
        }
        return sb.toString();
    }

    /** Decodes a list encoded by {@link #encodeList(List)} losslessly; throws on malformed input. */
    static List<@Nullable String> decodeList(String encoded) {
        int colon = encoded.indexOf(':');
        if (colon <= 0) {
            throw new IllegalStateException("Malformed encoded list: missing item count");
        }
        int count = parseNonNegativeInt(encoded, 0, colon, "item count");
        List<@Nullable String> out = new ArrayList<>(count);
        int pos = colon + 1;
        for (int i = 0; i < count; i++) {
            if (encoded.startsWith("null;", pos)) {
                out.add(null);
                pos += 5;
                continue;
            }
            int nextColon = encoded.indexOf(':', pos);
            if (nextColon <= pos) {
                throw new IllegalStateException("Malformed encoded list: missing item length");
            }
            int len = parseNonNegativeInt(encoded, pos, nextColon, "item length");
            int start = nextColon + 1;
            if (len > encoded.length() - start) {
                throw new IllegalStateException("Malformed encoded list: truncated item");
            }
            int end = start + len;
            if (end >= encoded.length() || encoded.charAt(end) != ';') {
                throw new IllegalStateException("Malformed encoded list: missing item terminator");
            }
            out.add(encoded.substring(start, end));
            pos = end + 1;
        }
        if (pos != encoded.length()) {
            throw new IllegalStateException("Malformed encoded list: trailing content");
        }
        return out;
    }

    private static List<String> decodeTargetMilestones(String encoded) {
        List<@Nullable String> ids = decodeList(encoded);
        List<String> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new IllegalStateException("Malformed encoded target_milestones: blank item");
            }
            out.add(id);
        }
        return List.copyOf(out);
    }

    private static int parseNonNegativeInt(String text, int start, int end, String label) {
        for (int i = start; i < end; i++) {
            char ch = text.charAt(i);
            if (ch < '0' || ch > '9') {
                throw new IllegalStateException("Malformed encoded list: invalid " + label);
            }
        }
        try {
            return Integer.parseInt(text, start, end, 10);
        } catch (NumberFormatException overflow) {
            throw new IllegalStateException("Malformed encoded list: " + label + " out of range", overflow);
        }
    }

    /**
     * An optional text, trimmed, refused when it is longer than {@code max} characters or holds what the database cannot store
     * as it is: a NUL or half of a surrogate pair.
     */
    static @Nullable String limited(String path, @Nullable String raw, int max) {
        String value = raw == null || raw.isBlank() ? null : raw.strip();
        if (value == null) {
            return null;
        }
        value.codePoints().filter(ResultMessage::unstorable).findFirst().ifPresent(cp -> {
            throw ValidationException.invalid(path, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(cp));
        });
        if (value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return value;
    }
}
