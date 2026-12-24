// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The one place that cuts the values of an {@code IN} list into chunks (at most {@value #CHUNK_SIZE} per statement), so that a
 * statement stays far below the 65,535 parameters that PostgreSQL takes and its text stays short. Every value is read once,
 * in the order it came in. A query run once per chunk is merged here too, so every repository cuts and merges the same
 * way.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class InLists {

    static final int CHUNK_SIZE = 500;
    /** The most IN-list parameters that one statement binds, however often it names the list. */
    static final int MAX_SQL_PARAMETERS = 2000;

    /** The distinct values in the order they came in, cut into lists of at most {@value #CHUNK_SIZE}. */
    static <T> List<List<T>> chunks(@Nullable Collection<T> values) {
        return chunks(values, 1);
    }

    /**
     * The distinct values in the order they came in, cut into lists sized so that binding the same collection
     * {@code occurrences} times in one SQL statement stays within both {@value #CHUNK_SIZE} items per {@code IN} clause
     * and {@value #MAX_SQL_PARAMETERS} total bound parameters.
     */
    static <T> List<List<T>> chunks(@Nullable Collection<T> values, int occurrences) {
        if (occurrences < 1) {
            throw new IllegalArgumentException("occurrences must be at least 1: " + occurrences);
        }
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        int limit = Math.clamp(MAX_SQL_PARAMETERS / occurrences, 1, CHUNK_SIZE);
        List<T> distinct = new ArrayList<>(new LinkedHashSet<>(values));
        List<List<T>> out = new ArrayList<>();
        for (int start = 0; start < distinct.size(); start += limit) {
            out.add(distinct.subList(start, Math.min(start + limit, distinct.size())));
        }
        return out;
    }

    /**
     * The rows of {@code query} run once per chunk of the distinct {@code values}, chunk after chunk. For a query whose
     * {@code IN} list has no limit of its own, such as a derived {@code findByIdIn} of Spring Data.
     */
    public static <I, R> List<R> read(Collection<I> values, Function<List<I>, List<R>> query) {
        List<R> out = new ArrayList<>();
        for (List<I> chunk : chunks(values)) {
            out.addAll(query.apply(chunk));
        }
        return out;
    }

    /**
     * The first {@code limit} rows, in {@code order}, of a query run once per chunk; each run gives its own first rows in
     * that order. One chunk is returned as its query gave it.
     */
    static <C, R> List<R> firstRows(List<C> chunks, Function<C, List<R>> query, Comparator<? super R> order, int limit) {
        if (chunks.size() == 1) {
            return query.apply(chunks.getFirst());
        }
        List<R> merged = new ArrayList<>();
        for (C chunk : chunks) {
            merged.addAll(query.apply(chunk));
        }
        merged.sort(order);
        return merged.size() > limit ? List.copyOf(merged.subList(0, limit)) : merged;
    }

    /**
     * As {@link #firstRows(List, Function, Comparator, int)}, for a query whose chunks can give the same row twice: the
     * first row of each {@code key} is kept.
     */
    static <C, R, K> List<R> firstRows(List<C> chunks, Function<C, List<R>> query, Function<R, K> key,
            Comparator<? super R> order, int limit) {
        if (chunks.size() == 1) {
            return query.apply(chunks.getFirst());
        }
        Map<K, R> merged = new LinkedHashMap<>();
        for (C chunk : chunks) {
            for (R row : query.apply(chunk)) {
                merged.putIfAbsent(key.apply(row), row);
            }
        }
        List<R> sorted = new ArrayList<>(merged.values());
        sorted.sort(order);
        return sorted.size() > limit ? List.copyOf(sorted.subList(0, limit)) : sorted;
    }

    /** The sum of a count run once per chunk. */
    static <C> long sum(List<C> chunks, ToLongFunction<C> count) {
        long total = 0L;
        for (C chunk : chunks) {
            total += count.applyAsLong(chunk);
        }
        return total;
    }
}
