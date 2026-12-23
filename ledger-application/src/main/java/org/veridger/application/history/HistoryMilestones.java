// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.history;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.history.EntryMilestones.Item;
import org.veridger.application.history.EntryMilestones.LinkChange;
import org.veridger.database.repository.HistoryMilestoneRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.rule.HistoryEntity;

/**
 * Finds the milestones of the history rows of one write and stores them with the rows. The links are read once for all rows, by one
 * statement for each kind of record.
 *
 * <p>The rows of a batch are written together at its end, when the links are those after its last operation. So the operations
 * are read from the last one back: each row gets the milestones as they were after its own operation, and what that operation
 * linked, unlinked or renamed is taken back before the rows of the one before it.
 */
@Component
class HistoryMilestones {

    /** A history row that was inserted, with the entry it was made from. */
    record Written(long historyId, Instant at, HistoryWriter.BatchItem source) {

        HistoryWriter.Entry entry() {
            return source.entry();
        }
    }

    private record Owned(String project, Item item) {
    }

    private record Group(String project, HistoryEntity kind) {
    }

    private final HistoryMilestoneRepository rows;
    private final MilestoneRepository milestones;

    HistoryMilestones(HistoryMilestoneRepository rows, MilestoneRepository milestones) {
        this.rows = rows;
        this.milestones = milestones;
    }

    void append(List<Written> written) {
        Map<Owned, Set<String>> links = linksAfterTheWrite(written);
        Map<String, String> names = names(written, links);
        List<HistoryMilestoneRepository.Row> found = new ArrayList<>();
        int end = written.size();
        while (end > 0) {
            int start = end - 1;
            while (start > 0 && written.get(start - 1).source().context() == written.get(start).source().context()) {
                start--;
            }
            List<Written> operation = written.subList(start, end);
            operation.forEach(row -> found.addAll(rowsOf(row, links, names)));
            for (int i = operation.size() - 1; i >= 0; i--) {
                takeBack(operation.get(i).entry(), links, names);
            }
            end = start;
        }
        if (!found.isEmpty()) {
            rows.insert(found);
        }
    }

    private Map<Owned, Set<String>> linksAfterTheWrite(List<Written> written) {
        Map<Group, Set<String>> asked = new HashMap<>();
        for (Written row : written) {
            String project = row.entry().projectId();
            if (project != null) {
                for (Item item : row.entry().milestones().items()) {
                    asked.computeIfAbsent(new Group(project, item.kind()), _ -> new HashSet<>()).add(item.id());
                }
            }
        }
        Map<Owned, Set<String>> links = new HashMap<>();
        asked.forEach((group, ids) -> {
            Map<String, Set<String>> linked = rows.linkedNow(group.project(), group.kind(), ids);
            ids.forEach(id -> links.put(new Owned(group.project(), new Item(group.kind(), id)),
                    new HashSet<>(linked.getOrDefault(id, Set.of()))));
        });
        return links;
    }

    private Map<String, String> names(List<Written> written, Map<Owned, Set<String>> links) {
        Set<String> ids = new HashSet<>();
        links.values().forEach(ids::addAll);
        for (Written row : written) {
            EntryMilestones named = row.entry().milestones();
            if (named.milestone() != null) {
                ids.add(named.milestone());
            }
            named.changes().forEach(change -> ids.add(change.milestoneId()));
        }
        return ids.isEmpty() ? new HashMap<>() : milestones.names(ids);
    }

    private static List<HistoryMilestoneRepository.Row> rowsOf(Written row, Map<Owned, Set<String>> links,
            Map<String, String> names) {
        String project = row.entry().projectId();
        if (project == null) {
            return List.of();
        }
        EntryMilestones named = row.entry().milestones();
        Set<String> ids = new TreeSet<>();
        named.items().forEach(item -> ids.addAll(links.getOrDefault(new Owned(project, item), Set.of())));
        if (named.milestone() != null) {
            ids.add(named.milestone());
        }
        named.changes().stream().filter(change -> Objects.equals(change.projectId(), project))
                .forEach(change -> ids.add(change.milestoneId()));
        return ids.stream().map(id -> new HistoryMilestoneRepository.Row(row.historyId(), id, project,
                Objects.requireNonNull(names.get(id), id), row.at())).toList();
    }

    /** Turns the links and the names back to what they were before the operation of the entry. */
    private static void takeBack(HistoryWriter.Entry entry, Map<Owned, Set<String>> links, Map<String, String> names) {
        for (LinkChange change : entry.milestones().changes()) {
            // a record that no row asks for has no links here
            Set<String> linked = links.get(new Owned(change.projectId(), change.item()));
            if (linked != null && change.linked()) {
                linked.remove(change.milestoneId());
            } else if (linked != null) {
                linked.add(change.milestoneId());
            }
        }
        if (entry.entity() == HistoryEntity.MILESTONE) {
            String before = nameBefore(entry.changes());
            if (before != null) {
                names.put(entry.entityId(), before);
            }
        }
    }

    private static @Nullable String nameBefore(ChangeSet changes) {
        Change name = changes.entries().get("name");
        return name == null ? null : name.before();
    }
}
