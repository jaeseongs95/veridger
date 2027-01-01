// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.value.Tokens;

/**
 * The localized names that the server writes into the model itself: the kinds of the attention list, the kinds of records
 * and their states. The screens name every other value from the same message bundles.
 */
@Component
@RequiredArgsConstructor
public class Labels {

    /** The states that the history of a release criterion of an earlier release names. */
    private static final Map<String, String> CRITERION_STATE_KEYS = Map.of(
            "UNKNOWN", "criterion.state.UNKNOWN",
            "PLANNED", "criterion.state.PLANNED",
            "ACTIVE", "criterion.state.ACTIVE",
            "COMPLETED", "criterion.state.COMPLETED",
            "MET", "criterion.state.MET",
            "NOT_MET", "criterion.state.NOT_MET");

    private static final Map<String, String> ADR_STATUS_KEYS = Map.of(
            AdrStatus.PROPOSED.name(), "adr.status.PROPOSED",
            AdrStatus.ACCEPTED.name(), "adr.status.ACCEPTED",
            AdrStatus.REJECTED.name(), "adr.status.REJECTED",
            AdrStatus.SUPERSEDED.name(), "adr.status.SUPERSEDED",
            AdrStatus.DEPRECATED.name(), "adr.status.DEPRECATED");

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

    private final MessageSource messages;

    /** Localized label for an overview attention category. */
    public String attention(@Nullable String kind) {
        return lookup(ATTENTION_KEYS, kind);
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

    /** Localized label for an {@link IssueStatus} name. */
    private String issueStatus(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<IssueStatus> parsed = Tokens.find(value, IssueStatus.values());
        if (parsed.isEmpty()) {
            return value;
        }
        String key = switch (parsed.orElseThrow()) {
            case OPEN -> "issue.status.OPEN";
            case ACTIVE -> "issue.status.ACTIVE";
            case RESOLVED -> "issue.status.RESOLVED";
            case VERIFIED -> "issue.status.VERIFIED";
            case NOT_AN_ISSUE -> "issue.status.NOT_AN_ISSUE";
            case DISPUTED -> "issue.status.DISPUTED";
            case MERGED -> "issue.status.MERGED";
        };
        return message(key, value);
    }

    /** Localized label for a {@link SpecStatus} name. */
    private String specStatus(@Nullable String value) {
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
    private String taskState(@Nullable String value) {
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
    private String adrStatus(String value) {
        // the value is a status the server stored (AdrStatus.name()); a value without a label shows as it is
        String key = ADR_STATUS_KEYS.get(value);
        return key == null ? value : message(key, value);
    }

    /** Localized label for a test case catalog state ({@code ACTIVE}, {@code RETIRED}). */
    private String testCaseState(@Nullable String value) {
        return lookup(TEST_CASE_STATE_KEYS, value);
    }

    /** Localized label for the state of a tag of the test cases ({@code ACTIVE}, {@code RETIRED}). */
    private String testTagState(@Nullable String value) {
        return lookup(TEST_TAG_STATE_KEYS, value);
    }

    /** Localized label for archived pre-v17 {@code TEST_PLAN} history states (read-only display). */
    private String testPlanState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String key = TEST_PLAN_STATE_KEYS.get(value);
        return message(key != null ? key : "tests.planState." + value, value);
    }

    /** Localized label for a {@link TestRunState}. */
    private String testRunState(@Nullable String value) {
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
