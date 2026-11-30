// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.veridger.domain.value.IssueId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Follows the merges of issues level by level with plain IN-list selects; a seen set guarantees termination.
 */
@Repository
public class MergeChainRepository {

    private static final int IN_CHUNK_SIZE = 500;

    private final JdbcClient jdbc;

    public MergeChainRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Every issue merged into {@code root}, directly or transitively (chunked for portable IN-list limits). */
    public Set<IssueId> mergedInto(IssueId root) {
        return mergedIntoEach(List.of(root)).get(root);
    }

    /**
     * For each of the {@code roots}, every issue merged into it, directly or transitively, in the order of the levels
     * and within a level by id. One select reads one level of all the roots at once (chunked for portable IN-list limits),
     * so the number of statements follows the depth of the deepest chain and not the number of roots; a seen set of each
     * root guarantees termination.
     */
    public Map<IssueId, Set<IssueId>> mergedIntoEach(Collection<IssueId> roots) {
        Map<IssueId, Set<IssueId>> found = new LinkedHashMap<>();
        Map<IssueId, Set<IssueId>> seen = new HashMap<>();
        Map<IssueId, List<IssueId>> level = new LinkedHashMap<>();
        for (IssueId root : roots) {
            found.put(root, new LinkedHashSet<>());
            seen.put(root, new HashSet<>(List.of(root)));
            level.put(root, List.of(root));
        }
        while (!level.isEmpty()) {
            Set<IssueId> parents = new LinkedHashSet<>();
            level.values().forEach(parents::addAll);
            Map<IssueId, List<IssueId>> childrenOf = childrenOf(parents);
            Map<IssueId, List<IssueId>> next = new LinkedHashMap<>();
            for (Map.Entry<IssueId, List<IssueId>> atLevel : level.entrySet()) {
                IssueId root = atLevel.getKey();
                List<IssueId> fresh = new ArrayList<>();
                for (IssueId parent : atLevel.getValue()) {
                    for (IssueId child : childrenOf.getOrDefault(parent, List.of())) {
                        if (seen.get(root).add(child)) {
                            found.get(root).add(child);
                            fresh.add(child);
                        }
                    }
                }
                if (!fresh.isEmpty()) {
                    next.put(root, fresh);
                }
            }
            level = next;
        }
        return found;
    }

    /** The issues merged directly into each of the parents, in id order. */
    private Map<IssueId, List<IssueId>> childrenOf(Set<IssueId> parents) {
        Map<IssueId, List<IssueId>> out = new HashMap<>();
        List<String> parentIds = parents.stream().map(IssueId::value).toList();
        for (int i = 0; i < parentIds.size(); i += IN_CHUNK_SIZE) {
            List<String> chunk = parentIds.subList(i, Math.min(i + IN_CHUNK_SIZE, parentIds.size()));
            jdbc.sql("SELECT id, merged_into FROM issue WHERE merged_into IN (:parents) ORDER BY id")
                    .param("parents", chunk).query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                    .forEach(row -> out.computeIfAbsent(IssueId.of(row.getValue()), key -> new ArrayList<>())
                            .add(IssueId.of(row.getKey())));
        }
        return out;
    }
}
