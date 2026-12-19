// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.veridger.application.admin.GrantScreens;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;

/**
 * The narrowing, the order, the page and the selected session of the grants list, as request parameters: {@code q} (text of
 * the session ID or of the alias), {@code host}, {@code project} (a project ID; the text of a project name, as links of earlier
 * editions carry, still narrows by name), {@code scope} (permission tokens, any of them), {@code status} ({@code granted},
 * {@code none} or {@code expiring}; anything else is any), {@code sort} ({@code recent} or {@code expiry}; anything else is the
 * alias order), {@code limit}, {@code cursor} and {@code back} (the page, see {@link Paging}) and {@code session} (the author of
 * the selected session). Blank values are absent.
 */
public record GrantsFilter(@Nullable String q, @Nullable String host, @Nullable String project, @Nullable List<String> scope, @Nullable String status, @Nullable String sort,
        @Nullable Integer limit, @Nullable String cursor, @Nullable String back, @Nullable String session) {

    /** The path of the list. */
    static final String PATH = "/grants";

    /** The list without a narrowing, on its first page. */
    static final GrantsFilter NONE = new GrantsFilter(null, null, null, null, null, null, null, null, null, null);

    /** The parameters the list knows; a return address with another one is not a page of the list. */
    private static final Set<String> PARAMETERS = Set.of("q", "host", "project", "scope", "status", "sort", "limit",
            "cursor", "back", "session");

    /**
     * The page of the list a form goes back to: the address the form carried when it is a page of the list
     * ({@link ReturnTo#parameters}), else the list without a narrowing.
     */
    static GrantsFilter returnedTo(@Nullable String returnTo) {
        return ReturnTo.parameters(returnTo, PATH, PARAMETERS).map(parameters -> new GrantsFilter(
                ReturnTo.first(parameters, "q"), ReturnTo.first(parameters, "host"), ReturnTo.first(parameters, "project"),
                parameters.get("scope"), ReturnTo.first(parameters, "status"), ReturnTo.first(parameters, "sort"),
                ReturnTo.limit(parameters), ReturnTo.first(parameters, "cursor"),
                ReturnTo.first(parameters, "back"), ReturnTo.first(parameters, "session"))).orElse(NONE);
    }

    /** The permission tokens asked for, whether they came as repeated parameters or as one comma-separated value. */
    public List<String> scopeTokens() {
        return scope == null ? List.of() : scope.stream().flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }

    /** The status asked for; any when none or an unknown one is asked for. */
    public SessionListStatus statusValue() {
        return enumOf(SessionListStatus.class, status, SessionListStatus.ANY);
    }

    /** The order asked for; the alias order when none or an unknown one is asked for. */
    public SessionListSort sortValue() {
        return enumOf(SessionListSort.class, sort, SessionListSort.ALIAS);
    }

    /** The selected session, or null. */
    public @Nullable String selected() {
        return StringUtils.hasText(session) ? session : null;
    }

    /** The narrowing, the order, the page and the selection as the screen asks for them. */
    GrantScreens.Narrowing narrowing() {
        return new GrantScreens.Narrowing(blankless(q), blankless(host), blankless(project), scopeTokens(), statusValue(),
                sortValue(), Paging.limitOf(limit), blankless(cursor), selected());
    }

    /** How many narrowings are set (search, host, project, permissions, status): the count on the folded filters. */
    public int narrowingCount() {
        int count = 0;
        for (String value : Arrays.asList(q, host, project)) {
            count += StringUtils.hasText(value) ? 1 : 0;
        }
        count += scopeTokens().isEmpty() ? 0 : 1;
        count += statusValue() == SessionListStatus.ANY ? 0 : 1;
        return count;
    }

    /** The narrowing and the order as the parameters of the links to the other pages, with the selected session. */
    Map<String, @Nullable String> parameters() {
        Map<String, @Nullable String> parameters = listParameters();
        parameters.put("session", selected());
        return parameters;
    }

    /** The narrowing and the order without the page and the selection. */
    private Map<String, @Nullable String> listParameters() {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("q", q);
        parameters.put("host", host);
        parameters.put("project", project);
        parameters.put("scope", String.join(",", scopeTokens()));
        parameters.put("status", statusValue() == SessionListStatus.ANY ? null : lower(statusValue()));
        parameters.put("sort", sortValue() == SessionListSort.ALIAS ? null : lower(sortValue()));
        return parameters;
    }

    /** The same page of the list with {@code author} selected (none when null). */
    public GrantsFilter selecting(@Nullable String author) {
        return new GrantsFilter(q, host, project, scope, status, sort, limit, cursor, back, author);
    }

    /**
     * The first page of the whole list in the same order with only this status ({@link SessionListStatus#ANY}:
     * any), without another narrowing and without a selection: where a count of the summary of the whole list leads.
     */
    public GrantsFilter allWithStatus(SessionListStatus wanted) {
        String token = wanted == SessionListStatus.ANY ? null : lower(wanted);
        return new GrantsFilter(null, null, null, null, token, sort, limit, null, null, null);
    }

    /** The address of this page of the list, with its selection. */
    public String href() {
        return Paging.currentHref(PATH, parameters(), limit, cursor, back);
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static @Nullable String blankless(@Nullable String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, @Nullable String value, E fallback) {
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        for (E candidate : type.getEnumConstants()) {
            if (candidate.name().equalsIgnoreCase(value.strip())) {
                return candidate;
            }
        }
        return fallback;
    }
}
