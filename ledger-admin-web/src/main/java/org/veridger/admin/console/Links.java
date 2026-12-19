// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.history.HistoryKey;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * What the pages may turn into a link: evidence addresses are shown as links only when they are http or https, and the
 * item of the attention list or history row goes to the page of its kind. Also builds filtered drilldown links from the
 * overview dashboard to the matching list pages.
 */
@Component("links")
public class Links {


    /** True for an address that starts with {@code http://} or {@code https://} (any case). */
    public boolean isHttp(@Nullable String address) {
        if (address == null) {
            return false;
        }
        int separator = address.indexOf("://");
        String scheme = separator < 0 ? "" : address.substring(0, separator);
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    /** True when the history/attention entity token has a dedicated detail page. */
    public boolean hasItemPage(@Nullable String entity) {
        for (HistoryEntity candidate : HistoryEntity.values()) {
            if (Objects.equals(candidate.token(), entity)) {
                return candidate == HistoryEntity.ISSUE
                        || candidate == HistoryEntity.SPEC
                        || candidate == HistoryEntity.TASK
                        || candidate == HistoryEntity.CRITERION
                        || candidate == HistoryEntity.ADR;
            }
        }
        return false;
    }

    /**
     * The page of an item of the attention or history list, as the link base the page gives the {@code id} to: the
     * issue page ({@code /issues/{id}}, the id is a path segment) for an issue, the specification page
     * ({@code /specs/detail}, query parameter) for a specification, the task page ({@code /tasks/detail}, query
     * parameter) for a task, the criterion page ({@code /criteria/detail}, query parameter) for a release gate, and the
     * decision record page ({@code /adrs/{id}}, the id is a path segment: its form has no character a segment cannot carry).
     *
     * @throws org.veridger.domain.error.ValidationException when the text names no kind of row
     * @throws IllegalArgumentException for a kind of row that has no page of its own
     */
    public String itemPage(String entity) {
        return switch (Tokens.parse("entity", entity, HistoryEntity.values())) {
            case ISSUE -> "/issues/{id}";
            case SPEC -> "/specs/detail";
            case TASK -> "/tasks/detail";
            case CRITERION -> "/criteria/detail";
            case ADR -> "/adrs/{id}";
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK,
                    ISSUE_CASE, MILESTONE, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw new IllegalArgumentException("the attention list has no item of the kind " + entity);
        };
    }

    /** Links a history row to the detail of its primary record, including cases and links. */
    public @Nullable String historyItemHref(String entity, String id) {
        HistoryEntity kind = Tokens.parse("entity", entity, HistoryEntity.values());
        if (kind == HistoryEntity.VERIFICATION) {
            return UriComponentsBuilder.fromPath("/verifications/{id}").encode().buildAndExpand(id).toUriString();
        }
        if (kind == HistoryEntity.TEST_CASE) {
            if (TestCaseId.isValid(id) || TestCaseId.isPreV17Format(id)) {
                return UriComponentsBuilder.fromPath("/tests/{id}").encode().buildAndExpand(id).toUriString();
            }
            return projectHref("/tests", id);
        }
        if (kind == HistoryEntity.TEST_PLAN) {
            // Pre-v17 test plan revisions are preserved in immutable history as read-only rows without detail pages.
            return null;
        }
        if (kind == HistoryEntity.TEST_RUN) {
            return UriComponentsBuilder.fromPath("/tests/runs/{id}").encode().buildAndExpand(id).toUriString();
        }
        HistoryEntity owner = switch (kind) {
            case ISSUE, ISSUE_CASE, ISSUE_TASK, ISSUE_SPEC, ISSUE_RELATION, ISSUE_RULE_LINK -> HistoryEntity.ISSUE;
            case SPEC, SPEC_TASK -> HistoryEntity.SPEC;
            case TASK -> HistoryEntity.TASK;
            case CRITERION, CRITERION_LINK -> HistoryEntity.CRITERION;
            case ADR, ADR_LINK -> HistoryEntity.ADR;
            case DELIVERABLE -> Tokens.find(id.split(":", 2)[0], HistoryEntity.values()).orElse(kind);
            case MILESTONE, TEST_SCOPE, RULE, RULE_PROPOSAL, RULE_ACK -> kind;
            case VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN -> throw new IllegalStateException("handled above");
        };
        if (!hasItemPage(owner.token())) {
            return null;
        }
        var href = UriComponentsBuilder.fromPath(itemPage(owner.token()));
        if (owner != HistoryEntity.ISSUE && owner != HistoryEntity.ADR) {
            href.queryParam("id", "{id}");
        }
        return href.encode().buildAndExpand(new HistoryKey(kind, id).ownerId()).toUriString();
    }

    /** Drilldown URL from an overview attention count to the matching list filtered by that attention kind. */
    public String attentionHref(@Nullable String project, AttentionKind kind) {
        return switch (kind) {
            case OPEN_WITH_DELIVERABLE, RESOLVED_WITHOUT_DELIVERABLE, OPEN_NO_OWNER, RESOLVED_TESTS_WAIVED,
                    RESOLVED_THEN_FAILED -> filteredHref("/issues", project, "attention", kind.name());
            case SPEC_COMPLETED_NOT_VERIFIED -> filteredHref("/specs", project, "attention", kind.name());
            case TASK_UNKNOWN, DONE_NOT_VERIFIED, DONE_TESTS_WAIVED, DONE_THEN_FAILED ->
                filteredHref("/tasks", project, "attention", kind.name());
            case CRITERION_NOT_MET -> filteredHref("/criteria", project, "state", CriterionState.NOT_MET.name());
            case CRITERION_COMPLETED_NOT_VERIFIED ->
                filteredHref("/criteria", project, "state", CriterionState.COMPLETED.name());
        };
    }

    /** Drilldown URL from an overview distribution bucket to the matching list filtered by a single parameter. */
    public String statHref(@Nullable String project, String path, String param, @Nullable String value) {
        return filteredHref(path, project, param, value);
    }

    /** Project-scoped URL to a list page, omitting the project query parameter when all projects are selected. */
    public String projectHref(String path, @Nullable String project) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(path);
        if (StringUtils.hasText(project)) {
            builder.queryParam("project", project);
        }
        return builder.build().encode().toUriString();
    }

    private static String filteredHref(String path, @Nullable String project, String param, @Nullable String value) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(path);
        if (StringUtils.hasText(project)) {
            builder.queryParam("project", project);
        }
        if (StringUtils.hasText(param) && StringUtils.hasText(value)) {
            builder.queryParam(param, value);
        }
        return builder.build().encode().toUriString();
    }
}
