// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Paging of a list that the services page by cursor. The page keeps the cursors of the pages before it in the
 * {@code back} parameter (a marker for the first page), so "previous" needs no offset and no total: the link goes back
 * to the cursor that started the previous page. The page that follows is the page of the next cursor of the
 * service, so paging stays stable when rows are inserted (the same rule as the keyset cursors of the tools).
 *
 * @param limit        rows per page
 * @param number       the number of this page, counted from 1
 * @param previousHref the link to the previous page, absent on the first page
 * @param nextHref     the link to the next page, absent on the last page
 */
public record Paging(int limit, int number, @Nullable String previousHref, @Nullable String nextHref) {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_TRAIL = 200;
    private static final String FIRST_PAGE = "-";
    private static final String CURSOR = "cursor";
    private static final String BACK = "back";
    private static final Names DEFAULT_NAMES = new Names(CURSOR, BACK);

    /** The page size choices of the page-size select. */
    public static final List<Integer> SIZES = List.of(25, 50, 100);

    public boolean hasPrevious() {
        return previousHref != null;
    }

    public boolean hasNext() {
        return nextHref != null;
    }

    /** The rows per page asked for, within 1 to {@value #MAX_LIMIT}; 50 when absent. */
    public static int limitOf(@Nullable Integer requested) {
        return requested == null ? DEFAULT_LIMIT : Math.clamp(requested, 1, MAX_LIMIT);
    }

    /**
     * @param path       the path of the list page
     * @param filters    the filters of the list, by parameter name; blank ones are left out of the links
     * @param limit      rows per page as asked for
     * @param cursor     the cursor that started this page, absent on the first page
     * @param back       the cursors of the pages before this one
     * @param nextCursor the cursor of the next page, absent on the last page
     */
    public static Paging of(String path, Map<String, @Nullable String> filters, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        return of(path, filters, CURSOR, BACK, limit, cursor, back, nextCursor);
    }

    /**
     * As {@link #of(String, Map, Integer, String, String, String)} for a page that pages more than one list: the cursor and the
     * cursors before it of this list are the parameters {@code cursorName} and {@code backName}, and {@code filters} carry
     * what the page keeps of the other lists.
     */
    public static Paging of(String path, Map<String, @Nullable String> filters, String cursorName, String backName,
            @Nullable Integer limit, @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        Names names = new Names(cursorName, backName);
        int size = limitOf(limit);
        List<String> rawTrail = StringUtils.hasText(back)
                ? List.of(StringUtils.commaDelimitedListToStringArray(back)) : List.of();
        List<String> trail = rawTrail.size() > MAX_TRAIL
                ? rawTrail.subList(rawTrail.size() - MAX_TRAIL, rawTrail.size()) : rawTrail;
        boolean first = !StringUtils.hasText(cursor);
        String previousHref = null;
        if (!first) {
            String last = trail.isEmpty() ? FIRST_PAGE : trail.getLast();
            List<String> before = trail.isEmpty() ? List.of() : trail.subList(0, trail.size() - 1);
            previousHref = href(path, filters, names, size, FIRST_PAGE.equals(last) ? null : last, before);
        }
        String nextHref = null;
        if (nextCursor != null) {
            List<String> after = new ArrayList<>(trail);
            after.add(first ? FIRST_PAGE : cursor);
            if (after.size() > MAX_TRAIL) {
                after = after.subList(after.size() - MAX_TRAIL, after.size());
            }
            nextHref = href(path, filters, names, size, nextCursor, after);
        }
        return new Paging(size, first ? 1 : trail.size() + 1, previousHref, nextHref);
    }

    /** The names of the parameters of the cursor of a page and of the cursors before it. */
    private record Names(String cursor, String back) {
    }

    private static String href(String path, Map<String, @Nullable String> filters, Names names, int limit,
            @Nullable String cursor, List<String> back) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>(filters);
        parameters.put("limit", Integer.toString(limit));
        parameters.put(names.cursor(), cursor);
        parameters.put(names.back(), back.isEmpty() ? null : String.join(",", back));
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(path);
        parameters.forEach((name, value) -> {
            if (StringUtils.hasText(value)) {
                uri.queryParam(name, value);
            }
        });
        // A literal plus in a zone such as Etc/GMT+4 must survive form-style query decoding.
        return uri.build().encode().toUriString().replace("+", "%2B");
    }

    /** Puts the paging of a list page ({@code paging}) and its own address ({@code listHref}) into {@code model}. */
    static void putLinks(Map<String, @Nullable Object> model, String path, Map<String, @Nullable String> filters,
            @Nullable Integer limit, @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        model.put("paging", of(path, filters, limit, cursor, back, nextCursor));
        model.put("listHref", currentHref(path, filters, limit, cursor, back));
    }

    /** The address of the page itself (its filters, size, cursor and the cursors before it), to come back to it. */
    static String currentHref(String path, Map<String, @Nullable String> filters, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back) {
        List<String> trail = StringUtils.hasText(back)
                ? List.of(StringUtils.commaDelimitedListToStringArray(back)) : List.of();
        return href(path, filters, DEFAULT_NAMES, limitOf(limit), StringUtils.hasText(cursor) ? cursor : null,
                trail.size() > MAX_TRAIL ? trail.subList(trail.size() - MAX_TRAIL, trail.size()) : trail);
    }

    static String firstHref(String path, Map<String, @Nullable String> filters, @Nullable Integer limit) {
        return href(path, filters, DEFAULT_NAMES, limitOf(limit), null, List.of());
    }
}
