// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.update.UpdateService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.MilestoneCasesTab;
import org.veridger.application.admin.RecordCoverageScreens;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.application.tests.PurposeChecks;
import org.veridger.application.tests.RecordChecks;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.CoverageStanding;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.PurposeState;
import org.veridger.domain.rule.RelationEnd;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.VerificationGap;
import org.veridger.domain.rule.VerificationTargetStatus;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.veridger.release.UpdateState;

/**
 * Resolves localized display names for closed domain enums (from the message bundles) and common codes (from each
 * code's Korean or English name according to the active request locale). Canonical wire tokens stay intact in form
 * values and URLs.
 */
@Component("labels")
@RequiredArgsConstructor
public class Labels {

    private static final String CODE_MAP_ATTR = Labels.class.getName() + ".codeMap";

    private static final Map<String, String> ADR_STATUS_KEYS = Map.of(
            AdrStatus.PROPOSED.name(), "adr.status.PROPOSED",
            AdrStatus.ACCEPTED.name(), "adr.status.ACCEPTED",
            AdrStatus.REJECTED.name(), "adr.status.REJECTED",
            AdrStatus.SUPERSEDED.name(), "adr.status.SUPERSEDED",
            AdrStatus.DEPRECATED.name(), "adr.status.DEPRECATED");

    private static final Map<String, String> ADR_PART_KEYS = Map.of(
            "context", "adr.context",
            "decision", "adr.decision",
            "alternatives", "adr.alternatives",
            "consequences", "adr.consequences");

    /** The states that the history of a release criterion of an earlier release names. */
    private static final Map<String, String> CRITERION_STATE_KEYS = Map.of(
            "UNKNOWN", "criterion.state.UNKNOWN",
            "PLANNED", "criterion.state.PLANNED",
            "ACTIVE", "criterion.state.ACTIVE",
            "COMPLETED", "criterion.state.COMPLETED",
            "MET", "criterion.state.MET",
            "NOT_MET", "criterion.state.NOT_MET");

    private static final Map<String, String> ATTENTION_KEYS = Map.ofEntries(
            Map.entry(AttentionKind.OPEN_WITH_DELIVERABLE.name(), "attention.OPEN_WITH_DELIVERABLE"),
            Map.entry(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE.name(), "attention.RESOLVED_WITHOUT_DELIVERABLE"),
            Map.entry(AttentionKind.OPEN_NO_OWNER.name(), "attention.OPEN_NO_OWNER"),
            Map.entry(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED.name(), "attention.SPEC_COMPLETED_NOT_VERIFIED"),
            Map.entry(AttentionKind.TASK_UNKNOWN.name(), "attention.TASK_UNKNOWN"),
            Map.entry(AttentionKind.DONE_NOT_VERIFIED.name(), "attention.DONE_NOT_VERIFIED"),
            Map.entry(AttentionKind.RESOLVED_TESTS_WAIVED.name(), "attention.RESOLVED_TESTS_WAIVED"),
            Map.entry(AttentionKind.RESOLVED_THEN_FAILED.name(), "attention.RESOLVED_THEN_FAILED"),
            Map.entry(AttentionKind.DONE_TESTS_WAIVED.name(), "attention.DONE_TESTS_WAIVED"),
            Map.entry(AttentionKind.DONE_THEN_FAILED.name(), "attention.DONE_THEN_FAILED"));

    private static final Map<String, String> TEST_CASE_STATE_KEYS = Map.of(
            TestCaseState.ACTIVE.name(), "tests.caseState.ACTIVE",
            TestCaseState.RETIRED.name(), "tests.caseState.RETIRED");

    private static final Map<String, String> TEST_TAG_STATE_KEYS = Map.of(
            TestTagState.ACTIVE.name(), "tests.tagState.ACTIVE",
            TestTagState.RETIRED.name(), "tests.tagState.RETIRED");

    private static final Map<String, String> TEST_PLAN_STATE_KEYS = Map.of(
            "STAGING", "tests.planState.STAGING",
            "PUBLISHED", "tests.planState.PUBLISHED",
            "HELD", "tests.planState.HELD",
            "ABANDONED", "tests.planState.ABANDONED");

    private static final Map<String, String> OAUTH_SCOPE_NAME_KEYS = Map.of(
            "mcp_tools", "oauth.scopeName.mcp_tools",
            "offline_access", "oauth.scopeName.offline_access");

    private static final Map<String, String> OAUTH_SCOPE_DESC_KEYS = Map.of(
            "mcp_tools", "oauth.scope.mcp_tools",
            "offline_access", "oauth.scope.offline_access");

    private static final Map<String, String> OAUTH_AUTH_METHOD_KEYS = Map.of(
            OAuthClientAuthMethod.NONE.wireValue(), "oauth.authMethod.none",
            OAuthClientAuthMethod.CLIENT_SECRET_POST.wireValue(), "oauth.authMethod.client_secret_post",
            OAuthClientAuthMethod.CLIENT_SECRET_BASIC.wireValue(), "oauth.authMethod.client_secret_basic");

    private static final Map<String, String> OAUTH_AUTH_METHOD_HELP_KEYS = Map.of(
            OAuthClientAuthMethod.NONE.wireValue(), "oauth.authMethod.help.none",
            OAuthClientAuthMethod.CLIENT_SECRET_POST.wireValue(), "oauth.authMethod.help.client_secret_post",
            OAuthClientAuthMethod.CLIENT_SECRET_BASIC.wireValue(), "oauth.authMethod.help.client_secret_basic");

    private static final Map<String, String> OAUTH_REG_KIND_KEYS = Map.of(
            OAuthRegistrationKind.DCR.name(), "oauth.regKind.DCR",
            OAuthRegistrationKind.MANUAL.name(), "oauth.regKind.MANUAL");

    private static final Map<String, String> OAUTH_REASON_KEYS = Map.of(
            OAuthRevocationReason.OWNER_REVOKED.name(), "oauth.reason.OWNER_REVOKED",
            OAuthRevocationReason.CLIENT_REVOKED.name(), "oauth.reason.CLIENT_REVOKED",
            OAuthRevocationReason.TOKEN_REVOKED.name(), "oauth.reason.TOKEN_REVOKED",
            OAuthRevocationReason.REUSE_DETECTED.name(), "oauth.reason.REUSE_DETECTED",
            OAuthRevocationReason.CODE_REPLAY.name(), "oauth.reason.CODE_REPLAY");

    private static final Map<String, String> OAUTH_KEY_STATE_KEYS = Map.of(
            OAuthKeyState.ACTIVE.name(), "oauth.keyState.ACTIVE",
            OAuthKeyState.VERIFY_ONLY.name(), "oauth.keyState.VERIFY_ONLY",
            OAuthKeyState.RETIRED.name(), "oauth.keyState.RETIRED");

    private static final Map<String, String> CI_PERMISSION_KEYS = Map.of(
            Scope.TEST_UPLOAD.token(), "ci.oidc.perm.test_upload",
            Scope.TEST_SYNC.token(), "ci.oidc.perm.test_sync");

    private static final Map<String, String> CI_OIDC_STATE_KEYS = Map.of(
            OidcTrustState.ACTIVE.name(), "ci.oidc.state.ACTIVE",
            OidcTrustState.PAUSED.name(), "ci.oidc.state.PAUSED",
            OidcTrustState.REVOKED.name(), "ci.oidc.state.REVOKED");

