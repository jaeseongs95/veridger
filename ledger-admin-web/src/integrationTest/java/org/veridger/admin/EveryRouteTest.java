// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminRoutes;
import org.veridger.admin.support.AdminRoutes.Route;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.FullAdminTest;

/**
 * What every route of the admin web has in common, asked of every route that the application has (the list is the one Spring
 * MVC serves from, so a route that is added is asked too): the sign-in, the form token, the authority of the session and of the
 * API token, and the security headers. What these do in detail has tests of its own ({@link LoginTest}, {@link CsrfTest},
 * {@link SecurityHeadersTest}), so the test of a feature does not ask for them again. The owner signs in with a passkey here; what
 * the API token may do where it is the sign-in is in {@link ApiWithTheAdminTokenTest}.
 */
@VeridgerKind("INT")
@FullAdminTest
class EveryRouteTest {

    /** The routes for everybody: the sign-in page and the page a client of OAuth sends the browser to. */
    private static final List<String> PUBLIC = List.of("GET /login", "GET /oauth/authorize");
    /** What the session of a one-time code reaches beside them: it registers a passkey and nothing else. */
    private static final List<String> OF_THE_ENROLMENT = List.of("GET /api/session", "GET /passkeys");

    private final MockMvc mvc;

    private final RequestMappingHandlerMapping mapping;

    private final EnrolmentCodes enrolmentCodes;

    EveryRouteTest(MockMvc mvc, @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping,
            EnrolmentCodes enrolmentCodes) {
        this.mvc = mvc;
        this.mapping = mapping;
        this.enrolmentCodes = enrolmentCodes;
    }

    private static MockHttpServletRequestBuilder ask(Route route, Browser browser) {
        String address = route.address("P-TC-INT-0001");
        return (route.writes() ? browser.form(address, Browser.Form.of(), null) : browser.get(address))
                .with(request -> {
                    request.setMethod(route.method().name());
                    return request;
                });
    }

    /** What a route answered. */
    private record Answer(Route route, MockHttpServletResponse response) {
    }

    private interface Ask {
        MockHttpServletRequestBuilder of(Route route) throws Exception;
    }

    private List<Route> routes() {
        return AdminRoutes.all(mapping);
    }

    private List<Answer> answers(List<Route> routes, Browser browser, Ask ask) throws Exception {
        List<Answer> answers = new ArrayList<>();
        for (Route route : routes) {
            answers.add(new Answer(route, browser.perform(ask.of(route)).andReturn().getResponse()));
        }
        return answers;
    }

    private static List<String> named(List<Answer> answers, Predicate<MockHttpServletResponse> which) {
        return answers.stream().filter(answer -> which.test(answer.response())).map(answer -> answer.route().toString()).toList();
    }

