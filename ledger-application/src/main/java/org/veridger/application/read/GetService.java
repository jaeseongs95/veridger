// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.EntityLookupRepository.Found;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fetches issues, specifications, tasks, milestone criteria and architecture decision records by exact IDs in caller-requested order without
 * erroring on unknown IDs.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class GetService {

    public static final int MAX_IDS = 200;

    public record Item(String entity, String id, String projectId, String state, long version,
            @Nullable String mergedInto) {
    }

    public record Result(List<Item> items, List<String> notFound) {
    }

    private final EntityLookupRepository lookup;

    public Result get(@Nullable List<@Nullable String> ids) {
        return get(ids, null);
    }

    public Result get(@Nullable List<@Nullable String> ids, @Nullable Set<ProjectId> allowedProjects) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_IDS) {
            throw ValidationException.invalid("ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_IDS));
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String raw : ids) {
            if (raw == null || VisibleText.isBlank("ids", raw)) {
                throw ValidationException.invalid("ids", ValidationReason.MUST_NOT_BE_BLANK);
            }
            distinct.add(raw);
        }
        List<String> keys = List.copyOf(distinct);
        Map<String, Found> issues = new LinkedHashMap<>();
        Map<String, Found> specs = new LinkedHashMap<>();
        Map<String, Found> tasks = new LinkedHashMap<>();
        Map<String, Found> criteria = new LinkedHashMap<>();
        Map<String, Found> adrs = new LinkedHashMap<>();
        for (EntityLookupRepository.TypedFound tf : lookup.findAny(keys)) {
            if (allowedProjects != null && (tf.row().projectId() == null || !allowedProjects.contains(ProjectId.of(tf.row().projectId())))) {
                continue;
            }
            switch (tf.entity()) {
                case ISSUE -> issues.put(tf.row().id(), tf.row());
                case SPEC -> specs.put(tf.row().id(), tf.row());
                case TASK -> tasks.put(tf.row().id(), tf.row());
                case CRITERION -> criteria.put(tf.row().id(), tf.row());
                case ADR -> adrs.put(tf.row().id(), tf.row());
                case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                        ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                        RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK -> {
                }
            }
        }

        Set<String> allowedMergedTargets = allowedMergedTargets(issues, allowedProjects);

        List<Item> items = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String id : keys) {
            boolean found = false;
            Found issue = issues.get(id);
            if (issue != null) {
                items.add(toItem(HistoryEntity.ISSUE, issue, allowedMergedTargets));
                found = true;
            }
            Found spec = specs.get(id);
            if (spec != null) {
                items.add(toItem(HistoryEntity.SPEC, spec, null));
                found = true;
            }
            Found task = tasks.get(id);
            if (task != null) {
                items.add(toItem(HistoryEntity.TASK, task, null));
                found = true;
            }
            Found crit = criteria.get(id);
            if (crit != null) {
                items.add(toItem(HistoryEntity.CRITERION, crit, null));
                found = true;
            }
            Found adr = adrs.get(id);
            if (adr != null) {
                items.add(toItem(HistoryEntity.ADR, adr, null));
                found = true;
            }
            if (!found) {
                missing.add(id);
            }
        }
        return new Result(items, missing);
    }

    private @Nullable Set<String> allowedMergedTargets(Map<String, Found> issues,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null) {
            return null;
        }
        Set<String> targetIds = new LinkedHashSet<>();
        for (Found issue : issues.values()) {
            if (issue.mergedInto() != null) {
                targetIds.add(issue.mergedInto());
            }
        }
        if (targetIds.isEmpty()) {
            return Set.of();
        }
        Set<String> permitted = new LinkedHashSet<>();
        for (Found target : lookup.issues(targetIds)) {
            if (target.projectId() != null && allowedProjects.contains(ProjectId.of(target.projectId()))) {
                permitted.add(target.id());
            }
        }
        return permitted;
    }

    private static Item toItem(HistoryEntity entity, Found row, @Nullable Set<String> allowedMergedTargets) {
        String mergedInto = row.mergedInto();
        if (mergedInto != null && allowedMergedTargets != null && !allowedMergedTargets.contains(mergedInto)) {
            mergedInto = null;
        }
        return new Item(entity.token(), row.id(), Objects.requireNonNull(row.projectId(), "projectId"),
                row.state(), row.version(), mergedInto);
    }
}
