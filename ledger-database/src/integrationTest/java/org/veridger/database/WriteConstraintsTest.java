// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import jakarta.validation.Valid;
import jakarta.validation.Validator;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aop.framework.Advised;
import org.springframework.data.repository.Repository;
import org.springframework.util.ClassUtils;
import org.springframework.validation.beanvalidation.MethodValidationInterceptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.AttachmentFileRepository;
import org.veridger.database.repository.AttachmentStorageRepository;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.GrantPresetRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.LinkedTestRepository;
import org.veridger.database.repository.LinkedTestRepository.LinkedTest;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthKeyRequestRepository;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthSettingRepository;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionKeyRepository;
import org.veridger.database.repository.SessionTokenRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestIngestRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleAckRepository;
import org.veridger.database.repository.WorkRuleMutationRepository;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.model.AttachmentStorage;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.CodeAttributes;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.SessionPublicKey;
import org.veridger.domain.model.SessionToken;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.UploadStaging;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableOrigin;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestIngestFormat;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.StorageKey;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalTarget;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * The schema has no CHECK: the constraints of the records and of the parameters keep a wrong value out. Every row of the table
 * writes one wrong value through the repository of the application context and is refused before a statement runs.
 */
@VeridgerKind("INT")
@DatabaseTest
class WriteConstraintsTest {

    private static final Instant T = Instant.parse("2026-11-05T10:00:00Z");
    private static final String REPOSITORIES = "org.veridger.database.repository";
    private static final Instant EARLIER = T.minusSeconds(1);
    private static final String SHA = "a".repeat(64);
    private static final ProjectId PROJECT = ProjectId.of("p");
    private static final IssueId ISSUE = IssueId.of("P-I-0001");

