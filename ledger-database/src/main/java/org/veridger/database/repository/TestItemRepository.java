// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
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

    /** One of the two tables of items; every statement is a constant text that names its table. */
    private enum Table {
        DROPS,
        DEMANDS;

        String insert() {
            return switch (this) {
                case DROPS -> "INSERT INTO test_item_drop (owner_entity, owner_id, item_key, project_id, item_text, history_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?)";
                case DEMANDS -> "INSERT INTO test_item_demand (owner_entity, owner_id, item_key, project_id, item_text, "
                        + "history_id) VALUES (?, ?, ?, ?, ?, ?)";
            };
        }

        String delete() {
            return switch (this) {
                case DROPS -> "DELETE FROM test_item_drop WHERE owner_entity = ? AND owner_id = ? AND item_key = ?";
                case DEMANDS -> "DELETE FROM test_item_demand WHERE owner_entity = ? AND owner_id = ? AND item_key = ?";
            };
        }

        String deleteAll() {
            return switch (this) {
                case DROPS -> "DELETE FROM test_item_drop WHERE owner_entity = :entity AND owner_id = :id";
                case DEMANDS -> "DELETE FROM test_item_demand WHERE owner_entity = :entity AND owner_id = :id";
            };
        }

        String select() {
            return switch (this) {
                case DROPS -> "SELECT t.item_key, t.item_text, t.history_id, h.author_id, h.occurred_at, h.reason "
                        + "FROM test_item_drop t JOIN history h ON h.id = t.history_id "
                        + "WHERE t.owner_entity = :entity AND t.owner_id = :id ORDER BY t.history_id, t.item_key";
                case DEMANDS -> "SELECT t.item_key, t.item_text, t.history_id, h.author_id, h.occurred_at, h.reason "
                        + "FROM test_item_demand t JOIN history h ON h.id = t.history_id "
                        + "WHERE t.owner_entity = :entity AND t.owner_id = :id ORDER BY t.history_id, t.item_key";
            };
        }
    }

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    /** Records that the save of {@code historyId} lost the items, in place of an earlier loss of one of them. */
    public void drop(Owner owner, String project, List<Item> items, long historyId) {
        replace(Table.DROPS, owner, project, items, historyId);
    }

    /** Asks the items back with the return of {@code historyId}, in place of an earlier return that named one of them. */
    public void demand(Owner owner, String project, List<Item> items, long historyId) {
        replace(Table.DEMANDS, owner, project, items, historyId);
    }

    /** Forgets the losses of the items of these digests, which the record has again. */
    public void undrop(Owner owner, Collection<String> keys) {
        delete(Table.DROPS, owner, keys);
    }

    /** Asks for the items of these digests no more. */
    public void undemand(Owner owner, Collection<String> keys) {
        delete(Table.DEMANDS, owner, keys);
    }

    /** The items that the record lost, in the order of the saves that lost them. */
    public List<Change> dropsOf(Owner owner) {
        return changes(Table.DROPS, owner);
    }

    /** The items that a reviewer asked back, in the order of the returns that named them. */
    public List<Change> demandsOf(Owner owner) {
        return changes(Table.DEMANDS, owner);
    }

    /** The texts of the items that each of the records of {@code entity} lost, by id; a record that lost none is left out. */
    public Map<String, List<String>> dropTexts(String entity, Collection<String> ids) {
        Map<String, List<String>> out = new HashMap<>();
        InLists.read(List.copyOf(ids), chunk -> jdbc.sql("SELECT owner_id, item_text FROM test_item_drop "
                + "WHERE owner_entity = :entity AND owner_id IN (:ids) ORDER BY owner_id, history_id, item_key")
                .param("entity", entity).param("ids", chunk)
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getString(2))).list())
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new ArrayList<>()).add(e.getValue()));
        return out;
    }

    /** Forgets every loss and request of the record, as when it leaves its project. */
    public void deleteAll(Owner owner) {
        for (Table table : Table.values()) {
            jdbc.sql(table.deleteAll()).param("entity", owner.entity()).param("id", owner.id()).update();
        }
    }

    private void replace(Table table, Owner owner, String project, List<Item> items, long historyId) {
        delete(table, owner, items.stream().map(Item::key).toList());
        batchJdbc.batchUpdate(table.insert(), items, BATCH, (ps, item) -> {
            ps.setString(1, owner.entity());
            ps.setString(2, owner.id());
            ps.setString(3, item.key());
            ps.setString(4, project);
            ps.setString(5, item.text());
            ps.setLong(6, historyId);
        });
    }

    private void delete(Table table, Owner owner, Collection<String> keys) {
        batchJdbc.batchUpdate(table.delete(), keys, BATCH, (ps, key) -> {
            ps.setString(1, owner.entity());
            ps.setString(2, owner.id());
            ps.setString(3, key);
        });
    }

    private List<Change> changes(Table table, Owner owner) {
        return jdbc.sql(table.select()).param("entity", owner.entity()).param("id", owner.id())
                .query((rs, _) -> new Change(rs.getString("item_key"), rs.getString("item_text"), rs.getLong("history_id"),
                        rs.getString("author_id"), UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"))).list();
    }
}