    private static boolean notRefused(MockHttpServletResponse response, int status, String code) {
        try {
            return response.getStatus() != status || !response.getContentAsString().contains("\"" + code + "\"");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10141")
    @Test
    @DisplayName("every route but the sign-in page and the entry of OAuth asks who is there: without a sign-in a browser that opens a "
            + "page is sent to the sign-in, and any other request, a form with its token included, is 401 UNAUTHORIZED")
    void everyRouteNeedsTheSignIn() throws Exception {
        Browser anonymous = new Browser(mvc);
        String token = anonymous.csrfOf("/login");
        List<Route> routes = routes();

        List<Answer> requests = answers(routes, anonymous, route -> ask(route, anonymous).header("X-CSRF-TOKEN", token)
                .accept(MediaType.APPLICATION_JSON));
        List<Answer> pages = answers(routes.stream().filter(route -> !route.writes() && !route.ofTheApi())
                .toList(), anonymous, route -> ask(route, anonymous));

        assertThat(named(requests, response -> notRefused(response, 401, "UNAUTHORIZED"))).isEqualTo(PUBLIC);
        assertThat(named(pages, response -> response.getStatus() != 302
                || !Objects.requireNonNull(response.getHeader(HttpHeaders.LOCATION)).endsWith("/login"))).isEqualTo(PUBLIC);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10142")
    @Test
    @DisplayName("every route that changes something asks for the token of its form: without it the signed-in owner is refused with 403 "
            + "CSRF_REJECTED")
    void everyWriteNeedsTheFormToken() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        List<Answer> writes = answers(routes().stream().filter(Route::writes).toList(), owner,
                route -> ask(route, owner).accept(MediaType.APPLICATION_JSON));

        assertThat(named(writes, response -> notRefused(response, 403, "CSRF_REJECTED"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10143")
    @Test
    @DisplayName("the session of a one-time code reaches the page of the passkeys and the name of its session, and no other route: each "
            + "of them is 403")
    void theEnrolmentSessionReachesOnlyItsPages() throws Exception {
        Browser enrolling = new Browser(mvc);
        enrolling.signInWithCode(enrolmentCodes.issue());
        String token = enrolling.csrfOf("/passkeys");

        List<Answer> answers = answers(routes(), enrolling, route -> ask(route, enrolling).header("X-CSRF-TOKEN", token)
                .accept(MediaType.APPLICATION_JSON));

        assertThat(named(answers, response -> response.getStatus() != 403)).containsExactlyInAnyOrderElementsOf(
                Stream.concat(PUBLIC.stream(), OF_THE_ENROLMENT.stream()).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10144")
    @Test
    @DisplayName("the admin token of an API client reads the routes below /api and no other: each of them is 403, a write included")
    void theApiTokenReadsTheApiOnly() throws Exception {
        List<Answer> answers = answers(routes(), new Browser(mvc), route -> ask(route, new Browser(mvc))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN).accept(MediaType.APPLICATION_JSON));

        assertThat(named(answers, response -> response.getStatus() != 403))
                .allMatch(route -> route.startsWith("GET /api/") || PUBLIC.contains(route))
                .contains("GET /api/session", "GET /api/overview");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10230")
    @Test
    @DisplayName("where the owner signs in with a passkey, the admin token writes nothing below /api, also when the request carries the "
            + "session of the owner beside it: each write is 403 FORBIDDEN")
    void theApiTokenBorrowsNothingFromTheSession() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        List<Answer> writes = answers(routes().stream().filter(route -> route.ofTheApi() && route.writes()).toList(), owner,
                route -> ask(route, owner).header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN)
                        .accept(MediaType.APPLICATION_JSON));

        assertThat(named(writes, response -> notRefused(response, 403, "FORBIDDEN"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10682")
    @Test
    @DisplayName("every screen that takes a project answers one that is not in the list with the not-found page; a page that "
            + "takes none, such as those of the authorization of OAuth, ignores the parameter")
    void anUnknownProjectIsNotFoundOnEveryScreenThatTakesOne() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        List<Route> screens = routes().stream().filter(route -> !route.writes() && !route.ofTheApi()).toList();

        List<String> without = named(answers(screens, owner, route -> owner.get(route.address("P-TC-INT-0001"))),
                response -> response.getStatus() == 404);
        List<String> with = named(answers(screens, owner,
                route -> owner.get(route.address("P-TC-INT-0001") + "?project=no-such-project")),
                response -> response.getStatus() == 404);

        assertThat(with.stream().filter(route -> !without.contains(route))).containsExactlyInAnyOrder("GET /", "GET /adrs",
                "GET /coverage", "GET /deliverables", "GET /history", "GET /issues", "GET /milestones",
                "GET /milestones/workspace", "GET /purposes", "GET /reviews", "GET /specs", "GET /tasks", "GET /tests",
                "GET /tests/new", "GET /verifications");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10145")
    @Test
    @DisplayName("the answer of every page to the owner, the way on from the sign-in page included, carries the content security policy "
            + "and the other security headers, and is not kept by a cache")
    void everyAnswerCarriesTheHeaders() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        List<Answer> pages = answers(routes().stream().filter(route -> !route.writes()).toList(), owner, route -> ask(route, owner));

        SecurityHeadersTest.SECURITY_HEADERS.forEach((name, value) ->
                assertThat(named(pages, response -> !value.equals(response.getHeader(name)))).as(name).isEmpty());
        assertThat(named(pages, response -> !String.valueOf(response.getHeader(HttpHeaders.CACHE_CONTROL))
                .contains("no-store"))).as(HttpHeaders.CACHE_CONTROL).isEmpty();
    }
}
