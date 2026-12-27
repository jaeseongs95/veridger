// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;

/**
 * Reads what records are linked to. Where a set of allowed projects is given, the records of other projects are left out;
 * {@code null} allows every project.
 */
@Component
@RequiredArgsConstructor
class LinkedRecords {

    private final LinkRepository links;
    private final EntityLookupRepository entityLookup;

    Map<String, List<String>> specsOfIssues(List<String> issueIds, @Nullable Set<ProjectId> allowedProjects) {
        return filterLinkedIds(HistoryEntity.SPEC, links.specsOfIssues(issueIds), allowedProjects);
    }

    Map<String, List<String>> tasksOfSpecs(List<String> specIds, @Nullable Set<ProjectId> allowedProjects) {
        return filterLinkedIds(HistoryEntity.TASK, links.tasksOfSpecs(specIds), allowedProjects);
    }

    Map<String, List<String>> issuesOfSpecs(List<String> specIds, @Nullable Set<ProjectId> allowedProjects) {
        return filterLinkedIds(HistoryEntity.ISSUE, links.issuesOfSpecs(specIds), allowedProjects);
    }

    Map<String, List<String>> issuesOfTasks(List<String> taskIds, @Nullable Set<ProjectId> allowedProjects) {
        return filterLinkedIds(HistoryEntity.ISSUE, links.issuesOfTasks(taskIds), allowedProjects);
    }

    Map<String, List<String>> specsOfTasks(List<String> taskIds, @Nullable Set<ProjectId> allowedProjects) {
        return filterLinkedIds(HistoryEntity.SPEC, links.specsOfTasks(taskIds), allowedProjects);
    }

    /** The ids of the tasks of issues, of every project: {@link #taskSummariesOf} leaves out those that are not allowed. */
    Map<String, List<String>> tasksOfIssues(List<String> issueIds) {
        return links.tasksOfIssues(issueIds);
    }

    Map<String, List<IssueRelation>> relationsOfIssues(List<String> issueIds) {
        return links.relationsOfIssues(issueIds);
    }

    private Map<String, List<String>> filterLinkedIds(HistoryEntity kind, Map<String, List<String>> linked,
            @Nullable Set<ProjectId> allowedProjects) {
        if (allowedProjects == null || linked.isEmpty()) {
            return linked;
        }
        Set<String> all = new LinkedHashSet<>();
        linked.values().forEach(all::addAll);
        if (all.isEmpty()) {
            return linked;
        }
        Set<String> permitted = allowedEntityIds(kind, all, allowedProjects);
        Map<String, List<String>> filtered = new HashMap<>(linked.size());
        linked.forEach((owner, ids) -> filtered.put(owner, ids.stream().filter(permitted::contains).toList()));
        return filtered;
    }

    /** The ids among these that name a record of an allowed project. */
    Set<String> allowedEntityIds(HistoryEntity kind, Collection<String> ids, Set<ProjectId> allowedProjects) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        List<EntityLookupRepository.Found> found = switch (kind) {
            case ISSUE -> entityLookup.issues(ids);
            case SPEC -> entityLookup.specs(ids);
            case TASK -> entityLookup.tasks(ids);
            default -> List.of();
        };
        Set<String> permitted = new LinkedHashSet<>();
        for (EntityLookupRepository.Found row : found) {
            if (row.projectId() != null && allowedProjects.contains(ProjectId.of(row.projectId()))) {
                permitted.add(row.id());
            }
        }
        return permitted;
    }

    /** The linked tasks in short, by id, without those of projects that are not allowed. */
    Map<String, EntityLookupRepository.TaskSummaryRow> taskSummariesOf(Map<String, List<String>> taskIds,
            @Nullable Set<ProjectId> allowedProjects) {
        List<String> all = taskIds.values().stream().flatMap(List::stream).distinct().toList();
        List<EntityLookupRepository.TaskSummaryRow> rows = entityLookup.taskSummaries(all);
        if (allowedProjects != null) {
            rows = rows.stream()
                    .filter(row -> row.projectId() != null && allowedProjects.contains(ProjectId.of(row.projectId())))
                    .toList();
        }
        return rows.stream().collect(Collectors.toMap(EntityLookupRepository.TaskSummaryRow::id, Function.identity()));
    }
}
