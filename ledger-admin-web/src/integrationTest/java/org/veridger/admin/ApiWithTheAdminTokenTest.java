// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.admin.support.AdminRoutes;
import org.veridger.admin.support.AdminRoutes.Route;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.model.CiToken;

/**
 * The administration API where the owner signs in with the admin token ({@code ledger.admin.sign-in=token}): the same token as
 * {@code Authorization: Bearer} writes below {@code /api}. What every route has in common is asked of every route that the
 * application has ({@link AdminRoutes}), so the test of a feature does not ask for it again. The security chain is asked alone,
 * without the handlers behind it: a request that is let through changes nothing here. The passkey sign-in, where the token only
 * reads, is in {@link EveryRouteTest}.
 */
@VeridgerKind("INT")
@AdminServerTest
class ApiWithTheAdminTokenTest {

    /** The routes for everybody, as in {@link EveryRouteTest}. */
    private static final List<String> PUBLIC = List.of("GET /login", "GET /oauth/authorize");

    private final MockMvc mvc;

    private final WebApplicationContext context;

    private final Filter security;

    private final RequestMappingHandlerMapping mapping;

    private final StepUpReauthResolver stepUps;

    private final LedgerAdminProperties settings;

    ApiWithTheAdminTokenTest(MockMvc mvc, WebApplicationContext context,
            @Qualifier("springSecurityFilterChain") Filter security,
            @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping,
            StepUpReauthResolver stepUps, LedgerAdminProperties settings) {
        this.mvc = mvc;
        this.context = context;
        this.security = security;
        this.mapping = mapping;
        this.stepUps = stepUps;
        this.settings = settings;
    }

