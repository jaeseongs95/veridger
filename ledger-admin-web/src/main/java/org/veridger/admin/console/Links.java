// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.application.history.HistoryKey;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The links that the server writes into the model: the item of the attention list or of a history row goes to the page of its
 * kind, and the drilldowns of the overview go to the matching list pages.
 */
@Component
public class Links {

    /**
     * Links a record to its page when no {@code owner_key} is known: the target of a deliverable or of a verification, an
     * item of the attention list, the owner of a test scope. As {@link #historyItemHref(String, String, String)} without
     * an owner.
     */
    public @Nullable String historyItemHref(String entity, String id) {
        return historyItemHref(entity, id, null);
    }

    /**
     * Links a history row to the detail of its primary record, including cases and links. The record of a composite row
     * (a link, case or deliverable) is read by {@link HistoryKey} from the key and the {@code owner_key} the row stores
     * ({@code ownerKey}, null for a row without one); a key that does not name its record one way gets no link (null),
     * never a guessed one.
     */
    public @Nullable String historyItemHref(String entity, String id, @Nullable String ownerKey) {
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
        if (kind == HistoryEntity.CRITERION || kind == HistoryEntity.CRITERION_LINK) {
            // the release criteria of earlier releases are gone; their history stays without a page to link to
            return null;
        }
        Optional<Owner> found = owner(kind, id, ownerKey);
        return found.map(Links::itemHref).orElse(null);
    }

    /**
     * The page of a record that has one of its own, else null: the issue and the decision record page take the id as a path
     * segment (the form of a decision record id has no character a segment cannot carry), the specification and the task page
     * as a query parameter (the id of a task may contain a {@code /}).
     */
    private static @Nullable String itemHref(Owner owner) {
        UriComponentsBuilder page = switch (owner.kind()) {
            case ISSUE -> UriComponentsBuilder.fromPath("/issues/{id}");
            case SPEC -> UriComponentsBuilder.fromPath("/specs/detail").queryParam("id", "{id}");
            case TASK -> UriComponentsBuilder.fromPath("/tasks/detail").queryParam("id", "{id}");
            case ADR -> UriComponentsBuilder.fromPath("/adrs/{id}");
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK,
                    ISSUE_CASE, MILESTONE, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK, PURPOSE -> null;
        };
        return page == null ? null : page.encode().buildAndExpand(owner.id()).toUriString();
    }

    /** The record whose page a history row links to: its kind and id. */
    private record Owner(HistoryEntity kind, String id) {
    }

    /**
     * The record a row of {@code kind} is about. A row of a record is about the record itself; the record of a composite
     * row is read by {@link HistoryKey}, and none when the key does not name it one way.
     */
    private static Optional<Owner> owner(HistoryEntity kind, String id, @Nullable String ownerKey) {
        return switch (kind) {
            case ISSUE, SPEC, TASK, ADR, MILESTONE, TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK, PURPOSE ->
                Optional.of(new Owner(kind, id));
            case ISSUE_CASE -> HistoryKey.issueCase(id, ownerKey).map(c -> issue(c.issue()));
            case ISSUE_TASK -> HistoryKey.issueTask(id, ownerKey).map(l -> issue(l.issueId()));
            case ISSUE_SPEC -> HistoryKey.issueSpec(id, ownerKey).map(l -> issue(l.issueId()));
            case ISSUE_RELATION -> HistoryKey.issueRelation(id, ownerKey).map(r -> issue(r.a()));
            case ISSUE_RULE_LINK -> HistoryKey.issueRule(id, ownerKey).map(l -> issue(l.issueId()));
            case SPEC_TASK -> HistoryKey.specTask(id, ownerKey)
                    .map(l -> new Owner(HistoryEntity.SPEC, l.specId().value()));
            // an ADR id has a fixed syntax without '|', so the key alone names the record when the row stores no owner
            case ADR_LINK -> AdrId.parse(ownerKey != null ? ownerKey : new HistoryKey(kind, id).ownerId())
                    .map(adr -> new Owner(HistoryEntity.ADR, adr.value()));
            case DELIVERABLE -> HistoryKey.deliverable(id, ownerKey)
                    .map(d -> new Owner(d.target().historyEntity(), d.targetId()));
            case CRITERION, CRITERION_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN ->
                throw new IllegalStateException("handled above");
        };
    }

    private static Owner issue(IssueId issue) {
        return new Owner(HistoryEntity.ISSUE, issue.value());
    }

    /** Drilldown URL from an overview attention count to the matching list filtered by that attention kind. */
    public String attentionHref(@Nullable String project, AttentionKind kind) {
        String path = switch (kind) {
            case OPEN_WITH_DELIVERABLE, RESOLVED_WITHOUT_DELIVERABLE, OPEN_NO_OWNER, RESOLVED_TESTS_WAIVED,
                    RESOLVED_THEN_FAILED -> "/issues";
            case SPEC_COMPLETED_NOT_VERIFIED -> "/specs";
            case TASK_UNKNOWN, DONE_NOT_VERIFIED, DONE_TESTS_WAIVED, DONE_THEN_FAILED -> "/tasks";
        };
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        parameters.put("attention", kind.name());
        return address(path, parameters);
    }

    /** Project-scoped URL to a list page, omitting the project query parameter when all projects are selected. */
    public String projectHref(String path, @Nullable String project) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        return address(path, parameters);
    }

    /**
     * The address of a page of the console: {@code path} with the parameters in their order, the blank ones left out. A parameter
     * whose value is a list is written once for each of its texts. Every address with a query is made here, so all of them write
     * a value in the same way.
     */
    static String address(String path, Map<String, ?> parameters) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(path);
        parameters.forEach((name, value) -> {
            for (Object one : value instanceof Collection<?> many ? many : Collections.singletonList(value)) {
                if (one != null && StringUtils.hasText(one.toString())) {
                    uri.queryParam(name, one);
                }
            }
        });
        // the encoding of an address leaves a plus as it is, and the server that reads a query takes it for a space
        return uri.build().encode().toUriString().replace("+", "%2B");
    }
}
