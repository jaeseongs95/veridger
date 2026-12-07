// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.util.StringUtils;
import org.veridger.application.oauth.OAuthScreens.ConsoleQuery;

/**
 * What the OAuth console ({@code /oauth}) shows, as request parameters: {@code clients} and {@code connections}
 * ({@code all} lists every row, anything else only the live ones), the page of the clients ({@code cursor}, {@code back}),
 * the page of the connections ({@code ccursor}, {@code cback}) and the rows a page holds ({@code limit}).
 */
public record OAuthConsoleFilter(String clients, String cursor, String back, String connections, String ccursor,
        String cback, Integer limit) {

    /** The path of the console. */
    static final String PATH = "/oauth";

    /** Both lists of live rows, on their first pages. */
    static final OAuthConsoleFilter NONE = new OAuthConsoleFilter(null, null, null, null, null, null, null);

    private static final String ALL = "all";
    private static final Set<String> PARAMETERS = Set.of("clients", "cursor", "back", "connections", "ccursor", "cback",
            "limit");

    /** The console page a form goes back to: the address it carried when it is a page of the console, else the first. */
    static OAuthConsoleFilter returnedTo(String returnTo) {
        return ReturnTo.parameters(returnTo, PATH, PARAMETERS).map(parameters -> new OAuthConsoleFilter(
                ReturnTo.first(parameters, "clients"), ReturnTo.first(parameters, "cursor"),
                ReturnTo.first(parameters, "back"), ReturnTo.first(parameters, "connections"),
                ReturnTo.first(parameters, "ccursor"), ReturnTo.first(parameters, "cback"),
                ReturnTo.number(parameters, "limit"))).orElse(NONE);
    }

    public boolean allClients() {
        return ALL.equals(clients);
    }

    public boolean allConnections() {
        return ALL.equals(connections);
    }

    /** What the screen reads. */
    ConsoleQuery query() {
        return new ConsoleQuery(allClients(), blankless(cursor), allConnections(), blankless(ccursor),
                Paging.limitOf(limit));
    }

    /** The parameters the links of the page of the clients keep: the choices of both lists and the place of the connections. */
    Map<String, String> clientLinkParameters() {
        Map<String, String> parameters = choices();
        parameters.put("ccursor", ccursor);
        parameters.put("cback", cback);
        return parameters;
    }

    /** The parameters the links of the page of the connections keep: the choices of both lists and the place of the clients. */
    Map<String, String> connectionLinkParameters() {
        Map<String, String> parameters = choices();
        parameters.put("cursor", cursor);
        parameters.put("back", back);
        return parameters;
    }

    private Map<String, String> choices() {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("clients", allClients() ? ALL : null);
        parameters.put("connections", allConnections() ? ALL : null);
        return parameters;
    }

    /** The address of this page of the console. */
    public String href() {
        return Paging.currentHref(PATH, clientLinkParameters(), limit, cursor, back);
    }

    private static String blankless(String value) {
        return StringUtils.hasText(value) ? value : null;
    }
}