    private static final Map<String, String> SIGN_IN_METHOD_KEYS = Map.of(
            AdminSignInMethod.PASSKEY.name(), "sessions.method.PASSKEY",
            AdminSignInMethod.OIDC.name(), "sessions.method.OIDC",
            AdminSignInMethod.TOKEN.name(), "sessions.method.TOKEN",
            "CLI", "sessions.method.CLI",
            OAuthRegistrationKind.DCR.name(), "sessions.method.DCR",
            "SYSTEM", "sessions.method.SYSTEM",
            "OTHER", "sessions.method.OTHER",
            "unknown", "sessions.method.unknown");

    private static final Map<String, String> AUDIT_SUBJECT_KEYS = Map.of(
            "oauth_setting", "oauth.audit.subject.oauth_setting",
            "oauth_token_policy", "oauth.audit.subject.oauth_token_policy",
            "oauth_signing_key", "oauth.audit.subject.oauth_signing_key",
            "oauth_pending_consent", "oauth.audit.subject.oauth_pending_consent",
            "all_oauth_grants", "oauth.audit.subject.all_oauth_grants",
            "unused_dcr_clients", "oauth.audit.subject.unused_dcr_clients",
            "grant_preset", "oauth.audit.subject.grant_preset",
            "admin_session_policy", "oauth.audit.subject.admin_session_policy",
            "attachment_storage", "oauth.audit.subject.attachment_storage",
            "review_guidelines", "oauth.audit.subject.review_guidelines");

    private static final Map<String, String> CODE_DIRECTION_KEYS = Map.of(
            CodeDirection.GIVEN.name(), "codes.direction.GIVEN",
            CodeDirection.CANONICAL.name(), "codes.direction.CANONICAL");

    private static final Map<String, String> DELIVERABLE_ATTACHMENT_KEYS = Map.of(
            "yes", "deliverables.attachment.yes",
            "no", "deliverables.attachment.no");

    private static final Map<String, String> ISSUE_RELATION_END_KEYS = Map.of(
            RelationEnd.A.token(), "issue.relationEnd.a",
            RelationEnd.B.token(), "issue.relationEnd.b");

    /** The scopes that stood for several permissions at once: none is granted any more, and revoked grants keep the name. */
    private static final Map<String, String> RETIRED_SCOPE_KEYS = Map.of(
            "issue", "grants.scope.issue",
            "spec", "grants.scope.spec",
            "task", "grants.scope.task",
            "deliverable", "grants.scope.deliverable");

    private static final Map<String, String> GRANT_GROUP_KEYS = Map.of(
            "issue", "grants.group.issue",
            "spec", "grants.group.spec",
            "task", "grants.group.task",
            "deliverable", "grants.group.deliverable",
            "adr", "grants.group.adr",
            "verification", "grants.group.verification",
            "milestone", "grants.group.milestone",
            "test", "grants.group.test",
            "rule", "grants.group.rule");

    private static final Map<String, String> GRANT_MATRIX_COL_KEYS = Map.of(
            "issue", "grants.matrix.col.issue",
            "spec", "grants.matrix.col.spec",
            "task", "grants.matrix.col.task",
            "deliverable", "grants.matrix.col.deliverable",
            "milestone", "grants.matrix.col.milestone",
            "adr", "grants.matrix.col.adr",
            "verification", "grants.matrix.col.verification",
            "test", "grants.matrix.col.test",
            "rule", "grants.matrix.col.rule");

    private static final Map<String, String> GRANT_STATUS_KEYS = Map.of(
            SessionListStatus.ANY.name(), "grants.status.ANY",
            SessionListStatus.GRANTED.name(), "grants.status.GRANTED",
            SessionListStatus.NONE.name(), "grants.status.NONE",
            SessionListStatus.EXPIRING.name(), "grants.status.EXPIRING");

    private static final Map<String, String> GRANT_SORT_KEYS = Map.of(
            SessionListSort.ALIAS.name(), "grants.sort.ALIAS",
            SessionListSort.RECENT.name(), "grants.sort.RECENT",
            SessionListSort.EXPIRY.name(), "grants.sort.EXPIRY");

    private static final Map<String, String> SCOPE_DESC_KEYS = Map.ofEntries(
            Map.entry(Scope.READ.token(), "grants.scope.desc.read"),
            Map.entry(Scope.ISSUE_CREATE.token(), "grants.scope.desc.issue_create"),
            Map.entry(Scope.ISSUE_UPDATE.token(), "grants.scope.desc.issue_update"),
            Map.entry(Scope.SPEC_CREATE.token(), "grants.scope.desc.spec_create"),
            Map.entry(Scope.SPEC_UPDATE.token(), "grants.scope.desc.spec_update"),
            Map.entry(Scope.TASK_CREATE.token(), "grants.scope.desc.task_create"),
            Map.entry(Scope.TASK_UPDATE.token(), "grants.scope.desc.task_update"),
            Map.entry(Scope.DELIVERABLE_ADD.token(), "grants.scope.desc.deliverable_create"),
            Map.entry(Scope.DELIVERABLE_EDIT.token(), "grants.scope.desc.deliverable_update"),
            Map.entry(Scope.MILESTONE_CREATE.token(), "grants.scope.desc.milestone_create"),
            Map.entry(Scope.MILESTONE_UPDATE.token(), "grants.scope.desc.milestone_update"),
            Map.entry(Scope.ADR_CREATE.token(), "grants.scope.desc.adr_create"),
            Map.entry(Scope.ADR_UPDATE.token(), "grants.scope.desc.adr_update"),
            Map.entry(Scope.VERIFICATION_REC.token(), "grants.scope.desc.verification_record"),
            Map.entry(Scope.VERIFY.token(), "grants.scope.desc.verify"),
            Map.entry(Scope.TEST_SYNC.token(), "grants.scope.desc.test_sync"),
            Map.entry(Scope.TEST_UPLOAD.token(), "grants.scope.desc.test_upload"),
            Map.entry(Scope.TEST_SCOPE.token(), "grants.scope.desc.test_scope"),
            Map.entry(Scope.RULE_PROPOSE.token(), "grants.scope.desc.rule_propose"),
            Map.entry(Scope.RULE_PUBLISH.token(), "grants.scope.desc.rule_publish"));

    private static final Map<String, String> SCOPE_HELP_KEYS = Map.ofEntries(
            Map.entry(Scope.READ.token(), "grants.scope.help.read"),
            Map.entry(Scope.ISSUE_CREATE.token(), "grants.scope.help.issue_create"),
            Map.entry(Scope.ISSUE_UPDATE.token(), "grants.scope.help.issue_update"),
            Map.entry(Scope.SPEC_CREATE.token(), "grants.scope.help.spec_create"),
            Map.entry(Scope.SPEC_UPDATE.token(), "grants.scope.help.spec_update"),
            Map.entry(Scope.TASK_CREATE.token(), "grants.scope.help.task_create"),
            Map.entry(Scope.TASK_UPDATE.token(), "grants.scope.help.task_update"),
            Map.entry(Scope.DELIVERABLE_ADD.token(), "grants.scope.help.deliverable_create"),
            Map.entry(Scope.DELIVERABLE_EDIT.token(), "grants.scope.help.deliverable_update"),
            Map.entry(Scope.MILESTONE_CREATE.token(), "grants.scope.help.milestone_create"),
            Map.entry(Scope.MILESTONE_UPDATE.token(), "grants.scope.help.milestone_update"),
            Map.entry(Scope.ADR_CREATE.token(), "grants.scope.help.adr_create"),
            Map.entry(Scope.ADR_UPDATE.token(), "grants.scope.help.adr_update"),
            Map.entry(Scope.VERIFICATION_REC.token(), "grants.scope.help.verification_record"),
            Map.entry(Scope.VERIFY.token(), "grants.scope.help.verify"),
            Map.entry(Scope.TEST_SYNC.token(), "grants.scope.help.test_sync"),
            Map.entry(Scope.TEST_UPLOAD.token(), "grants.scope.help.test_upload"),
            Map.entry(Scope.TEST_SCOPE.token(), "grants.scope.help.test_scope"),
            Map.entry(Scope.RULE_PROPOSE.token(), "grants.scope.help.rule_propose"),
            Map.entry(Scope.RULE_PUBLISH.token(), "grants.scope.help.rule_publish"));

