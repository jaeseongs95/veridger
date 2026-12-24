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
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.Tokens;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Resolves localized display names for closed domain enums (from the message bundles) and common codes (from each
 * code's Korean or English name according to the active request locale). Canonical wire tokens stay intact in form
 * values and URLs.
 */
@Component("labels")
public class Labels {

    private static final String CODE_MAP_ATTR = Labels.class.getName() + ".codeMap";

    private static final Map<String, String> ADR_STATUS_KEYS = Map.of(
            "PROPOSED", "adr.status.PROPOSED",
            "ACCEPTED", "adr.status.ACCEPTED",
            "REJECTED", "adr.status.REJECTED",
            "SUPERSEDED", "adr.status.SUPERSEDED",
            "DEPRECATED", "adr.status.DEPRECATED");

    private static final Map<String, String> ADR_PART_KEYS = Map.of(
            "context", "adr.context",
            "decision", "adr.decision",
            "alternatives", "adr.alternatives",
            "consequences", "adr.consequences");

    private static final Map<String, String> ARCHIVED_LINK_SOURCE_KEYS = Map.of(
            "BACKUP", "criteria.detail.archivedSource.BACKUP",
            "HISTORY_KEEP", "criteria.detail.archivedSource.HISTORY_KEEP",
            "HISTORY", "criteria.detail.archivedSource.HISTORY");

    private static final Map<String, String> ATTENTION_KEYS = Map.ofEntries(
            Map.entry("OPEN_WITH_DELIVERABLE", "attention.OPEN_WITH_DELIVERABLE"),
            Map.entry("RESOLVED_WITHOUT_DELIVERABLE", "attention.RESOLVED_WITHOUT_DELIVERABLE"),
            Map.entry("OPEN_NO_OWNER", "attention.OPEN_NO_OWNER"),
            Map.entry("SPEC_COMPLETED_NOT_VERIFIED", "attention.SPEC_COMPLETED_NOT_VERIFIED"),
            Map.entry("TASK_UNKNOWN", "attention.TASK_UNKNOWN"),
            Map.entry("DONE_NOT_VERIFIED", "attention.DONE_NOT_VERIFIED"),
            Map.entry("CRITERION_NOT_MET", "attention.CRITERION_NOT_MET"),
            Map.entry("CRITERION_COMPLETED_NOT_VERIFIED", "attention.CRITERION_COMPLETED_NOT_VERIFIED"),
            Map.entry("RESOLVED_TESTS_WAIVED", "attention.RESOLVED_TESTS_WAIVED"),
            Map.entry("RESOLVED_THEN_FAILED", "attention.RESOLVED_THEN_FAILED"),
            Map.entry("DONE_TESTS_WAIVED", "attention.DONE_TESTS_WAIVED"),
            Map.entry("DONE_THEN_FAILED", "attention.DONE_THEN_FAILED"));

    private static final Map<String, String> TEST_CASE_STATE_KEYS = Map.of(
            "ACTIVE", "tests.caseState.ACTIVE",
            "RETIRED", "tests.caseState.RETIRED");

    private static final Map<String, String> TEST_TAG_STATE_KEYS = Map.of(
            "ACTIVE", "tests.tagState.ACTIVE",
            "RETIRED", "tests.tagState.RETIRED");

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
            "none", "oauth.authMethod.none",
            "client_secret_post", "oauth.authMethod.client_secret_post",
            "client_secret_basic", "oauth.authMethod.client_secret_basic");

    private static final Map<String, String> OAUTH_AUTH_METHOD_HELP_KEYS = Map.of(
            "none", "oauth.authMethod.help.none",
            "client_secret_post", "oauth.authMethod.help.client_secret_post",
            "client_secret_basic", "oauth.authMethod.help.client_secret_basic");

    private static final Map<String, String> OAUTH_REG_KIND_KEYS = Map.of(
            "DCR", "oauth.regKind.DCR",
            "MANUAL", "oauth.regKind.MANUAL");

    private static final Map<String, String> OAUTH_REASON_KEYS = Map.of(
            "OWNER_REVOKED", "oauth.reason.OWNER_REVOKED",
            "CLIENT_REVOKED", "oauth.reason.CLIENT_REVOKED",
            "TOKEN_REVOKED", "oauth.reason.TOKEN_REVOKED",
            "REUSE_DETECTED", "oauth.reason.REUSE_DETECTED",
            "CODE_REPLAY", "oauth.reason.CODE_REPLAY");

    private static final Map<String, String> OAUTH_KEY_STATE_KEYS = Map.of(
            "ACTIVE", "oauth.keyState.ACTIVE",
            "VERIFY_ONLY", "oauth.keyState.VERIFY_ONLY",
            "RETIRED", "oauth.keyState.RETIRED");

    private static final Map<String, String> CI_PERMISSION_KEYS = Map.of(
            "test_upload", "ci.oidc.perm.test_upload",
            "test_sync", "ci.oidc.perm.test_sync");

    private static final Map<String, String> CI_OIDC_STATE_KEYS = Map.of(
            "ACTIVE", "ci.oidc.state.ACTIVE",
            "PAUSED", "ci.oidc.state.PAUSED",
            "REVOKED", "ci.oidc.state.REVOKED");

    private static final Map<String, String> SIGN_IN_METHOD_KEYS = Map.of(
            "PASSKEY", "sessions.method.PASSKEY",
            "OIDC", "sessions.method.OIDC",
            "TOKEN", "sessions.method.TOKEN",
            "CLI", "sessions.method.CLI",
            "DCR", "sessions.method.DCR",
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
            "attachment_storage", "oauth.audit.subject.attachment_storage");

    private static final Map<String, String> CODE_DIRECTION_KEYS = Map.of(
            "GIVEN", "codes.direction.GIVEN",
            "CANONICAL", "codes.direction.CANONICAL");

    private static final Map<String, String> DELIVERABLE_ATTACHMENT_KEYS = Map.of(
            "yes", "deliverables.attachment.yes",
            "no", "deliverables.attachment.no");

    private static final Map<String, String> ISSUE_RELATION_END_KEYS = Map.of(
            "a", "issue.relationEnd.a",
            "b", "issue.relationEnd.b");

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
            "criterion", "grants.group.criterion",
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
            "criterion", "grants.matrix.col.criterion",
            "deliverable", "grants.matrix.col.deliverable",
            "milestone", "grants.matrix.col.milestone",
            "adr", "grants.matrix.col.adr",
            "verification", "grants.matrix.col.verification",
            "test", "grants.matrix.col.test",
            "rule", "grants.matrix.col.rule");

    private static final Map<String, String> GRANT_STATUS_KEYS = Map.of(
            "ANY", "grants.status.ANY",
            "GRANTED", "grants.status.GRANTED",
            "NONE", "grants.status.NONE",
            "EXPIRING", "grants.status.EXPIRING");

    private static final Map<String, String> GRANT_SORT_KEYS = Map.of(
            "ALIAS", "grants.sort.ALIAS",
            "RECENT", "grants.sort.RECENT",
            "EXPIRY", "grants.sort.EXPIRY");

    private static final Map<String, String> SCOPE_DESC_KEYS = Map.ofEntries(
            Map.entry("read", "grants.scope.desc.read"),
            Map.entry("issue_create", "grants.scope.desc.issue_create"),
            Map.entry("issue_update", "grants.scope.desc.issue_update"),
            Map.entry("spec_create", "grants.scope.desc.spec_create"),
            Map.entry("spec_update", "grants.scope.desc.spec_update"),
            Map.entry("task_create", "grants.scope.desc.task_create"),
            Map.entry("task_update", "grants.scope.desc.task_update"),
            Map.entry("criterion_create", "grants.scope.desc.criterion_create"),
            Map.entry("criterion_update", "grants.scope.desc.criterion_update"),
            Map.entry("deliverable_create", "grants.scope.desc.deliverable_create"),
            Map.entry("deliverable_update", "grants.scope.desc.deliverable_update"),
            Map.entry("milestone_create", "grants.scope.desc.milestone_create"),
            Map.entry("milestone_update", "grants.scope.desc.milestone_update"),
            Map.entry("adr_create", "grants.scope.desc.adr_create"),
            Map.entry("adr_update", "grants.scope.desc.adr_update"),
            Map.entry("verification_record", "grants.scope.desc.verification_record"),
            Map.entry("verify", "grants.scope.desc.verify"),
            Map.entry("test_sync", "grants.scope.desc.test_sync"),
            Map.entry("test_upload", "grants.scope.desc.test_upload"),
            Map.entry("test_scope", "grants.scope.desc.test_scope"),
            Map.entry("test_review", "grants.scope.desc.test_review"),
            Map.entry("rule_propose", "grants.scope.desc.rule_propose"),
            Map.entry("rule_publish", "grants.scope.desc.rule_publish"));

    private static final Map<String, String> SCOPE_HELP_KEYS = Map.ofEntries(
            Map.entry("read", "grants.scope.help.read"),
            Map.entry("issue_create", "grants.scope.help.issue_create"),
            Map.entry("issue_update", "grants.scope.help.issue_update"),
            Map.entry("spec_create", "grants.scope.help.spec_create"),
            Map.entry("spec_update", "grants.scope.help.spec_update"),
            Map.entry("task_create", "grants.scope.help.task_create"),
            Map.entry("task_update", "grants.scope.help.task_update"),
            Map.entry("criterion_create", "grants.scope.help.criterion_create"),
            Map.entry("criterion_update", "grants.scope.help.criterion_update"),
            Map.entry("deliverable_create", "grants.scope.help.deliverable_create"),
            Map.entry("deliverable_update", "grants.scope.help.deliverable_update"),
            Map.entry("milestone_create", "grants.scope.help.milestone_create"),
            Map.entry("milestone_update", "grants.scope.help.milestone_update"),
            Map.entry("adr_create", "grants.scope.help.adr_create"),
            Map.entry("adr_update", "grants.scope.help.adr_update"),
            Map.entry("verification_record", "grants.scope.help.verification_record"),
            Map.entry("verify", "grants.scope.help.verify"),
            Map.entry("test_sync", "grants.scope.help.test_sync"),
            Map.entry("test_upload", "grants.scope.help.test_upload"),
            Map.entry("test_scope", "grants.scope.help.test_scope"),
            Map.entry("test_review", "grants.scope.help.test_review"),
            Map.entry("rule_propose", "grants.scope.help.rule_propose"),
            Map.entry("rule_publish", "grants.scope.help.rule_publish"));

    private static final Map<String, String> MCP_STATE_KEYS = Map.of(
            "UP", "mcp.state.UP",
            "DOWN", "mcp.state.DOWN",
            "NOT_CONFIGURED", "mcp.state.NOT_CONFIGURED");

    private static final Map<String, String> MCP_REASON_KEYS = Map.of(
            "NONE", "mcp.reason.NONE",
            "REPORTS_DOWN", "mcp.reason.REPORTS_DOWN",
            "UNREACHABLE", "mcp.reason.UNREACHABLE",
            "TIMEOUT", "mcp.reason.TIMEOUT",
            "HTTP_ERROR", "mcp.reason.HTTP_ERROR",
            "INVALID_ANSWER", "mcp.reason.INVALID_ANSWER");

    private static final Map<String, String> MILESTONE_STATUS_KEYS = Map.of(
            "ACTIVE", "milestones.status.ACTIVE",
            "CLOSED", "milestones.status.CLOSED",
            "ARCHIVED", "milestones.status.ARCHIVED");

    private static final Map<String, String> MILESTONE_READINESS_KEYS = Map.of(
            "READY_TO_CLOSE", "milestones.readiness.READY_TO_CLOSE",
            "EMPTY", "milestones.readiness.EMPTY",
            "BLOCKED", "milestones.readiness.BLOCKED");

    private static final Map<String, String> NAV_KEYS = Map.ofEntries(
            Map.entry("overview", "nav.overview"),
            Map.entry("projects", "nav.projects"),
            Map.entry("issues", "nav.issues"),
            Map.entry("adrs", "nav.adrs"),
            Map.entry("specs", "nav.specs"),
            Map.entry("tasks", "nav.tasks"),
            Map.entry("milestones", "nav.milestones"),
            Map.entry("criteria", "nav.criteria"),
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
            Map.entry("verifications", "nav.verifications"),
            Map.entry("rule-sets", "nav.rule-sets"),
            Map.entry("error", "nav.error"));

    private static final Map<String, String> RULE_ACTION_KEYS = Map.of(
            "ADD", "rules.action.ADD",
            "CHANGE", "rules.action.CHANGE",
            "RETIRE", "rules.action.RETIRE");

    private static final Map<String, String> RULE_ENFORCE_KEYS = Map.of(
            "NONE", "rules.enforce.NONE",
            "ACK", "rules.enforce.ACK",
            "CHECK", "rules.enforce.CHECK");

    private static final Map<String, String> RULE_LEVEL_KEYS = Map.of(
            "MUST", "rules.level.MUST",
            "SHOULD", "rules.level.SHOULD");

    private static final Map<String, String> RULE_PHASE_KEYS = Map.of(
            "BEFORE_COMPLETE", "rules.phase.BEFORE_COMPLETE",
            "BEFORE_REVIEW", "rules.phase.BEFORE_REVIEW",
            "BEFORE_RELEASE", "rules.phase.BEFORE_RELEASE",
            "GENERAL", "rules.phase.GENERAL");

    private static final Map<String, String> RULE_PROPOSAL_STATE_KEYS = Map.of(
            "PENDING", "rules.proposal.state.PENDING",
            "ACCEPTED", "rules.proposal.state.ACCEPTED",
            "REJECTED", "rules.proposal.state.REJECTED");

    private static final Map<String, String> RULE_ROLE_KEYS = Map.of(
            "ALL", "rules.role.ALL",
            "AUTHOR", "rules.role.AUTHOR",
            "REVIEWER", "rules.role.REVIEWER");

    private static final Map<String, String> RULE_SET_STATE_KEYS = Map.of(
            "ACTIVE", "rules.setState.ACTIVE",
            "RETIRED", "rules.setState.RETIRED");

    private static final Map<String, String> STATUS_VERIFICATION_KEYS = Map.of(
            "NONE", "status.verification.NONE",
            "LATEST_FAILED", "status.verification.LATEST_FAILED",
            "STALE_AFTER_RETURN", "status.verification.STALE_AFTER_RETURN");

    private static final Map<String, String> TEST_SELECTOR_KIND_KEYS = Map.of(
            "CASE", "testsCard.selector.kind.CASE",
            "TAG", "testsCard.selector.kind.TAG",
            "KIND", "testsCard.selector.kind.KIND");

    private static final Map<String, String> TEST_SELECTOR_MODE_KEYS = Map.of(
            "INCLUDE", "testsCard.selector.mode.INCLUDE",
            "EXCLUDE", "testsCard.selector.mode.EXCLUDE");

    private static final Map<String, String> UPDATE_AVAILABILITY_KEYS = Map.of(
            "DISABLED", "updates.availability.DISABLED",
            "UP_TO_DATE", "updates.availability.UP_TO_DATE",
            "UPDATE_AVAILABLE", "updates.availability.UPDATE_AVAILABLE",
            "SCHEMA_MIGRATION_REQUIRED", "updates.availability.SCHEMA_MIGRATION_REQUIRED",
            "CHECK_FAILED", "updates.availability.CHECK_FAILED");

    private static final Map<String, String> UPDATE_QUEUE_KEYS = Map.of(
            "IDLE", "updates.queue.IDLE",
            "STAGING", "updates.queue.STAGING",
            "PENDING", "updates.queue.PENDING",
            "SUCCEEDED", "updates.queue.SUCCEEDED",
            "ROLLED_BACK", "updates.queue.ROLLED_BACK",
            "FAILED", "updates.queue.FAILED");

    private static final Map<String, String> VERIFICATION_CARD_STATUS_KEYS = Map.of(
            "PASSED", "verificationCard.status.PASSED",
            "NONE", "verificationCard.status.NONE",
            "LATEST_FAILED", "verificationCard.status.LATEST_FAILED",
            "STALE_AFTER_RETURN", "verificationCard.status.STALE_AFTER_RETURN");

    private static final Map<String, String> VERIFICATION_OUTCOME_KEYS = Map.of(
            "PASS", "verification.outcome.PASS",
            "FAIL", "verification.outcome.FAIL",
            "NA", "verification.outcome.NA");

    private static final Map<String, String> VERIFICATION_RESULT_KEYS = Map.of(
            "PASS", "verification.result.PASS",
            "FAIL", "verification.result.FAIL");

    private final MessageSource messages;
    private final ChoiceLists choices;

    public Labels(MessageSource messages, ChoiceLists choices) {
        this.messages = messages;
        this.choices = choices;
    }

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

    /** Localized label for a {@link CriterionState} name. */
    public String criterionState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CriterionState> parsed = Tokens.find(value, CriterionState.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case UNKNOWN -> "criterion.state.UNKNOWN";
            case PLANNED -> "criterion.state.PLANNED";
            case ACTIVE -> "criterion.state.ACTIVE";
            case COMPLETED -> "criterion.state.COMPLETED";
            case MET -> "criterion.state.MET";
            case NOT_MET -> "criterion.state.NOT_MET";
        };
        return message(key, value);
    }

    /**
     * Localized label for where an archived 12.x link of a criterion to another version was restored from ({@code BACKUP},
     * {@code HISTORY_KEEP} or {@code HISTORY}); another value is shown as it is.
     */
    public String archivedLinkSource(@Nullable String value) {
        return lookup(ARCHIVED_LINK_SOURCE_KEYS, value);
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
            case CRITERION -> criterionState(stateValue);
            case ADR -> adrStatus(stateValue);
            case TEST_PLAN -> testPlanState(stateValue);
            case TEST_RUN -> testRunState(stateValue);
            case TEST_CASE -> Tokens.find(stateValue, TestWaiverState.values()).isPresent()
                    ? testWaiverState(stateValue) : testCaseState(stateValue);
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
            case CRITERION_CREATE -> "grants.scope.criterion_create";
            case CRITERION_UPDATE -> "grants.scope.criterion_update";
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
            case TEST_REVIEW -> "grants.scope.test_review";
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
            case WAIVED -> "tests.standing.WAIVED";
            case NOT_RUN -> "tests.standing.NOT_RUN";
            case FAIL -> "tests.standing.FAIL";
            case ERROR -> "tests.standing.ERROR";
            case SKIP -> "tests.standing.SKIP";
            case UNSTABLE -> "tests.standing.UNSTABLE";
        };
        return message(key, value);
    }

    /** Localized label for a {@link TestWaiverKind}. */
    public String testWaiverKind(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestWaiverKind> parsed = Tokens.find(value, TestWaiverKind.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case FAIL -> "tests.waiverKind.FAIL";
            case SKIP -> "tests.waiverKind.SKIP";
            case FLAKY -> "tests.waiverKind.FLAKY";
            case NOT_RUN -> "tests.waiverKind.NOT_RUN";
        };
        return message(key, value);
    }

    /** Localized label for a {@link TestWaiverState}. */
    public String testWaiverState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestWaiverState> parsed = Tokens.find(value, TestWaiverState.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case REQUESTED -> "tests.waiverState.REQUESTED";
            case APPROVED -> "tests.waiverState.APPROVED";
            case REJECTED -> "tests.waiverState.REJECTED";
            case EXPIRED -> "tests.waiverState.EXPIRED";
            case WITHDRAWN -> "tests.waiverState.WITHDRAWN";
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

    private String message(String key, String fallback) {
        Locale locale = LocaleContextHolder.getLocale();
        return Objects.requireNonNullElse(messages.getMessage(key, null, fallback, locale), fallback);
    }
}
