// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.time.UtcTime;

/**
 * The items that the text of a specification or a task lost ({@code test_item_drop}), and those that a reviewer asked back when
 * they returned the work ({@code test_item_demand}). A row names the history row of the save or of the return, which tells who,
 * when and why. Like every repository it joins the transaction of its caller and opens none; the callers hold the row of the
 * specification or task.
 */
@Repository
@RequiredArgsConstructor
public class TestItemRepository {

    /** An item by the digest of its text, and its text. */
    public record Item(String key, String text) {
    }

    /** An item that the record lost or that a reviewer asked back, with the history row that did so and who, when and why. */
    public record Change(String key, String text, long historyId, String by, Instant at, String reason) {
    }

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    /** Records that the save of {@code historyId} lost the items, in place of an earlier loss of one of them. */
    public void drop(Owner owner, String project, List<Item> items, long historyId) {
        replace("test_item_drop", owner, project, items, historyId);
    }

    /** Asks the items back with the return of {@code historyId}, in place of an earlier return that named one of them. */
    public void demand(Owner owner, String project, List<Item> items, long historyId) {
        replace("test_item_demand", owner, project, items, historyId);
    }

    /** Forgets the losses of the items of these digests, which the record has again. */
    public void undrop(Owner owner, Collection<String> keys) {
        delete("test_item_drop", owner, keys);
    }

    /** Asks for the items of these digests no more. */
    public void undemand(Owner owner, Collection<String> keys) {
        delete("test_item_demand", owner, keys);
    }

    /** The items that the record lost, in the order of the saves that lost them. */
    public List<Change> dropsOf(Owner owner) {
        return changes("test_item_drop", owner);
    }

    /** The items that a reviewer asked back, in the order of the returns that named them. */
    public List<Change> demandsOf(Owner owner) {
        return changes("test_item_demand", owner);
    }

    /** How many items each of the records of {@code entity} lost, by id; a record that lost none is left out. */
    public Map<String, Integer> dropCounts(String entity, Collection<String> ids) {
        Map<String, Integer> out = new HashMap<>();
        InLists.read(List.copyOf(ids), chunk -> jdbc.sql("SELECT owner_id, COUNT(*) FROM test_item_drop WHERE owner_entity = :entity "
                + "AND owner_id IN (:ids) GROUP BY owner_id").param("entity", entity).param("ids", chunk)
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getInt(2))).list())
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /** Forgets every loss and request of the record, as when it leaves its project. */
    public void deleteAll(Owner owner) {
        for (String table : List.of("test_item_drop", "test_item_demand")) {
            jdbc.sql("DELETE FROM " + table + " WHERE owner_entity = :entity AND owner_id = :id")
                    .param("entity", owner.entity()).param("id", owner.id()).update();
        }
    }

    private void replace(String table, Owner owner, String project, List<Item> items, long historyId) {
        delete(table, owner, items.stream().map(Item::key).toList());
        batchJdbc.batchUpdate("INSERT INTO " + table + " (owner_entity, owner_id, item_key, project_id, item_text, history_id) "
                + "VALUES (?, ?, ?, ?, ?, ?)", items, BATCH, (ps, item) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, item.key());
                    ps.setString(4, project);
                    ps.setString(5, item.text());
                    ps.setLong(6, historyId);
                });
    }

    private void delete(String table, Owner owner, Collection<String> keys) {
        batchJdbc.batchUpdate("DELETE FROM " + table + " WHERE owner_entity = ? AND owner_id = ? AND item_key = ?", keys, BATCH,
                (ps, key) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, key);
                });
    }

    private List<Change> changes(String table, Owner owner) {
        return jdbc.sql("SELECT t.item_key, t.item_text, t.history_id, h.author_id, h.occurred_at, h.reason FROM " + table
                + " t JOIN history h ON h.id = t.history_id WHERE t.owner_entity = :entity AND t.owner_id = :id "
                + "ORDER BY t.history_id, t.item_key")
                .param("entity", owner.entity()).param("id", owner.id())
                .query((rs, _) -> new Change(rs.getString("item_key"), rs.getString("item_text"), rs.getLong("history_id"),
                        rs.getString("author_id"), UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"))).list();
    }
}