    private static final Map<String, String> MCP_STATE_KEYS = Map.of(
            McpStatus.State.UP.name(), "mcp.state.UP",
            McpStatus.State.DOWN.name(), "mcp.state.DOWN",
            McpStatus.State.NOT_CONFIGURED.name(), "mcp.state.NOT_CONFIGURED");

    private static final Map<String, String> MCP_REASON_KEYS = Map.of(
            McpStatus.Reason.NONE.name(), "mcp.reason.NONE",
            McpStatus.Reason.REPORTS_DOWN.name(), "mcp.reason.REPORTS_DOWN",
            McpStatus.Reason.UNREACHABLE.name(), "mcp.reason.UNREACHABLE",
            McpStatus.Reason.TIMEOUT.name(), "mcp.reason.TIMEOUT",
            McpStatus.Reason.HTTP_ERROR.name(), "mcp.reason.HTTP_ERROR",
            McpStatus.Reason.INVALID_ANSWER.name(), "mcp.reason.INVALID_ANSWER");

    private static final Map<String, String> MILESTONE_STATUS_KEYS = Map.of(
            MilestoneStatus.ACTIVE.name(), "milestones.status.ACTIVE",
            MilestoneStatus.CLOSED.name(), "milestones.status.CLOSED",
            MilestoneStatus.ARCHIVED.name(), "milestones.status.ARCHIVED");

    private static final Map<String, String> MILESTONE_READINESS_KEYS = Map.of(
            MilestoneReadinessState.READY_TO_CLOSE.name(), "milestones.readiness.READY_TO_CLOSE",
            MilestoneReadinessState.EMPTY.name(), "milestones.readiness.EMPTY",
            MilestoneReadinessState.BLOCKED.name(), "milestones.readiness.BLOCKED");

    private static final Map<String, String> NAV_KEYS = Map.ofEntries(
            Map.entry("overview", "nav.overview"),
            Map.entry("projects", "nav.projects"),
            Map.entry("issues", "nav.issues"),
            Map.entry("adrs", "nav.adrs"),
            Map.entry("specs", "nav.specs"),
            Map.entry("tasks", "nav.tasks"),
            Map.entry("milestones", "nav.milestones"),
            Map.entry("deliverables", "nav.deliverables"),
            Map.entry("history", "nav.history"),
            Map.entry("attachments", "nav.attachments"),
            Map.entry("grants", "nav.grants"),
            Map.entry("codes", "nav.codes"),
            Map.entry("driver", "nav.driver"),
            Map.entry("passkeys", "nav.passkeys"),
            Map.entry("sessions", "nav.sessions"),
            Map.entry("updates", "nav.updates"),
            Map.entry("oauth", "nav.oauth"),
            Map.entry("tests", "nav.tests"),
            Map.entry("coverage", "recordCoverage.title"),
            Map.entry("purposes", "purposes.title"),
            Map.entry("verifications", "nav.verifications"),
            Map.entry("reviews", "nav.reviews"),
            Map.entry("rule-sets", "nav.rule-sets"),
            Map.entry("error", "nav.error"));

    private static final Map<String, String> RULE_ACTION_KEYS = Map.of(
            WorkRuleDraftAction.ADD.name(), "rules.action.ADD",
            WorkRuleDraftAction.CHANGE.name(), "rules.action.CHANGE",
            WorkRuleDraftAction.RETIRE.name(), "rules.action.RETIRE");

    private static final Map<String, String> RULE_ENFORCE_KEYS = Map.of(
            RulesEnforce.NONE.name(), "rules.enforce.NONE",
            RulesEnforce.ACK.name(), "rules.enforce.ACK",
            RulesEnforce.CHECK.name(), "rules.enforce.CHECK");

    private static final Map<String, String> RULE_LEVEL_KEYS = Map.of(
            WorkRuleLevel.MUST.name(), "rules.level.MUST",
            WorkRuleLevel.SHOULD.name(), "rules.level.SHOULD");

    private static final Map<String, String> RULE_PHASE_KEYS = Map.of(
            WorkRulePhase.BEFORE_COMPLETE.name(), "rules.phase.BEFORE_COMPLETE",
            WorkRulePhase.BEFORE_REVIEW.name(), "rules.phase.BEFORE_REVIEW",
            WorkRulePhase.BEFORE_RELEASE.name(), "rules.phase.BEFORE_RELEASE",
            WorkRulePhase.GENERAL.name(), "rules.phase.GENERAL");

    private static final Map<String, String> RULE_PROPOSAL_STATE_KEYS = Map.of(
            WorkRuleProposalState.PENDING.name(), "rules.proposal.state.PENDING",
            WorkRuleProposalState.ACCEPTED.name(), "rules.proposal.state.ACCEPTED",
            WorkRuleProposalState.REJECTED.name(), "rules.proposal.state.REJECTED");

    private static final Map<String, String> RULE_ROLE_KEYS = Map.of(
            WorkRuleRole.ALL.name(), "rules.role.ALL",
            WorkRuleRole.AUTHOR.name(), "rules.role.AUTHOR",
            WorkRuleRole.REVIEWER.name(), "rules.role.REVIEWER");

    private static final Map<String, String> RULE_SET_STATE_KEYS = Map.of(
            WorkRuleSetState.ACTIVE.name(), "rules.setState.ACTIVE",
            WorkRuleSetState.RETIRED.name(), "rules.setState.RETIRED");

    private static final Map<String, String> STATUS_VERIFICATION_KEYS = Map.of(
            VerificationGap.NONE.name(), "status.verification.NONE",
            VerificationGap.LATEST_FAILED.name(), "status.verification.LATEST_FAILED",
            VerificationGap.STALE_AFTER_RETURN.name(), "status.verification.STALE_AFTER_RETURN");

    private static final Map<String, String> TEST_SELECTOR_KIND_KEYS = Map.of(
            TestPatternKind.CASE.name(), "testsCard.selector.kind.CASE",
            TestPatternKind.TAG.name(), "testsCard.selector.kind.TAG",
            TestPatternKind.KIND.name(), "testsCard.selector.kind.KIND");

    private static final Map<String, String> TEST_SELECTOR_MODE_KEYS = Map.of(
            TestSelectorMode.INCLUDE.name(), "testsCard.selector.mode.INCLUDE",
            TestSelectorMode.EXCLUDE.name(), "testsCard.selector.mode.EXCLUDE");

    private static final Map<String, String> UPDATE_AVAILABILITY_KEYS = Map.of(
            UpdateService.Availability.DISABLED.name(), "updates.availability.DISABLED",
            UpdateService.Availability.UP_TO_DATE.name(), "updates.availability.UP_TO_DATE",
            UpdateService.Availability.UPDATE_AVAILABLE.name(), "updates.availability.UPDATE_AVAILABLE",
            UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED.name(), "updates.availability.SCHEMA_MIGRATION_REQUIRED",
            UpdateService.Availability.CHECK_FAILED.name(), "updates.availability.CHECK_FAILED");

