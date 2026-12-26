// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.app.WebAddress;
import org.veridger.application.history.HistoryKey;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.IssueId;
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

    /** True for an address that a page may link to: the one rule of {@link WebAddress}. */
    public boolean isHttp(@Nullable String address) {
        return WebAddress.isUsable(address);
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
                    ISSUE_CASE, MILESTONE, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw new IllegalArgumentException("the attention list has no item of the kind " + entity);
        };
    }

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
        Optional<Owner> found = owner(kind, id, ownerKey);
        if (found.isEmpty() || !hasItemPage(found.orElseThrow().kind().token())) {
            return null;
        }
        Owner owner = found.orElseThrow();
        var href = UriComponentsBuilder.fromPath(itemPage(owner.kind().token()));
        if (owner.kind() != HistoryEntity.ISSUE && owner.kind() != HistoryEntity.ADR) {
            href.queryParam("id", "{id}");
        }
        return href.encode().buildAndExpand(owner.id()).toUriString();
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
            case ISSUE, SPEC, TASK, CRITERION, ADR, MILESTONE, TEST_SCOPE, TEST_TAG, RULE, RULE_PROPOSAL, RULE_ACK ->
                Optional.of(new Owner(kind, id));
            case ISSUE_CASE -> HistoryKey.issueCase(id, ownerKey).map(c -> issue(c.issue()));
            case ISSUE_TASK -> HistoryKey.issueTask(id, ownerKey).map(l -> issue(l.issueId()));
            case ISSUE_SPEC -> HistoryKey.issueSpec(id, ownerKey).map(l -> issue(l.issueId()));
            case ISSUE_RELATION -> HistoryKey.issueRelation(id, ownerKey).map(r -> issue(r.a()));
            case ISSUE_RULE_LINK -> HistoryKey.issueRule(id, ownerKey).map(l -> issue(l.issueId()));
            case SPEC_TASK -> HistoryKey.specTask(id, ownerKey)
                    .map(l -> new Owner(HistoryEntity.SPEC, l.specId().value()));
            case CRITERION_LINK -> criterionOwner(id, ownerKey);
            // an ADR id has a fixed syntax without '|', so the key alone names the record when the row stores no owner
            case ADR_LINK -> AdrId.parse(ownerKey != null ? ownerKey : new HistoryKey(kind, id).ownerId())
                    .map(adr -> new Owner(HistoryEntity.ADR, adr.value()));
            case DELIVERABLE -> HistoryKey.deliverable(id, ownerKey)
                    .map(d -> new Owner(d.target().historyEntity(), d.targetId()));
            case VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN -> throw new IllegalStateException("handled above");
        };
    }

    private static Owner issue(IssueId issue) {
        return new Owner(HistoryEntity.ISSUE, issue.value());
    }

    /**
     * The criterion of a {@code CRITERION_LINK} row. Which kind of record the criterion links to is in the changes of the
     * row, not in its key: with an owner every kind splits the key after it. Without one, the kinds whose target is free
     * text split the key only at a single {@code |}, which every kind reads the same way; the issue reading (at the last
     * {@code |}) holds only for a row known to link an issue, so it is not taken. The link is the criterion of the
     * readings when they all name one.
     */
    private static Optional<Owner> criterionOwner(String id, @Nullable String ownerKey) {
        List<LinkKind> kinds = ownerKey != null
                ? List.of(LinkKind.CRITERION_TASK, LinkKind.CRITERION_SPEC, LinkKind.CRITERION_ISSUE)
                : List.of(LinkKind.CRITERION_TASK, LinkKind.CRITERION_SPEC);
        List<String> criteria = kinds.stream()
                .flatMap(linkKind -> HistoryKey.criterionLink(id, ownerKey, linkKind).stream())
                .map(link -> link.criterionId().value())
                .distinct()
                .toList();
        return criteria.size() == 1 ? Optional.of(new Owner(HistoryEntity.CRITERION, criteria.getFirst()))
                : Optional.empty();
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
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        return address(path, parameters);
    }

    private static String filteredHref(String path, @Nullable String project, String param, @Nullable String value) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        if (StringUtils.hasText(param)) {
            parameters.put(param, value);
        }
        return address(path, parameters);
    }

    /**
     * The address of a page of the console: {@code path} with the parameters in their order, the blank ones left out. Every
     * address with a query is made here, so all of them write a value in the same way.
     */
    static String address(String path, Map<String, @Nullable String> parameters) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(path);
        parameters.forEach((name, value) -> {
            if (StringUtils.hasText(value)) {
                uri.queryParam(name, value);
            }
        });
        // the encoding of an address leaves a plus as it is, and the server that reads a query takes it for a space
        return uri.build().encode().toUriString().replace("+", "%2B");
    }
}
