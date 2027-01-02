// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.WebUtils;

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

    public static final int DEFAULT_LIMIT = 25;
    public static final int MAX_LIMIT = 100;
    public static final int MAX_TRAIL = 200;
    /**
     * The cookie in which a browser tells the rows of its lists ({@code rows.ts}): the number the person chose, or else, after
     * {@value #FITTING}, the number its window showed last. A number that is none of {@link #SIZES} is ignored.
     */
    public static final String ROWS_COOKIE = "LEDGER_ADMIN_ROWS";
    private static final String FITTING = "fit-";
    private static final String FIRST_PAGE = "-";
    private static final String CURSOR = "cursor";
    private static final String BACK = "back";
    private static final Names DEFAULT_NAMES = new Names(CURSOR, BACK);

    /**
     * The page size choices of the page-size select; the small ones fit a window without scrolling. The pages offer the same
     * to a list of their own ({@code ROW_SIZES}).
     */
    public static final List<Integer> SIZES = List.of(10, 15, 25, 50, 100);

    /**
     * The rows per page of a list page: those its address asks for, within 1 to {@value #MAX_LIMIT}; without them those of
     * the cookie of the browser, else {@value #DEFAULT_LIMIT}.
     */
    public static int limitOf(@Nullable Integer requested) {
        return limitOf(requested, DEFAULT_LIMIT);
    }

    /**
     * As {@link #limitOf(Integer)} for a list that has {@code otherwise} rows while the browser tells none. It takes a chosen
     * number as it is, but one that only fitted a window no higher than {@code otherwise}.
     */
    static int limitOf(@Nullable Integer requested, int otherwise) {
        return requested == null ? toldByBrowser(otherwise) : Math.clamp(requested, 1, MAX_LIMIT);
    }

    /** The rows per page of a request that is no list page, which reads no cookie. */
    public static int apiLimitOf(@Nullable Integer requested) {
        return requested == null ? DEFAULT_LIMIT : Math.clamp(requested, 1, MAX_LIMIT);
    }

    private static int toldByBrowser(int otherwise) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return otherwise;
        }
        Cookie cookie = WebUtils.getCookie(attributes.getRequest(), ROWS_COOKIE);
        String value = cookie == null ? null : cookie.getValue();
        if (value == null) {
            return otherwise;
        }
        boolean fitting = value.startsWith(FITTING);
        String number = fitting ? value.substring(FITTING.length()) : value;
        return SIZES.stream().filter(size -> Objects.equals(size.toString(), number)).findFirst()
                .map(size -> fitting ? Math.min(size, otherwise) : size).orElse(otherwise);
    }

    /**
     * @param path       the path of the list page
     * @param filters    the filters of the list, by parameter name; blank ones are left out of the links
     * @param limit      rows per page as asked for
     * @param cursor     the cursor that started this page, absent on the first page
     * @param back       the cursors of the pages before this one
     * @param nextCursor the cursor of the next page, absent on the last page
     */
    public static Paging of(String path, Map<String, ?> filters, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        return of(path, filters, CURSOR, BACK, limit, cursor, back, nextCursor);
    }

    /**
     * As {@link #of(String, Map, Integer, String, String, String)} for a page that pages more than one list: the cursor and the
     * cursors before it of this list are the parameters {@code cursorName} and {@code backName}, and {@code filters} carry
     * what the page keeps of the other lists.
     */
    public static Paging of(String path, Map<String, ?> filters, String cursorName, String backName,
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

    private static String href(String path, Map<String, ?> filters, Names names, int limit,
            @Nullable String cursor, List<String> back) {
        Map<String, @Nullable Object> parameters = new LinkedHashMap<>(filters);
        parameters.put("limit", Integer.toString(limit));
        parameters.put(names.cursor(), cursor);
        parameters.put(names.back(), back.isEmpty() ? null : String.join(",", back));
        return Links.address(path, parameters);
    }

    /** Puts the paging of a list page ({@code paging}) and its own address ({@code listHref}) into {@code model}. */
    static void putLinks(Map<String, @Nullable Object> model, String path, Map<String, ?> filters,
            @Nullable Integer limit, @Nullable String cursor, @Nullable String back, @Nullable String nextCursor) {
        model.put("paging", of(path, filters, limit, cursor, back, nextCursor));
        model.put("listHref", currentHref(path, filters, limit, cursor, back));
    }

    /** The address of the page itself (its filters, size, cursor and the cursors before it), to come back to it. */
    static String currentHref(String path, Map<String, ?> filters, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back) {
        List<String> trail = StringUtils.hasText(back)
                ? List.of(StringUtils.commaDelimitedListToStringArray(back)) : List.of();
        return href(path, filters, DEFAULT_NAMES, limitOf(limit), StringUtils.hasText(cursor) ? cursor : null,
                trail.size() > MAX_TRAIL ? trail.subList(trail.size() - MAX_TRAIL, trail.size()) : trail);
    }

    static String firstHref(String path, Map<String, ?> filters, @Nullable Integer limit) {
        return href(path, filters, DEFAULT_NAMES, limitOf(limit), null, List.of());
    }
}
