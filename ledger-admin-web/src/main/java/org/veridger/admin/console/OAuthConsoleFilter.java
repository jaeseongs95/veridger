// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthScreens.ConsoleQuery;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.FilterValues;

/**
 * What the OAuth console ({@code /oauth}) shows, as request parameters: {@code clients} and {@code connections}
 * ({@code all} lists every row, anything else only the live ones), the page of the clients ({@code cursor},
 * {@code back}), the page of the connections ({@code ccursor}, {@code cback}), the rows a page holds ({@code limit}),
 * the optional active tab ({@code tab}), server-side connection filters ({@code clientId}, {@code authorId},
 * {@code projectId}, {@code refreshed}), the audit keyset cursor ({@code auditAfter}), and what the audit records are narrowed
 * to: any of the actions ({@code auditAction}, once for each), the days back from now ({@code auditDays}) and a text of their subject or detail
 * ({@code auditText}).
 */
public record OAuthConsoleFilter(@Nullable String clients, @Nullable String cursor, @Nullable String back, @Nullable String connections, @Nullable String ccursor,
        @Nullable String cback, @Nullable Integer limit, @Nullable String tab, @Nullable String clientId, @Nullable String authorId, @Nullable String projectId, @Nullable String refreshed,
        @Nullable String auditAfter, @Nullable List<String> auditAction, @Nullable String auditDays, @Nullable String auditText) {

    /** A console page without a text to look for in the audit records. */
    public static OAuthConsoleFilter of(@Nullable String clients, @Nullable String cursor, @Nullable String back, @Nullable String connections,
            @Nullable String ccursor, @Nullable String cback, @Nullable Integer limit, @Nullable String tab, @Nullable String clientId,
            @Nullable String authorId, @Nullable String projectId, @Nullable String refreshed, @Nullable String auditAfter,
            @Nullable List<String> auditAction, @Nullable String auditDays) {
        return new OAuthConsoleFilter(clients, cursor, back, connections, ccursor, cback, limit, tab, clientId, authorId, projectId,
                refreshed, auditAfter, auditAction, auditDays, null);
    }

    /** The path of the console. */
    static final String PATH = "/oauth";

    /** Known section tabs on {@code /oauth}. */
    static final Set<String> VALID_TABS = Set.of("status", "clients", "connections", "keys", "settings", "ci", "audit");

    /** Both lists of live rows, on their first pages. */
    static final OAuthConsoleFilter NONE = OAuthConsoleFilter.of(null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null);

    private static final String ALL = "all";
    private static final String AUDIT_AFTER = "auditAfter";
    private static final String AUDIT_ACTION = "auditAction";
    private static final String AUDIT_DAYS = "auditDays";
    private static final String AUDIT_TEXT = "auditText";
    private static final Set<String> PARAMETERS = Set.of("clients", "cursor", "back", "connections", "ccursor", "cback",
            "limit", "tab", "clientId", "authorId", "projectId", "refreshed", AUDIT_AFTER, AUDIT_ACTION, AUDIT_DAYS, AUDIT_TEXT);

    /** The console page a form goes back to: the address it carried when it is a page of the console, else the first. */
    static OAuthConsoleFilter returnedTo(@Nullable String returnTo) {
        return ReturnTo.parse(returnTo, PATH, PARAMETERS).map(page -> new OAuthConsoleFilter(
                page.first("clients"), page.first("cursor"), page.first("back"), page.first("connections"),
                page.first("ccursor"), page.first("cback"), page.limit(), page.first("tab"), page.first("clientId"),
                page.first("authorId"), page.first("projectId"), page.first("refreshed"), page.first(AUDIT_AFTER),
                page.parameters().get(AUDIT_ACTION), page.first(AUDIT_DAYS), page.first(AUDIT_TEXT)))
                .orElse(NONE);
    }

    public boolean allClients() {
        return ALL.equals(clients);
    }

    public boolean allConnections() {
        return ALL.equals(connections);
    }

    /** Returns the normalized active tab name when valid, or {@code null} to render all sections together. */
    public @Nullable String normalizedTab() {
        if (!StringUtils.hasText(tab)) {
            return null;
        }
        String candidate = tab.strip();
        return VALID_TABS.contains(candidate) ? candidate : null;
    }

    /**
     * What the screen reads.
     *
     * @throws ValidationException when {@code auditAfter} is not a whole number from 1 (no audit row has another id), when
     *     {@code auditAction} holds a text that is no action of the audit tab, or when {@code auditDays} is not one of its periods
     */
    ConsoleQuery query() {
        return new ConsoleQuery(allClients(), blankless(cursor), allConnections(), blankless(ccursor),
                Paging.limitOf(limit), normalizedTab(), blankless(clientId), blankless(authorId), blankless(projectId),
                blankless(refreshed), auditAfterId(auditAfter), auditActionsOf(auditAction), auditDaysOf(auditDays),
                stripped(auditText));
    }

    /** The parameters the links of the page of the clients keep: the choices of both lists and the place of the connections. */
    Map<String, @Nullable Object> clientLinkParameters() {
        Map<String, @Nullable Object> parameters = choices();
        parameters.put("ccursor", ccursor);
        parameters.put("cback", cback);
        return parameters;
    }

    /** The parameters the links of the page of the connections keep: the choices of both lists and the place of the clients. */
    Map<String, @Nullable Object> connectionLinkParameters() {
        Map<String, @Nullable Object> parameters = choices();
        parameters.put("cursor", cursor);
        parameters.put("back", back);
        return parameters;
    }

    private Map<String, @Nullable Object> choices() {
        Map<String, @Nullable Object> parameters = new LinkedHashMap<>();
        parameters.put("clients", allClients() ? ALL : null);
        parameters.put("connections", allConnections() ? ALL : null);
        parameters.put("tab", normalizedTab());
        parameters.put("clientId", blankless(clientId));
        parameters.put("authorId", blankless(authorId));
        parameters.put("projectId", blankless(projectId));
        parameters.put("refreshed", blankless(refreshed));
        parameters.put(AUDIT_AFTER, blankless(auditAfter));
        parameters.put(AUDIT_ACTION, FilterValues.given(auditAction));
        parameters.put(AUDIT_DAYS, stripped(auditDays));
        parameters.put(AUDIT_TEXT, stripped(auditText));
        return parameters;
    }

    /** The address of this page of the console. */
    public String href() {
        return Paging.currentHref(PATH, clientLinkParameters(), limit, cursor, back);
    }

    /** Builds a console href switching to {@code targetTab} (or overview when {@code null}). */
    public String tabHref(@Nullable String targetTab) {
        Map<String, @Nullable Object> parameters = new LinkedHashMap<>();
        parameters.put("tab", targetTab);
        return Paging.currentHref(PATH, parameters, limit, null, null);
    }

    /** Builds a console href pointing to the next keyset page of the audit tab. */
    public @Nullable String auditNextHref(@Nullable Long nextAfterId) {
        if (nextAfterId == null) {
            return null;
        }
        Map<String, @Nullable Object> parameters = new LinkedHashMap<>();
        parameters.put("tab", "audit");
        parameters.put(AUDIT_ACTION, FilterValues.given(auditAction));
        parameters.put(AUDIT_DAYS, stripped(auditDays));
        parameters.put(AUDIT_TEXT, stripped(auditText));
        parameters.put(AUDIT_AFTER, Long.toString(nextAfterId));
        return Paging.currentHref(PATH, parameters, limit, null, null);
    }

    /** A choice as the links carry it: without the spaces around it, which the address may have. */
    private static @Nullable String stripped(@Nullable String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    private static @Nullable String blankless(@Nullable String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    /** The audit cursor: absent for the first page, else the id of the last row of the page before; never guessed. */
    private static @Nullable Long auditAfterId(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        long id;
        try {
            id = Long.parseLong(value.strip());
        } catch (NumberFormatException notANumber) {
            throw ValidationException.invalid(AUDIT_AFTER, ValidationReason.NOT_AN_INTEGER, notANumber);
        }
        if (id < 1) {
            throw ValidationException.invalid(AUDIT_AFTER, ValidationReason.OUT_OF_RANGE, "1",
                    Long.toString(Long.MAX_VALUE));
        }
        return id;
    }

    /** The actions the audit records are narrowed to (none: every one); only actions of the audit tab, never guessed. */
    private static List<OwnerAction> auditActionsOf(@Nullable List<String> values) {
        return FilterValues.parsed(values, OAuthConsoleFilter::auditActionOf);
    }

    private static OwnerAction auditActionOf(String name) {
        List<String> allowed = OAuthAdminService.OAUTH_AND_CI_AUDIT_ACTIONS.stream().map(OwnerAction::name).toList();
        return OAuthAdminService.OAUTH_AND_CI_AUDIT_ACTIONS.stream().filter(action -> Objects.equals(action.name(), name))
                .findFirst().orElseThrow(() -> ValidationException.invalid(AUDIT_ACTION, ValidationReason.UNKNOWN_VALUE, allowed, name));
    }

    /** The days back from now the audit records are narrowed to: one of the periods the tab offers. */
    private static @Nullable Integer auditDaysOf(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String days = value.strip();
        List<String> allowed = ConsoleQuery.AUDIT_DAYS.stream().map(String::valueOf).toList();
        if (!allowed.contains(days)) {
            throw ValidationException.invalid(AUDIT_DAYS, ValidationReason.UNKNOWN_VALUE, allowed, days);
        }
        return Integer.valueOf(days);
    }
}
