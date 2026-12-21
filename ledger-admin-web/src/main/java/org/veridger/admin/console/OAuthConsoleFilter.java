// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.veridger.application.oauth.OAuthScreens.ConsoleQuery;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * What the OAuth console ({@code /oauth}) shows, as request parameters: {@code clients} and {@code connections}
 * ({@code all} lists every row, anything else only the live ones), the page of the clients ({@code cursor},
 * {@code back}), the page of the connections ({@code ccursor}, {@code cback}), the rows a page holds ({@code limit}),
 * the optional active tab ({@code tab}), server-side connection filters ({@code clientId}, {@code authorId},
 * {@code projectId}, {@code refreshed}), and the audit keyset cursor ({@code auditAfter}).
 */
public record OAuthConsoleFilter(@Nullable String clients, @Nullable String cursor, @Nullable String back, @Nullable String connections, @Nullable String ccursor,
        @Nullable String cback, @Nullable Integer limit, @Nullable String tab, @Nullable String clientId, @Nullable String authorId, @Nullable String projectId, @Nullable String refreshed,
        @Nullable String auditAfter) {

    /** The path of the console. */
    static final String PATH = "/oauth";

    /** Known section tabs on {@code /oauth}. */
    static final Set<String> VALID_TABS = Set.of("status", "clients", "connections", "keys", "settings", "ci", "audit");

    /** Both lists of live rows, on their first pages. */
    static final OAuthConsoleFilter NONE = new OAuthConsoleFilter(null, null, null, null, null, null, null, null, null,
            null, null, null, null);

    private static final String ALL = "all";
    private static final String AUDIT_AFTER = "auditAfter";
    private static final Set<String> PARAMETERS = Set.of("clients", "cursor", "back", "connections", "ccursor", "cback",
            "limit", "tab", "clientId", "authorId", "projectId", "refreshed", "auditAfter");

    /** The console page a form goes back to: the address it carried when it is a page of the console, else the first. */
    static OAuthConsoleFilter returnedTo(@Nullable String returnTo) {
        return ReturnTo.parameters(returnTo, PATH, PARAMETERS).map(parameters -> new OAuthConsoleFilter(
                ReturnTo.first(parameters, "clients"), ReturnTo.first(parameters, "cursor"),
                ReturnTo.first(parameters, "back"), ReturnTo.first(parameters, "connections"),
                ReturnTo.first(parameters, "ccursor"), ReturnTo.first(parameters, "cback"),
                ReturnTo.limit(parameters), ReturnTo.first(parameters, "tab"),
                ReturnTo.first(parameters, "clientId"), ReturnTo.first(parameters, "authorId"),
                ReturnTo.first(parameters, "projectId"), ReturnTo.first(parameters, "refreshed"),
                ReturnTo.first(parameters, "auditAfter"))).orElse(NONE);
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
     * @throws ValidationException when {@code auditAfter} is not a whole number from 1 (no audit row has another id)
     */
    ConsoleQuery query() {
        return new ConsoleQuery(allClients(), blankless(cursor), allConnections(), blankless(ccursor),
                Paging.limitOf(limit), normalizedTab(), blankless(clientId), blankless(authorId), blankless(projectId),
                blankless(refreshed), auditAfterId(auditAfter));
    }

    /** The parameters the links of the page of the clients keep: the choices of both lists and the place of the connections. */
    Map<String, @Nullable String> clientLinkParameters() {
        Map<String, @Nullable String> parameters = choices();
        parameters.put("ccursor", ccursor);
        parameters.put("cback", cback);
        return parameters;
    }

    /** The parameters the links of the page of the connections keep: the choices of both lists and the place of the clients. */
    Map<String, @Nullable String> connectionLinkParameters() {
        Map<String, @Nullable String> parameters = choices();
        parameters.put("cursor", cursor);
        parameters.put("back", back);
        return parameters;
    }

    private Map<String, @Nullable String> choices() {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("clients", allClients() ? ALL : null);
        parameters.put("connections", allConnections() ? ALL : null);
        parameters.put("tab", normalizedTab());
        parameters.put("clientId", blankless(clientId));
        parameters.put("authorId", blankless(authorId));
        parameters.put("projectId", blankless(projectId));
        parameters.put("refreshed", blankless(refreshed));
        parameters.put("auditAfter", blankless(auditAfter));
        return parameters;
    }

    /** The address of this page of the console. */
    public String href() {
        return Paging.currentHref(PATH, clientLinkParameters(), limit, cursor, back);
    }

    /** Builds a console href switching to {@code targetTab} (or overview when {@code null}). */
    public String tabHref(@Nullable String targetTab) {
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("tab", targetTab);
        return Paging.currentHref(PATH, parameters, limit, null, null);
    }

    /** Builds a console href pointing to the next keyset page of the audit tab. */
    public @Nullable String auditNextHref(@Nullable Long nextAfterId) {
        if (nextAfterId == null) {
            return null;
        }
        Map<String, @Nullable String> parameters = new LinkedHashMap<>();
        parameters.put("tab", "audit");
        parameters.put("auditAfter", Long.toString(nextAfterId));
        return Paging.currentHref(PATH, parameters, limit, null, null);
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
}
