// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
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
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.VisibleText;

class TestSyncOperationBoundaryUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    private static <T> ObjectProvider<T> provider(T bean) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return bean;
            }

            @Override
            public T getObject() {
                return bean;
            }

            @Override
            public T getIfAvailable() {
                return bean;
            }

            @Override
            public T getIfUnique() {
                return bean;
            }
        };
    }

    private static CodeCatalog unitCatalog() {
        CommonCode unit = new CommonCode(CodeGroup.TEST_CASE_KIND, CodeValue.of("UNIT"),
                "단위", "Unit", null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL, AuthorId.OWNER);
        return new CodeCatalog(CodeGroup.TEST_CASE_KIND, List.of(unit));
    }

    private static WriteContext authorCtx() {
        return new WriteContext(new GateSession(AuthorId.of("claude:a"), Channel.AUTHOR),
                Reason.of("sync reason text"), OperationKey.parse(UUID.randomUUID().toString()));
    }

    /** Twenty target milestones: 19 with ids of 198 characters (3860 characters encoded) and one of {@code lastId}. */
    private static List<TestMilestones.Milestone> targets(int lastId) {
        return IntStream.range(0, 20).mapToObj(i -> new TestMilestones.Milestone(
                "m".repeat((i < 19 ? 198 : lastId) - 2) + (10 + i), "v" + i)).toList();
    }

    private static TestSyncCommand stagedFor(@Nullable List<String> ids, @Nullable List<String> names,
            TestResultsCommand.UploadInput up) {
        return new TestSyncCommand("op-sync-targets", "p1", null, null, ids, names, null, null, null, up, null, null,
                "sync reason text");
    }

    private static WriteContext ciCtx(CiCaller ci) {
        return new WriteContext(GateSession.ci(ci), Reason.of("sync reason text"),
                OperationKey.parse(UUID.randomUUID().toString()));
    }

    @Test
    @DisplayName("TestSyncOperation enforces beginUpload and sync CI/unlink_missing guards, fromFile target resolution, and hash collision refusal")
    void uploadCiGuardsFromFileTargetsAndCollisionRefusal() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository caseRepo = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);

        TestSyncOperation op = new TestSyncOperation(gate, receipts, rows, ids, codes, attributes, milestones,
                caseRepo, runs, waivers, milestonePin, standings, scopes, history, CLOCK, ingests,
                provider(store), TestIngestProperties.defaults(), room);

        Project proj = mock(Project.class);
        when(proj.id()).thenReturn(ProjectId.of("p1"));
        when(proj.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(proj);
        ProjectAttributes attrs = mock(ProjectAttributes.class);
        when(attrs.testGate()).thenReturn(false);
        when(attributes.of("p1")).thenReturn(attrs);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(unitCatalog());
        TestMilestones.Milestone ms1 = new TestMilestones.Milestone("ms1", "1.0");

        // 1. beginUpload with unlinkMissing=true and empty targets -> EXISTS_ONLY_FOR
        TestResultsCommand.UploadInput up = new TestResultsCommand.UploadInput(128L, "a".repeat(64), "MANIFEST_NDJSON");
        when(milestones.activeMilestones(eq("p1"), any(), any(), any(), any())).thenReturn(List.of());
        TestSyncCommand badUnlinkUp = new TestSyncCommand("op-sync-1", "p1", null, null, null, null, Boolean.TRUE,
                null, null, up, null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(badUnlinkUp).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        // Targets of 4000 encoded characters are kept; one more is refused before any row is written, naming the argument.
        when(milestones.activeMilestones(eq("p1"), any(), any(), eq(List.of("fits")), any())).thenReturn(targets(135));
        when(milestones.activeMilestones(eq("p1"), any(), any(), eq(List.of("long")), any())).thenReturn(targets(136));
        when(milestones.activeMilestones(eq("p1"), any(), any(), any(), eq(List.of("long")))).thenReturn(targets(136));
        op.prepare(stagedFor(List.of("fits"), null, up)).execute().apply(authorCtx());
        org.mockito.ArgumentCaptor<TestIngestRepository.Ingest> kept = org.mockito.ArgumentCaptor.captor();
        verify(ingests).insert(kept.capture());
        assertThat(kept.getValue().targetMilestones()).hasSize(TestSyncOperation.MAX_ENCODED_TARGETS);
        clearInvocations(ingests);
        assertThatThrownBy(() -> op.prepare(stagedFor(List.of("long"), null, up)).execute().apply(authorCtx()))
                .satisfies(refusal("milestone_ids", ValidationReason.MUST_HOLD_ITEMS, "1", "19"));
        assertThatThrownBy(() -> op.prepare(stagedFor(null, List.of("long"), up)).execute().apply(authorCtx()))
                .satisfies(refusal("milestones", ValidationReason.MUST_HOLD_ITEMS, "1", "19"));
        verify(ingests, never()).insert(any());

        // 2. beginUpload with CI context and unlinkMissing=true -> TEST_CASE_UNMET_PROTECTED
        CiCaller ci = mock(CiCaller.class);
        when(ci.authorId()).thenReturn(AuthorId.of("ci:tok"));
        when(milestones.activeMilestones(eq("p1"), eq("ms1"), any(), any(), any())).thenReturn(List.of(ms1));
        TestSyncCommand ciUnlinkUp = new TestSyncCommand("op-sync-2", "p1", "ms1", null, null, null, Boolean.TRUE,
                null, null, up, null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(ciUnlinkUp).execute().apply(ciCtx(ci)))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        // 3. beginUpload with CI context and unlinkMissing=false calls ci.requireMilestone
        when(ingests.stagedManifest(anyString(), any(), any(), eq(false), anyString(), anyString(), anyLong()))
                .thenReturn(Optional.empty());
        when(room.answer(any())).thenReturn(new WriteResult.TestResultsResult.Upload("ing-1", 128L, "a".repeat(64),
                "MANIFEST_NDJSON", 0L, "STAGED", null));
        TestSyncCommand ciOkUp = new TestSyncCommand("op-sync-3", "p1", "ms1", null, null, null, Boolean.FALSE,
                null, null, up, null, null, "sync reason text");
        TestSyncResult upRes = op.prepare(ciOkUp).execute().apply(ciCtx(ci));
        assertThat(upRes.milestoneIds()).containsExactly("ms1");
        verify(ci).requireMilestone("ms1");

        // 4. Inline sync with CI context and unlinkMissing=true -> TEST_CASE_UNMET_PROTECTED
        TestSyncCommand.CaseInput ciCase = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t1", "T1", "Purpose 1",
                "Pre 1", "Step 1", "Exp 1", "P1", "junit5", "A.java", List.of("fast"), Boolean.FALSE);
        TestSyncCommand ciInlineUnlink = new TestSyncCommand("op-sync-4", "p1", "ms1", null, null, null, Boolean.TRUE,
                List.of(ciCase), null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(ciInlineUnlink).execute().apply(ciCtx(ci)))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        // 5. Hash collision on test_ref triggers ConflictCode.DUPLICATE_KEY
        TestCaseKey k = TestCaseKey.of("pkg.A.t1", "test_ref");
        TestCaseRepository.Case colliding = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "Other", "Other purpose", null, null, null, null, "pkg.A.other", k.hash(), k.hash(), "junit5",
                "Other.java", null, null, TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any())).thenReturn(Map.of(k.hash(), colliding));
        TestSyncCommand collisionCmd = new TestSyncCommand("op-sync-5", "p1", null, null, null, null, Boolean.FALSE,
                List.of(ciCase), null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(collisionCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ConflictException.class, e ->
                        assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));

        // 6. fromFile with fallback file.milestoneId() + callerSuppliedTargets override + metadata updates
        TestIngestRepository.Ingest stagedFile = new TestIngestRepository.Ingest("ing-9", "p1", "ms1", null,
                "b".repeat(64), 64L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), null, false);
        when(ingests.find("ing-9")).thenReturn(Optional.of(stagedFile));
        TestCaseRepository.Case existing = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "T1", "Purpose 1", "Old pre", "Old step", "Old exp", TestCasePriority.P2,
                "pkg.A.t1", k.hash(), k.hash(), "junit4", "Old.java", "old", null, TestCaseState.RETIRED, 0,
                "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any())).thenReturn(Map.of(k.hash(), existing));
        when(caseRepo.updateCase(any(), eq(0L))).thenReturn(true);
        when(runs.ensureSummary("p1", "ms1"))
                .thenReturn(new TestRunRepository.Summary("p1", "ms1", 0, 0, 0, 0, 0, 1L, 0L));
        when(caseRepo.milestonesByCases(eq("p1"), any())).thenReturn(Map.of());
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(Map.of());
        when(caseRepo.enabledCasesOfMilestone("p1", "ms1")).thenReturn(List.of());
        when(scopes.checkMilestoneReduction(eq("p1"), eq("ms1"), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(0, 0, 0, List.of()));

        TestSyncCommand fromFileFallback = new TestSyncCommand("op-sync-6", "p1", null, null, null, null, null,
                null, null, null, "ing-9", null, "sync reason text", List.of(ciCase));
        TestSyncResult synced = op.prepare(fromFileFallback).execute().apply(authorCtx());
        assertThat(synced.updatedCases()).isEqualTo(1);
        assertThat(synced.linked()).isEqualTo(1);
        verify(ingests).markParsed(eq("ing-9"), anyString(), any());

        TestIngestRepository.Ingest parsedFile = new TestIngestRepository.Ingest("ing-10", "p1", null, null,
                "c".repeat(64), 64L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.PARSED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), null, false);
        when(ingests.find("ing-10")).thenReturn(Optional.of(parsedFile));
        TestSyncCommand fromFileOverride = new TestSyncCommand("op-sync-7", "p1", "ms1", null, null, null, Boolean.FALSE,
                null, null, null, "ing-10", null, "sync reason text", List.of(ciCase));
        TestSyncResult syncedOverride = op.prepare(fromFileOverride).execute().apply(authorCtx());
        assertThat(syncedOverride.milestoneIds()).containsExactly("ms1");
    }

    @Test
    @DisplayName("TestSyncOperation fromFile enforces NOT_FOUND, TEST_INGEST_STATE, ARTIFACT_EXPIRED, and stored targetMilestones")
    void fromFileErrorPathsAndStoredTargets() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository caseRepo = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);

        TestSyncOperation op = new TestSyncOperation(gate, receipts, rows, ids, codes, attributes, milestones,
                caseRepo, runs, waivers, milestonePin, standings, scopes, history, CLOCK, ingests,
                provider(store), TestIngestProperties.defaults(), room);

        Project proj = mock(Project.class);
        when(proj.id()).thenReturn(ProjectId.of("p1"));
        when(proj.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(proj);
        ProjectAttributes attrs = mock(ProjectAttributes.class);
        when(attrs.testGate()).thenReturn(false);
        when(attributes.of("p1")).thenReturn(attrs);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(unitCatalog());

        TestSyncCommand.CaseInput c1 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t1", "T1", "P1",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);

        // Missing ingest -> NOT_FOUND
        when(ingests.find("ing-missing")).thenReturn(Optional.empty());
        TestSyncCommand missingCmd = new TestSyncCommand("op-f-1", "p1", null, null, null, null, null,
                null, null, null, "ing-missing", null, "sync reason text", List.of(c1));
        assertThatThrownBy(() -> op.prepare(missingCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Wrong state (PURGED) -> TEST_INGEST_STATE
        TestIngestRepository.Ingest purged = new TestIngestRepository.Ingest("ing-purged", "p1", "ms1", null,
                "a".repeat(64), 32L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.PURGED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), null, false);
        when(ingests.find("ing-purged")).thenReturn(Optional.of(purged));
        TestSyncCommand purgedCmd = new TestSyncCommand("op-f-2", "p1", null, null, null, null, null,
                null, null, null, "ing-purged", null, "sync reason text", List.of(c1));
        assertThatThrownBy(() -> op.prepare(purgedCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_INGEST_STATE));

        // Expired purgeAfter -> ARTIFACT_EXPIRED
        TestIngestRepository.Ingest expired = new TestIngestRepository.Ingest("ing-exp", "p1", "ms1", null,
                "a".repeat(64), 32L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null,
                "claude:a", T0.minusSeconds(10), T0, null, false);
        when(ingests.find("ing-exp")).thenReturn(Optional.of(expired));
        TestSyncCommand expCmd = new TestSyncCommand("op-f-3", "p1", null, null, null, null, null,
                null, null, null, "ing-exp", null, "sync reason text", List.of(c1));
        assertThatThrownBy(() -> op.prepare(expCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ConflictException.class, e ->
                        assertThat(e.code()).isEqualTo(ConflictCode.ARTIFACT_EXPIRED));

        // Stored targetMilestones length-prefixed list resolved when caller supplies no milestones
        TestIngestRepository.Ingest multiMs = new TestIngestRepository.Ingest("ing-multi", "p1", null, null,
                "a".repeat(64), 32L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), TestSyncOperation.encodeList(List.of("ms1", "ms2")), false);
        when(ingests.find("ing-multi")).thenReturn(Optional.of(multiMs));
        when(milestones.activeMilestones(eq("p1"), eq(null), eq(null), eq(List.of("ms1", "ms2")), eq(null)))
                .thenReturn(List.of(new TestMilestones.Milestone("ms1", "1.0"), new TestMilestones.Milestone("ms2", "2.0")));
        TestCaseKey k = TestCaseKey.of("pkg.A.t1", "test_ref");
        TestCaseRepository.Case existing = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "T1", "P1", null, null, null, null, "pkg.A.t1", k.hash(), k.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any())).thenReturn(Map.of(k.hash(), existing));
        when(runs.ensureSummary("p1", "ms1"))
                .thenReturn(new TestRunRepository.Summary("p1", "ms1", 0, 0, 0, 0, 0, 1L, 0L));
        when(runs.ensureSummary("p1", "ms2"))
                .thenReturn(new TestRunRepository.Summary("p1", "ms2", 0, 0, 0, 0, 0, 1L, 0L));
        when(caseRepo.milestoneLinks(eq("p1"), anyString())).thenReturn(Map.of());

        TestSyncCommand multiCmd = new TestSyncCommand("op-f-4", "p1", null, null, null, null, null,
                null, null, null, "ing-multi", null, "sync reason text", List.of(c1));
        TestSyncResult res = op.prepare(multiCmd).execute().apply(authorCtx());
        assertThat(res.milestoneIds()).containsExactly("ms1", "ms2");
        assertThat(res.linked()).isEqualTo(2);

        // Blank targetMilestones falls back to file.milestoneId(), and caller-supplied milestone/milestoneIds/milestones overrides work
        TestIngestRepository.Ingest blankTargets = new TestIngestRepository.Ingest("ing-blank-t", "p1", "ms1", null,
                "a".repeat(64), 32L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.PARSED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), "   ", false);
        when(ingests.find("ing-blank-t")).thenReturn(Optional.of(blankTargets));
        when(milestones.activeMilestones(eq("p1"), eq("ms1"), eq(null), eq(null), eq(null)))
                .thenReturn(List.of(new TestMilestones.Milestone("ms1", "1.0")));
        when(milestones.activeMilestones(eq("p1"), eq("   "), eq("1.0"), eq(List.of()), eq(List.of())))
                .thenReturn(List.of(new TestMilestones.Milestone("ms1", "1.0")));
        when(milestones.activeMilestones(eq("p1"), eq("   "), eq("   "), eq(List.of("ms1")), eq(List.of())))
                .thenReturn(List.of(new TestMilestones.Milestone("ms1", "1.0")));
        when(milestones.activeMilestones(eq("p1"), eq("   "), eq("   "), eq(List.of()), eq(List.of("1.0"))))
                .thenReturn(List.of(new TestMilestones.Milestone("ms1", "1.0")));

        TestSyncResult blankFallback = op.prepare(new TestSyncCommand("op-f-5", "p1", "   ", "   ", List.of(), List.of(),
                null, null, null, null, "ing-blank-t", null, "sync reason text", List.of(c1)))
                .execute().apply(authorCtx());
        assertThat(blankFallback.milestoneIds()).containsExactly("ms1");

        TestSyncResult byName = op.prepare(new TestSyncCommand("op-f-6", "p1", "   ", "1.0", List.of(), List.of(),
                null, null, null, null, "ing-blank-t", null, "sync reason text", List.of(c1)))
                .execute().apply(authorCtx());
        assertThat(byName.milestoneIds()).containsExactly("ms1");

        TestSyncResult byIds = op.prepare(new TestSyncCommand("op-f-7", "p1", "   ", "   ", List.of("ms1"), List.of(),
                null, null, null, null, "ing-blank-t", null, "sync reason text", List.of(c1)))
                .execute().apply(authorCtx());
        assertThat(byIds.milestoneIds()).containsExactly("ms1");

        TestSyncResult byNames = op.prepare(new TestSyncCommand("op-f-8", "p1", "   ", "   ", List.of(), List.of("1.0"),
                null, null, null, null, "ing-blank-t", null, "sync reason text", List.of(c1)))
                .execute().apply(authorCtx());
        assertThat(byNames.milestoneIds()).containsExactly("ms1");
    }

    @Test
    @DisplayName("TestSyncOperation enforces anti-gaming protection on unmet disable, unlink, unsafe rename, and scope reduction")
    void antiGamingGuardsUnmetDisableUnlinkRenameAndScopeReduction() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository caseRepo = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);

        TestSyncOperation op = new TestSyncOperation(gate, receipts, rows, ids, codes, attributes, milestones,
                caseRepo, runs, waivers, milestonePin, standings, scopes, history, CLOCK, ingests,
                provider(store), TestIngestProperties.defaults(), room);

        Project proj = mock(Project.class);
        when(proj.id()).thenReturn(ProjectId.of("p1"));
        when(proj.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(proj);
        ProjectAttributes attrs = mock(ProjectAttributes.class);
        when(attrs.testGate()).thenReturn(true);
        when(attributes.of("p1")).thenReturn(attrs);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(unitCatalog());
        TestMilestones.Milestone ms1 = new TestMilestones.Milestone("ms1", "1.0");
        when(milestones.activeMilestones(eq("p1"), eq("ms1"), any(), any(), any())).thenReturn(List.of(ms1));
        when(runs.ensureSummary("p1", "ms1"))
                .thenReturn(new TestRunRepository.Summary("p1", "ms1", 1, 0, 1, 0, 0, 2L, 0L));

        TestCaseKey k1 = TestCaseKey.of("pkg.A.t1", "test_ref");
        TestCaseKey k2 = TestCaseKey.of("pkg.A.t2", "test_ref");
        TestCaseRepository.Case c1 = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "T1", "P1", null, null, null, null, "pkg.A.t1", k1.hash(), k1.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        TestCaseRepository.Case c2 = new TestCaseRepository.Case("DEMO-TC-UNIT-0002", "p1", "UNIT", 2, 2,
                "T2", "P2", null, null, null, null, "pkg.A.t2", k2.hash(), k2.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any())).thenReturn(Map.of(k1.hash(), c1, k2.hash(), c2));
        TestCaseRepository.MilestoneLink link1 = new TestCaseRepository.MilestoneLink("p1", c1.id(), "ms1", false,
                1L, "u", T0);
        TestCaseRepository.MilestoneLink link2 = new TestCaseRepository.MilestoneLink("p1", c2.id(), "ms1", false,
                1L, "u", T0);
        when(caseRepo.milestoneLinks("p1", "ms1")).thenReturn(Map.of(c1.id(), link1, c2.id(), link2));
        when(standings.of("p1", "ms1")).thenReturn(Map.of(c1.id(), TestStanding.FAIL, c2.id(), TestStanding.MET));

        // 1. Disabling an unmet (FAIL) case with test_gate=Y -> TEST_CASE_UNMET_PROTECTED
        TestSyncCommand.CaseInput disableC1 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t1", "T1", "P1",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.TRUE);
        TestSyncCommand disableCmd = new TestSyncCommand("op-ag-1", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(disableC1), null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(disableCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        // 2. Unlinking an unmet (FAIL) case with test_gate=Y -> TEST_CASE_UNMET_PROTECTED
        TestSyncCommand.CaseInput keepC2 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t2", "T2", "P2",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        TestSyncCommand unlinkCmd = new TestSyncCommand("op-ag-2", "p1", "ms1", null, null, null, Boolean.TRUE,
                List.of(keepC2), null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(unlinkCmd).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        // 3. Unsafe rename of unmet case to a disabled target -> TEST_CASE_UNMET_PROTECTED (author and CI)
        TestSyncCommand.CaseInput disabledTarget = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t2", "T2", "P2",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.TRUE);
        TestSyncCommand unsafeRename = new TestSyncCommand("op-ag-3", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(disabledTarget), List.of(new TestSyncCommand.RenameInput("pkg.A.t1", "pkg.A.t2")),
                null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(unsafeRename).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        CiCaller ci = mock(CiCaller.class);
        when(ci.authorId()).thenReturn(AuthorId.of("ci:tok"));
        assertThatThrownBy(() -> op.prepare(unsafeRename).execute().apply(ciCtx(ci)))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED));

        // Safe rename of satisfied case (c2 -> c1 enabled) passes anti-gaming check
        TestSyncCommand.CaseInput activeTarget = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t1", "T1", "P1",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        when(scopes.checkMilestoneReduction(eq("p1"), eq("ms1"), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(0, 2, 1, List.of()));
        TestSyncCommand satisfiedRename = new TestSyncCommand("op-ag-3b", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(activeTarget), List.of(new TestSyncCommand.RenameInput("pkg.A.t2", "pkg.A.t1")),
                null, "sync reason text");
        assertThat(op.prepare(satisfiedRename).execute().apply(authorCtx()).unlinked()).isEqualTo(0);
        verify(waivers).expireStandingOfCase(eq("p1"), eq("ms1"), eq(c2.id()), eq("claude:a"), eq(T0),
                eq("renamed in manifest"));
        clearInvocations(waivers);

        // 4. Disabling a PASS case whose removal reduces an active task/issue scope -> TEST_SCOPE_REDUCED
        when(caseRepo.enabledCasesOfMilestone("p1", "ms1")).thenReturn(List.of(c1, c2));
        when(scopes.checkMilestoneReduction(eq("p1"), eq("ms1"), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(1, 2, 1, List.of("DEMO-T-0001")));
        TestSyncCommand.CaseInput disableC2 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t2", "T2", "P2",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.TRUE);
        TestSyncCommand scopeReduced = new TestSyncCommand("op-ag-4", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(disableC2), null, null, "sync reason text");
        assertThatThrownBy(() -> op.prepare(scopeReduced).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED));

        // 5. Disabling a PASS case when scope is NOT reduced succeeds and expires waivers,
        //    and simulateEnabledAfter includes reactivated, newly linked existing, and unseen active cases
        TestCaseKey k3 = TestCaseKey.of("pkg.A.t3", "test_ref");
        TestCaseRepository.Case c3 = new TestCaseRepository.Case("DEMO-TC-UNIT-0003", "p1", "UNIT", 3, 3,
                "T3", "P3", null, null, null, null, "pkg.A.t3", k3.hash(), k3.hash(), "junit5", "A.java", null, null,
                TestCaseState.RETIRED, 0, "user:a", T0, "user:a", T0);
        TestCaseKey k4 = TestCaseKey.of("pkg.A.t4", "test_ref");
        TestCaseRepository.Case c4 = new TestCaseRepository.Case("DEMO-TC-UNIT-0004", "p1", "UNIT", 4, 4,
                "T4", "P4", null, null, null, null, "pkg.A.t4", k4.hash(), k4.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any()))
                .thenReturn(Map.of(k1.hash(), c1, k2.hash(), c2, k3.hash(), c3, k4.hash(), c4));
        when(caseRepo.updateCase(any(), eq(0L))).thenReturn(true);
        when(ids.nextTestCaseNos(ProjectCode.of("DEMO"), 1)).thenReturn(5L);
        when(ids.nextTestCaseKindNos("p1", "UNIT", 1)).thenReturn(5L);
        when(scopes.checkMilestoneReduction(eq("p1"), eq("ms1"), any(), any()))
                .thenReturn(new TestScopes.ScopeReduction(0, 2, 3, List.of()));
        TestSyncCommand.CaseInput reactivateC3 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t3", "T3", "P3",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        TestSyncCommand.CaseInput linkC4 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t4", "T4", "P4",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        TestSyncCommand.CaseInput brandNew = new TestSyncCommand.CaseInput("UNIT", "pkg.A.t5", "T5", "P5",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        TestSyncCommand mixedDisable = new TestSyncCommand("op-ag-5", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(disableC2, reactivateC3, linkC4, brandNew), null, null, "sync reason text");
        TestSyncResult disabledRes = op.prepare(mixedDisable).execute().apply(authorCtx());
        assertThat(disabledRes.disabled()).isEqualTo(1);
        assertThat(disabledRes.newCases()).isEqualTo(1);
        verify(waivers).expireStandingOfCase(eq("p1"), eq("ms1"), eq(c2.id()), eq("claude:a"), eq(T0),
                eq("disabled in manifest"));
        verify(waivers, never()).expireStandingOfCase(anyString(), anyString(), anyString(), anyString(), any(),
                eq("renamed in manifest"));
    }

    @Test
    @DisplayName("target_milestones encoding round-trips commas, colons, semicolons, and newlines losslessly and rejects malformed values")
    void targetMilestonesRoundTripAndRejectMalformed() {
        List<String> special = List.of("ms,1", "ms;2:3", "ms\n4", "plain");
        String encoded = Objects.requireNonNull(TestSyncOperation.encodeList(special));
        assertThat(TestSyncOperation.decodeList(encoded)).containsExactlyElementsOf(special);
        assertThat(TestSyncOperation.decodeList(Objects.requireNonNull(TestSyncOperation.encodeList(List.of())))).isEmpty();
        assertThat(TestSyncOperation.decodeList(Objects.requireNonNull(
                TestSyncOperation.encodeList(java.util.Arrays.asList("a", null, "b")))))
                .containsExactly("a", null, "b");

        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        TestMilestones milestones = mock(TestMilestones.class);
        TestCaseRepository caseRepo = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestStandings standings = mock(TestStandings.class);
        TestScopes scopes = mock(TestScopes.class);
        HistoryWriter history = mock(HistoryWriter.class);
        TestIngestRepository ingests = mock(TestIngestRepository.class);
        TestIngestStore store = mock(TestIngestStore.class);
        TestIngestRoom room = mock(TestIngestRoom.class);
        TestSyncOperation op = new TestSyncOperation(gate, receipts, rows, ids, codes, attributes, milestones,
                caseRepo, runs, waivers, milestonePin, standings, scopes, history, CLOCK, ingests,
                provider(store), TestIngestProperties.defaults(), room);

        Project proj = mock(Project.class);
        when(proj.id()).thenReturn(ProjectId.of("p1"));
        when(proj.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(proj);
        ProjectAttributes attrs = mock(ProjectAttributes.class);
        when(attrs.testGate()).thenReturn(false);
        when(attributes.of("p1")).thenReturn(attrs);
        when(codes.catalog(CodeGroup.TEST_CASE_KIND)).thenReturn(unitCatalog());

        // Stage preserves comma-containing milestone IDs verbatim instead of comma-joining.
        List<String> commaIds = List.of("ms,alpha", "ms;beta:1");
        when(milestones.activeMilestones(eq("p1"), eq(null), eq(null), eq(commaIds), eq(null)))
                .thenReturn(List.of(new TestMilestones.Milestone("ms,alpha", "A"),
                        new TestMilestones.Milestone("ms;beta:1", "B")));
        org.mockito.ArgumentCaptor<TestIngestRepository.Ingest> inserted = org.mockito.ArgumentCaptor.captor();
        TestSyncCommand stageCmd = new TestSyncCommand("op-rt-stage", "p1", null, null, commaIds, null,
                Boolean.FALSE, null, null, new TestResultsCommand.UploadInput(16L, "a".repeat(64), "MANIFEST_NDJSON"),
                null, null, "stage comma ids", null);
        op.prepare(stageCmd).execute().apply(authorCtx());
        verify(ingests).insert(inserted.capture());
        String storedEncoded = inserted.getValue().targetMilestones();
        assertThat(storedEncoded).isEqualTo(TestSyncOperation.encodeList(commaIds));

        // Reading the staged value back preserves both milestone IDs without splitting on commas.
        when(ingests.find("ing-comma")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-comma", "p1", null,
                null, "a".repeat(64), 16L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null, null,
                "claude:a", T0, T0.plusSeconds(3600), storedEncoded, false)));
        TestCaseKey k = TestCaseKey.of("pkg.A.rt", "test_ref");
        TestCaseRepository.Case existing = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "T1", "P1", null, null, null, null, "pkg.A.rt", k.hash(), k.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 0, "user:a", T0, "user:a", T0);
        when(caseRepo.casesByRefHash(eq("p1"), any())).thenReturn(Map.of(k.hash(), existing));
        when(runs.ensureSummary(eq("p1"), anyString()))
                .thenAnswer(inv -> new TestRunRepository.Summary("p1", inv.getArgument(1), 0, 0, 0, 0, 0, 1L, 0L));
        when(caseRepo.milestoneLinks(eq("p1"), anyString())).thenReturn(Map.of());
        TestSyncCommand.CaseInput c1 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.rt", "T1", "P1",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);
        TestSyncResult synced = op.prepare(new TestSyncCommand("op-rt-sync", "p1", null, null, null, null, null,
                null, null, null, "ing-comma", null, "sync comma ids", List.of(c1))).execute().apply(authorCtx());
        assertThat(synced.milestoneIds()).containsExactlyElementsOf(commaIds);

        Map<String, String> refusals = Map.of(
                "ms1,ms2", "Malformed encoded list: missing item count",
                "-1:a;", "Malformed encoded list: invalid item count",
                "2:1:a;", "Malformed encoded list: missing item length",
                "1:5:ab;", "Malformed encoded list: truncated item",
                "1:2:abx", "Malformed encoded list: missing item terminator",
                "1:2:ab;extra", "Malformed encoded list: trailing content",
                "1:null;", "Malformed encoded target_milestones: blank item",
                "1:1: ;", "Malformed encoded target_milestones: blank item");
        refusals.forEach((malformed, message) -> {
            when(ingests.find("ing-bad")).thenReturn(Optional.of(new TestIngestRepository.Ingest("ing-bad", "p1", null,
                    null, "a".repeat(64), 16L, TestIngestFormat.MANIFEST_NDJSON, "2", TestIngestState.STAGED, null,
                    null, "claude:a", T0, T0.plusSeconds(3600), malformed, false)));
            assertThatThrownBy(() -> op.prepare(new TestSyncCommand("op-rt-bad", "p1", null, null, null, null, null,
                    null, null, null, "ing-bad", null, "sync malformed", List.of(c1))).execute().apply(authorCtx()))
                    .isInstanceOf(IllegalStateException.class).hasMessage(message);
        });
    }

    @Test
    @DisplayName("a text of the call that the database cannot store is refused by name, and its length is counted in characters")
    void limitedRefusesWhatCannotBeStored() {
        assertThat(TestSyncOperation.limited("source_ref", null, 3)).isNull();
        assertThat(TestSyncOperation.limited("source_ref", "  ", 3)).isNull();
        assertThat(TestSyncOperation.limited("source_ref", " abc ", 3)).isEqualTo("abc");
        String faces = "\uD83D\uDE00".repeat(3);
        assertThat(TestSyncOperation.limited("source_ref", faces, 3)).isEqualTo(faces);
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", faces + "x", 3))
                .satisfies(refusal("source_ref", ValidationReason.MUST_BE_AT_MOST_CHARS, "3"));
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", "a\u0000b", 3))
                .satisfies(refusal("source_ref", ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(0)));
        assertThatThrownBy(() -> TestSyncOperation.limited("source_ref", "a\uD800b", 3))
                .satisfies(refusal("source_ref", ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(0xD800)));
    }

    @Test
    @DisplayName("manifestDigest separates case fields, renames, tags, and null vs empty values losslessly")
    void manifestDigestPreventsDelimiterCollisions() {
        TestCaseKey ref1 = TestCaseKey.of("pkg.A.one", "test_ref");
        TestCaseKey ref2 = TestCaseKey.of("pkg.A.two", "test_ref");
        TestCaseKey oldRef = TestCaseKey.of("pkg.A.old", "test_ref");
        TestSyncOperation.ManifestCase forged = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title",
                "Purpose\u0000\nrename\u0000pkg.A.old\u0000pkg.A.one", null, null, null, null, "junit5", "A.java",
                null, false);
        TestSyncOperation.ManifestCase plain = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title", "Purpose",
                null, null, null, null, "junit5", "A.java", null, false);
        TestSyncOperation.ManifestCase emptyPre = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title", "Purpose",
                "", null, null, null, "junit5", "A.java", null, false);
        TestSyncOperation.ManifestCase emptyTags = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title", "Purpose",
                null, null, null, null, "junit5", "A.java", List.of(), false);
        TestSyncOperation.ManifestCase tagWithNewline = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title",
                "Purpose", null, null, null, null, "junit5", "A.java\u0000tag", null, false);
        TestSyncOperation.ManifestCase pathAndTag = new TestSyncOperation.ManifestCase("UNIT", ref1, "Title",
                "Purpose", null, null, null, null, "junit5", "A.java", List.of("tag"), false);
        TestSyncOperation.ManifestCase second = new TestSyncOperation.ManifestCase("UNIT", ref2, "T2", "P2",
                null, null, null, null, "junit5", "A.java", null, false);
        TestSyncOperation.Rename rename = new TestSyncOperation.Rename(oldRef, ref1);

        assertThat(TestSyncOperation.manifestDigest(List.of(forged), List.of()))
                .isNotEqualTo(TestSyncOperation.manifestDigest(List.of(plain), List.of(rename)));
        assertThat(TestSyncOperation.manifestDigest(List.of(plain), List.of()))
                .isNotEqualTo(TestSyncOperation.manifestDigest(List.of(emptyPre), List.of()));
        assertThat(TestSyncOperation.manifestDigest(List.of(plain), List.of()))
                .isNotEqualTo(TestSyncOperation.manifestDigest(List.of(emptyTags), List.of()));
        assertThat(TestSyncOperation.manifestDigest(List.of(tagWithNewline), List.of()))
                .isNotEqualTo(TestSyncOperation.manifestDigest(List.of(pathAndTag), List.of()));
        assertThat(TestSyncOperation.manifestDigest(List.of(plain, second), List.of()))
                .isEqualTo(TestSyncOperation.manifestDigest(List.of(second, plain), List.of()));
    }

    @Test
    @DisplayName("receipt payload distinguishes null, false, and true unlink_missing on both inline and ingest_id sync paths")
    void receiptPayloadSeparatesNullFalseAndTrueUnlinkMissing() {
        TestSyncOperation op = new TestSyncOperation(mock(WriteGate.class), mock(ReceiptService.class),
                mock(Rows.class), mock(IdAllocator.class), mock(CommonCodeRepository.class),
                mock(ProjectAttributeService.class), mock(TestMilestones.class), mock(TestCaseRepository.class),
                mock(TestRunRepository.class), mock(TestWaiverRepository.class), mock(TestMilestonePin.class),
                mock(TestStandings.class), mock(TestScopes.class), mock(HistoryWriter.class), CLOCK,
                mock(TestIngestRepository.class), provider(mock(TestIngestStore.class)),
                TestIngestProperties.defaults(), mock(TestIngestRoom.class));
        TestSyncCommand.CaseInput c1 = new TestSyncCommand.CaseInput("UNIT", "pkg.A.u", "T", "P",
                null, null, null, null, "junit5", "A.java", List.of(), Boolean.FALSE);

        var inlineNull = op.prepare(new TestSyncCommand("op-u-1", "p1", "ms1", null, null, null, null,
                List.of(c1), null, null, "r")).payload();
        var inlineFalse = op.prepare(new TestSyncCommand("op-u-1", "p1", "ms1", null, null, null, Boolean.FALSE,
                List.of(c1), null, null, "r")).payload();
        var inlineTrue = op.prepare(new TestSyncCommand("op-u-1", "p1", "ms1", null, null, null, Boolean.TRUE,
                List.of(c1), null, null, "r")).payload();
        assertThat(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", inlineNull).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", inlineFalse).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", inlineTrue).hex());
        assertThat(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", inlineFalse).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", inlineTrue).hex());

        var fileNull = op.prepare(new TestSyncCommand("op-u-2", "p1", null, null, null, null, null,
                null, null, null, "ing-1", null, "r", List.of(c1))).payload();
        var fileFalse = op.prepare(new TestSyncCommand("op-u-2", "p1", null, null, null, null, Boolean.FALSE,
                null, null, null, "ing-1", null, "r", List.of(c1))).payload();
        var fileTrue = op.prepare(new TestSyncCommand("op-u-2", "p1", null, null, null, null, Boolean.TRUE,
                null, null, null, "ing-1", null, "r", List.of(c1))).payload();
        assertThat(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", fileNull).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", fileFalse).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", fileTrue).hex());
        assertThat(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", fileFalse).hex())
                .isNotEqualTo(org.veridger.domain.value.CanonicalPayload.digest("TEST_SYNC", fileTrue).hex());
    }
}