    private static final Map<String, String> UPDATE_QUEUE_KEYS = Map.of(
            UpdateState.IDLE.name(), "updates.queue.IDLE",
            UpdateState.STAGING.name(), "updates.queue.STAGING",
            UpdateState.PENDING.name(), "updates.queue.PENDING",
            UpdateState.SUCCEEDED.name(), "updates.queue.SUCCEEDED",
            UpdateState.ROLLED_BACK.name(), "updates.queue.ROLLED_BACK",
            UpdateState.RECOVERY_REQUIRED.name(), "updates.queue.RECOVERY_REQUIRED",
            UpdateState.FAILED.name(), "updates.queue.FAILED",
            UpdateState.UNKNOWN.name(), "updates.queue.UNKNOWN");

    private static final Map<String, String> VERIFICATION_CARD_STATUS_KEYS = Map.of(
            VerificationTargetStatus.PASSED.name(), "verificationCard.status.PASSED",
            VerificationTargetStatus.NONE.name(), "verificationCard.status.NONE",
            VerificationTargetStatus.LATEST_FAILED.name(), "verificationCard.status.LATEST_FAILED",
            VerificationTargetStatus.STALE_AFTER_RETURN.name(), "verificationCard.status.STALE_AFTER_RETURN");

    private static final Map<String, String> VERIFICATION_OUTCOME_KEYS = Map.of(
            CheckOutcome.PASS.name(), "verification.outcome.PASS",
            CheckOutcome.FAIL.name(), "verification.outcome.FAIL",
            CheckOutcome.NA.name(), "verification.outcome.NA");

    private static final Map<String, String> VERIFICATION_RESULT_KEYS = Map.of(
            VerificationVerdict.PASS.name(), "verification.result.PASS",
            VerificationVerdict.FAIL.name(), "verification.result.FAIL");

    private final MessageSource messages;
    private final ChoiceLists choices;

    /** Localized label for an {@link IssueStatus} name. */
    public String issueStatus(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<IssueStatus> parsed = Tokens.find(value, IssueStatus.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case OPEN -> "issue.status.OPEN";
            case RESOLVED -> "issue.status.RESOLVED";
            case VERIFIED -> "issue.status.VERIFIED";
            case NOT_AN_ISSUE -> "issue.status.NOT_AN_ISSUE";
            case DISPUTED -> "issue.status.DISPUTED";
            case MERGED -> "issue.status.MERGED";
        };
        return message(key, value);
    }

    /** Localized label for a {@link SpecStatus} name. */
    public String specStatus(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<SpecStatus> parsed = Tokens.find(value, SpecStatus.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case DRAFT -> "spec.status.DRAFT";
            case PLANNED -> "spec.status.PLANNED";
            case ACTIVE -> "spec.status.ACTIVE";
            case BLOCKED -> "spec.status.BLOCKED";
            case COMPLETED -> "spec.status.COMPLETED";
            case VERIFIED -> "spec.status.VERIFIED";
            case CANCELLED -> "spec.status.CANCELLED";
        };
        return message(key, value);
    }

