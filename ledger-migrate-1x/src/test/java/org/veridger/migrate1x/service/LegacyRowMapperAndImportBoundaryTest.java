// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.application.admin.MilestoneOrderBackfill;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;
import org.veridger.migrate1x.database.ColumnRule;
import org.veridger.migrate1x.database.LegacyColumn;
import org.veridger.migrate1x.database.LegacyRow;
import org.veridger.migrate1x.database.LegacySourceRepository;
import org.veridger.migrate1x.database.LegacyTable;
import org.veridger.migrate1x.database.LegacyTargetRepository;
import org.veridger.testing.TestOwners;

/**
 * Boundary and branch unit tests for {@link LegacyRowMapper} and {@link LegacyImportService}
 * covering remaining null/format/code-point/deduplication mapping paths and import validation,
 * unknown-direction reporting, and integrity-failure branches.
 */
class LegacyRowMapperAndImportBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");

    private final LegacyRowMapper mapper = new LegacyRowMapper();

    private static Map<String, ColumnRule> permissiveRules(LegacyTable table) {
        Map<String, ColumnRule> rules = new LinkedHashMap<>();
        for (LegacyColumn col : table.targetColumns()) {
            rules.put(col.name(), new ColumnRule(true, 0));
        }
        return rules;
    }

    private static LegacyRow row(@Nullable Object... kv) {
        Map<String, @Nullable Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return new LegacyRow(map);
    }

    @Test
    @DisplayName("maps remaining null, deduplication, code-point, case, task, link, grant, and history branches")
    void legacyRowMapperCoversRemainingBranches() {
        ImportCounters counters = new ImportCounters();

        // PROJECT: already-reported column is not reported a second time for maxChars; non-actor "agent:" stays intact;
        // supplementary Unicode code points are counted by code point rather than UTF-16 code units.
        Map<String, ColumnRule> projRules = permissiveRules(LegacyTable.PROJECT);
        projRules.put("code", new ColumnRule(false, 4));
        projRules.put("title", new ColumnRule(false, 3));
        projRules.put("version", new ColumnRule(false, 1));
        LegacyRowMapper.Mapped projDedup = mapper.map(LegacyTable.PROJECT,
                row("id", "proj_a", "code", "bad code too long", "title", "😀😀😀", "created_by", "owner:admin"),
                projRules, counters);
        assertThat(projDedup.violations()).extracting(LegacyViolation::column, LegacyViolation::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("code", ValidationReason.MUST_MATCH));

        Map<String, ColumnRule> nonActorRules = permissiveRules(LegacyTable.PROJECT);
        nonActorRules.put("title", new ColumnRule(false, 20));
        LegacyRowMapper.Mapped nonActorPrefix = mapper.map(LegacyTable.PROJECT,
                row("id", "proj_a", "code", "PRJ", "title", "agent:not-an-actor", "created_by", "owner:admin"),
                nonActorRules, counters);
        assertThat(nonActorPrefix.row().text("title")).isEqualTo("agent:not-an-actor");
        assertThat(nonActorPrefix.violations()).isEmpty();

        // COMMON_CODE: active == true, valid code_group
        LegacyRowMapper.Mapped activeCode = mapper.map(LegacyTable.COMMON_CODE,
                row("code_group", "DEFECT_CATEGORY", "code", "bug", "name_ko", "버그", "name_en", "Bug",
                        "description_ko", "d", "description_en", "d", "sort_order", 1L, "active", true,
                        "created_by", "owner:admin"),
                permissiveRules(LegacyTable.COMMON_CODE), counters);
        assertThat(activeCode.row().text("code_group")).isEqualTo("ISSUE_CATEGORY");
        assertThat(activeCode.row().text("state")).isEqualTo("ACTIVE");
        assertThat(activeCode.violations()).isEmpty();

        // DEFECT: null id, null category, null severity, null status
        LegacyRowMapper.Mapped defectNulls = mapper.map(LegacyTable.DEFECT,
                row("id", null, "project_id", "p1", "title", "t", "category", null, "severity", null,
                        "status", null, "merged_into", null, "behavior", "sym", "root_cause", null,
                        "owner_actor_id", null, "version", 1L, "created_at", null, "updated_at", null,
                        "created_by", "owner:admin"),
                permissiveRules(LegacyTable.DEFECT), counters);
        assertThat(defectNulls.violations()).isEmpty();
        assertThat(defectNulls.row().text("status")).isNull();

        // DEFECT_FIX: valid ci_ref + ci_conclusion, ci_ref without ci_conclusion, neither set
        LegacyRowMapper.Mapped fixValidCi = mapper.map(LegacyTable.DEFECT_FIX,
                row("id", 10L, "defect_id", "PRJ-I-0001", "repo", "org/repo", "commit_sha", "abc", "branch", "main",
                        "ci_ref", "https://ci/1", "ci_conclusion", "passed", "ci_completed_at", T0,
                        "recorded_by", "owner:admin", "recorded_at", T0, "imported", false),
                permissiveRules(LegacyTable.DEFECT_FIX), counters);
        assertThat(fixValidCi.row().text("check_result")).isEqualTo("PASSED");
        assertThat(fixValidCi.violations()).isEmpty();

        LegacyRowMapper.Mapped fixNoConclusion = mapper.map(LegacyTable.DEFECT_FIX,
                row("id", 11L, "defect_id", "PRJ-I-0001", "repo", "org/repo", "commit_sha", "def", "branch", null,
                        "ci_ref", "https://ci/2", "ci_conclusion", null, "ci_completed_at", null,
                        "recorded_by", "owner:admin", "recorded_at", T0, "imported", false),
                permissiveRules(LegacyTable.DEFECT_FIX), counters);
        assertThat(fixNoConclusion.violations()).isEmpty();

        // DEFECT_CASE & DEFECT_TASK
        LegacyRowMapper.Mapped defectCase = mapper.map(LegacyTable.DEFECT_CASE,
                row("id", 1L, "defect_id", "PRJ-I-0001", "observation", "obs", "evidence", "ev",
                        "user_quote", "quote", "observed_at", T0, "recorded_by", "agent:codex:s1",
                        "recorded_at", T0),
                permissiveRules(LegacyTable.DEFECT_CASE), counters);
        assertThat(defectCase.row().text("issue_id")).isEqualTo("PRJ-I-0001");
        assertThat(defectCase.row().text("source_quote")).isEqualTo("quote");
        assertThat(defectCase.row().text("recorded_by")).isEqualTo("codex:s1");

        LegacyRowMapper.Mapped defectTask = mapper.map(LegacyTable.DEFECT_TASK,
                row("defect_id", "PRJ-I-0001", "task_id", "T-1", "created_by", "agent:codex:s1"),
                permissiveRules(LegacyTable.DEFECT_TASK), counters);
        assertThat(defectTask.row().text("issue_id")).isEqualTo("PRJ-I-0001");
        assertThat(defectTask.row().text("task_id")).isEqualTo("T-1");
        assertThat(defectTask.row().text("created_by")).isEqualTo("codex:s1");

        // RELEASE_CONDITION: null state and valid state
        LegacyRowMapper.Mapped condNullState = mapper.map(LegacyTable.RELEASE_CONDITION,
                row("id", "C-1", "project_id", "p1", "release", "v1", "goal_label", null, "code", "c",
                        "condition_text", "txt", "state", null, "version", 1L, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.RELEASE_CONDITION), counters);
        assertThat(condNullState.violations()).isEmpty();

        LegacyRowMapper.Mapped condValidState = mapper.map(LegacyTable.RELEASE_CONDITION,
                row("id", "C-1", "project_id", "p1", "release", "v1", "goal_label", null, "code", "c",
                        "condition_text", "txt", "state", "MET", "version", 1L, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.RELEASE_CONDITION), counters);
        assertThat(condValidState.violations()).isEmpty();
        assertThat(condValidState.row().text("milestone_id")).isEqualTo("ms:p1:v1");

        // RELEASE_CONDITION: a release longer than a milestone name is reported once, on milestone_name; without a release
        // there is no milestone id, and the release is REQUIRED on milestone_name
        LegacyRowMapper.Mapped condLongRelease = mapper.map(LegacyTable.RELEASE_CONDITION,
                row("id", "C-1", "project_id", "p1", "release", "r".repeat(201), "goal_label", null, "code", "c",
                        "condition_text", "txt", "state", "MET", "version", 1L, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.RELEASE_CONDITION), counters);
        assertThat(condLongRelease.violations()).extracting(LegacyViolation::column, LegacyViolation::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("milestone_name",
                        ValidationReason.MUST_BE_AT_MOST_CHARS));
        Map<String, ColumnRule> strictMilestone = permissiveRules(LegacyTable.RELEASE_CONDITION);
        strictMilestone.put("milestone_id", new ColumnRule(false, 0));
        LegacyRowMapper.Mapped condNoRelease = mapper.map(LegacyTable.RELEASE_CONDITION,
                row("id", "C-1", "project_id", "p1", "release", null, "goal_label", null, "code", "c",
                        "condition_text", "txt", "state", "MET", "version", 1L, "created_by", "owner:admin"),
                strictMilestone, counters);
        assertThat(condNoRelease.violations()).extracting(LegacyViolation::column, LegacyViolation::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("milestone_name", ValidationReason.REQUIRED));
        assertThat(LegacyRowMapper.importedMilestoneId(null, "v1")).isNull();
        assertThat(LegacyRowMapper.importedMilestoneId("p1", null)).isNull();
        assertThat(LegacyRowMapper.importedMilestoneId("p1", "")).isNull();

        // CONDITION_LINK: null criterion, valid task link, valid criterion with both targets null
        LegacyRowMapper.Mapped clNullCrit = mapper.map(LegacyTable.CONDITION_LINK,
                row("condition_id", null, "task_id", "T-1", "defect_id", null, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.CONDITION_LINK), counters);
        assertThat(clNullCrit.row().text("link_key")).isNull();
        assertThat(clNullCrit.violations()).isEmpty();

        LegacyRowMapper.Mapped clValidTask = mapper.map(LegacyTable.CONDITION_LINK,
                row("condition_id", "C-1", "task_id", "T-1", "defect_id", null, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.CONDITION_LINK), counters);
        assertThat(clValidTask.violations()).isEmpty();
        assertThat(clValidTask.row().text("link_key"))
                .isEqualTo(CriterionLink.toTask(CriterionId.of("C-1"), TaskId.of("T-1"), AuthorId.OWNER).linkKey());

        LegacyRowMapper.Mapped clValidCritBothNull = mapper.map(LegacyTable.CONDITION_LINK,
                row("condition_id", "C-1", "task_id", null, "defect_id", null, "created_by", "owner:admin"),
                permissiveRules(LegacyTable.CONDITION_LINK), counters);
        assertThat(clValidCritBothNull.row().text("link_key")).isNull();
        assertThat(clValidCritBothNull.violations()).extracting(LegacyViolation::reason)
                .containsExactly(ValidationReason.MUST_BE_EXACTLY_ONE_OF);

        // SESSION_GRANT: null fields, active valid liveKey, and partial invalid short-circuit branches
        LegacyRowMapper.Mapped grantNulls = mapper.map(LegacyTable.SESSION_GRANT,
                row("id", 1L, "author_id", null, "project", null, "scope", null,
                        "granted_by", null, "granted_at", T0, "expires_at", null, "revoked_at", null, "note", null),
                permissiveRules(LegacyTable.SESSION_GRANT), counters);
        assertThat(grantNulls.row().text("active_key")).isNull();
        assertThat(grantNulls.violations()).isEmpty();

        LegacyRowMapper.Mapped grantActive = mapper.map(LegacyTable.SESSION_GRANT,
                row("id", 2L, "author_id", "codex:sess1", "project", "proj_a", "scope", "fix",
                        "granted_by", "owner:admin", "granted_at", T0, "expires_at", T0.plusSeconds(60),
                        "revoked_at", null, "note", "active"),
                permissiveRules(LegacyTable.SESSION_GRANT), counters);
        assertThat(grantActive.violations()).isEmpty();
        assertThat(grantActive.row().text("grant_scope")).isEqualTo("DELIVERABLE");
        assertThat(grantActive.row().text("active_key")).isEqualTo(
                SessionGrant.liveKey(new AuthorId("codex:sess1"), new ProjectId("proj_a"), Scope.DELIVERABLE));

        LegacyRowMapper.Mapped grantBadProject = mapper.map(LegacyTable.SESSION_GRANT,
                row("id", 3L, "author_id", "codex:sess1", "project", "BAD PROJ", "scope", "fix",
                        "granted_by", "owner:admin", "granted_at", T0, "expires_at", null, "revoked_at", null,
                        "note", null),
                permissiveRules(LegacyTable.SESSION_GRANT), counters);
        assertThat(grantBadProject.row().text("active_key")).isNull();

        LegacyRowMapper.Mapped grantBadScope = mapper.map(LegacyTable.SESSION_GRANT,
                row("id", 4L, "author_id", "codex:sess1", "project", "proj_a", "scope", "bad_scope",
                        "granted_by", "owner:admin", "granted_at", T0, "expires_at", null, "revoked_at", null,
                        "note", null),
                permissiveRules(LegacyTable.SESSION_GRANT), counters);
        assertThat(grantBadScope.row().text("active_key")).isNull();

        // HISTORY: null optional fields and LEGACY_* renamed constants
        LegacyRowMapper.Mapped histNulls = mapper.map(LegacyTable.HISTORY,
                row("id", 1L, "at", T0, "author_id", "owner:admin", "login", "ledger_app",
                        "actor_assurance", null, "entity", null, "entity_id", "E-1", "op", null,
                        "from_state", null, "to_state", null, "changes", null, "reason", null,
                        "evidence_uri", null, "evidence_sha256", null, "corrects_id", null,
                        "request_id", "req-1", "legacy_ref", null),
                permissiveRules(LegacyTable.HISTORY), counters);
        assertThat(histNulls.violations()).isEmpty();
        assertThat(histNulls.row().text("from_state")).isNull();
        assertThat(histNulls.row().text("to_state")).isNull();

        LegacyRowMapper.Mapped histLegacyNames = mapper.map(LegacyTable.HISTORY,
                row("id", 2L, "at", T0, "author_id", "owner:admin", "login", "ledger_app",
                        "actor_assurance", "LEGACY_LOGIN", "entity", "defect", "entity_id", "PRJ-I-0001",
                        "op", "LEGACY_NOTE", "from_state", "REPORTED_DONE", "to_state", "NOT_DEFECT",
                        "changes", "{}", "reason", "valid reason text", "evidence_uri", null,
                        "evidence_sha256", null, "corrects_id", null, "request_id", "req-2", "legacy_ref", "ref-2"),
                permissiveRules(LegacyTable.HISTORY), counters);
        assertThat(histLegacyNames.violations()).isEmpty();
        assertThat(histLegacyNames.row().text("actor_assurance")).isEqualTo("IMPORTED_LOGIN");
        assertThat(histLegacyNames.row().text("op")).isEqualTo("IMPORTED_NOTE");
        assertThat(histLegacyNames.row().text("from_state")).isEqualTo("COMPLETED");
        assertThat(histLegacyNames.row().text("to_state")).isEqualTo("NOT_AN_ISSUE");
    }

    @Test
    @DisplayName("legacy import service handles missing source, occupied target, missing steps, validation, directions, and mismatches")
    void legacyImportServiceCoversConfigurationValidationDirectionsAndMismatchBranches() throws SQLException {
        ObjectProvider<LegacySourceRepository> absentSources = mock();
        when(absentSources.getIfAvailable()).thenReturn(null);
        LegacyTargetRepository target = mock(LegacyTargetRepository.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        LegacyImportService unconfigured = new LegacyImportService(absentSources, new LegacySnapshotService(),
                target, mock(IdAllocator.class), mock(CodeRevisionRepository.class), mock(OwnerAuditWriter.class),
                mapper, codes, mock(MilestoneOrderBackfill.class));

        assertThat(unconfigured.sourceConfigured()).isFalse();
        assertThatThrownBy(unconfigured::verify)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not configured");

        // Occupied target refuses importLegacy with DUPLICATE_KEY
        LegacySourceRepository emptySource = stubSource(Map.of(), List.of("schema", "defect_case", "common_code",
                "created_by"));
        ObjectProvider<LegacySourceRepository> presentSources = mock();
        when(presentSources.getIfAvailable()).thenReturn(emptySource);
        when(target.tablesWithData()).thenReturn(List.of("project", "issue"));
        LegacyImportService occupiedService = new LegacyImportService(presentSources, new LegacySnapshotService(),
                target, mock(IdAllocator.class), mock(CodeRevisionRepository.class), mock(OwnerAuditWriter.class),
                mapper, codes, mock(MilestoneOrderBackfill.class));
        assertThat(occupiedService.sourceConfigured()).isTrue();
        assertThatThrownBy(() -> occupiedService.importLegacy(TestOwners.OWNER))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY);
                    assertThat(e.args().getFirst()).contains("project, issue");
                });

        // Missing legacy installer steps -> LookupException(NOT_FOUND)
        LegacySourceRepository incompleteSource = stubSource(Map.of(), List.of("schema"));
        ObjectProvider<LegacySourceRepository> incompleteProvider = mock();
        when(incompleteProvider.getIfAvailable()).thenReturn(incompleteSource);
        LegacyImportService incompleteService = new LegacyImportService(incompleteProvider, new LegacySnapshotService(),
                target, mock(IdAllocator.class), mock(CodeRevisionRepository.class), mock(OwnerAuditWriter.class),
                mapper, codes, mock(MilestoneOrderBackfill.class));
        assertThatThrownBy(incompleteService::verify)
                .isInstanceOfSatisfying(LookupException.class, e -> assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND));

        // Validation pass: duplicate deliverable key, null-field defect_fix short-circuits, task/condition case
        // collisions, identical duplicate task id, null task id, and defect merge chain loop
        Map<LegacyTable, List<Map<String, @Nullable Object>>> badRows = new EnumMap<>(LegacyTable.class);
        badRows.put(LegacyTable.DEFECT, List.of(
                defectMap("PRJ-I-0001", "PRJ-I-0002"),
                defectMap("PRJ-I-0002", "PRJ-I-0001")));
        badRows.put(LegacyTable.DEFECT_FIX, List.of(
                fixMap(1L, "PRJ-I-0001", "sha1"),
                fixMap(2L, "PRJ-I-0001", "sha1"),
                fixMap(3L, null, "sha2"),
                fixMap(4L, "PRJ-I-0001", null),
                fixMap(null, "PRJ-I-0001", "sha3")));
        badRows.put(LegacyTable.TASK, List.of(
                taskMap("Task-A"),
                taskMap("Task-A"),
                taskMap("task-a"),
                taskMap(null)));
        badRows.put(LegacyTable.RELEASE_CONDITION, List.of(
                condMap("Cond-1"),
                condMap("cond-1")));

        LegacySourceRepository badSource = stubSource(badRows,
                List.of("schema", "defect_case", "common_code", "created_by"));
        ObjectProvider<LegacySourceRepository> badProvider = mock();
        when(badProvider.getIfAvailable()).thenReturn(badSource);
        for (LegacyTable table : LegacyTable.values()) {
            when(target.columnRules(table)).thenReturn(permissiveRules(table));
        }

        LegacyImportService validationService = new LegacyImportService(badProvider, new LegacySnapshotService(),
                target, mock(IdAllocator.class), mock(CodeRevisionRepository.class), mock(OwnerAuditWriter.class),
                mapper, codes, mock(MilestoneOrderBackfill.class));
        assertThatThrownBy(validationService::verify)
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues()).extracting(ValidationIssue::reason).contains(
                            ValidationReason.DUPLICATE_DELIVERABLE_KEY,
                            ValidationReason.ID_DIFFERS_ONLY_IN_CASE,
                            ValidationReason.MERGE_CHAIN_LOOPS);
                });

        // verify() with no directed relation codes (empty directed set) and matching empty target -> succeeds
        when(codes.catalog(CodeGroup.RELATION_KIND)).thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of(
                new CommonCode(CodeGroup.RELATION_KIND, CodeValue.of("same_site"), "동일", "Same", "d", "d", 1,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, ActorId.ofStored("user:owner")))));
        ImportReport emptyReport = occupiedService.verify();
        assertThat(emptyReport.relationsOfUnknownDirection()).isEmpty();

        // verify() with directed + canonical relations reports only directed relations in unknownDirections
        Map<LegacyTable, List<Map<String, @Nullable Object>>> relRows = new EnumMap<>(LegacyTable.class);
        relRows.put(LegacyTable.DEFECT_RELATION, List.of(
                relMap("PRJ-I-0002", "blocks"),
                relMap("PRJ-I-0003", "same_site")));
        LegacySourceRepository relSource = stubSource(relRows,
                List.of("schema", "defect_case", "common_code", "created_by"));
        ObjectProvider<LegacySourceRepository> relProvider = mock();
        when(relProvider.getIfAvailable()).thenReturn(relSource);

        LegacyTargetRepository matchingTarget = mock(LegacyTargetRepository.class);
        for (LegacyTable table : LegacyTable.values()) {
            when(matchingTarget.columnRules(table)).thenReturn(permissiveRules(table));
        }
        doAnswer(inv -> {
            LegacyTable table = inv.getArgument(0);
            java.util.function.Consumer<LegacyRow> consumer = inv.getArgument(1);
            if (table == LegacyTable.DEFECT_RELATION) {
                for (Map<String, @Nullable Object> raw : relRows.get(table)) {
                    consumer.accept(new LegacyRow(raw));
                }
            }
            return null;
        }).when(matchingTarget).scan(any(LegacyTable.class), any());

        when(codes.catalog(CodeGroup.RELATION_KIND)).thenReturn(new CodeCatalog(CodeGroup.RELATION_KIND, List.of(
                new CommonCode(CodeGroup.RELATION_KIND, CodeValue.of("blocks"), "차단", "Blocks", "d", "d", 1,
                        CodeState.ACTIVE, CodeDirection.GIVEN, ActorId.ofStored("user:owner")),
                new CommonCode(CodeGroup.RELATION_KIND, CodeValue.of("same_site"), "동일", "Same", "d", "d", 2,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, ActorId.ofStored("user:owner")))));

        LegacyImportService dirService = new LegacyImportService(relProvider, new LegacySnapshotService(),
                matchingTarget, mock(IdAllocator.class), mock(CodeRevisionRepository.class),
                mock(OwnerAuditWriter.class), mapper, codes, mock(MilestoneOrderBackfill.class));
        ImportReport dirReport = dirService.verify();
        assertThat(dirReport.relationsOfUnknownDirection()).containsExactly("PRJ-I-0001|PRJ-I-0002|blocks");

        // Mismatch between source and target triggers INTEGRITY_VIOLATION in conclude()
        LegacyTargetRepository emptyTarget = mock(LegacyTargetRepository.class);
        for (LegacyTable table : LegacyTable.values()) {
            when(emptyTarget.columnRules(table)).thenReturn(permissiveRules(table));
        }
        LegacyImportService mismatchService = new LegacyImportService(relProvider, new LegacySnapshotService(),
                emptyTarget, mock(IdAllocator.class), mock(CodeRevisionRepository.class),
                mock(OwnerAuditWriter.class), mapper, codes, mock(MilestoneOrderBackfill.class));
        assertThatThrownBy(mismatchService::verify)
                .isInstanceOfSatisfying(InfrastructureException.class, e -> {
                    assertThat(e.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(e.args()).contains("issue_relation", "2", "0");
                });
    }

    private static Map<String, @Nullable Object> defectMap(String id, String mergedInto) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("project_id", "p1");
        m.put("title", "t");
        m.put("category", "bug");
        m.put("severity", "P2");
        m.put("status", "MERGED");
        m.put("merged_into", mergedInto);
        m.put("behavior", "sym");
        m.put("root_cause", "rc");
        m.put("owner_actor_id", null);
        m.put("version", 1L);
        m.put("created_at", T0);
        m.put("updated_at", T0);
        m.put("created_by", "owner:admin");
        return m;
    }

    private static Map<String, @Nullable Object> fixMap(@Nullable Long id, @Nullable String defectId, @Nullable String commitSha) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("defect_id", defectId);
        m.put("repo", "org/repo");
        m.put("commit_sha", commitSha);
        m.put("branch", "main");
        m.put("ci_ref", null);
        m.put("ci_conclusion", null);
        m.put("ci_completed_at", null);
        m.put("recorded_by", "owner:admin");
        m.put("recorded_at", T0);
        m.put("imported", false);
        return m;
    }

    private static Map<String, @Nullable Object> taskMap(@Nullable String id) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("project_id", "p1");
        m.put("title", "t");
        m.put("purpose", "p");
        m.put("success_condition", "s");
        m.put("state", "PLANNED");
        m.put("owner_actor_id", null);
        m.put("origin_ref", null);
        m.put("origin_quote", null);
        m.put("version", 1L);
        m.put("created_at", T0);
        m.put("updated_at", T0);
        m.put("created_by", "owner:admin");
        return m;
    }

    private static Map<String, @Nullable Object> condMap(String id) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("project_id", "p1");
        m.put("release", "v1");
        m.put("goal_label", "g");
        m.put("code", "c");
        m.put("condition_text", "txt");
        m.put("state", "PLANNED");
        m.put("version", 1L);
        m.put("created_by", "owner:admin");
        return m;
    }

    private static Map<String, @Nullable Object> relMap(String b, String kind) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("a", "PRJ-I-0001");
        m.put("b", b);
        m.put("kind", kind);
        m.put("created_by", "owner:admin");
        return m;
    }

    private static LegacySourceRepository stubSource(Map<LegacyTable, List<Map<String, @Nullable Object>>> rowsByTable,
            List<String> presentSteps) throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        ResultSet tablesRs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.storesUpperCaseIdentifiers()).thenReturn(false);
        when(meta.storesLowerCaseIdentifiers()).thenReturn(true);
        when(meta.getSearchStringEscape()).thenReturn("\\");
        when(meta.getTables(any(), any(), any(), any())).thenReturn(tablesRs);
        when(tablesRs.next()).thenReturn(true);

        JdbcClient jdbc = mock(JdbcClient.class);
        when(jdbc.sql(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);
            if ("SELECT step FROM legacy._migration".equals(sql)) {
                JdbcClient.MappedQuerySpec<String> q = mock();
                when(q.list()).thenReturn(presentSteps);
                when(stmt.query(String.class)).thenReturn(q);
                return stmt;
            }
            LegacyTable matched = findTableBySelect(sql);
            doAnswer(cbInv -> {
                RowCallbackHandler handler = cbInv.getArgument(0);
                List<Map<String, @Nullable Object>> tableRows = rowsByTable.getOrDefault(matched, List.of());
                for (Map<String, @Nullable Object> rowMap : tableRows) {
                    handler.processRow(resultSetFor(matched.sourceColumns(), rowMap));
                }
                return null;
            }).when(stmt).query(any(RowCallbackHandler.class));
            return stmt;
        });
        return new LegacySourceRepository(jdbc, ds, "legacy");
    }

    private static LegacyTable findTableBySelect(String sql) {
        for (LegacyTable table : LegacyTable.values()) {
            if (table.sourceSelect("legacy").equals(sql)) {
                return table;
            }
        }
        throw new IllegalArgumentException("unexpected SQL: " + sql);
    }

    private static ResultSet resultSetFor(List<LegacyColumn> columns, Map<String, @Nullable Object> values) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        AtomicBoolean lastNull = new AtomicBoolean(false);
        when(rs.wasNull()).thenAnswer(_ -> lastNull.get());
        for (int i = 0; i < columns.size(); i++) {
            int idx = i + 1;
            LegacyColumn col = columns.get(i);
            Object val = values.get(col.name());
            switch (col.kind()) {
                case TEXT -> when(rs.getString(idx)).thenReturn((String) val);
                case LONG -> when(rs.getLong(idx)).thenAnswer(_ -> {
                    lastNull.set(val == null);
                    return val == null ? 0L : (Long) val;
                });
                case INSTANT -> when(rs.getObject(idx, OffsetDateTime.class))
                        .thenReturn(val == null ? null : ((Instant) val).atOffset(ZoneOffset.UTC));
                case BOOLEAN -> when(rs.getBoolean(idx)).thenAnswer(_ -> {
                    lastNull.set(val == null);
                    return val != null && (Boolean) val;
                });
            }
        }
        return rs;
    }
}
