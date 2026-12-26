// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The chunked reads of {@link InLists} and the project scope of {@link ProjectScope}. */
@VeridgerKind("UNIT")
class InListsTest {

    private static List<String> ids(int count) {
        return IntStream.range(0, count).mapToObj(i -> String.format("id-%04d", i)).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7567")
    @Test
    @DisplayName("read: one query per chunk of at most CHUNK_SIZE distinct values, every row once, in the order of the chunks; "
            + "no values, no query")
    void readQueriesOncePerChunk() {
        List<String> values = new ArrayList<>(ids(InLists.CHUNK_SIZE * 2 + 1));
        values.add("id-0000");
        List<Integer> sizes = new ArrayList<>();

        List<String> rows = InLists.read(values, chunk -> {
            sizes.add(chunk.size());
            return chunk.stream().map(id -> "row-" + id).toList();
        });

        assertThat(sizes).containsExactly(InLists.CHUNK_SIZE, InLists.CHUNK_SIZE, 1);
        assertThat(rows).hasSize(InLists.CHUNK_SIZE * 2 + 1).startsWith("row-id-0000").endsWith("row-id-1000");
        assertThat(InLists.read(List.<String>of(), _ -> List.of("never"))).isEmpty();
        assertThat(InLists.chunks(null)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7568")
    @Test
    @DisplayName("firstRows: one chunk is returned as its query gave it; several are merged, sorted and cut to the limit")
    void firstRowsMergesSortsAndCuts() {
        List<List<Integer>> one = List.of(List.of(3, 1, 2));
        assertThat(InLists.firstRows(one, chunk -> chunk, Comparator.naturalOrder(), 2)).containsExactly(3, 1, 2);

        List<List<Integer>> three = List.of(List.of(9, 4), List.of(7, 1), List.of(8, 2));
        assertThat(InLists.firstRows(three, chunk -> chunk, Comparator.naturalOrder(), 4)).containsExactly(1, 2, 4, 7);
        assertThat(InLists.firstRows(three, chunk -> chunk, Comparator.reverseOrder(), 10))
                .containsExactly(9, 8, 7, 4, 2, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7569")
    @Test
    @DisplayName("firstRows with a key keeps the first row of each key across chunks before sorting and cutting")
    void firstRowsWithAKeyDropsRepeats() {
        record Row(String key, int rank) {
        }
        List<List<Row>> chunks = List.of(List.of(new Row("a", 2), new Row("b", 5)),
                List.of(new Row("a", 9), new Row("c", 1)));

        assertThat(InLists.firstRows(chunks, chunk -> chunk, Row::key, Comparator.comparingInt(Row::rank), 10))
                .containsExactly(new Row("c", 1), new Row("a", 2), new Row("b", 5));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7570")
    @Test
    @DisplayName("sum adds the count of every chunk")
    void sumAddsEveryChunk() {
        assertThat(InLists.sum(List.of(List.of(1, 2), List.of(3)), chunk -> chunk.size() * 10L)).isEqualTo(30L);
        assertThat(InLists.sum(List.<List<Integer>>of(), _ -> 1L)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7571")
    @Test
    @DisplayName("ProjectScope: no allow-list lets everything through; an empty one, or a chosen project outside it, lets nothing")
    void scopeExcludesAll() {
        assertThat(ProjectScope.excludesAll(null, null)).isFalse();
        assertThat(ProjectScope.excludesAll("p1", null)).isFalse();
        assertThat(ProjectScope.excludesAll(null, Set.<String>of())).isTrue();
        assertThat(ProjectScope.excludesAll("p1", Set.of("p2"))).isTrue();
        assertThat(ProjectScope.excludesAll("p1", Set.of("p1", "p2"))).isFalse();
        assertThat(ProjectScope.excludesAll(null, Set.of("p1"))).isFalse();
    }

    /** A chosen project and an allow-list, either of which may be missing, and whether the query spans the list. */
    private record Spanning(@Nullable String project, @Nullable Set<String> allowed, boolean spans) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7572")
    @Test
    @DisplayName("ProjectScope: only a query with no chosen project and an allow-list spans the list chunk by chunk")
    void scopeSpansAllowed() {
        assertThat(List.of(new Spanning(null, Set.of("p1"), true), new Spanning("p1", Set.of("p1"), false),
                new Spanning(null, null, false)))
                .allSatisfy(query -> assertThat(ProjectScope.spansAllowed(query.project(), query.allowed()))
                        .isEqualTo(query.spans()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7573")
    @Test
    @DisplayName("ProjectScope.chunks: the ids of the allow-list in sorted order, cut for the number of times one statement "
            + "binds them, which is at least one; no id is lost")
    void scopeChunksAreSortedAndSized() {
        Set<String> allowed = Set.copyOf(ids(1200));

        List<List<String>> once = ProjectScope.chunks(allowed, id -> id, 1);
        List<List<String>> fiveTimes = ProjectScope.chunks(allowed, id -> id, 5);

        assertThat(once).hasSize(3);
        assertThat(once.stream().flatMap(List::stream)).containsExactlyElementsOf(ids(1200));
        assertThat(fiveTimes).hasSize(3).allSatisfy(chunk -> assertThat(chunk.size() * 5)
                .isLessThanOrEqualTo(InLists.MAX_SQL_PARAMETERS));
        assertThat(fiveTimes.stream().flatMap(List::stream)).containsExactlyElementsOf(ids(1200));
        assertThatThrownBy(() -> ProjectScope.chunks(allowed, id -> id, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