    /** Localized label for a {@link TaskState} name. */
    public String taskState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TaskState> parsed = Tokens.find(value, TaskState.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case PLANNED -> "task.state.PLANNED";
            case UNKNOWN -> "task.state.UNKNOWN";
            case ACTIVE -> "task.state.ACTIVE";
            case BLOCKED -> "task.state.BLOCKED";
            case COMPLETED -> "task.state.COMPLETED";
            case VERIFIED -> "task.state.VERIFIED";
            case CANCELLED -> "task.state.CANCELLED";
        };
        return message(key, value);
    }

    /** Localized label for an architecture decision record status name. */
    public String adrStatus(String value) {
        // the value is a status the server stored (AdrStatus.name()); a value without a label shows as it is
        String key = ADR_STATUS_KEYS.get(value);
        return key == null ? value : message(key, value);
    }

    /** Localized heading for an architecture decision record section. */
    public String adrPart(@Nullable String part) {
        return lookup(ADR_PART_KEYS, part);
    }

    /** Localized label for a {@link HistoryEntity} token (e.g. {@code issue}, {@code task}). */
    public String entity(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<HistoryEntity> parsed = Tokens.find(token, HistoryEntity.values());
        if (parsed.isEmpty()) {
            return token;
        }
        String key = switch (parsed.orElseThrow()) {
            case ISSUE -> "entity.issue";
            case SPEC -> "entity.spec";
            case TASK -> "entity.task";
            case CRITERION -> "entity.criterion";
            case DELIVERABLE -> "entity.deliverable";
            case ISSUE_TASK -> "entity.issue_task";
            case ISSUE_SPEC -> "entity.issue_spec";
            case SPEC_TASK -> "entity.spec_task";
            case ISSUE_RELATION -> "entity.issue_relation";
            case CRITERION_LINK -> "entity.criterion_link";
            case ISSUE_CASE -> "entity.issue_case";
            case MILESTONE -> "entity.milestone";
            case ADR -> "entity.adr";
            case ADR_LINK -> "entity.adr_link";
            case VERIFICATION -> "entity.verification";
            case TEST_CASE -> "entity.test_case";
            case TEST_PLAN -> "entity.test_plan";
            case TEST_RUN -> "entity.test_run";
            case TEST_SCOPE -> "entity.test_scope";
            case TEST_TAG -> "entity.test_tag";
            case RULE -> "entity.rule";
            case RULE_PROPOSAL -> "entity.rule_proposal";
            case RULE_ACK -> "entity.rule_ack";
            case ISSUE_RULE_LINK -> "entity.issue_rule_link";
            case PURPOSE -> "entity.purpose";
        };
        return message(key, token);
    }

    /** Localized label for a {@link HistoryOp} name. */
    public String historyOp(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<HistoryOp> parsed = Tokens.find(value, HistoryOp.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case CREATE -> "history.op.CREATE";
            case EDIT -> "history.op.EDIT";
            case TRANSITION -> "history.op.TRANSITION";
            case LINK -> "history.op.LINK";
            case UNLINK -> "history.op.UNLINK";
            case CORRECT -> "history.op.CORRECT";
            case IMPORT -> "history.op.IMPORT";
            case IMPORTED_NOTE -> "history.op.IMPORTED_NOTE";
            case IMPORTED_CHANGE -> "history.op.IMPORTED_CHANGE";
        };
        return message(key, value);
    }

    /** Localized label for a state token on a history row, disambiguated by the row's entity token. */
    public String historyState(String entityToken, String stateValue) {
        if (!StringUtils.hasText(stateValue)) {
            return "";
        }
        Optional<HistoryEntity> entity = Tokens.find(entityToken, HistoryEntity.values());
        if (entity.isEmpty()) {
            return stateValue;
        }
        return switch (entity.orElseThrow()) {
            case ISSUE -> issueStatus(stateValue);
            case SPEC -> specStatus(stateValue);
            case TASK -> taskState(stateValue);
            case CRITERION -> lookup(CRITERION_STATE_KEYS, stateValue);
            case ADR -> adrStatus(stateValue);
            case TEST_PLAN -> testPlanState(stateValue);
            case TEST_RUN -> testRunState(stateValue);
            case TEST_CASE -> testCaseState(stateValue);
            case TEST_TAG -> testTagState(stateValue);
            default -> stateValue;
        };
    }

    /** Localized label for a {@link CodeGroup} name. */
    public String codeGroup(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CodeGroup> parsed = Tokens.find(value, CodeGroup.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case ISSUE_SEVERITY -> "codes.group.ISSUE_SEVERITY";
            case ISSUE_CATEGORY -> "codes.group.ISSUE_CATEGORY";
            case DELIVERABLE_KIND -> "codes.group.DELIVERABLE_KIND";
            case RELATION_KIND -> "codes.group.RELATION_KIND";
            case PROJECT_KIND -> "codes.group.PROJECT_KIND";
            case TEST_CASE_KIND -> "codes.group.TEST_CASE_KIND";
            case WORK_RULE_KIND -> "codes.group.WORK_RULE_KIND";
            case RULES_ENFORCEMENT -> "codes.group.RULES_ENFORCEMENT";
        };
        return message(key, value);
    }

    /** Localized label for a {@link CodeState} name. */
    public String codeState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CodeState> parsed = Tokens.find(value, CodeState.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case ACTIVE -> "codes.state.ACTIVE";
            case INACTIVE -> "codes.state.INACTIVE";
        };
        return message(key, value);
    }

    /** Localized label for a relation direction token ({@code GIVEN}, {@code CANONICAL}). */
    public String codeDirection(@Nullable String direction) {
        return lookup(CODE_DIRECTION_KEYS, direction);
    }

    /** Localized label for a deliverable {@link CheckResult} token (e.g. {@code passed}). */
    public String checkResult(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<CheckResult> parsed = Tokens.find(token, CheckResult.values());
        if (parsed.isEmpty()) {
            return token;
        }
        String key = switch (parsed.orElseThrow()) {
            case PASSED -> "deliverable.checkResult.passed";
            case FAILED -> "deliverable.checkResult.failed";
            case CANCELLED -> "deliverable.checkResult.cancelled";
        };
        return message(key, token);
    }

    /** Localized label for a deliverable attachment filter choice ({@code yes}, {@code no}). */
    public String deliverableAttachment(@Nullable String value) {
        return lookup(DELIVERABLE_ATTACHMENT_KEYS, value);
    }

    /** Localized label for an issue relation end token ({@code a}, {@code b}). */
    public String issueRelationEnd(@Nullable String end) {
        return lookup(ISSUE_RELATION_END_KEYS, end);
    }

    /** Localized label for a {@link Scope} token, or for the token of a scope that only the history still names. */
    public String scope(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<Scope> parsed = Tokens.find(token, Scope.values());
        if (parsed.isEmpty()) {
            return lookup(RETIRED_SCOPE_KEYS, token);
        }
        String key = switch (parsed.orElseThrow()) {
            case READ -> "grants.scope.read";
            case ISSUE_CREATE -> "grants.scope.issue_create";
            case ISSUE_UPDATE -> "grants.scope.issue_update";
            case SPEC_CREATE -> "grants.scope.spec_create";
            case SPEC_UPDATE -> "grants.scope.spec_update";
            case TASK_CREATE -> "grants.scope.task_create";
            case TASK_UPDATE -> "grants.scope.task_update";
            case DELIVERABLE_ADD -> "grants.scope.deliverable_create";
            case DELIVERABLE_EDIT -> "grants.scope.deliverable_update";
            case MILESTONE_CREATE -> "grants.scope.milestone_create";
            case MILESTONE_UPDATE -> "grants.scope.milestone_update";
            case ADR_CREATE -> "grants.scope.adr_create";
            case ADR_UPDATE -> "grants.scope.adr_update";
            case VERIFICATION_REC -> "grants.scope.verification_record";
            case VERIFY -> "grants.scope.verify";
            case TEST_SYNC -> "grants.scope.test_sync";
            case TEST_UPLOAD -> "grants.scope.test_upload";
            case TEST_SCOPE -> "grants.scope.test_scope";
            case RULE_PROPOSE -> "grants.scope.rule_propose";
            case RULE_PUBLISH -> "grants.scope.rule_publish";
        };
        return message(key, token);
    }

    /** Localized short description for an assignable {@link Scope} token. */
    public String scopeDesc(@Nullable String token) {
        return lookup(SCOPE_DESC_KEYS, token);
    }

    /** Localized detailed help text for an assignable {@link Scope} token. */
    public String scopeHelp(@Nullable String token) {
        return lookup(SCOPE_HELP_KEYS, token);
    }

    /** Localized name of a set of permissions that the product offers. */
    public String providedPreset(ProvidedPreset preset) {
        return message(switch (preset) {
            case VIEW -> "grants.preset.view";
            case AUTHOR -> "grants.preset.author";
            case REVIEW -> "grants.preset.review";
        }, preset.token());
    }

    /** Localized sentence of what a session with a provided set of permissions can do. */
    public String providedPresetDesc(ProvidedPreset preset) {
        return message(switch (preset) {
            case VIEW -> "grants.preset.desc.view";
            case AUTHOR -> "grants.preset.desc.author";
            case REVIEW -> "grants.preset.desc.review";
        }, preset.token());
    }

    /** Localized label for a grant editor scope group. */
    public String grantGroup(@Nullable String group) {
        return lookup(GRANT_GROUP_KEYS, group);
    }

    /** Localized column heading for the session grants matrix. */
    public String grantMatrixCol(@Nullable String group) {
        return lookup(GRANT_MATRIX_COL_KEYS, group);
    }

    /** Localized label for a session list status filter value. */
    public String grantStatus(@Nullable String status) {
        return lookup(GRANT_STATUS_KEYS, status);
    }

    /** Localized label for a session list sort option. */
    public String grantSort(@Nullable String sort) {
        return lookup(GRANT_SORT_KEYS, sort);
    }

    /** Localized label for a test case catalog state ({@code ACTIVE}, {@code RETIRED}). */
    public String testCaseState(@Nullable String value) {
        return lookup(TEST_CASE_STATE_KEYS, value);
    }

    /** Localized label for the state of a tag of the test cases ({@code ACTIVE}, {@code RETIRED}). */
    public String testTagState(@Nullable String value) {
        return lookup(TEST_TAG_STATE_KEYS, value);
    }

    /** Localized label for a test case priority ({@code P1}, {@code P2}, {@code P3}). */
    public String testCasePriority(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestCasePriority> parsed = Tokens.find(value, TestCasePriority.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case P1 -> "tests.priority.P1";
            case P2 -> "tests.priority.P2";
            case P3 -> "tests.priority.P3";
        };
        return message(key, value);
    }

    /** Localized label for archived pre-v17 {@code TEST_PLAN} history states (read-only display). */
    public String testPlanState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String key = TEST_PLAN_STATE_KEYS.get(value);
        return message(key != null ? key : "tests.planState." + value, value);
    }

    /** Localized label for a {@link TestRunState}. */
    public String testRunState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestRunState> parsed = Tokens.find(value, TestRunState.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case OPEN -> "tests.runState.OPEN";
            case PUBLISHED -> "tests.runState.PUBLISHED";
            case SEALED -> "tests.runState.SEALED";
            case FAILED_IMPORT -> "tests.runState.FAILED_IMPORT";
            case ABANDONED -> "tests.runState.ABANDONED";
        };
        return message(key, value);
    }

    /** Localized label for a {@link CoverageStanding}. */
    public String coverageStanding(CoverageStanding standing) {
        String key = switch (standing) {
            case MET -> "coverage.standing.MET";
            case NOT_MET -> "coverage.standing.NOT_MET";
            case NOT_REPORTED -> "coverage.standing.NOT_REPORTED";
            case NO_MINIMUM -> "coverage.standing.NO_MINIMUM";
        };
        return message(key, standing.name());
    }

    /** Where a record stands by its test cases. */
    public String recordStanding(RecordChecks.Standing standing) {
        return text(switch (standing) {
            case WAIVED -> "coverage.standing.WAIVED";
            case NO_CASE -> "coverage.standing.NO_CASE";
            case FAILED -> "coverage.standing.FAILED";
            case NOT_RUN -> "coverage.standing.NOT_RUN";
            case PARTIAL -> "coverage.standing.PARTIAL";
            case CONFIRMED -> "coverage.standing.CONFIRMED";
            case CONFIRMED_UNSPLIT -> "coverage.standing.CONFIRMED_UNSPLIT";
        });
    }

    /** The heading of a list of the coverage page. */
    public String coverageListing(RecordCoverageScreens.Listing listing) {
        return text(switch (listing) {
            case LEFT_OUT -> "coverage.list.LEFT_OUT";
            case RETURNED_RESULTS -> "coverage.list.RETURNED_RESULTS";
            case CASES -> "coverage.list.CASES";
            case CASES_LEFT_OUT -> "coverage.list.CASES_LEFT_OUT";
            case ITEMS_WITHOUT_CASE -> "coverage.list.ITEMS_WITHOUT_CASE";
            case RECHECK -> "coverage.list.RECHECK";
            case DROPPED_ITEMS -> "coverage.list.DROPPED_ITEMS";
        });
    }

    /** Where an item of a record stands by its test cases. */
    public String itemStanding(RecordChecks.ItemStanding standing) {
        return text(switch (standing) {
            case MET -> "testsCard.items.standing.MET";
            case FAILED -> "testsCard.items.standing.FAILED";
            case NOT_RUN -> "testsCard.items.standing.NOT_RUN";
            case NO_CASE -> "testsCard.items.standing.NO_CASE";
        });
    }

    /** Where a purpose stands in a milestone. */
    public String purposeStanding(PurposeChecks.Standing standing) {
        return text(switch (standing) {
            case NO_TEST -> "purposes.standing.NO_TEST";
            case FAILED -> "purposes.standing.FAILED";
            case NOT_RUN -> "purposes.standing.NOT_RUN";
            case CHECKED -> "purposes.standing.CHECKED";
        });
    }

    /** The state of a purpose. */
    public String purposeState(PurposeState state) {
        return text(switch (state) {
            case PROPOSED -> "purposes.state.PROPOSED";
            case CONFIRMED -> "purposes.state.CONFIRMED";
            case RETIRED -> "purposes.state.RETIRED";
        });
    }

    /**
     * The choice of what a tab of a milestone shows, with its number of rows. {@code token} is that of a
     * {@link MilestoneItemView}, of a {@link MilestoneCaseView}, or the one of the dropped test cases.
     */
    public String milestoneView(String token, long count) {
        Optional<MilestoneItemView> items = Tokens.find(token, MilestoneItemView.values());
        if (items.isPresent()) {
            return text(switch (items.orElseThrow()) {
                case OPEN -> "milestones.view.open";
                case UNVERIFIED -> "milestones.view.unverified";
                case ALL -> "milestones.view.all";
            }, count);
        }
        if (MilestoneCasesTab.DROPPED_VIEW.equals(token)) {
            return text("milestones.view.dropped", count);
        }
        MilestoneCaseView cases = Tokens.find(token, MilestoneCaseView.values())
                .orElseThrow(() -> new IllegalArgumentException("No view of a milestone is " + token));
        return text(switch (cases) {
            case UNMET -> "milestones.view.unmet";
            case FAILED -> "milestones.view.failed";
            case NOT_RUN -> "milestones.view.not_run";
            case ALL -> "milestones.view.all";
        }, count);
    }

    /** The heading of a group of the milestones that an action is confirmed for; the script puts the number at {@code {0}}. */
    public String milestoneGroup(MilestoneReadinessState state) {
        return text(switch (state) {
            case BLOCKED -> "milestones.confirm.group.BLOCKED";
            case READY_TO_CLOSE -> "milestones.confirm.group.READY_TO_CLOSE";
            case EMPTY -> "milestones.confirm.group.EMPTY";
        }, "{0}");
    }

    /** Localized label for a {@link TestRunSource}. */
    public String testRunSource(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestRunSource> parsed = Tokens.find(value, TestRunSource.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case LOCAL -> "tests.runSource.LOCAL";
            case OAUTH -> "tests.runSource.OAUTH";
            case CI -> "tests.runSource.CI";
        };
        return message(key, value);
    }

    /** Localized label for a {@link TestOutcome}. */
    public String testOutcome(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestOutcome> parsed = Tokens.find(value, TestOutcome.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case PASS -> "tests.outcome.PASS";
            case FAIL -> "tests.outcome.FAIL";
            case ERROR -> "tests.outcome.ERROR";
            case SKIP -> "tests.outcome.SKIP";
        };
        return message(key, value);
    }

    /** Localized label for a {@link TestStanding}. */
    public String testStanding(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestStanding> parsed = Tokens.find(value, TestStanding.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case MET -> "tests.standing.MET";
            case NOT_RUN -> "tests.standing.NOT_RUN";
            case FAIL -> "tests.standing.FAIL";
            case ERROR -> "tests.standing.ERROR";
            case SKIP -> "tests.standing.SKIP";
            case UNSTABLE -> "tests.standing.UNSTABLE";
        };
        return message(key, value);
    }

    /** Localized label for a project attribute {@link AttributeFormat}. */
    public String attrFormat(@Nullable AttributeFormat format) {
        if (format == null) {
            return "";
        }
        String key = switch (format) {
            case FLAG -> "attrs.type.FLAG";
            case INTEGER -> "attrs.type.INTEGER";
            case TEXT -> "attrs.type.TEXT";
            case DATE -> "attrs.type.DATE";
            case CODE -> "attrs.type.CODE";
        };
        return message(key, format.name());
    }

    /** Localized label for a Y/N flag value. */
    public String flag(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        if (AttributeFormat.YES.equalsIgnoreCase(value)) {
            return message("common.yes", value);
        }
        if (AttributeFormat.NO.equalsIgnoreCase(value)) {
            return message("common.no", value);
        }
        return value;
    }

    /** Formats project attribute values using localized code names for CODE and yes/no labels for FLAG attributes. */
    public String attrValues(@Nullable ProjectAttrDef def, @Nullable List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        if (def == null) {
            return String.join(", ", values);
        }
        if (def.type() == AttributeFormat.CODE && def.codeGroup() != null) {
            String group = def.codeGroup().token();
            return values.stream().map(v -> codeName(group, v)).collect(Collectors.joining(", "));
        }
        if (def.type() == AttributeFormat.FLAG) {
            return values.stream().map(this::flag).collect(Collectors.joining(", "));
        }
        return String.join(", ", values);
    }

    /** Localized display label for an attribute key (e.g. {@code showWhen}), falling back to the raw key. */
    public String attrDefLabel(@Nullable List<ProjectAttrDef> defs, @Nullable String attrName) {
        if (!StringUtils.hasText(attrName)) {
            return "";
        }
        if (defs != null) {
            for (ProjectAttrDef def : defs) {
                if (Objects.equals(def.name(), attrName)) {
                    return localizedCodeName(def.name(), def.nameKo(), def.nameEn());
                }
            }
        }
        return attrName;
    }

    /** Formats a common-code attribute slot value, localizing Y/N flags. */
    public String codeAttrValue(@Nullable CodeAttributeSlot meaning, @Nullable String value) {
        if (meaning != null && meaning.format() == AttributeFormat.FLAG) {
            return flag(value);
        }
        return value == null ? "" : value;
    }

    /**
     * The display name of a session host, or the host as it is when the message bundles name no such host. The server code knows
     * no host by name: the message {@code grants.hostNames} lists every host with its name.
     */
    public String sessionHost(@Nullable String host) {
        if (!StringUtils.hasText(host)) {
            return "";
        }
        String token = host.strip().toLowerCase(Locale.ROOT);
        return Arrays.stream(message("grants.hostNames", "").split(";"))
                .map(entry -> entry.split(":", 2))
                .filter(entry -> entry.length == 2 && Objects.equals(token, entry[0].strip()))
                .map(entry -> entry[1].strip())
                .findFirst().orElse(host);
    }

    /** Localized label for an OAuth wire scope token (e.g. {@code mcp:tools}). */
    public String oauthScope(@Nullable String scope) {
        if (!StringUtils.hasText(scope)) {
            return "";
        }
        String key = OAUTH_SCOPE_NAME_KEYS.get(scope.strip().replace(':', '_'));
        return key == null ? scope : message(key, scope);
    }

    /** Localized description for an OAuth wire scope token shown on the consent entry page. */
    public String oauthScopeDesc(@Nullable String scope) {
        if (!StringUtils.hasText(scope)) {
            return "";
        }
        String key = OAUTH_SCOPE_DESC_KEYS.get(scope.strip().replace(':', '_'));
        return key == null ? scope : message(key, scope);
    }

    /** Localized label for an OAuth client authentication method wire value. */
    public String oauthAuthMethod(@Nullable String method) {
        return lookup(OAUTH_AUTH_METHOD_KEYS, method);
    }

    /** Localized help text for an OAuth client authentication method wire value. */
    public String oauthAuthMethodHelp(@Nullable String method) {
        return lookup(OAUTH_AUTH_METHOD_HELP_KEYS, method);
    }

    /** Localized label for an OAuth client registration kind. */
    public String oauthRegKind(@Nullable String kind) {
        return lookup(OAUTH_REG_KIND_KEYS, kind);
    }

    /** Localized label for an OAuth token revocation reason. */
    public String oauthReason(@Nullable String reason) {
        return lookup(OAUTH_REASON_KEYS, reason);
    }

    /** Localized label for an OAuth signing key state. */
    public String oauthKeyState(@Nullable String state) {
        return lookup(OAUTH_KEY_STATE_KEYS, state);
    }

    /** Localized label for a CI OIDC permission token ({@code test_upload}, {@code test_sync}). */
    public String ciPermission(@Nullable String permission) {
        if (!StringUtils.hasText(permission)) {
            return "";
        }
        String key = CI_PERMISSION_KEYS.get(permission.strip());
        return key == null ? permission : message(key, permission);
    }

    /** Localized label for a CI OIDC trust policy state. */
    public String ciOidcState(@Nullable String state) {
        return lookup(CI_OIDC_STATE_KEYS, state);
    }

    /** Localized label for an audit/session sign-in method token ({@code PASSKEY}, {@code OIDC}, {@code TOKEN}, {@code CLI}). */
    public String signInMethod(@Nullable String method) {
        if (!StringUtils.hasText(method)) {
            return "";
        }
        String key = SIGN_IN_METHOD_KEYS.get(method.strip());
        return key == null ? method : message(key, method);
    }

    /** Localized label for an {@link OwnerAction} audit operation. */
    public String ownerAction(@Nullable OwnerAction action) {
        if (action == null) {
            return "";
        }
        String key = switch (action) {
            case GRANT_ISSUED -> "owner.action.GRANT_ISSUED";
            case GRANT_REVOKED -> "owner.action.GRANT_REVOKED";
            case SESSION_ALIAS_SET -> "owner.action.SESSION_ALIAS_SET";
            case KEY_REGISTERED -> "owner.action.KEY_REGISTERED";
            case KEY_REPLACED -> "owner.action.KEY_REPLACED";
            case KEY_REVOKED -> "owner.action.KEY_REVOKED";
            case HOST_KEY_REGISTERED -> "owner.action.HOST_KEY_REGISTERED";
            case HOST_KEY_REVOKED -> "owner.action.HOST_KEY_REVOKED";
            case TOKEN_ISSUED -> "owner.action.TOKEN_ISSUED";
            case TOKEN_REVOKED -> "owner.action.TOKEN_REVOKED";
            case CODE_SET -> "owner.action.CODE_SET";
            case PROJECT_ADDED -> "owner.action.PROJECT_ADDED";
            case PROJECT_RENAMED -> "owner.action.PROJECT_RENAMED";
            case PROJECT_EDITED -> "owner.action.PROJECT_EDITED";
            case MILESTONE_CLOSED -> "owner.action.MILESTONE_CLOSED";
            case MILESTONE_ARCHIVED -> "owner.action.MILESTONE_ARCHIVED";
            case MILESTONE_RESTORED -> "owner.action.MILESTONE_RESTORED";
            case MILESTONE_RENAMED -> "owner.action.MILESTONE_RENAMED";
            case DRIVER_REGISTERED -> "owner.action.DRIVER_REGISTERED";
            case IMPORT -> "owner.action.IMPORT";
            case PASSKEY_CODE_ISSUED -> "owner.action.PASSKEY_CODE_ISSUED";
            case PASSKEY_REGISTERED -> "owner.action.PASSKEY_REGISTERED";
            case PASSKEY_REVOKED -> "owner.action.PASSKEY_REVOKED";
            case PASSKEY_RESET -> "owner.action.PASSKEY_RESET";
            case ATTACHMENT_REKEY -> "owner.action.ATTACHMENT_REKEY";
            case ATTACHMENT_LOCATION -> "owner.action.ATTACHMENT_LOCATION";
            case ATTACHMENT_LIMIT -> "owner.action.ATTACHMENT_LIMIT";
            case ORPHANS_PURGED -> "owner.action.ORPHANS_PURGED";
            case SESSION_POLICY_SET -> "owner.action.SESSION_POLICY_SET";
            case SESSION_REVOKED -> "owner.action.SESSION_REVOKED";
            case SESSION_REVOKED_ALL -> "owner.action.SESSION_REVOKED_ALL";
            case SESSION_COMPROMISE -> "owner.action.SESSION_COMPROMISE";
            case OAUTH_CLIENT_ADDED -> "owner.action.OAUTH_CLIENT_ADDED";
            case OAUTH_CLIENT_EDITED -> "owner.action.OAUTH_CLIENT_EDITED";
            case OAUTH_CLIENT_REVOKED -> "owner.action.OAUTH_CLIENT_REVOKED";
            case OAUTH_GRANT_ISSUED -> "owner.action.OAUTH_GRANT_ISSUED";
            case OAUTH_GRANT_REVOKED -> "owner.action.OAUTH_GRANT_REVOKED";
            case OAUTH_KEY_RETIRED -> "owner.action.OAUTH_KEY_RETIRED";
            case OAUTH_TTL_SET -> "owner.action.OAUTH_TTL_SET";
            case SIGN_IN_CHANGED -> "owner.action.SIGN_IN_CHANGED";
            case CRIT_LINK_RESTORED -> "owner.action.CRIT_LINK_RESTORED";
            case CRIT_LINK_DISCARDED -> "owner.action.CRIT_LINK_DISCARDED";
            case PROJECT_ATTR_DEF -> "owner.action.PROJECT_ATTR_DEF";
            case CI_TOKEN_ISSUE -> "owner.action.CI_TOKEN_ISSUE";
            case CI_TOKEN_REVOKE -> "owner.action.CI_TOKEN_REVOKE";
            case OIDC_TRUST_SET -> "owner.action.OIDC_TRUST_SET";
            case OAUTH_SETTING_SET -> "owner.action.OAUTH_SETTING_SET";
            case OAUTH_KEY_ROTATE -> "owner.action.OAUTH_KEY_ROTATE";
            case OAUTH_GRANT_REV_ALL -> "owner.action.OAUTH_GRANT_REV_ALL";
            case OAUTH_DCR_PRUNED -> "owner.action.OAUTH_DCR_PRUNED";
            case OAUTH_CONSENT_CLEAR -> "owner.action.OAUTH_CONSENT_CLEAR";
            case RULE_PUBLISH -> "owner.action.RULE_PUBLISH";
            case RULE_SET_EDIT -> "owner.action.RULE_SET_EDIT";
            case RULE_SET_LINK -> "owner.action.RULE_SET_LINK";
            case RULE_PROPOSAL_DECIDE -> "owner.action.RULE_PROPOSAL_DECIDE";
            case RULE_GATE_OVERRIDE -> "owner.action.RULE_GATE_OVERRIDE";
            case GRANT_PRESET_ADD -> "owner.action.GRANT_PRESET_ADD";
            case GRANT_PRESET_EDIT -> "owner.action.GRANT_PRESET_EDIT";
            case GRANT_PRESET_DEL -> "owner.action.GRANT_PRESET_DEL";
            case REVIEW_GUIDE_SET -> "owner.action.REVIEW_GUIDE_SET";
            case PURPOSE_DECIDE -> "owner.action.PURPOSE_DECIDE";
        };
        return message(key, action.name());
    }

    /** Localized label for an owner audit subject (system singleton name or project name, else raw id). */
    public String auditSubject(@Nullable String subject, @Nullable Map<String, String> projectNames) {
        if (!StringUtils.hasText(subject)) {
            return "";
        }
        String trimmed = subject.strip();
        String key = AUDIT_SUBJECT_KEYS.get(trimmed.replace('-', '_'));
        if (key != null) {
            String localized = message(key, "");
            if (StringUtils.hasText(localized)) {
                return localized;
            }
        }
        if (projectNames != null && projectNames.containsKey(trimmed)) {
            return projectNames.get(trimmed);
        }
        return trimmed;
    }

    /** Localized label for an overview attention category. */
    public String attention(@Nullable String kind) {
        return lookup(ATTENTION_KEYS, kind);
    }

    /** Localized label for the MCP server state on the overview page. */
    public String mcpState(@Nullable String state) {
        return lookup(MCP_STATE_KEYS, state);
    }

    /** Localized explanation for why the MCP server is down. */
    public String mcpReason(@Nullable String reason) {
        return lookup(MCP_REASON_KEYS, reason);
    }

    /** Localized label for a milestone lifecycle status. */
    public String milestoneStatus(@Nullable String status) {
        return lookup(MILESTONE_STATUS_KEYS, status);
    }

    /** Localized label for a milestone readiness state. */
    public String milestoneReadiness(@Nullable String state) {
        return lookup(MILESTONE_READINESS_KEYS, state);
    }

    /** Localized navigation breadcrumb label for the active console page. */
    public String nav(@Nullable String active) {
        return lookup(NAV_KEYS, active);
    }

    /** Localized label for a work rule draft or proposal action. */
    public String ruleAction(@Nullable String action) {
        return lookup(RULE_ACTION_KEYS, action);
    }

    /** Localized label for a project work rule enforcement mode. */
    public String ruleEnforce(@Nullable String enforce) {
        return lookup(RULE_ENFORCE_KEYS, enforce);
    }

    /** Localized label for a work rule requirement level (unknown levels fall back to the raw name). */
    public String ruleLevel(@Nullable String level) {
        return lookup(RULE_LEVEL_KEYS, level);
    }

    /** Localized label for a work rule lifecycle phase. */
    public String rulePhase(@Nullable String phase) {
        return lookup(RULE_PHASE_KEYS, phase);
    }

    /** Localized label for a work rule proposal state. */
    public String ruleProposalState(@Nullable String state) {
        return lookup(RULE_PROPOSAL_STATE_KEYS, state);
    }

    /** Localized label for a work rule audience role. */
    public String ruleRole(@Nullable String role) {
        return lookup(RULE_ROLE_KEYS, role);
    }

    /** Localized label for a work rule set state. */
    public String ruleSetState(@Nullable String state) {
        return lookup(RULE_SET_STATE_KEYS, state);
    }

    /** Localized warning text for a status-panel verification gap. */
    public String statusVerification(@Nullable String gap) {
        return lookup(STATUS_VERIFICATION_KEYS, gap);
    }

    /** Localized label for a test scope selector pattern kind. */
    public String testSelectorKind(@Nullable String kind) {
        return lookup(TEST_SELECTOR_KIND_KEYS, kind);
    }

    /** Localized label for a test scope selector mode. */
    public String testSelectorMode(@Nullable String mode) {
        return lookup(TEST_SELECTOR_MODE_KEYS, mode);
    }

    /** Localized label for an update check availability state. */
    public String updateAvailability(@Nullable String availability) {
        return lookup(UPDATE_AVAILABILITY_KEYS, availability);
    }

    /** Localized label for an update queue state. */
    public String updateQueue(@Nullable String state) {
        return lookup(UPDATE_QUEUE_KEYS, state);
    }

    /** Localized badge label for a verification card status. */
    public String verificationCardStatus(@Nullable String status) {
        return lookup(VERIFICATION_CARD_STATUS_KEYS, status);
    }

    /** Localized label for a verification check outcome. */
    public String verificationOutcome(@Nullable String outcome) {
        return lookup(VERIFICATION_OUTCOME_KEYS, outcome);
    }

    /** Localized label for a verification verdict result. */
    public String verificationResult(@Nullable String result) {
        return lookup(VERIFICATION_RESULT_KEYS, result);
    }

    /** Localized display name of a {@link CodeView} for the active locale, falling back to the other name or raw code. */
    public String code(@Nullable CodeView view) {
        if (view == null) {
            return "";
        }
        return localizedCodeName(view.code(), view.nameKo(), view.nameEn());
    }

    /**
     * Localized display name for a common code value inside the named {@link CodeGroup}, using a request-scoped lookup
     * map so rendering a full page reads {@link ChoiceLists#allCodes()} at most once per HTTP request.
     */
    public String codeName(String group, String code) {
        if (!StringUtils.hasText(code)) {
            return "";
        }
        if (!StringUtils.hasText(group)) {
            return code;
        }
        Map<String, String> map = requestCodeMap();
        return map.getOrDefault(group + "\0" + code, code);
    }

    private Map<String, String> requestCodeMap() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            Object cached = attrs.getAttribute(CODE_MAP_ATTR, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof CodeNames(Map<String, String> names)) {
                return names;
            }
        }
        Map<String, String> built = new HashMap<>();
        for (CodeView view : choices.allCodes()) {
            built.put(view.group() + "\0" + view.code(), localizedCodeName(view.code(), view.nameKo(), view.nameEn()));
        }
        if (attrs != null) {
            attrs.setAttribute(CODE_MAP_ATTR, new CodeNames(built), RequestAttributes.SCOPE_REQUEST);
        }
        return built;
    }

    /** The code names of one request, typed so that reading them back from the request attribute needs no cast. */
    private record CodeNames(Map<String, String> names) {}

    private String localizedCodeName(String code, String nameKo, String nameEn) {
        boolean korean = isKorean();
        if (korean) {
            if (StringUtils.hasText(nameKo)) {
                return nameKo;
            }
            if (StringUtils.hasText(nameEn)) {
                return nameEn;
            }
            return code;
        }
        if (StringUtils.hasText(nameEn)) {
            return nameEn;
        }
        if (StringUtils.hasText(nameKo)) {
            return nameKo;
        }
        return code;
    }

    private static boolean isKorean() {
        Locale locale = LocaleContextHolder.getLocale();
        return "ko".equalsIgnoreCase(locale.getLanguage());
    }

    private String lookup(Map<String, String> keys, @Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String key = keys.get(value);
        return key == null ? value : message(key, value);
    }

    /** The text of a key that has to exist. */
    private String text(String key, Object... arguments) {
        return messages.getMessage(key, arguments.length == 0 ? null : arguments, LocaleContextHolder.getLocale());
    }

    private String message(String key, String fallback) {
        Locale locale = LocaleContextHolder.getLocale();
        return Objects.requireNonNullElse(messages.getMessage(key, null, fallback, locale), fallback);
    }
}