    private LedgerTestContext ctx;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
    }

    /** One wrong write: the rule that it breaks, the path that the failure names, and the call. */
    record Wrong(String rule, String path, Consumer<LedgerTestContext> write) {
        @Override
        public String toString() {
            return rule;
        }
    }

    private static <T> Wrong wrong(String rule, String path, Class<T> repository, Consumer<T> write) {
        return new Wrong(rule, path, ctx -> write.accept(ctx.bean(repository)));
    }

    /** A wrong write whose wrong value is one number. */
    private static <T> Wrong wrong(String rule, String path, Class<T> repository, int value, ObjIntConsumer<T> write) {
        return wrong(rule, path, repository, r -> write.accept(r, value));
    }

    private static CommonCode code(CodeGroup group, String code, CodeDirection direction) {
        return new CommonCode(group, CodeValue.of(code), "x", "x", null, null, 1, CodeState.ACTIVE, direction, AuthorId.OWNER,
                CodeAttributes.NONE);
    }

    private static HistoryEntry history(ActorAssurance assurance, HistoryOp op, @Nullable String toState) {
        return new HistoryEntry(1L, T, AuthorId.OWNER, "owner", assurance, HistoryEntity.ISSUE, ISSUE.value(), op, null, toState,
                null, null, "a reason that is long enough", null, null, null, null, null);
    }

    private static Issue issue(IssueStatus status, @Nullable IssueId mergedInto) {
        return new Issue(ISSUE, PROJECT, "x", null, null, status, mergedInto, null, null, null, 0, 0, T, T, null);
    }

    private static Adr adr(AdrStatus status, @Nullable Instant decidedAt, @Nullable AdrId supersededBy) {
        return new Adr(AdrId.of("P-ADR-0001"), PROJECT, "x", status, null, null, null, null, decidedAt, supersededBy, null, null, 1,
                T, T, "user:owner");
    }

    private static ProjectAttrDef attribute(AttributeFormat type, @Nullable CodeGroup group, int multi, int main, int required,
            int system, int max) {
        return new ProjectAttrDef("attr", "x", "x", type, group, multi, main, required, system, max, null, null, 1,
                CodeState.ACTIVE, 0, AuthorId.OWNER, T);
    }

    private static CiToken ciToken(String scope, Instant expires, @Nullable Instant revokedAt) {
        return new CiToken("t", "p", null, "x", "vdu_x", SHA, scope, "user:owner", T, expires, null, revokedAt, null);
    }

    private static UploadStaging upload(int seq, long declared, long received, long stored, long next) {
        return new UploadStaging("u", "a", seq, AuthorId.OWNER, "k", "f", "text/plain", declared, new Sha256(SHA), received, stored,
                next, null, StorageKey.of("b".repeat(32)), "key", UploadState.STAGING, T.plusSeconds(60), T, T);
    }

    private static TestCaseRepository.Case testCase(String kind, long seq, long no, String title, String purpose,
            @Nullable String refHash, String refKey, long version) {
        return new TestCaseRepository.Case("P-TC-FUN-0001", "p", kind, seq, no, title, purpose, null, null, null, null, null, null,
                null, null, refHash, refKey, null, null, null, TestCaseState.ACTIVE, version, "user:owner", T, "user:owner", T);
    }

    private static TestRunRepository.Run run(long no, int shards, TestRunState state, int pass, @Nullable Instant publishedAt,
            long version) {
        return new TestRunRepository.Run("r", "p", "m", no, "k", SHA, null, TestRunSource.LOCAL, null, null, null, shards, state, null,
                pass, 0, 0, 0, 0, "user:owner", T, publishedAt, version);
    }

    private static TestIngestRepository.Ingest ingest(@Nullable String milestone, long size, @Nullable Long errorLine) {
        return new TestIngestRepository.Ingest("i", "p", milestone, null, SHA, size, TestIngestFormat.JUNIT_XML, "1",
                TestIngestState.STAGED, errorLine, null, "user:owner", T, T.plusSeconds(60));
    }

    private static OwnerPasskey passkey(long count, int uv, int eligible, int state) {
        return new OwnerPasskey("c", "u", "k", count, uv, eligible, state, null, "o", "x", SHA, "user:owner", T);
    }

    private static OidcTrustRepository.PolicyRow trust(int sync, int privateJwks, long version) {
        return new OidcTrustRepository.PolicyRow("t", "p", "x", "https://ci.example", "a", "s", JsonDocument.of("[]"), sync, privateJwks,
                null, null, OidcTrustState.ACTIVE, version, "user:owner", T, "user:owner", T);
    }

    private static void addShardWithPart(TestRunRepository runs, long durationMs) {
        TestCaseResult result = new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 1,
                List.of(new TestResultPart(null, null, TestOutcome.PASS, false, durationMs, null)));
        runs.addShard("r", new TestRunRepository.Shard(1, SHA, 1), List.of(new TestRunRepository.CaseResult("P-TC-FUN-0001", result)),
                "user:owner", T);
    }

    static Stream<Wrong> wrongWrites() {
        return Stream.of(aggregates(), records(), administration(), tests(), invisibleTexts(), workRules()).flatMap(List::stream);
    }

    /** What Spring Data writes. */
    private static List<Wrong> aggregates() {
        return List.of(
                wrong("deliverable: a result needs its reference", "check_ref", DeliverableRepository.class,
                        r -> r.insert(new Deliverable(1L, DeliverableTarget.ISSUE, ISSUE.value(), CodeValue.of("document"), "x", null,
                                "x", "x", null, CheckResult.PASSED, T, null, AuthorId.OWNER, T, DeliverableOrigin.NATIVE))),
                wrong("history: a transition has a state", "to_state", HistoryRepository.class,
                        r -> r.insert(history(ActorAssurance.DECLARED, HistoryOp.TRANSITION, null))),
                wrong("history: only a transition has a state", "to_state", HistoryRepository.class,
                        r -> r.insertAll(List.of(history(ActorAssurance.DECLARED, HistoryOp.CREATE, "OPEN")))),
                wrong("history: a correction names the row", "corrects_id", HistoryRepository.class,
                        r -> r.insert(history(ActorAssurance.DECLARED, HistoryOp.CORRECT, null))),
                wrong("history: an imported operation has a source", "source_ref", HistoryRepository.class,
                        r -> r.insert(history(ActorAssurance.DECLARED, HistoryOp.IMPORT, null))),
                wrong("history: a row of the ledger is declared", "actor_assurance", HistoryRepository.class,
                        r -> r.insert(history(ActorAssurance.IMPORTED_LOGIN, HistoryOp.CREATE, null))),
                wrong("history: a verdict is written by a reviewer", "login", HistoryRepository.class,
                        r -> r.insert(history(ActorAssurance.DECLARED, HistoryOp.TRANSITION, "VERIFIED"))),
                wrong("issue: merged needs the target", "merged_into", IssueRepository.class,
                        r -> r.save(issue(IssueStatus.MERGED, null))),
                wrong("issue: only merged has a target", "merged_into", IssueRepository.class,
                        r -> r.save(issue(IssueStatus.OPEN, IssueId.of("P-I-0002")))),
                wrong("issue: not merged into itself", "merged_into", IssueRepository.class,
                        r -> r.save(issue(IssueStatus.MERGED, ISSUE))),
                wrong("project: active is 0 or 1", "active", ProjectRepository.class,
                        r -> r.insert(new Project(PROJECT, ProjectCode.of("P"), "x", null, 0, 0, 0, 2, 0, null))),
                wrong("project: active is 0 or 1 in the edit", "active", ProjectRepository.class,
                        r -> r.edit(PROJECT, "x", "x", 2, 0)),
                wrong("project: active is 0 or 1 in the switch", "active", ProjectRepository.class,
                        r -> r.setActive(PROJECT, -1, 0)),
                wrong("grant: ends after it begins", "expires_at", SessionGrantRepository.class,
                        r -> r.insert(SessionGrant.issue(1, AuthorId.OWNER, PROJECT, Scope.READ, AuthorId.OWNER, T, T, null))),
                wrong("session token: ends after it begins", "expires_at", SessionTokenRepository.class,
                        r -> r.insert(SessionToken.issue(1, AuthorId.OWNER, SHA, "x", AuthorId.OWNER, T, EARLIER, null))),
                wrong("spec: not its own parent", "parent_id", SpecRepository.class,
                        r -> r.save(new Spec(SpecId.of("P-S-0001"), PROJECT, SpecId.of("P-S-0001"), "x", null, null,
                                SpecStatus.PLANNED, null, null, null, null, 0, T, T, null, null))));
    }

    private static List<Wrong> records() {
        return List.of(
                wrong("adr: number", "id", AdrRepository.class, r -> r.insert(new Adr(AdrId.of("P-ADR-0000"), PROJECT, "x",
                        AdrStatus.PROPOSED, null, null, null, null, null, null, null, null, 1, T, T, "user:owner"))),
                wrong("adr: proposed is not decided", "decided_at", AdrRepository.class, r -> r.insert(adr(AdrStatus.PROPOSED, T, null))),
                wrong("adr: accepted is decided", "decided_at", AdrRepository.class, r -> r.update(adr(AdrStatus.ACCEPTED, null, null))),
                wrong("adr: superseded names the other", "superseded_by", AdrRepository.class,
                        r -> r.update(adr(AdrStatus.SUPERSEDED, T, null))),
                wrong("adr: not superseded by itself", "superseded_by", AdrRepository.class,
                        r -> r.update(adr(AdrStatus.SUPERSEDED, T, AdrId.of("P-ADR-0001")))),
                wrong("attachment file: position", "seq", AttachmentFileRepository.class,
                        r -> r.insert(new AttachmentFile("a", -1, "f", "text/plain", 1, new Sha256(SHA)))),
                wrong("attachment file: size", "size_bytes", AttachmentFileRepository.class,
                        r -> r.insert(new AttachmentFile("a", 0, "f", "text/plain", -1, new Sha256(SHA)))),
                wrong("attachment storage: position", "seq", AttachmentStorageRepository.class,
                        r -> r.insert(new AttachmentStorage("a", -1, 0, StorageKey.of("b".repeat(32)), "k", T))),
                wrong("attachment storage: revision", "rev", AttachmentStorageRepository.class,
                        r -> r.insert(new AttachmentStorage("a", 0, -1, StorageKey.of("b".repeat(32)), "k", T))),
                wrong("criterion link: one target", "target", LinkRepository.class,
                        r -> r.add(new CriterionLink("k", CriterionId.of("c"), null, null, null, AuthorId.OWNER))),
                wrong("issue relation: two issues", "b", LinkRepository.class,
                        r -> r.add(new IssueRelation(ISSUE, ISSUE, CodeValue.of("blocks"), AuthorId.OWNER))),
                wrong("version archive: name", "version_name", CriterionVersionArchiveRepository.class,
                        r -> r.insert(new Archived("p", "c", "", null, "m", SourceKind.HISTORY, 1L, T, "user:owner"))),
                wrong("version archive: history row", "history_id", CriterionVersionArchiveRepository.class,
                        r -> r.insert(new Archived("p", "c", "1", null, "m", SourceKind.HISTORY, null, T, "user:owner"))),
                wrong("verification: number", "ver_no", VerificationRepository.class,
                        r -> r.insert(new VerificationRepository.Stored("v", "p", 0, VerificationVerdict.PASS, "x", null, T, T,
                                "user:owner"),
                                List.of(), List.of(), List.of())),
                wrong("verification: performed before it is recorded", "performed_at", VerificationRepository.class,
                        r -> r.insert(new VerificationRepository.Stored("v", "p", 1, VerificationVerdict.PASS, "x", null, T, EARLIER,
                                "user:owner"), List.of(), List.of(), List.of())),
                item("verification item: number", "no", 0, null, null),
                item("verification item: the rule has its version", "rule_ver_no", 1, "P-R-0001", null),
                item("verification item: version", "rule_ver_no", 1, "P-R-0001", 0L),
                itemText("verification item: what was checked shows", "what", "\u200B", null, null, null),
                itemText("verification item: no hidden character in what was checked", "what", "x\u0007y", null, null, null),
                itemText("verification item: no hidden character in how it was checked", "how", "x", "x\u0007y", null, null),
                itemText("verification item: no hidden character in what was expected", "expected", "x", null, "x\u0007y", null),
                itemText("verification item: no hidden character in what was seen", "actual", "x", null, null, "x\u0007y"),
                record("verification: how it was checked shows", "method_summary", "\u200B", null),
                record("verification: no hidden character in how it was checked", "method_summary", "x\u0007y", null),
                record("verification: no hidden character in its environment", "environment", "x", "x\u0007y"),
                wrong("retraction: no hidden character in its reason", "reason", VerificationRepository.class,
                        r -> r.insertRetraction(new VerificationRepository.Retraction("v", 1, "x\u0007y", "user:owner", T))),
                wrong("verification waiver: no hidden character in its reason", "reason", VerificationRepository.class,
                        r -> r.insertWaiver(new VerificationRepository.Waiver(1, "p", DeliverableTarget.ISSUE, ISSUE.value(),
                                "RESOLVED", "x\u0007y", "user:owner", T))),
                wrong("upload: position", "seq", UploadStagingRepository.class, r -> r.insert(upload(-1, 1, 0, 0, 0))),
                wrong("upload: declared size", "declared_size", UploadStagingRepository.class, r -> r.insert(upload(0, -1, 0, 0, 0))),
                wrong("upload: received size", "received_bytes", UploadStagingRepository.class, r -> r.insert(upload(0, 1, -1, 0, 0))),
                wrong("upload: stored size", "stored_bytes", UploadStagingRepository.class, r -> r.insert(upload(0, 1, 0, -1, 0))),
                wrong("upload: next chunk", "next_sequence", UploadStagingRepository.class, r -> r.insert(upload(0, 1, 0, 0, -1))),
                wrong("upload: stored size while it grows", "stored_bytes", UploadStagingRepository.class, -1,
                        (r, n) -> r.advance("u", 0, n, 0, new Sha256(SHA), T, T)),
                wrong("upload: stored size at the end", "final_stored_bytes", UploadStagingRepository.class, -1,
                        (r, n) -> r.complete("u", n, T)),
                wrong("quota: a sum that is set", "kept_bytes", UploadStagingRepository.class,
                        r -> r.setQuotaCounters(new UploadStagingRepository.QuotaCounters(0, -1))));
    }

    private static Wrong item(String rule, String path, int no, @Nullable String ruleId, @Nullable Long ruleVerNo) {
        return wrong(rule, path, VerificationRepository.class,
                r -> r.insert(new VerificationRepository.Stored("v", "p", 1, VerificationVerdict.PASS, "x", null, T, T, "user:owner"),
                        List.of(), List.of(new VerificationRepository.Item(no, "x", null, null, null, CheckOutcome.PASS, ruleId,
                                ruleVerNo)), List.of()));
    }

    private static Wrong itemText(String rule, String path, String what, @Nullable String how, @Nullable String expected,
            @Nullable String actual) {
        return wrong(rule, path, VerificationRepository.class,
                r -> r.insert(new VerificationRepository.Stored("v", "p", 1, VerificationVerdict.PASS, "x", null, T, T, "user:owner"),
                        List.of(), List.of(new VerificationRepository.Item(1, what, how, expected, actual, CheckOutcome.PASS, null,
                                null)), List.of()));
    }

    private static Wrong record(String rule, String path, String methodSummary, @Nullable String environment) {
        return wrong(rule, path, VerificationRepository.class,
                r -> r.insert(new VerificationRepository.Stored("v", "p", 1, VerificationVerdict.PASS, methodSummary, environment, T, T,
                        "user:owner"), List.of(), List.of(), List.of()));
    }

    private static List<Wrong> administration() {
        return List.of(
                wrong("console session: shortest", "ttlValue", AdminSessionRepository.class, r -> r.updatePolicy(14, null, T)),
                wrong("console session: longest", "ttlValue", AdminSessionRepository.class,
                        r -> r.updatePolicyIf(60, 43_201, "user:owner", T)),
                wrong("code: direction", "direction", CommonCodeRepository.class,
                        r -> r.insert(code(CodeGroup.ISSUE_CATEGORY, "x", CodeDirection.GIVEN))),
                wrong("code: issue_rule is a link", "code", CommonCodeRepository.class,
                        r -> r.insert(code(CodeGroup.RELATION_KIND, "issue_rule", CodeDirection.CANONICAL))),
                wrong("code: test_case_milestone is a link", "code", CommonCodeRepository.class,
                        r -> r.update(code(CodeGroup.RELATION_KIND, "test_case_milestone", CodeDirection.CANONICAL), 0)),
                wrong("preset: days", "defaultExpiryDays", GrantPresetRepository.class,
                        r -> r.insert(new GrantPreset("g", "x", null, List.of(Scope.READ), 0, 1, T, T), "x")),
                wrong("preset: version", "version", GrantPresetRepository.class, 0,
                        (r, n) -> r.insert(new GrantPreset("g", "x", null, List.of(Scope.READ), null, n, T, T), "x")),
                wrong("preset: days in the edit", "defaultExpiryDays", GrantPresetRepository.class,
                        r -> r.update("g", "x", "x", null, 3651, List.of(Scope.READ), 1, T)),
                wrong("attribute: flag", "multi_use", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 2, 0, 0, 0, 1))),
                wrong("attribute: main flag", "main_use", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 1, 2, 0, 0, 1))),
                wrong("attribute: required flag", "required_flag", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 1, 0, 2, 0, 1))),
                wrong("attribute: system flag", "system_flag", ProjectAttrRepository.class,
                        r -> r.updateDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 1, 0, 0, 2, 1), 0)),
                wrong("attribute: count", "max_count", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 1, 0, 0, 0, 51))),
                wrong("attribute: codes have a group", "code_group", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, null, 0, 0, 0, 0, 1))),
                wrong("attribute: several values are codes", "multi_use", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.TEXT, null, 1, 0, 0, 0, 1))),
                wrong("attribute: main of several", "main_use", ProjectAttrRepository.class,
                        r -> r.insertDefinition(attribute(AttributeFormat.CODE, CodeGroup.PROJECT_KIND, 0, 1, 0, 0, 1))),
                value("attribute value: a code or a text", "value", "-", null, null, 0),
                value("attribute value: the key of a text", "key", "x", null, "text", 0),
                value("attribute value: only a code is main", "main_flag", "-", null, "text", 1),
                value("attribute value: the flag", "main_flag", "software", CodeValue.of("software"), null, 2),
                wrong("client: a secret has a method", "secret_hash", OAuthClientRepository.class,
                        r -> r.insert(new ClientRow("c", SHA, "x", JsonDocument.of("[]"), OAuthRegistrationKind.MANUAL,
                                OAuthClientAuthMethod.NONE, T, "user:owner", null, null))),
                wrong("client: the method has a secret", "secret_hash", OAuthClientRepository.class,
                        r -> r.insert(new ClientRow("c", null, "x", JsonDocument.of("[]"), OAuthRegistrationKind.MANUAL,
                                OAuthClientAuthMethod.CLIENT_SECRET_BASIC, T, "user:owner", null, null))),
                wrong("key request: done with its key", "new_key_id", OAuthKeyRequestRepository.class,
                        r -> r.insert(new OAuthKeyRequest("q", "user:owner", T, T, null, null))),
                wrong("consent: ends after it begins", "expires_at", OAuthPendingConsentRepository.class,
                        r -> r.insert(new OAuthPendingConsent("c", "c", "user:owner", "https://a", null, "x", "https://b", "read", T, T,
                                null))),
                wrong("OAuth setting: registration flag", "dcr_enabled_flag", OAuthSettingRepository.class,
                        r -> r.update(OAuthOperationalState.ON, 2, null, null, null, null, T)),
                wrong("OAuth setting: most clients", "dcr_max_clients", OAuthSettingRepository.class,
                        r -> r.update(OAuthOperationalState.ON, null, 10_001, null, null, null, T)),
                wrong("OAuth setting: shortest retention", "prune_retention_sec", OAuthSettingRepository.class,
                        r -> r.update(OAuthOperationalState.ON, null, null, 899, null, null, T)),
                lifetimes("token lifetimes: access", "accessTokenTtl", Duration.ofSeconds(59), Duration.ofDays(1)),
                lifetimes("token lifetimes: refresh", "refreshTokenTtl", Duration.ofSeconds(60), Duration.ofDays(366)),
                lifetimes("token lifetimes: refresh is longer", "refreshTokenTtl", Duration.ofHours(1), Duration.ofHours(1)),
                wrong("trust: sync flag", "allow_sync_flag", OidcTrustRepository.class, r -> r.insert(trust(2, 0, 0))),
                wrong("trust: private address flag", "allow_private_jwks_flag", OidcTrustRepository.class,
                        r -> r.update(trust(0, 2, 1), 0)),
                wrong("trust: version", "version", OidcTrustRepository.class, r -> r.insert(trust(0, 0, -1))),
                wrong("passkey: count", "signature_count", PasskeyRepository.class, r -> r.insert(passkey(-1, 1, 0, 0))),
                wrong("passkey: verified flag", "uv_initialized", PasskeyRepository.class, r -> r.insert(passkey(0, 2, 0, 0))),
                wrong("passkey: eligible flag", "backup_eligible", PasskeyRepository.class, r -> r.insert(passkey(0, 1, 2, 0))),
                wrong("passkey: state flag", "backup_state", PasskeyRepository.class, r -> r.insert(passkey(0, 1, 0, 2))),
                wrong("CI token: scope", "allowed_scope", CiTokenRepository.class, r -> r.insert(ciToken("READ", T.plusSeconds(1), null))),
                wrong("CI token: ends after it begins", "expires_at", CiTokenRepository.class,
                        r -> r.insert(ciToken(CiToken.UPLOAD_SCOPE, T, null))),
                wrong("CI token: revoked by someone", "revoked_by", CiTokenRepository.class,
                        r -> r.insert(ciToken(CiToken.UPLOAD_SCOPE, T.plusSeconds(1), T))),
                wrong("CI exchange: scope", "allowed_scopes", CiExchangeTokenRepository.class,
                        r -> r.insert(new CiExchangeToken("x", "t", "p", SHA, "TEST_SYNC", "s", null, null, T, T.plusSeconds(1), null))),
                wrong("CI exchange: ends after it begins", "expires_at", CiExchangeTokenRepository.class,
                        r -> r.insert(new CiExchangeToken("x", "t", "p", SHA, CiExchangeToken.UPLOAD_ONLY, "s", null, null, T, T, null))));
    }

    /** A row that ends before it begins, and the name of the time it begins at. */
    record EndBefore(Wrong write, String beginning) {
        @Override
        public String toString() {
            return write.rule();
        }
    }

    static Stream<EndBefore> endsBeforeTheBeginning() {
        return Stream.of(
                new EndBefore(wrong("grant: revoked before it was given", "revoked_at", SessionGrantRepository.class,
                        r -> r.insert(new SessionGrant(1L, AuthorId.OWNER, PROJECT, Scope.READ, AuthorId.OWNER, T, null, EARLIER, null,
                                null, SessionGrant.revokedKey(1)))), "granted_at"),
                new EndBefore(wrong("session token: revoked before it was issued", "revoked_at", SessionTokenRepository.class,
                        r -> r.insert(new SessionToken(1L, AuthorId.OWNER, SHA, "x", AuthorId.OWNER, T, null, EARLIER, null, null))),
                        "issued_at"),
                new EndBefore(wrong("session key: closed before it was registered", "revoked_at", SessionKeyRepository.class,
                        r -> r.insert(new SessionPublicKey(1L, AuthorId.OWNER, "k", SHA, AuthorId.OWNER, T, EARLIER, null,
                                SessionPublicKey.closedKey(1), SessionPublicKey.closedKey(1)))), "registered_at"),
                new EndBefore(wrong("host key: closed before it was registered", "revoked_at", HostKeyRepository.class,
                        r -> r.insert(new HostKey(1L, "pc", "k", SHA, "user:owner", T, EARLIER, null, HostKey.closedKey(1),
                                HostKey.closedKey(1)))), "registered_at"),
                new EndBefore(wrong("signing key: retired before it was made", "retired_at", OAuthSigningKeyRepository.class,
                        r -> r.insert(new OAuthSigningKey("k", "k", OAuthKeyState.RETIRED, T, EARLIER))), "created_at"),
                new EndBefore(wrong("client: revoked before it was made", "revoked_at", OAuthClientRepository.class,
                        r -> r.insert(new ClientRow("c", null, "x", JsonDocument.of("[]"), OAuthRegistrationKind.MANUAL,
                                OAuthClientAuthMethod.NONE, T, "user:owner", EARLIER, "user:owner"))), "created_at"),
                new EndBefore(wrong("CI token: revoked before it was made", "revoked_at", CiTokenRepository.class,
                        r -> r.insert(new CiToken("t", "p", null, "x", "vdu_x", SHA, CiToken.UPLOAD_SCOPE, "user:owner", T,
                                T.plusSeconds(1), null, EARLIER, "user:owner"))), "created_at"),
                new EndBefore(wrong("CI exchange: revoked before it was made", "revoked_at", CiExchangeTokenRepository.class,
                        r -> r.insert(new CiExchangeToken("x", "t", "p", SHA, CiExchangeToken.UPLOAD_ONLY, "s", null, null, T,
                                T.plusSeconds(1), EARLIER))), "created_at"));
    }

    private static Wrong value(String rule, String path, String key, @Nullable CodeValue code, @Nullable String text,
            int main) {
        return wrong(rule, path, ProjectAttrRepository.class, r -> r.replace("p", "kind",
                List.of(new ProjectAttrValue("kind", key, code == null ? null : CodeGroup.PROJECT_KIND, code, text, main)),
                AuthorId.OWNER, T));
    }

    private static Wrong lifetimes(String rule, String path, Duration access, Duration refresh) {
        return wrong(rule, path, OAuthTokenPolicyRepository.class,
                r -> r.updatePolicy(new OAuthTokenLifetimes(access, refresh), "user:owner", T));
    }

    private static List<Wrong> tests() {
        return List.of(
                testCaseWrong("test case: kind", "kind_code", testCase(" ", 1, 1, "x", "x", null, "k", 0)),
                testCaseWrong("test case: number of the kind", "kind_seq", testCase("FUN", 0, 1, "x", "x", null, "k", 0)),
                testCaseWrong("test case: number", "case_no", testCase("FUN", 1, 0, "x", "x", null, "k", 0)),
                testCaseWrong("test case: title", "title", testCase("FUN", 1, 1, " ", "x", null, "k", 0)),
                testCaseWrong("test case: purpose", "purpose", testCase("FUN", 1, 1, "x", "", null, "k", 0)),
                testCaseWrong("test case: reference and digest", "test_ref_hash", testCase("FUN", 1, 1, "x", "x", SHA, "k", 0)),
                testCaseWrong("test case: reference key", "test_ref_key", testCase("FUN", 1, 1, "x", "x", null, "", 0)),
                testCaseWrong("test case: version", "version", testCase("FUN", 1, 1, "x", "x", null, "k", -1)),
                wrong("test case: title in the edit", "title", TestCaseRepository.class,
                        r -> r.updateCase(testCase("FUN", 1, 1, " ", "x", null, "k", 0), 0)),
                wrong("test case: title in the edit of many", "title", TestCaseRepository.class,
                        r -> r.updateCases(List.of(testCase("FUN", 1, 1, " ", "x", null, "k", 0)))),
                wrong("test case of a milestone: sequence", "linked_seq", TestCaseRepository.class,
                        r -> r.linkCases(List.of(new TestCaseRepository.MilestoneLink("p", "c", "m", false, -1, "user:owner", T)))),
                wrong("test case of a milestone: sequence in the edit", "linked_seq", TestCaseRepository.class, -1,
                        (r, n) -> r.updateMilestoneLink("p", "c", "m", false, n, "user:owner", T)),
                wrong("test numbers: how many of a kind", "count", IdAllocator.class, 0,
                        (r, n) -> r.nextTestCaseKindNos("p", "FUN", n)),
                wrong("test numbers: the kind", "kind_code", IdAllocator.class, r -> r.nextTestCaseKindNos("p", "", 1)),
                wrong("test numbers: how many", "count", IdAllocator.class, 0, (r, n) -> r.nextTestCaseNos(ProjectCode.of("P"), n)),
                wrong("a range of keys: how many", "count", IdAllocator.class, 0, (r, n) -> r.reserveRange(Counter.OWNER_AUDIT, n)),
                wrong("linked test: suite", "suite", LinkedTestRepository.class,
                        r -> r.replaceSuite("p", "s", List.of(new LinkedTest("c", "", "n", null, null, false)), "user:owner", T)),
                wrong("linked test: name", "test_name", LinkedTestRepository.class,
                        r -> r.replaceSuite("p", "s", List.of(new LinkedTest("c", "s", "", null, null, false)), "user:owner", T)),
                wrong("run: number", "run_no", TestRunRepository.class, r -> r.insertRun(run(0, 1, TestRunState.OPEN, 0, null, 0))),
                wrong("run: shards", "expected_shards", TestRunRepository.class,
                        r -> r.insertRun(run(1, 0, TestRunState.OPEN, 0, null, 0))),
                wrong("run: count", "pass", TestRunRepository.class, r -> r.insertRun(run(1, 1, TestRunState.OPEN, -1, null, 0))),
                wrong("run: version", "version", TestRunRepository.class, r -> r.insertRun(run(1, 1, TestRunState.OPEN, 0,
                        null, -1))),
                wrong("run: published has a sequence", "publish_seq", TestRunRepository.class,
                        r -> r.insertRun(run(1, 1, TestRunState.PUBLISHED, 0, T, 0))),
                wrong("run: only published has a time", "published_at", TestRunRepository.class,
                        r -> r.insertRun(run(1, 1, TestRunState.OPEN, 0, T, 0))),
                wrong("run: count of a publication", "fail", TestRunRepository.class, -1,
                        (r, n) -> r.publish(run(1, 1, TestRunState.SEALED, 0, null, 0), 1, 0, n, 0, 0, 0, T)),
                wrong("run: shards of a change", "expected_shards", TestRunRepository.class, 0,
                        (r, n) -> r.move(run(1, 1, TestRunState.OPEN, 0, null, 0), TestRunState.SEALED, n)),
                wrong("shard: number", "shard_no", TestRunRepository.class, 0,
                        (r, n) -> r.insertShard("r", n, SHA, 0, "user:owner", T)),
                wrong("shard: rows", "rows", TestRunRepository.class, -1, (r, n) -> r.insertShard("r", 1, SHA, n, "user:owner", T)),
                wrong("shard: number with its results", "shard_no", TestRunRepository.class,
                        r -> r.addShard("r", new TestRunRepository.Shard(0, SHA, 0), List.of(), "user:owner", T)),
                wrong("part of a result: time", "result.parts.duration_ms", TestRunRepository.class, -1,
                        WriteConstraintsTest::addShardWithPart),
                result("result: shard", "shard_no", 0, TestOutcome.PASS, false, 1, null),
                result("result: attempts", "attempts", 1, TestOutcome.PASS, false, 0, null),
                result("result: time", "duration_ms", 1, TestOutcome.PASS, false, 1, -1L),
                result("result: only a pass is flaky", "flaky", 1, TestOutcome.FAIL, true, 1, null),
                wrong("summary: count", "members", TestRunRepository.class,
                        r -> r.putSummary(new TestRunRepository.Summary("p", "m", -1, 0, 0, 0, 0, 0))),
                wrong("summary: sequence", "publish_seq", TestRunRepository.class,
                        r -> r.putSummary(new TestRunRepository.Summary("p", "m", 0, 0, 0, 0, -1, 0))),
                wrong("test file: size", "byte_size", TestIngestRepository.class,
                        r -> r.insert(ingest("m", -1, null))),
                wrong("test file: line", "error_line", TestIngestRepository.class,
                        r -> r.insert(ingest("m", 1, 0L))),
                wrong("test file: results have a milestone", "milestone_id", TestIngestRepository.class,
                        r -> r.insert(ingest(null, 1, null))),
                wrong("test file: line of a failure", "line", TestIngestRepository.class, 0,
                        (r, n) -> r.markFailed("i", "1", T, (long) n, "x")),
                wrong("test file chunk: number", "chunk_no", TestIngestRepository.class,
                        r -> r.insertChunk("i", new TestIngestRepository.Chunk(-1, "s", "k", 1, SHA), T)),
                wrong("test file chunk: size", "byte_size", TestIngestRepository.class,
                        r -> r.insertChunk("i", new TestIngestRepository.Chunk(0, "s", "k", -1, SHA), T)),
                wrong("selector: number", "selector_no", TestScopeRepository.class,
                        r -> r.insertSelector(new TestScopeRepository.Selector("p", "ISSUE", ISSUE.value(), 0, "m",
                                TestSelectorMode.INCLUDE, TestPatternKind.CASE, "c", "user:owner", T))),
                wrong("completion waiver: count", "not_run", TestCompletionWaiverRepository.class,
                        r -> r.insert(new TestCompletionWaiverRepository.Waiver(1, "p", DeliverableTarget.ISSUE, ISSUE.value(), "RESOLVED",
                                null, 0, -1, 0, 0, 0, 0, "x", "user:owner", T))),
                wrong("completion waiver: no hidden character in its reason", "reason", TestCompletionWaiverRepository.class,
                        r -> r.insert(new TestCompletionWaiverRepository.Waiver(1, "p", DeliverableTarget.ISSUE, ISSUE.value(), "RESOLVED",
                                null, 0, 0, 0, 0, 0, 0, "x\u0007y", "user:owner", T))));
    }

    /** A text of a test case that shows nothing (a Hangul filler; the characters of this kind are those of VisibleTextTest). */
    private static List<Wrong> invisibleTexts() {
        String text = Character.toString(0x3164);
        return List.of(
                testCaseWrong("test case: kind that shows nothing", "kind_code", testCase(text, 1, 1, "x", "x", null, "k", 0)),
                testCaseWrong("test case: title that shows nothing", "title", testCase("FUN", 1, 1, text, "x", null, "k", 0)),
                testCaseWrong("test case: purpose that shows nothing", "purpose", testCase("FUN", 1, 1, "x", text, null, "k", 0)),
                testCaseWrong("test case: reference key that shows nothing", "test_ref_key",
                        testCase("FUN", 1, 1, "x", "x", null, text, 0)));
    }

    private static Wrong testCaseWrong(String rule, String path, TestCaseRepository.Case wrong) {
        return wrong(rule, path, TestCaseRepository.class, r -> r.insertCases(List.of(wrong)));
    }

    private static Wrong result(String rule, String path, int shard, TestOutcome outcome, boolean flaky, int attempts,
            @Nullable Long time) {
        return wrong(rule, path, TestRunRepository.class, r -> r.insertResults("r",
                List.of(new TestRunRepository.Result("P-TC-FUN-0001", shard, outcome, flaky, attempts, time, null))));
    }

    private static List<Wrong> workRules() {
        return List.of(
                revision("project rules: no digest at 0", "sha256", new RulesRevision(0, SHA)),
                revision("project rules: a digest above 0", "sha256", new RulesRevision(1, null)),
                revision("project rules: number", "no", new RulesRevision(-1, null)),
                wrong("project rules: the advance", "sha256", WorkRuleMutationRepository.class,
                        r -> r.updateHead("p", new RulesRevision(2, null))),
                wrong("acknowledgement: digest", "sha256", WorkRuleAckRepository.class,
                        r -> r.insertAckIfAbsent("p", "user:owner", new RulesRevision(1, null), T)),
                wrong("rule waiver: revision", "rules_rev", WorkRuleAckRepository.class, 0, (r, n) -> r.insertWaiver(1,
                        "p", DeliverableTarget.ISSUE, ISSUE.value(), "RESOLVED", n, "x", "x", "user:owner", T)),
                wrong("rule waiver: no hidden character in its reason", "reason", WorkRuleAckRepository.class, r -> r.insertWaiver(1,
                        "p", DeliverableTarget.ISSUE, ISSUE.value(), "RESOLVED", 1, "x", "x\u0007y", "user:owner", T)),
                wrong("project revision: number", "rev_no", WorkRuleMutationRepository.class, 0,
                        (r, n) -> r.insertProjectRev("p", n, SHA, T)),
                wrong("project revision: position", "pos", WorkRuleMutationRepository.class, -1,
                        (r, n) -> r.insertProjectRevSet("p", 1, n, "S", 1, SHA)),
                wrong("set revision: number", "rev_no", WorkRuleMutationRepository.class, 0,
                        (r, n) -> r.insertSetRev("S", n, SHA, "user:owner", T, "x", false)),
                wrong("rule: version", "ver_no", WorkRuleMutationRepository.class, 0,
                        (r, n) -> r.insertRule("S-R-0001", "S", n, WorkRuleSetState.ACTIVE)),
                wrong("rule: version of the pointer", "ver_no", WorkRuleMutationRepository.class, 0,
                        (r, n) -> r.updateRulePointer("S-R-0001", n, WorkRuleSetState.ACTIVE)),
                wrong("rule version: number", "ver_no", WorkRuleMutationRepository.class, r -> r.insertRuleVer(ruleVersion(0, null))),
                wrong("rule version: not over itself", "overrides_rule_id", WorkRuleMutationRepository.class,
                        r -> r.insertRuleVer(ruleVersion(1, "S-R-0001"))),
                proposal("proposal: a new rule has no target", "target_rule_id", WorkRuleDraftAction.ADD, "S-R-0001", null),
                proposal("proposal: a new rule has no version", "base_ver_no", WorkRuleDraftAction.ADD, null, 1L),
                proposal("proposal: a change has a target", "target_rule_id", WorkRuleDraftAction.CHANGE, null, 1L),
                proposal("proposal: a change has a version", "base_ver_no", WorkRuleDraftAction.RETIRE, "S-R-0001", null),
                proposal("proposal: version", "base_ver_no", WorkRuleDraftAction.CHANGE, "S-R-0001", 0L));
    }

    private static Wrong revision(String rule, String path, RulesRevision revision) {
        return wrong(rule, path, WorkRuleMutationRepository.class, r -> r.insertHead("p", revision));
    }

    private static RuleVerRow ruleVersion(long no, @Nullable String overrides) {
        return new RuleVerRow("S-R-0001", "S", no, WorkRuleLevel.MUST, WorkRuleRole.ALL, "PROCESS", null, null, overrides, 1,
                List.of(WorkRulePhase.GENERAL), "x", "x", "user:owner", T);
    }

    private static Wrong proposal(String rule, String path, WorkRuleDraftAction action, @Nullable String target,
            @Nullable Long base) {
        return wrong(rule, path, WorkRuleMutationRepository.class, r -> r.insertProposal("S-P-0001", "p", "S",
                new WorkRuleProposalTarget(action, target, base), null, null, null, null, null, null, null, null, null, "x",
                "user:owner", T));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9833")
    @DisplayName("a wrong value is refused where it is written, with the path of the rule, before a statement runs")
    @ParameterizedTest
    @MethodSource("wrongWrites")
    void aWrongValueIsRefused(Wrong wrong) {
        ctx.spy().clear();

        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> ctx.txVoid(() -> LedgerTestContext.asVoid(AuthorId.OWNER, () -> wrong.write().accept(ctx))));

        assertThat(refused).as("refused by a constraint").isNotNull();
        assertThat(refused.issues()).extracting(ValidationIssue::path).contains(wrong.path());
        assertThat(ctx.spy().statements()).as("no statement ran").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9834")
    @DisplayName("a row that ends before it begins is refused, before a statement runs, with the reason that it must not be before its beginning")
    @ParameterizedTest
    @MethodSource("endsBeforeTheBeginning")
    void anEndBeforeTheBeginningSaysSo(EndBefore wrong) {
        ctx.spy().clear();

        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> ctx.txVoid(() -> LedgerTestContext.asVoid(AuthorId.OWNER, () -> wrong.write().write().accept(ctx))));

        assertThat(refused.issues()).containsExactly(new ValidationIssue(wrong.write().path(), ValidationReason.MUST_NOT_BE_BEFORE,
                List.of(wrong.beginning()), List.of()));
        assertThat(ctx.spy().statements()).as("no statement ran").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9835")
    @DisplayName("a text of a test case with a character that its field may not hold is refused with that character, also between "
            + "visible ones; a line break and a tab are refused in a field of one line and kept in the purpose")
    @Test
    void aForbiddenCharacterInATextIsNamed() {
        for (int cp : new int[] {0x0000, 0x000D, 0x200B, 0x202E, 0xD800, 0xE000}) {
            String mixed = "a" + Character.toString(cp) + "b";
            assertRefused(testCase("FUN", 1, 1, "x", mixed, null, "k", 0), "purpose", cp);
        }
        for (int cp : new int[] {0x0000, '\n', '\t', 0x200B, 0x202E}) {
            String mixed = "a" + Character.toString(cp) + "b";
            assertRefused(testCase(mixed, 1, 1, "x", "x", null, "k", 0), "kind_code", cp);
            assertRefused(testCase("FUN", 1, 1, mixed, "x", null, "k", 0), "title", cp);
            assertRefused(testCase("FUN", 1, 1, "x", "x", null, mixed, 0), "test_ref_key", cp);
        }
        assertThat(refusal(testCase("FUN", 1, 1, "x", "x", null, " ", 0)).issues())
                .containsExactly(new ValidationIssue("test_ref_key", ValidationReason.REQUIRED, List.of()));
        assertThat(ctx.bean(Validator.class).validate(
                testCase("FUN", 1, 1, "a title", "first line\n\tsecond line", null, "manual:P-TC-FUN-0001", 0))).isEmpty();
    }

    private void assertRefused(TestCaseRepository.Case wrong, String path, int cp) {
        assertThat(refusal(wrong).issues()).containsExactly(new ValidationIssue(path, ValidationReason.CONTAINS_CONTROL_CHAR,
                List.of("U+%04X".formatted(cp))));
    }

    private ValidationException refusal(TestCaseRepository.Case wrong) {
        ValidationException refused = catchThrowableOfType(ValidationException.class,
                () -> ctx.bean(TestCaseRepository.class).insertCases(List.of(wrong)));
        assertThat(refused).as("refused by a constraint").isNotNull();
        return refused;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9836")
    @DisplayName("every repository method that has a constraint is run by the method validation, and every record with a constraint is validated where it is passed")
    @Test
    void everyConstraintIsRun() {
        Validator validator = ctx.bean(Validator.class);
        List<String> notRun = new ArrayList<>();
        int constrained = 0;
        for (String name : ctx.beanNames()) {
            Object bean = ctx.bean(name);
            // Spring Data makes a repository from an interface; the others are classes
            Class<?> type = bean instanceof Repository<?, ?> && bean instanceof Advised advised
                    ? Arrays.stream(advised.getProxiedInterfaces()).filter(i -> i.getPackageName().equals(REPOSITORIES))
                            .findFirst().orElseThrow()
                    : ClassUtils.getUserClass(bean);
            if (!type.getPackageName().equals(REPOSITORIES)) {
                continue;
            }
            boolean validated = bean instanceof Advised advised && Arrays.stream(advised.getAdvisors())
                    .anyMatch(advisor -> advisor.getAdvice().getClass().getName().contains("LedgerValidationConfiguration")
                            || advisor.getAdvice() instanceof MethodValidationInterceptor);
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) {
                    continue; // a private method is reached through a public one, and a static one writes nothing
                }
                for (Parameter parameter : method.getParameters()) {
                    boolean marked = isMarked(parameter) || elements(parameter).anyMatch(WriteConstraintsTest::isMarked);
                    boolean holdsRules = validator.getConstraintsForClass(parameter.getType()).isBeanConstrained()
                            || elements(parameter).anyMatch(e -> e.getType() instanceof Class<?> element
                                    && validator.getConstraintsForClass(element).isBeanConstrained());
                    if (holdsRules && !marked && !(bean instanceof Repository<?, ?>)) { // an aggregate is validated when it is converted
                        notRun.add(method + ": " + parameter.getName() + " has constraints and is not @Valid");
                    }
                    if (marked) {
                        constrained++;
                        if (!validated) {
                            notRun.add(method + ": the class is not @Validated");
                        }
                    }
                }
            }
        }
        assertThat(constrained).as("the rule is not vacuous").isGreaterThan(50);
        assertThat(notRun).isEmpty();
    }

    private static boolean isMarked(AnnotatedElement element) {
        return element.isAnnotationPresent(Valid.class) || Arrays.stream(element.getAnnotations())
                .anyMatch(a -> a.annotationType().isAnnotationPresent(jakarta.validation.Constraint.class));
    }

    private static Stream<java.lang.reflect.AnnotatedType> elements(Parameter parameter) {
        return parameter.getAnnotatedType() instanceof AnnotatedParameterizedType generic
                ? Arrays.stream(generic.getAnnotatedActualTypeArguments()) : Stream.empty();
    }
}
