// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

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
    private static final Map<String, String> TEST_FRAMEWORKS = Map.ofEntries(
            Map.entry("junit", "JUnit"),
            Map.entry("junit4", "JUnit"),
            Map.entry("junit5", "JUnit"),
            Map.entry("testng", "TestNG"),
            Map.entry("pytest", "pytest"),
            Map.entry("unittest", "unittest"),
            Map.entry("jest", "Jest"),
            Map.entry("vitest", "Vitest"),
            Map.entry("node-test", "Node.js Test"),
            Map.entry("node:test", "Node.js Test"),
            Map.entry("nodetest", "Node.js Test"),
            Map.entry("mocha", "Mocha"),
            Map.entry("playwright", "Playwright"),
            Map.entry("cypress", "Cypress"));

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
        return parsed.isPresent() ? message("issue.status." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link SpecStatus} name. */
    public String specStatus(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<SpecStatus> parsed = Tokens.find(value, SpecStatus.values());
        return parsed.isPresent() ? message("spec.status." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TaskState} name. */
    public String taskState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TaskState> parsed = Tokens.find(value, TaskState.values());
        return parsed.isPresent() ? message("task.state." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for an architecture decision record status name. */
    public String adrStatus(String value) {
        // the value is a status the server stored (AdrStatus.name()); a value without a label shows as it is
        return message("adr.status." + value, value);
    }

    /** Localized label for a {@link CriterionState} name. */
    public String criterionState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CriterionState> parsed = Tokens.find(value, CriterionState.values());
        return parsed.isPresent() ? message("criterion.state." + parsed.orElseThrow().name(), value) : value;
    }

    /**
     * Localized label for where an archived 12.x link of a criterion to another version was restored from ({@code BACKUP},
     * {@code HISTORY_KEEP} or {@code HISTORY}); another value is shown as it is.
     */
    public String archivedLinkSource(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return message("criteria.detail.archivedSource." + value, value);
    }

    /** Localized label for a {@link HistoryEntity} token (e.g. {@code issue}, {@code task}). */
    public String entity(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<HistoryEntity> parsed = Tokens.find(token, HistoryEntity.values());
        return parsed.isPresent() ? message("entity." + parsed.orElseThrow().token(), token) : token;
    }

    /** Localized label for a {@link HistoryOp} name. */
    public String historyOp(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<HistoryOp> parsed = Tokens.find(value, HistoryOp.values());
        return parsed.isPresent() ? message("history.op." + parsed.orElseThrow().name(), value) : value;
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
            default -> stateValue;
        };
    }

    /** Localized label for a {@link CodeGroup} name. */
    public String codeGroup(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CodeGroup> parsed = Tokens.find(value, CodeGroup.values());
        return parsed.isPresent() ? message("codes.group." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link CodeState} name. */
    public String codeState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<CodeState> parsed = Tokens.find(value, CodeState.values());
        return parsed.isPresent() ? message("codes.state." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a deliverable {@link CheckResult} token (e.g. {@code passed}). */
    public String checkResult(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<CheckResult> parsed = Tokens.find(token, CheckResult.values());
        return parsed.isPresent() ? message("deliverable.checkResult." + parsed.orElseThrow().token(), token) : token;
    }

    /** Localized label for a {@link Scope} token (e.g. {@code issue}, {@code verify}). */
    public String scope(@Nullable String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        Optional<Scope> parsed = Tokens.find(token, Scope.values());
        return parsed.isPresent() ? message("grants.scope." + parsed.orElseThrow().token(), token) : token;
    }

    /** Localized label for a test case catalog state ({@code ACTIVE}, {@code RETIRED}). */
    public String testCaseState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return message("tests.caseState." + value, value);
    }

    /** Localized label for a test case priority ({@code P1}, {@code P2}, {@code P3}). */
    public String testCasePriority(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestCasePriority> parsed = Tokens.find(value, TestCasePriority.values());
        return parsed.isPresent() ? message("tests.priority." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for archived pre-v17 {@code TEST_PLAN} history states (read-only display). */
    public String testPlanState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return message("tests.planState." + value, value);
    }

    /** Localized label for a {@link TestRunState}. */
    public String testRunState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestRunState> parsed = Tokens.find(value, TestRunState.values());
        return parsed.isPresent() ? message("tests.runState." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TestRunSource}. */
    public String testRunSource(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestRunSource> parsed = Tokens.find(value, TestRunSource.values());
        return parsed.isPresent() ? message("tests.runSource." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TestOutcome}. */
    public String testOutcome(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestOutcome> parsed = Tokens.find(value, TestOutcome.values());
        return parsed.isPresent() ? message("tests.outcome." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TestStanding}. */
    public String testStanding(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestStanding> parsed = Tokens.find(value, TestStanding.values());
        return parsed.isPresent() ? message("tests.standing." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TestWaiverKind}. */
    public String testWaiverKind(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestWaiverKind> parsed = Tokens.find(value, TestWaiverKind.values());
        return parsed.isPresent() ? message("tests.waiverKind." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a {@link TestWaiverState}. */
    public String testWaiverState(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        Optional<TestWaiverState> parsed = Tokens.find(value, TestWaiverState.values());
        return parsed.isPresent() ? message("tests.waiverState." + parsed.orElseThrow().name(), value) : value;
    }

    /** Localized label for a project attribute {@link AttributeFormat}. */
    public String attrFormat(@Nullable AttributeFormat format) {
        if (format == null) {
            return "";
        }
        return message("attrs.type." + format.name(), format.name());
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

    /** Display label for a session host token resolved from the message bundles, falling back to the raw host. */
    public String sessionHost(@Nullable String host) {
        if (!StringUtils.hasText(host)) {
            return "";
        }
        return message("grants.hostName." + host.strip().toLowerCase(Locale.ROOT), host);
    }

    /** Canonical display name for a test framework token ({@code junit}, {@code pytest}, {@code node-test}, etc.). */
    public String testFramework(@Nullable String framework) {
        if (!StringUtils.hasText(framework)) {
            return "";
        }
        return Objects.requireNonNullElse(TEST_FRAMEWORKS.get(framework.strip().toLowerCase(Locale.ROOT)), framework);
    }

    /** Localized label for an OAuth wire scope token (e.g. {@code mcp:tools}). */
    public String oauthScope(@Nullable String scope) {
        if (!StringUtils.hasText(scope)) {
            return "";
        }
        String key = "oauth.scopeName." + scope.strip().replace(':', '_');
        return message(key, scope);
    }

    /** Localized label for a CI OIDC permission token ({@code test_upload}, {@code test_sync}). */
    public String ciPermission(@Nullable String permission) {
        if (!StringUtils.hasText(permission)) {
            return "";
        }
        return message("ci.oidc.perm." + permission.strip(), permission);
    }

    /** Localized label for an audit/session sign-in method token ({@code PASSKEY}, {@code OIDC}, {@code TOKEN}, {@code CLI}). */
    public String signInMethod(@Nullable String method) {
        if (!StringUtils.hasText(method)) {
            return "";
        }
        return message("sessions.method." + method.strip(), method);
    }

    /** Localized label for an {@link OwnerAction} audit operation. */
    public String ownerAction(@Nullable OwnerAction action) {
        if (action == null) {
            return "";
        }
        return message("owner.action." + action.name(), action.name());
    }

    /** Localized label for an owner audit subject (system singleton name or project name, else raw id). */
    public String auditSubject(@Nullable String subject, @Nullable Map<String, String> projectNames) {
        if (!StringUtils.hasText(subject)) {
            return "";
        }
        String trimmed = subject.strip();
        String key = "oauth.audit.subject." + trimmed.replace('-', '_');
        String localized = message(key, "");
        if (StringUtils.hasText(localized)) {
            return localized;
        }
        if (projectNames != null && projectNames.containsKey(trimmed)) {
            return projectNames.get(trimmed);
        }
        return trimmed;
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

    private String message(String key, String fallback) {
        Locale locale = LocaleContextHolder.getLocale();
        return Objects.requireNonNullElse(messages.getMessage(key, null, fallback, locale), fallback);
    }
}
