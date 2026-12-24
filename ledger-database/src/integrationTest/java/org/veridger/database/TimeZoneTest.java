// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.HistoryMilestoneRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.PasskeyCodeRepository;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.database.repository.ReceiptRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionKeyRepository;
import org.veridger.database.repository.SessionKeyStateRepository;
import org.veridger.database.repository.SessionTokenRepository;
import org.veridger.database.repository.SessionTokenStateRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCaseSpecRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleAckRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.UtcSessionCheck;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.RecordingDataSource.Binding;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Receipt;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.SessionPublicKey;
import org.veridger.domain.model.SessionToken;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.StorageKey;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * REPO-029, REPO-030, SVC-TZ-01, SVC-TZ-02, SCH-019: every time value is UTC whatever the zone of the database session says, and
 * every timestamp is bound as a UTC {@link LocalDateTime} (SCH-019), so the default zone of the JVM is never read. The test changes
 * no state of the whole JVM: a JVM whose zone is not UTC is started as a child process by JvmZoneTest (processTest), where the
 * database layer refuses it unless the entry point pinned UTC.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class TimeZoneTest {

    private static final Instant I = Instant.parse("2026-11-05T10:00:00.123456Z");

    private static LocalDateTime wall(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private LocalDateTime rawWall(LedgerTestContext ctx, String sql, Object... values) {
        return JdbcClient.create(ctx.pool()).sql(sql).params(values)
                .query((rs, _) -> rs.getObject(1, LocalDateTime.class)).single();
    }

    private record Stored(Instant instant, LocalDateTime wall) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9825")
    @DisplayName("REPO-029: the stored value is utc and reads back equal in other session zones")
    @ParameterizedTest
    @ValueSource(strings = {"Asia/Seoul", "America/New_York"})
    void repo029_svcTz02_theStoredValueIsUtcAndReadsBackEqualInOtherSessionZones(String zone) {
        List<Instant> instants = List.of(I, Instant.parse("2026-03-08T07:30:00Z"),
                Instant.parse("2026-11-01T06:30:00Z"));
        try (LedgerTestContext ctx = LedgerTestContext.create(zone)) {
            Seed seed = new Seed(ctx);
            Project project = seed.project();
            List<Stored> stored = IntStream.range(0, instants.size()).mapToObj(i -> {
                Issue issue = seed.issue(project, i + 1, "zone " + i, instants.get(i));
                Issue read = ctx.bean(IssueRepository.class).findById(issue.id()).orElseThrow();
                return new Stored(read.createdAt(), rawWall(ctx, "SELECT created_at FROM issue WHERE id = ?",
                        issue.id().value()));
            }).toList();
            assertThat(stored).isEqualTo(instants.stream().map(i -> new Stored(i, wall(i))).toList());
            assertThat(stored.getFirst().wall().toString()).isEqualTo("2026-11-05T10:00:00.123456");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9826")
    @DisplayName("SVC-TZ-01 / REPO-030: a session that is not utc stops the application with SESSION_ZONE_NOT_UTC and no connection string, and utc starts it")
    @Test
    void svcTz01_aSessionThatIsNotUtcStopsTheApplicationAndUtcStartsIt() {
        try (LedgerTestContext seoul = LedgerTestContext.create("Asia/Seoul")) {
            UtcSessionCheck check = org.veridger.testing.database.TestSchemaServices.utcCheck(seoul.pool(),
                    Clock.systemUTC());
            assertThatThrownBy(check::verify).isInstanceOfSatisfying(InfrastructureException.class, e -> {
                assertThat(e.code()).isEqualTo(InfrastructureCode.SESSION_ZONE_NOT_UTC);
                assertThat(e.args()).hasSize(1);
                assertThat(e.getMessage()).doesNotContain("jdbc:");
            });
            assertThatThrownBy(() -> startWithGuard(seoul)).isInstanceOf(BeanCreationException.class)
                    .hasStackTraceContaining("SESSION_ZONE_NOT_UTC");
        }
        try (LedgerTestContext utc = LedgerTestContext.create("UTC")) {
            org.veridger.testing.database.TestSchemaServices.utcCheck(utc.pool(), Clock.systemUTC()).verify();
            startWithGuard(utc).close();
        }
        UtcSessionCheck.verifyJvmZone();
    }

    private AnnotationConfigApplicationContext startWithGuard(LedgerTestContext ctx) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().registerSingleton("dataSource", ctx.pool());
        context.getBeanFactory().registerSingleton("jdbcClient",
                org.springframework.jdbc.core.simple.JdbcClient.create(ctx.pool()));
        context.getBeanFactory().registerSingleton("jdbcTemplate", new JdbcTemplate(ctx.pool()));
        context.getBeanFactory().registerSingleton("clock", Clock.systemUTC());
        context.register(LedgerSchemaGuardConfiguration.class);
        context.refresh();
        return context;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9827")
    @DisplayName("SCH-019: every timestamp column is written through the single utc conversion")
    @Test
    void sch019_everyTimestampColumnIsWrittenThroughTheSingleUtcConversion() {
        String zone = "Asia/Seoul";
        try (LedgerTestContext ctx = LedgerTestContext.create(zone)) {
            writeAllTimestampColumns(ctx);
            List<Binding> bound = ctx.spy().bindings();
            Class<?>[] forbidden = {java.sql.Timestamp.class, java.util.Date.class, Instant.class,
                    java.time.OffsetDateTime.class, java.time.ZonedDateTime.class};
            assertThat(bound).as("no timestamp is bound in any other way").noneMatch(
                    b -> b.type() != null && List.of(forbidden).contains(b.type()));
            assertThat(bound).noneMatch(b -> "setTimestamp".equals(b.setter()));
            assertThat(bound.stream().filter(b -> b.type() == LocalDateTime.class).count())
                    .isGreaterThanOrEqualTo(15);
            Map<String, Instant> expected = new LinkedHashMap<>();
            expected.put("issue.created_at", I);
            expected.put("issue.updated_at", I);
            expected.put("spec.created_at", I);
            expected.put("spec.updated_at", I);
            expected.put("task.created_at", I);
            expected.put("task.updated_at", I);
            expected.put("deliverable.checked_at", I.plusSeconds(1));
            expected.put("deliverable.recorded_at", I);
            expected.put("issue_case.observed_at", I.plusSeconds(2));
            expected.put("issue_case.recorded_at", I);
            expected.put("ledger_session.opened_at", I);
            expected.put("session_grant.granted_at", I);
            expected.put("session_grant.expires_at", I.plusSeconds(3600));
            expected.put("session_grant.revoked_at", I.plusSeconds(5));
            expected.put("session_grant.last_used_at", I.plusSeconds(4));
            expected.put("grant_preset.created_at", I.plusSeconds(59));
            expected.put("grant_preset.updated_at", I.plusSeconds(60));
            expected.put("session_key.registered_at", I);
            expected.put("session_key.revoked_at", I.plusSeconds(6));
            expected.put("host_key.registered_at", I);
            expected.put("host_key.revoked_at", I.plusSeconds(13));
            expected.put("session_token.issued_at", I);
            expected.put("session_token.expires_at", I.plusSeconds(3600));
            expected.put("session_token.revoked_at", I.plusSeconds(7));
            expected.put("session_token.last_used_at", I.plusSeconds(4));
            expected.put("owner_audit.occurred_at", I);
            expected.put("history.occurred_at", I);
            expected.put("history_milestone.occurred_at", I.plusSeconds(62));
            expected.put("request_receipt.created_at", I);
            expected.put("schema_history.applied_at", LedgerTestContext.START);
            expected.put("owner_passkey.registered_at", I);
            expected.put("owner_passkey_counter.updated_at", I.plusSeconds(12));
            expected.put("owner_passkey_revocation.revoked_at", I.plusSeconds(9));
            expected.put("owner_passkey_code.issued_at", I);
            expected.put("owner_passkey_code.expires_at", I.plusSeconds(900));
            expected.put("owner_passkey_code.used_at", I.plusSeconds(8));
            expected.put("upload_staging.expires_at", I.plusSeconds(600));
            expected.put("upload_staging.created_at", I);
            expected.put("upload_staging.updated_at", I.plusSeconds(10));
            expected.put("attachment.created_at", I);
            expected.put("attachment_storage.created_at", I.plusSeconds(11));
            expected.put("admin_session_policy.updated_at", I.plusSeconds(14));
            expected.put("admin_session_family.created_at", I);
            expected.put("admin_session_family.last_seen_at", I.plusSeconds(15));
            expected.put("admin_session_family.expires_at", I.plusSeconds(86400));
            expected.put("admin_session_family.revoked_at", I.plusSeconds(16));
            expected.put("admin_session_token.issued_at", I);
            expected.put("admin_session_token.rotated_at", I.plusSeconds(17));
            expected.put("oauth_signing_key.created_at", I);
            expected.put("oauth_signing_key.retired_at", I.plusSeconds(18));
            expected.put("oauth_client.created_at", I);
            expected.put("oauth_client.revoked_at", I.plusSeconds(19));
            expected.put("oauth_auth_code.issued_at", I);
            expected.put("oauth_auth_code.handoff_expires_at", I.plusSeconds(60));
            expected.put("oauth_auth_code.handed_off_at", I.plusSeconds(20));
            expected.put("oauth_auth_code.expires_at", I.plusSeconds(120));
            expected.put("oauth_auth_code.consumed_at", I.plusSeconds(21));
            expected.put("oauth_token_family.created_at", I);
            expected.put("oauth_token_family.refreshed_at", I.plusSeconds(22));
            expected.put("oauth_token_family.expires_at", I.plusSeconds(7200));
            expected.put("oauth_token_family.revoked_at", I.plusSeconds(23));
            expected.put("oauth_refresh_token.issued_at", I);
            expected.put("oauth_refresh_token.rotated_at", I.plusSeconds(24));
            expected.put("oauth_token_policy.updated_at", I.plusSeconds(30));
            expected.put("oauth_setting.updated_at", I.plusSeconds(46));
            expected.put("oauth_key_request.requested_at", I.plusSeconds(47));
            expected.put("oauth_key_request.fulfilled_at", I.plusSeconds(48));
            expected.put("oauth_pending_consent.created_at", I.plusSeconds(49));
            expected.put("oauth_pending_consent.expires_at", I.plusSeconds(349));
            expected.put("oauth_pending_consent.consumed_at", I.plusSeconds(50));
            expected.put("test_ci_token.created_at", I.plusSeconds(51));
            expected.put("test_ci_token.expires_at", I.plusSeconds(86451));
            expected.put("test_ci_token.last_used_at", I.plusSeconds(52));
            expected.put("test_ci_token.revoked_at", I.plusSeconds(53));
            expected.put("test_oidc_trust.created_at", I.plusSeconds(54));
            expected.put("test_oidc_trust.updated_at", I.plusSeconds(55));
            expected.put("test_oidc_jti.created_at", I.plusSeconds(56));
            expected.put("test_oidc_jti.expires_at", I.plusSeconds(3656));
            expected.put("test_ci_exchange.created_at", I.plusSeconds(57));
            expected.put("test_ci_exchange.expires_at", I.plusSeconds(957));
            expected.put("test_ci_exchange.revoked_at", I.plusSeconds(58));
            expected.put("adr.created_at", I);
            expected.put("adr.decided_at", I.plusSeconds(25));
            expected.put("adr.updated_at", I.plusSeconds(26));
            expected.put("verification.performed_at", I.plusSeconds(25));
            expected.put("verification.recorded_at", I.plusSeconds(26));
            expected.put("verification_retraction.retracted_at", I.plusSeconds(27));
            expected.put("verification_waiver.waived_at", I.plusSeconds(28));
            expected.put("criterion_version_link.restored_at", I.plusSeconds(29));
            expected.put("project_attr_def.created_at", I.plusSeconds(30));
            expected.put("project_attr.created_at", I.plusSeconds(31));
            expected.put("test_case.created_at", I.plusSeconds(32));
            expected.put("test_case.updated_at", I.plusSeconds(53));
            expected.put("test_case_milestone.linked_at", I.plusSeconds(33));
            expected.put("test_case_test.synced_at", I.plusSeconds(62));
            expected.put("test_case_spec.linked_at", I.plusSeconds(63));
            expected.put("test_tag.created_at", I.plusSeconds(64));
            expected.put("test_case_alias.recorded_at", I.plusSeconds(34));
            expected.put("test_run.created_at", I.plusSeconds(35));
            expected.put("test_run.published_at", I.plusSeconds(36));
            expected.put("test_run_shard.created_at", I.plusSeconds(37));
            expected.put("test_case_state.result_at", I.plusSeconds(61));
            expected.put("test_case_state.non_ci_result_at", I.plusSeconds(38));
            expected.put("test_selector.created_at", I.plusSeconds(39));
            expected.put("test_case_waiver.requested_at", I.plusSeconds(40));
            expected.put("test_case_waiver.decided_at", I.plusSeconds(41));
            expected.put("test_ingest.created_at", I.plusSeconds(42));
            expected.put("test_ingest.purge_after", I.plusSeconds(43));
            expected.put("test_ingest_file.created_at", I.plusSeconds(44));
            expected.put("test_completion_waiver.waived_at", I.plusSeconds(45));
            expected.put("work_rule_ver.created_at", I.plusSeconds(46));
            expected.put("work_rule_rev.published_at", I.plusSeconds(47));
            expected.put("project_rules_rev.created_at", I.plusSeconds(48));
            expected.put("work_rule_proposal.proposed_at", I.plusSeconds(49));
            expected.put("work_rule_proposal.decided_at", I.plusSeconds(50));
            expected.put("work_rule_ack.acked_at", I.plusSeconds(51));
            expected.put("work_rule_waiver.waived_at", I.plusSeconds(52));
            assertThat(expected.keySet()).containsExactlyInAnyOrderElementsOf(SchemaCatalogTest.TIMESTAMP_COLUMNS);
            Map<String, LocalDateTime> actual = expected.keySet().stream().collect(Collectors.toMap(
                    column -> column, column -> rawWall(ctx, "SELECT MAX(" + column.substring(column.indexOf('.') + 1)
                            + ") FROM " + column.substring(0, column.indexOf('.')))));
            assertThat(actual).isEqualTo(expected.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                    e -> wall(e.getValue()))));
        }
    }

    /** The time columns of the test cases: the catalog and the runs through their repositories, the rest by their statements. */
    private static void writeTestTimestamps(LedgerTestContext ctx, Project project, String milestone) {
        String p = project.id().value();
        String code = project.code().value();
        String caseId = code + "-TC-UNIT-0001";
        String caseId2 = code + "-TC-UNIT-0002";
        String run = code + "-TR-0001";
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        ctx.txVoid(() -> {
            cases.insertCases(List.of(
                    new TestCaseRepository.Case(caseId, p, "UNIT", 1, 1, "Case 1", "Verify case 1", null, null, null,
                            null, null, null, null, "k", "b".repeat(64), "b".repeat(64), null, null, null, TestCaseState.ACTIVE, 0,
                            Seed.ALICE.value(), I.plusSeconds(32), Seed.ALICE.value(), I.plusSeconds(53)),
                    new TestCaseRepository.Case(caseId2, p, "UNIT", 2, 2, "Case 2", "Verify case 2", null, null, null,
                            null, null, null, null, "k2", "a".repeat(64), "a".repeat(64), null, null, null, TestCaseState.ACTIVE, 0,
                            Seed.ALICE.value(), I.plusSeconds(32), Seed.ALICE.value(), I.plusSeconds(53))));
            cases.linkCases(List.of(new TestCaseRepository.MilestoneLink(p, caseId, milestone, false, 0,
                    Seed.ALICE.value(), I.plusSeconds(33))));
            cases.insertAliases(p, List.of(new TestCaseRepository.Alias(caseId, caseId2)),
                    Seed.ALICE.value(), I.plusSeconds(34));
            assertThat(ctx.bean(LinkedTestRepository.class).replaceSuite(p, "unit", List.of(new LinkedTestRepository.LinkedTest(caseId,
                    "unit", "pkg.A.t()", null, null, false)), Seed.ALICE.value(), I.plusSeconds(62))).isEmpty();
            Spec checked = new Seed(ctx).spec(project, 9, "checked by a case", I);
            ctx.bean(TestCaseSpecRepository.class).link(new TestCaseSpecRepository.Link(p, caseId, checked.id().value(),
                    Seed.ALICE.value(), I.plusSeconds(63)));
            ctx.bean(TestTagRepository.class).insert(new TestTagRepository.Tag(p, "K", "k", TestTagState.ACTIVE, 0,
                    Seed.ALICE.value(), I.plusSeconds(64)));
            TestRunRepository.Run open = new TestRunRepository.Run(run, p, milestone, 1, "rk", "c".repeat(64), null,
                    TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(),
                    I.plusSeconds(35), null, 0);
            runs.insertRun(open);
            runs.insertShard(run, 1, "d".repeat(64), 1, Seed.ALICE.value(), I.plusSeconds(37));
            List<TestRunRepository.Result> results = List.of(new TestRunRepository.Result(caseId, 1, TestOutcome.PASS,
                    false, 1, null, null));
            runs.insertResults(run, results);
            runs.publish(open, 1, 1, 0, 0, 0, 0, I.plusSeconds(36));
            runs.applyResults(p, milestone, open, results, 1, I.plusSeconds(38));
            // a later result of CI moves the time of the last result and leaves that of the last result outside CI
            TestRunRepository.Run ci = new TestRunRepository.Run(code + "-TR-0002", p, milestone, 2, "rk2", "c".repeat(64), null,
                    TestRunSource.CI, "sub", "main", "abc", 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(),
                    I.plusSeconds(35), null, 0);
            runs.insertRun(ci);
            runs.applyResults(p, milestone, ci, results, 2, I.plusSeconds(61));
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            jdbc.sql("INSERT INTO test_selector (project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, "
                    + "pattern_kind, pattern, created_by, created_at) VALUES (:p, 'TASK', 'T', 1, :m, 'INCLUDE', 'TAG', 'K', "
                    + "'claude:a', :at)").param("p", p).param("m", milestone)
                    .param("at", UtcTime.toDb(I.plusSeconds(39))).update();
            jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, "
                    + "state, requested_by, requested_at, decided_by, decided_at, decide_reason, version) VALUES ("
                    + "'00000000-0000-0000-0000-000000000001', :p, :m, :c, 'FAIL', 'r', 'APPROVED', 'claude:a', :at, "
                    + "'user:owner', :decided, 'ok', 1)").param("p", p).param("m", milestone).param("c", caseId)
                    .param("at", UtcTime.toDb(I.plusSeconds(40)))
                    .param("decided", UtcTime.toDb(I.plusSeconds(41))).update();
            jdbc.sql("INSERT INTO test_ingest (id, project_id, milestone_id, run_id, file_format, parser_version, state, "
                    + "error_line, error_text, created_by, created_at, purge_after, file_sha256, byte_size) VALUES ("
                    + "'00000000-0000-0000-0000-000000000002', :p, :m, :run, 'JUNIT_XML', '1', 'PARSED', NULL, NULL, "
                    + "'claude:a', :at, :purge, :sha, 1)").param("sha", "9".repeat(64)).param("p", p).param("m", milestone).param("run", run)
                    .param("at", UtcTime.toDb(I.plusSeconds(42))).param("purge", UtcTime.toDb(I.plusSeconds(43))).update();
            jdbc.sql("INSERT INTO test_ingest_file (ingest_id, chunk_no, storage_key, key_id, byte_size, chunk_sha256, "
                    + "created_at) VALUES ('00000000-0000-0000-0000-000000000002', 1, :key, 'k1', 1, :sha, :at)")
                    .param("key", "e".repeat(32)).param("sha", "f".repeat(64))
                    .param("at", UtcTime.toDb(I.plusSeconds(44))).update();
        });
    }

    private void writeAllTimestampColumns(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "all columns", I);
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(SpecRepository.class).save(
                Spec.create(SpecId.issue(project.code(), 1),
                        SpecFields.of(Patch.set(project.id().value()), Patch.absent(), Patch.set("s"), Patch.set("d"),
                                Patch.set("ac"), Patch.absent(), Patch.absent(), Patch.absent(), Patch.absent()), I))));
        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> ctx.bean(TaskRepository.class).save(
                Task.plan(TaskId.issue(project.code(), 1),
                        TaskFields.of(Patch.set(project.id().value()), Patch.set("t"), Patch.set("p"),
                                Patch.set("s"), Patch.absent(), Patch.absent(), Patch.absent()), I))));
        Adr adr = new Adr(AdrId.of(project.code(), ctx.tx(() -> ids.nextAdrNo(project.code()))), project.id(), "a",
                AdrStatus.PROPOSED, null, null, null, null, null, null, null, null, 1, I, I, Seed.ALICE.value());
        ctx.tx(() -> {
            ctx.bean(AdrRepository.class).insert(adr);
            Adr decided = adr.moved(AdrStatus.ACCEPTED, null, I.plusSeconds(25));
            return ctx.bean(AdrRepository.class).update(new Adr(decided.id(), decided.projectId(), decided.title(),
                    decided.status(), null, null, null, null, decided.decidedAt(), null, null, null, decided.version(),
                    I, I.plusSeconds(26), decided.createdBy()));
        });
        ctx.tx(() -> ctx.bean(DeliverableRepository.class).insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, issue.id().value(), CodeValue.of("CODE_PATCH"), "f".repeat(40), null,
                "deliverable", "ref", CheckResult.PASSED, I.plusSeconds(1), null, Seed.ALICE, I)));
        ctx.tx(() -> ctx.bean(IssueCaseRepository.class).insert(IssueCase.observe(ids.next(Counter.ISSUE_CASE),
                issue.id(), "seen", null, null, I.plusSeconds(2), Seed.ALICE, I)));
        LedgerSessionRepository sessions = ctx.bean(LedgerSessionRepository.class);
        ctx.txVoid(() -> sessions.insert(Seed.ALICE, 1, "Alias", true, I));
        assertThat(sessions.findByAuthors(List.of(Seed.ALICE.value())))
                .singleElement().satisfies(session -> assertThat(session.openedAt()).isEqualTo(I));
        SessionGrant grant = ctx.tx(() -> ctx.bean(SessionGrantRepository.class).insert(SessionGrant.issue(
                ids.next(Counter.SESSION_GRANT), Seed.ALICE, project.id(), Scope.ISSUE_CREATE, AuthorId.OWNER, I,
                I.plusSeconds(3600), null)));
        GrantStateRepository grants = ctx.bean(GrantStateRepository.class);
        ctx.tx(() -> grants.markUsed(Seed.ALICE, project.id(), Scope.ISSUE_CREATE, I.plusSeconds(4)));
        ctx.tx(() -> grants.revoke(grant.id(), I.plusSeconds(5)));
        SessionPublicKey key = ctx.tx(() -> ctx.bean(SessionKeyRepository.class).insert(SessionPublicKey.register(
                ids.next(Counter.SESSION_KEY), Seed.ALICE, "MCowBQYDK2VwAyEA" + "A".repeat(43), "c".repeat(64),
                AuthorId.OWNER, I, null)));
        ctx.tx(() -> ctx.bean(SessionKeyStateRepository.class).close(key.id(), I.plusSeconds(6)));
        HostKey hostKey = ctx.tx(() -> ctx.bean(HostKeyRepository.class).insert(HostKey.register(
                ids.next(Counter.HOST_KEY), "tz-host", "MCowBQYDK2VwAyEA" + "B".repeat(43), "e".repeat(64), "cli:tz", I,
                null)));
        ctx.tx(() -> ctx.bean(HostKeyStateRepository.class).close(hostKey.id(), I.plusSeconds(13)));
        SessionToken token = ctx.tx(() -> ctx.bean(SessionTokenRepository.class).insert(SessionToken.issue(
                ids.next(Counter.SESSION_TOKEN), Seed.ALICE, "d".repeat(64), "pgtk_tz", AuthorId.OWNER, I,
                I.plusSeconds(3600), null)));
        SessionTokenStateRepository tokenStates = ctx.bean(SessionTokenStateRepository.class);
        ctx.txVoid(() -> {
            tokenStates.touchLastUsed(token.id(), I.plusSeconds(4));
            tokenStates.revoke(token.id(), I.plusSeconds(7));
        });
        ctx.tx(() -> ctx.bean(OwnerAuditRepository.class).insert(new OwnerAuditEntry(
                ids.next(Counter.OWNER_AUDIT), I, "owner", OwnerAction.GRANT_ISSUED, "claude:a|p", null)));
        long historyId = ids.next(Counter.HISTORY);
        ctx.tx(() -> ctx.bean(HistoryRepository.class).insert(new HistoryEntry(historyId, I,
                Seed.ALICE, Channel.AUTHOR.login(), ActorAssurance.DECLARED, HistoryEntity.ISSUE,
                issue.id().value(), HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                "a reason of enough length", null, null, null, new OperationKey(UUID.randomUUID().toString()),
                null, null)));
        VerificationRepository verifications = ctx.bean(VerificationRepository.class);
        String verification = project.code().value() + "-VER-0001";
        ctx.txVoid(() -> {
            verifications.insert(new VerificationRepository.Stored(verification, project.id().value(), 1,
                    VerificationVerdict.PASS,
                    "read it", null, I.plusSeconds(25), I.plusSeconds(26), Seed.ALICE.value()),
                    List.of(new VerificationRepository.Target(DeliverableTarget.ISSUE, issue.id().value())),
                    List.of(new VerificationRepository.Item(1, "what", null, null, null, CheckOutcome.PASS)), List.of());
            verifications.insertRetraction(new VerificationRepository.Retraction(verification, historyId,
                    "a reason of enough length", Seed.ALICE.value(), I.plusSeconds(27)));
            verifications.insertWaiver(new VerificationRepository.Waiver(historyId, project.id().value(),
                    DeliverableTarget.ISSUE,
                    issue.id().value(), "RESOLVED", "no bench", Seed.ALICE.value(), I.plusSeconds(28)));
            ctx.bean(TestCompletionWaiverRepository.class).insert(new TestCompletionWaiverRepository.Waiver(historyId,
                    project.id().value(), DeliverableTarget.ISSUE, issue.id().value(), "RESOLVED", null, 0, 0, 0, 0,
                    0, 0, "no runner", Seed.ALICE.value(), I.plusSeconds(45)));
        });
        // the archive of a 12.x criterion link to another version, restored by the owner tool
        Criterion criterion = seed.criterion(project, project.code().value() + "-C-1", "1.0", "G1");
        ctx.txVoid(() -> ctx.bean(HistoryMilestoneRepository.class).insert(List.of(new HistoryMilestoneRepository.Row(historyId,
                criterion.milestoneId(), project.id().value(), "1.0", I.plusSeconds(62)))));
        ctx.txVoid(() -> ctx.bean(CriterionVersionArchiveRepository.class).insert(
                new CriterionVersionArchiveRepository.Archived(
                        project.id().value(), criterion.id().value(), "0.9", "v-0.9", criterion.milestoneId(),
                        CriterionVersionArchiveRepository.SourceKind.BACKUP, null, I.plusSeconds(29), "cli:alice")));
        writeTestTimestamps(ctx, project, criterion.milestoneId());
        writeWorkRuleTimestamps(ctx, project, issue, historyId);
        ctx.tx(() -> ctx.bean(ReceiptRepository.class).insert(Receipt.reserve(
                new OperationKey(UUID.randomUUID().toString()), ReceiptOperation.SAVE, Sha256.of("a".repeat(64)),
                Seed.ALICE, Channel.AUTHOR, I)));
        PasskeyRepository passkeys = ctx.bean(PasskeyRepository.class);
        ctx.txVoid(() -> {
            passkeys.insert(new OwnerPasskey("credential-1", "owner", "public-key", 0, 1, 0, 0, null, "attestation",
                    "laptop", "AAAA-BBBB-CCCC-DDDD", "owner", I));
            passkeys.advanceSignatureCount("credential-1", 1L, I.plusSeconds(12));
            passkeys.revoke("credential-1", "owner", I.plusSeconds(9));
        });
        PasskeyCodeRepository codes = ctx.bean(PasskeyCodeRepository.class);
        ctx.tx(() -> {
            codes.insert("h".repeat(64), "owner", I, I.plusSeconds(900));
            return codes.spend("h".repeat(64), I.plusSeconds(8));
        });
        String attachmentId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        StorageKey uploadKey = StorageKey.of("a".repeat(32));
        StorageKey fileKey = StorageKey.of("b".repeat(32));
        Sha256 sha = Sha256.of("c".repeat(64));
        ctx.txVoid(() -> {
            ctx.bean(UploadStagingRepository.class).insert(new UploadStaging(uploadId, attachmentId, 0, Seed.ALICE,
                    "op-tz", "f.txt", "text/plain", 1, sha, 0, 0, 0, null, uploadKey, "k1", UploadState.STAGING,
                    I.plusSeconds(600), I, I.plusSeconds(10)));
            ctx.bean(AttachmentRepository.class).insert(new Attachment(attachmentId, Seed.ALICE, I));
            ctx.bean(AttachmentFileRepository.class).insert(new AttachmentFile(attachmentId, 0, "f.txt", "text/plain",
                    1, sha));
            ctx.bean(AttachmentStorageRepository.class).insert(new AttachmentStorage(attachmentId, 0, 0, fileKey, "k1",
                    I.plusSeconds(11)));
        });
        AdminSessionRepository adminSessions = ctx.bean(AdminSessionRepository.class);
        String familyId = UUID.randomUUID().toString();
        String tokenHash = "e".repeat(64);
        ctx.txVoid(() -> {
            adminSessions.updatePolicy(1440, "passkey:owner", I.plusSeconds(14));
            adminSessions.insertFamily(new AdminSessionRepository.FamilyRow(familyId, "passkey:owner", "owner",
                    AdminSignInMethod.PASSKEY, null, "Chrome / Windows", "f".repeat(64), I, I, I.plusSeconds(86400),
                    null, null, null));
            adminSessions.insertToken(new AdminSessionRepository.TokenRow(tokenHash, familyId, I, null));
            adminSessions.touchFamily(familyId, I.plusSeconds(15));
            adminSessions.markTokenRotated(tokenHash, I.plusSeconds(17));
            adminSessions.revokeFamily(familyId, I.plusSeconds(16), "passkey:owner",
                    AdminSessionRevocationReason.REVOKED);
        });
        writeOAuthTimestampColumns(ctx, ids);
        writeCiTimestampColumns(ctx, project.id().value(), criterion.milestoneId());
        var grantPresets = ctx.bean(org.veridger.database.repository.GrantPresetRepository.class);
        ctx.txVoid(() -> {
            grantPresets.insert(new org.veridger.domain.model.GrantPreset("gp_tz_1", "TZ Preset", null,
                    List.of(Scope.READ), 30, 1L, I.plusSeconds(59), I.plusSeconds(59)), "tz preset");
            assertThat(grantPresets.update("gp_tz_1", "TZ Preset", "tz preset", "updated", 30,
                    List.of(Scope.READ, Scope.ISSUE_CREATE), 1L, I.plusSeconds(60))).isTrue();
        });
        org.veridger.database.repository.ProjectAttrRepository attrs =
                ctx.bean(org.veridger.database.repository.ProjectAttrRepository.class);
        ctx.txVoid(() -> {
            attrs.insertDefinition(org.veridger.domain.model.ProjectAttrDef.of("release_note", "릴리스 노트", null,
                    org.veridger.domain.rule.AttributeFormat.TEXT, null, false, false, false, false, 1, null, null, 50,
                    null, 0L, org.veridger.domain.value.AuthorId.OWNER, I.plusSeconds(30)));
            attrs.replace(project.id().value(), "release_note",
                    List.of(org.veridger.domain.model.ProjectAttrValue.ofText("release_note", "yes")),
                    org.veridger.domain.value.AuthorId.OWNER, I.plusSeconds(31));
        });
        assertThat(JdbcClient.create(ctx.pool()).sql("SELECT COUNT(*) FROM issue").query(Integer.class).single())
                .isEqualTo(1);
    }

    /** Writes every timestamp column of the OAuth tables through their repositories: each insert, then each update. */
    private void writeOAuthTimestampColumns(LedgerTestContext ctx, IdAllocator ids) {
        OAuthSigningKeyRepository signingKeys = ctx.bean(OAuthSigningKeyRepository.class);
        OAuthClientRepository clients = ctx.bean(OAuthClientRepository.class);
        OAuthAuthCodeRepository codes = ctx.bean(OAuthAuthCodeRepository.class);
        OAuthTokenRepository tokens = ctx.bean(OAuthTokenRepository.class);
        OAuthTokenPolicyRepository tokenPolicy = ctx.bean(OAuthTokenPolicyRepository.class);
        String keyId = "f".repeat(32);
        String clientId = "oc_tz";
        String handoffHash = "1".repeat(64);
        String codeHash = "2".repeat(64);
        String refreshHash = "3".repeat(64);
        String family = UUID.randomUUID().toString();
        AuthorId author = AuthorId.of("oauth:tz");
        ctx.txVoid(() -> {
            signingKeys.insert(new OAuthSigningKey(keyId, "MCowBQYDK2VwAyEA" + "C".repeat(43), OAuthKeyState.ACTIVE, I,
                    null));
            assertThat(signingKeys.transitionState(keyId, OAuthKeyState.ACTIVE, OAuthKeyState.RETIRED,
                    I.plusSeconds(18))).isTrue();
            clients.insert(new OAuthClientRepository.ClientRow(clientId, null, "tz client",
                    JsonDocument.of("[\"http://127.0.0.1/cb\"]"), OAuthRegistrationKind.MANUAL,
                    OAuthClientAuthMethod.NONE, I, "passkey:owner", null, null));
            long codeId = ids.next(Counter.OAUTH_AUTH_CODE);
            codes.insertHandoff(new OAuthAuthCode(codeId, handoffHash, null, clientId, author, "passkey:owner",
                    "http://127.0.0.1/cb", "st", "challenge", "https://mcp.example.test/mcp", "mcp:tools", I,
                    I.plusSeconds(60), null, I.plusSeconds(120), null, null));
            assertThat(codes.issueCodeForHandoff(handoffHash, "passkey:owner", codeHash, I.plusSeconds(20))).isTrue();
            assertThat(codes.consumeCode(codeId, codeHash, family, I.plusSeconds(21))).isTrue();
            tokens.insertFamily(new OAuthTokenFamily(family, clientId, author, "https://mcp.example.test/mcp",
                    "mcp:tools", "passkey:owner", I, I, I.plusSeconds(7200), null, null, null));
            tokens.insertRefreshToken(new OAuthRefreshToken(refreshHash, family, I, null));
            assertThat(tokens.touchRefreshedFamily(family, I.plusSeconds(22))).isTrue();
            assertThat(tokens.markRefreshTokenRotated(refreshHash, I.plusSeconds(24))).isTrue();
            assertThat(tokens.revokeFamily(family, I.plusSeconds(23), "passkey:owner",
                    OAuthRevocationReason.OWNER_REVOKED)).isTrue();
            assertThat(clients.revoke(clientId, I.plusSeconds(19), "passkey:owner")).isTrue();
            tokenPolicy.updatePolicy(new OAuthTokenLifetimes(Duration.ofSeconds(3600), Duration.ofSeconds(86400)),
                    "passkey:owner", I.plusSeconds(30));
            assertThat(tokenPolicy.readPolicy().updatedAt()).isEqualTo(I.plusSeconds(30));
            ctx.bean(org.veridger.database.repository.OAuthSettingRepository.class).update(
                    org.veridger.domain.rule.OAuthOperationalState.PAUSED, 0, 50, 3600,
                    JsonDocument.of("[\"client.example.test\"]"), "passkey:owner", I.plusSeconds(46));
            var keyRequests = ctx.bean(org.veridger.database.repository.OAuthKeyRequestRepository.class);
            keyRequests.insert(new org.veridger.domain.model.OAuthKeyRequest("kr_tz_1", "passkey:owner",
                    I.plusSeconds(47), null, null, "rotate"));
            keyRequests.fulfillAllPending(I.plusSeconds(48), keyId);
            var pendingConsents = ctx.bean(org.veridger.database.repository.OAuthPendingConsentRepository.class);
            pendingConsents.insert(new org.veridger.domain.model.OAuthPendingConsent("pc_tz_1", clientId,
                    "passkey:owner", "http://127.0.0.1/cb", "st", "challenge", "https://mcp.example.test/mcp",
                    "mcp:tools", I.plusSeconds(49), I.plusSeconds(349), null));
            assertThat(pendingConsents.consume("pc_tz_1", "passkey:owner", I.plusSeconds(50))).isTrue();
        });
    }

    private void writeCiTimestampColumns(LedgerTestContext ctx, String projectId, String milestoneId) {
        var ciTokens = ctx.bean(org.veridger.database.repository.CiTokenRepository.class);
        var oidcTrusts = ctx.bean(org.veridger.database.repository.OidcTrustRepository.class);
        var oidcJtis = ctx.bean(org.veridger.database.repository.OidcJtiRepository.class);
        var ciExchanges = ctx.bean(org.veridger.database.repository.CiExchangeTokenRepository.class);
        ctx.txVoid(() -> {
            ciTokens.insert(new org.veridger.domain.model.CiToken("ct_tz_1", projectId, milestoneId, "ci token",
                    "vdu_12345678", "4".repeat(64), org.veridger.domain.model.CiToken.UPLOAD_SCOPE, "passkey:owner",
                    I.plusSeconds(51), I.plusSeconds(86451), null, null, null));
            assertThat(ciTokens.touchLastUsed("ct_tz_1", I.plusSeconds(52))).isTrue();
            assertThat(ciTokens.revoke("ct_tz_1", I.plusSeconds(53), "passkey:owner")).isTrue();
            oidcTrusts.insert(new org.veridger.database.repository.OidcTrustRepository.PolicyRow("tp_tz_1", projectId,
                    "ci oidc", "https://issuer.example.test", "veridger:test", "sub:1", JsonDocument.of("[]"), 0, 0,
                    null, null, org.veridger.domain.rule.OidcTrustState.ACTIVE, 0L, "passkey:owner",
                    I.plusSeconds(54), "passkey:owner", I.plusSeconds(54)));
            assertThat(oidcTrusts.updateState("tp_tz_1", org.veridger.domain.rule.OidcTrustState.PAUSED, 0L,
                    "passkey:owner", I.plusSeconds(55))).isTrue();
            assertThat(oidcJtis.consume("tp_tz_1", "5".repeat(64), I.plusSeconds(3656), I.plusSeconds(56))).isTrue();
            ciExchanges.insert(new org.veridger.domain.model.CiExchangeToken("cx_tz_1", "tp_tz_1", projectId,
                    "6".repeat(64), org.veridger.domain.model.CiExchangeToken.UPLOAD_ONLY, "sub:1", null, null,
                    I.plusSeconds(57), I.plusSeconds(957), null));
            assertThat(ciExchanges.revokeByTrustId("tp_tz_1", I.plusSeconds(58))).isEqualTo(1);
        });
    }

    /** Writes every timestamp column of the work-rule tables through their repositories. */
    private void writeWorkRuleTimestamps(LedgerTestContext ctx, Project project, Issue issue, long historyId) {
        WorkRuleMutationRepository mut = ctx.bean(WorkRuleMutationRepository.class);
        WorkRuleAckRepository ack = ctx.bean(WorkRuleAckRepository.class);
        String code = project.code().value();
        String ruleId = code + "-R-0001";
        String propId = code + "-P-0001";
        String sha = "a".repeat(64);
        ctx.txVoid(() -> {
            mut.insertNamespace(code, WorkRuleSetKind.PROJECT);
            mut.insertProjectSet(code, project.id().value(), code);
            mut.insertHead(project.id().value(), new RulesRevision(0, null));
            mut.insertRule(ruleId, code, 1, WorkRuleSetState.ACTIVE);
            mut.insertRuleVer(new RuleVerRow(ruleId, code, 1, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null,
                    null, 1, List.of(WorkRulePhase.GENERAL), "Rule", "Body", "token:owner", I.plusSeconds(46)));
            mut.insertSetRev(code, 1, sha, "token:owner", I.plusSeconds(47), "initial publish", false);
            mut.insertSetRevItem(code, 1, ruleId, 1);
            mut.insertProjectRev(project.id().value(), 1, sha, I.plusSeconds(48));
            mut.insertProjectRevSet(project.id().value(), 1, 0, code, 1, sha);
            mut.updateHead(project.id().value(), new RulesRevision(1, sha));
            mut.insertProposal(propId, project.id().value(), code, new WorkRuleProposalTarget(WorkRuleDraftAction.ADD, null,
                    null), WorkRuleLevel.SHOULD, WorkRuleRole.ALL, "PROCESS", null, null, null, "Prop", "Body",
                    List.of(WorkRulePhase.GENERAL), "propose reason", Seed.ALICE.value(), I.plusSeconds(49));
            mut.decideProposal(propId, WorkRuleProposalState.REJECTED, "token:owner", I.plusSeconds(50),
                    "reject reason", 0);
            ack.insertAckIfAbsent(project.id().value(), Seed.ALICE.value(), new RulesRevision(1, sha), I.plusSeconds(51));
            ack.insertWaiver(historyId, project.id().value(), DeliverableTarget.ISSUE, issue.id().value(),
                    "RESOLVED", 1, ruleId + "@v1", "waived reason", Seed.ALICE.value(), I.plusSeconds(52));
        });
    }
}
