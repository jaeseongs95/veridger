// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;

/**
 * A request of nobody signed in makes no HTTP session: neither a page that needs the sign-in (sent to the sign-in page, or
 * refused) nor a form sent without a session (refused by the CSRF check). The sign-in page still makes the session that keeps
 * the CSRF token of its forms, and every sign-in form is still refused without that session and its token. The page asked for
 * before the sign-in is still where the sign-in leads when the browser had a session to keep it in. The sign-in with the token
 * is used ({@code ledger.admin.sign-in=token}), the one whose success follows the page asked for.
 */
@VeridgerKind("INT")
@AdminTest
class AnonymousSessionTest {

    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    @DynamicPropertySource
    static void token(DynamicPropertyRegistry registry) {
        registry.add("ledger.admin.sign-in", () -> "token");
        registry.add("ledger.admin.oauth.enabled", () -> "true");
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EnrolmentCodes codes;

    @Autowired
    private OAuthAdminService oauth;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7554")
    @Test
    @DisplayName("ANS-01: pages that need the sign-in, asked for by nobody signed in, make no session: a page of a browser is "
            + "sent to /login, a request that asks for anything or for JSON, or says that HTML is not acceptable, is refused "
            + "401, a JSON endpoint is refused 401; the "
            + "error page of an open page (an authorization entry of an unknown client, 404) makes none either")
    void ans01_protectedPagesMakeNoSession() throws Exception {
        assertNoSession(anonymous(get("/attachments").accept(MediaType.TEXT_HTML)), 302);
        assertNoSession(anonymous(get("/").accept(MediaType.TEXT_HTML)), 302);
        assertNoSession(anonymous(get("/issues?project=X").accept(MediaType.TEXT_HTML)), 302);
        assertNoSession(anonymous(get("/attachments").accept(MediaType.ALL)), 401);
        assertNoSession(anonymous(get("/attachments").accept(MediaType.APPLICATION_JSON)), 401);
        assertNoSession(anonymous(get("/attachments").accept("text/html;q=0", "application/json")), 401);
        assertNoSession(anonymous(get("/attachments").accept("text/html;q=0", "application/xhtml+xml;q=0", "*/*")), 401);
        assertNoSession(anonymous(get("/attachments").accept(MediaType.TEXT_PLAIN)), 401);
        assertNoSession(anonymous(get("/attachments").accept("image/avif", "image/webp", "*/*;q=0.8")), 401);
        assertNoSession(anonymous(get("/api/session").accept(MediaType.APPLICATION_JSON)), 401);
        MvcResult unknown = anonymous(get("/oauth/authorize?client_id=oc_missing&redirect_uri=https://client.example/cb"
                + "&response_type=code&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256")
                .accept(MediaType.TEXT_HTML));
        assertThat(unknown.getResponse().getContentAsString()).as("the error page shows the token of its head")
                .contains("name=\"_csrf\"");
        assertNoSession(unknown, 404);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7555")
    @Test
    @DisplayName("ANS-02: forms sent by nobody signed in and without a session make no session and are refused 403, with or "
            + "without a token, a console form as the sign-in forms (token, one-time code): no sign-in follows even with the "
            + "right token or code")
    void ans02_formsWithoutASessionMakeNoSessionAndAreRefused() throws Exception {
        assertNoSession(anonymous(post("/attachments/upload-limit").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("manifestLimit", "64").accept(MediaType.TEXT_HTML)), 403);
        assertNoSession(anonymous(post("/attachments/upload-limit").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("manifestLimit", "64").param("_csrf", "made-up").accept(MediaType.TEXT_HTML)), 403);
        assertNoSession(anonymous(post("/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", "owner").param("token", AdminTestSettings.TOKEN).param("_csrf", "made-up")
                .accept(MediaType.TEXT_HTML)), 403);
        assertNoSession(anonymous(post("/login/ott").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("token", codes.issue()).accept(MediaType.TEXT_HTML)), 403);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7556")
    @Test
    @DisplayName("ANS-03: the sign-in page makes the session that keeps the token of its forms; with that session the token "
            + "signs in, while the same session without its CSRF token or with another one is refused 403 and stays signed out")
    void ans03_theSignInPageKeepsItsToken() throws Exception {
        MvcResult page = anonymous(get("/login").accept(MediaType.TEXT_HTML));
        assertThat(page.getResponse().getStatus()).isEqualTo(200);
        MockHttpSession session = sessionOf(page);
        assertThat(session).as("the sign-in page keeps the token of its forms in a session").isNotNull();
        String csrf = csrfOf(page.getResponse().getContentAsString());

        mvc.perform(signIn(session).param("_csrf", "another-" + csrf)).andExpect(status().isForbidden());
        mvc.perform(signIn(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/session").session(session).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        mvc.perform(signIn(session).param("_csrf", csrf)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
        mvc.perform(get("/api/session").session(session).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7557")
    @Test
    @DisplayName("ANS-04: with the session of the sign-in page, a page asked for before the sign-in is where the sign-in "
            + "leads; a page asked for without a session is not kept, and the sign-in leads to the overview")
    void ans04_thePageAskedForIsKeptInASessionThatExists() throws Exception {
        MvcResult page = anonymous(get("/login").accept(MediaType.TEXT_HTML));
        MockHttpSession session = sessionOf(page);
        String csrf = csrfOf(page.getResponse().getContentAsString());
        mvc.perform(get("/attachments").session(session).accept(MediaType.TEXT_HTML))
                .andExpect(redirectedUrl("/login"));
        mvc.perform(signIn(session).param("_csrf", csrf)).andExpect(redirectedUrl("http://localhost/attachments?continue"));

        assertNoSession(anonymous(get("/attachments").accept(MediaType.TEXT_HTML)), 302);
        MvcResult fresh = anonymous(get("/login").accept(MediaType.TEXT_HTML));
        MockHttpSession other = sessionOf(fresh);
        mvc.perform(signIn(other).param("_csrf", csrfOf(fresh.getResponse().getContentAsString())))
                .andExpect(redirectedUrl("/"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7558")
    @Test
    @DisplayName("ANS-05: a signed-in owner keeps the CSRF token of the session: a console form with it is saved, without it "
            + "refused 403")
    void ans05_aSignedInFormStillNeedsItsToken() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/attachments");
        owner.perform(owner.form("/attachments/upload-limit", Form.of("manifestLimit", "10241"), null))
                .andExpect(status().isForbidden());
        owner.perform(owner.form("/attachments/upload-limit", Form.of("manifestLimit", "10241"), "another-" + csrf))
                .andExpect(status().isForbidden());
        owner.perform(owner.form("/attachments/upload-limit", Form.of("manifestLimit", "10241"), csrf))
                .andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7559")
    @Test
    @DisplayName("ANS-07: the entry page of an MCP client's authorization, opened by nobody signed in, keeps the session of "
            + "the sign-in, so its link to the consent page leads to the sign-in and the sign-in leads back to the consent page")
    void ans07_theAuthorizationEntryLeadsBackAfterTheSignIn() throws Exception {
        String callback = "http://127.0.0.1:54321/oauth/callback";
        DcrOutcome outcome = oauth.registerDynamicClient(new DcrRequest("Anonymous Session Client", List.of(callback),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), 100);
        String clientId = ((DcrOutcome.Registered) outcome).client().client().clientId();
        String query = "client_id=" + clientId + "&redirect_uri=" + callback + "&response_type=code&state=s1"
                + "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"
                + "&resource=http://127.0.0.1:8765/mcp&scope=mcp:tools";

        MvcResult entry = anonymous(get("/oauth/authorize?" + query).accept(MediaType.TEXT_HTML));
        assertThat(entry.getResponse().getStatus()).isEqualTo(200);
        MockHttpSession session = (MockHttpSession) entry.getRequest().getSession(false);
        assertThat(session).as("the entry page keeps the session of the sign-in that follows").isNotNull();
        mvc.perform(get("/oauth/authorize/consent?" + query).session(session).accept(MediaType.TEXT_HTML))
                .andExpect(redirectedUrl("/login"));
        String csrf = csrfOf(mvc.perform(get("/login").session(session).accept(MediaType.TEXT_HTML)).andReturn()
                .getResponse().getContentAsString());

        String back = mvc.perform(signIn(session).param("_csrf", csrf)).andExpect(status().is3xxRedirection()).andReturn()
                .getResponse().getRedirectedUrl();
        assertThat(back).startsWith("http://localhost/oauth/authorize/consent?").contains("client_id=" + clientId)
                .endsWith("&continue");
    }

    private MockHttpServletRequestBuilder signIn(MockHttpSession session) {
        return post("/login").session(session).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("username", "owner")
                .param("token", AdminTestSettings.TOKEN).accept(MediaType.TEXT_HTML);
    }

    /** A request of a client of its own (so that the delay after failed sign-ins of one test does not reach another). */
    private MvcResult anonymous(MockHttpServletRequestBuilder request) throws Exception {
        int number = ADDRESSES.incrementAndGet();
        return mvc.perform(request.with(r -> {
            r.setRemoteAddr("10.250." + (number / 250) + "." + (number % 250 + 1));
            return r;
        })).andReturn();
    }

    private static void assertNoSession(MvcResult result, int status) {
        assertThat(result.getResponse().getStatus()).as("the status of %s", result.getRequest().getRequestURI())
                .isEqualTo(status);
        assertThat(result.getRequest().getSession(false)).as("a session made by %s %s", result.getRequest().getMethod(),
                result.getRequest().getRequestURI()).isNull();
    }

    private static String csrfOf(String html) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(html);
        assertThat(matcher.find()).as("the CSRF field of the page").isTrue();
        return matcher.group(1);
    }

    /** The session that the request of {@code result} made. */
    private static MockHttpSession sessionOf(MvcResult result) {
        if (!(result.getRequest().getSession(false) instanceof MockHttpSession session)) {
            throw new AssertionError("the request made no session");
        }
        return session;
    }
}