    /** Sends a request through the security chain; {@code handler} gets it when the chain lets it through. */
    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, Consumer<HttpServletRequest> handler)
            throws Exception {
        ServletContext servlet = Objects.requireNonNull(context.getServletContext());
        MockHttpServletResponse response = new MockHttpServletResponse();
        security.doFilter(request.buildRequest(servlet), response,
                (passed, _) -> handler.accept((HttpServletRequest) passed));
        return response;
    }

    private static MockHttpServletRequestBuilder bearer(Route route, String token) {
        return bearer(route.method(), route.address("1"), token);
    }

    private static MockHttpServletRequestBuilder bearer(HttpMethod method, String address, String token) {
        return request(method, address).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .accept(MediaType.APPLICATION_JSON);
    }

    /** The routes below {@code /api} that did not refuse the token with 401 and this code. */
    private List<String> notRefused(String token, AdminCode code) throws Exception {
        List<String> open = new ArrayList<>();
        for (Route route : AdminRoutes.all(mapping)) {
            if (route.ofTheApi()) {
                MockHttpServletResponse response = send(bearer(route, token), _ -> open.add(route.toString()));
                if (response.getStatus() != 401 || !response.getContentAsString().contains("\"" + code.token() + "\"")) {
                    open.add(route + " answered " + response.getStatus());
                }
            }
        }
        return open;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10224")
    @Test
    @DisplayName("where the owner signs in with the admin token, the token as a bearer reads and writes every route below /api without a form token, and reaches no page of the console")
    void theTokenReachesTheWholeApiAndNothingElse() throws Exception {
        List<Route> routes = AdminRoutes.all(mapping);
        List<String> passed = new ArrayList<>();

        for (Route route : routes) {
            send(bearer(route, AdminTestSettings.TOKEN), _ -> passed.add(route.toString()));
        }

        assertThat(passed).containsExactlyElementsOf(routes.stream()
                .filter(route -> route.ofTheApi() || PUBLIC.contains(route.toString())).map(Route::toString).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10225")
    @Test
    @DisplayName("the token of the agents is refused at every route below /api with 401 AGENT_TOKEN_FORBIDDEN, and a CI token with 401 UNAUTHORIZED, also where the admin token writes")
    void theOtherTokensReachNothing() throws Exception {
        assertThat(notRefused(AdminTestSettings.AGENT_TOKEN, AdminCode.AGENT_TOKEN_FORBIDDEN)).isEmpty();
        assertThat(notRefused(CiToken.PREFIX + "0123456789abcdef", AdminCode.UNAUTHORIZED)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10226")
    @Test
    @DisplayName("every route below /api that reads a body refuses a field that it does not have with 400 and names the field")
    void anUnknownFieldIsRefusedEverywhere() throws Exception {
        List<String> accepted = new ArrayList<>();

        for (Route route : AdminRoutes.all(mapping)) {
            if (route.ofTheApi() && route.readsFields()) {
                MockHttpServletResponse response = mvc.perform(bearer(route, AdminTestSettings.TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"noSuchField\": 1}")).andReturn().getResponse();
                if (response.getStatus() != 400 || !response.getContentAsString().contains("\"path\":\"noSuchField\"")) {
                    accepted.add(route + " answered " + response.getStatus() + " " + response.getContentAsString());
                }
            }
        }

        assertThat(accepted).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10227")
    @Test
    @DisplayName("the three routes below /api that take a rule document accept the largest one, also when every character of it is two bytes in JSON, and refuse a larger body with 413; every other route that reads a body keeps the configured limit")
    void onlyTheDocumentRoutesTakeALargeBody() throws Exception {
        long configured = settings.maxRequestSize().toBytes();
        String document = "{\"noSuchField\": \"" + "\\n".repeat(WorkRuleDraftService.MAX_IMPORT_BYTES) + "\"}";
        String tooLarge = " ".repeat(Math.toIntExact(configured + 2L * WorkRuleDraftService.MAX_IMPORT_BYTES + 1));
        List<String> large = new ArrayList<>();

        for (Route route : AdminRoutes.all(mapping)) {
            if (route.ofTheApi() && route.readsFields()) {
                int answered = statusOf(route, document);
                if (answered != 413) {
                    large.add(route.toString());
                    assertThat(answered).as("%s read the whole body", route).isEqualTo(400);
                }
                assertThat(statusOf(route, tooLarge)).as("%s above its limit", route).isEqualTo(413);
            }
        }

        assertThat(large).containsExactlyInAnyOrder("POST /api/rule-sets/{setCode}/imports",
                "POST /api/rule-sets/{setCode}/imports/preview", "POST /api/projects/{projectId}/rules/export/check");
    }

    private int statusOf(Route route, String body) throws Exception {
        return mvc.perform(bearer(route, AdminTestSettings.TOKEN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10228")
    @Test
    @DisplayName("a refused value is named as the request names it and not as the ledger does: in another spelling (nameKo), under another name (id of a project) and inside an object (attributes.atrb01); a field that the caller made up is repeated as written")
    void aRefusedFieldHasTheNameOfTheRequest() throws Exception {
        assertThat(refusedField("/api/codes", "{\"group\": \"PROJECT_KIND\", \"code\": \"named\"}")).isEqualTo("nameKo");
        assertThat(refusedField("/api/codes", """
                {"group": "PROJECT_KIND", "code": "named", "nameKo": "x", "attributes": {"atrb01": "maybe"}}"""))
                .isEqualTo("attributes.atrb01");
        assertThat(refusedField("/api/projects", "{\"id\": \"not an id\", \"code\": \"NAMED\", \"title\": \"x\"}"))
                .isEqualTo("id");
        assertThat(refusedField("/api/projects", "{\"id\": \"named\", \"code\": \"NAMED\"}")).isEqualTo("title");
        assertThat(refusedField("/api/projects", "{\"project_id\": \"named\"}")).isEqualTo("project_id");
        assertThat(refusedField("/api/grants", """
                {"author": "claude:named", "project": "not an id", "scopes": ["read"]}""")).isEqualTo("project");
    }

    /** The first field that the answer to a refused addition names; its sentence starts with the same name. */
    private String refusedField(String address, String body) throws Exception {
        String answer = mvc.perform(bearer(HttpMethod.POST, address, AdminTestSettings.TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest()).andReturn()
                .getResponse().getContentAsString();
        String field = JsonPath.read(answer, "$.errors[0].path");
        assertThat(JsonPath.<String>read(answer, "$.detail")).startsWith(field + ": ");
        return field;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10229")
    @Test
    @DisplayName("an action that asks for a re-authentication: a write with the admin token as its bearer is its own proof, a session that signed in with the same token is refused with REAUTH_REQUIRED until it presents the token again, and that proof is spent once")
    void theBearerIsItsOwnProofAndTheSessionIsNot() throws Exception {
        assertThat(stepUp(bearer(HttpMethod.POST, "/api/codes", AdminTestSettings.TOKEN))).isNull();

        Browser owner = new Browser(mvc);
        owner.perform(owner.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN),
                owner.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        assertThat(stepUp(owner.get("/api/session"))).isEqualTo(AdminCode.REAUTH_REQUIRED);

        owner.perform(owner.form("/reauth/token", Form.of("token", AdminTestSettings.TOKEN, "returnTo", "/oauth"),
                owner.csrfOf("/oauth"))).andExpect(status().is3xxRedirection());
        assertThat(stepUp(owner.get("/api/session"))).isNull();
        assertThat(stepUp(owner.get("/api/session"))).isEqualTo(AdminCode.REAUTH_REQUIRED);
    }

    /** What a sensitive action behind the security chain answers to the request: null when it may go on, else why not. */
    private @Nullable ErrorCode stepUp(MockHttpServletRequestBuilder request) throws Exception {
        AtomicReference<@Nullable StepUpState> state = new AtomicReference<>();
        send(request, passed -> state.set(stepUps.resolve(passed)));
        StepUpState reached = Objects.requireNonNull(state.get(), "the security chain refused the request");
        try {
            reached.requireAndConsume();
            return null;
        } catch (AdminException refused) {
            return refused.code();
        }
    }
}
