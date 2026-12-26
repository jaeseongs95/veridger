// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.veridger.application.admin.Shown;

/**
 * One browser: a session of its own and a client address of its own. It reads the CSRF token the way a browser does,
 * from the hidden field that Thymeleaf puts into every form, and posts forms with that CSRF token.
 */
public final class Browser {

    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");
    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    private final MockMvc mvc;
    @Getter
    private final String address;
    @Getter
    private final MockHttpSession session = new MockHttpSession();

    public Browser(MockMvc mvc) {
        this.mvc = mvc;
        int number = ADDRESSES.incrementAndGet();
        this.address = "10." + (number / 65_000) + "." + (number % 65_000 / 250) + "." + (number % 250 + 1);
    }

    /**
     * A browser that is signed in as the owner (a session of the owner, as a sign-in leaves it: the sign-ins
     * themselves are tested through their endpoints).
     */
    public static Browser signedIn(MockMvc mvc) {
        Browser browser = new Browser(mvc);
        browser.session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated("owner", null,
                        List.of(new SimpleGrantedAuthority("ROLE_OWNER")))));
        return browser;
    }

    public MockHttpServletRequestBuilder get(String uri, Object... variables) {
        return withClient(MockMvcRequestBuilders.get(uri, variables));
    }

    /** A form post with the CSRF token of the given page (when non-null). */
    public MockHttpServletRequestBuilder form(String uri, MultiValueMap<String, String> fields, @Nullable String csrf) {
        MockHttpServletRequestBuilder request = withClient(MockMvcRequestBuilders.post(uri))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .params(fields);
        return csrf == null ? request : request.param("_csrf", csrf);
    }

    /** A JSON post as the scripts of the passkey page send it (the CSRF token in the header); the body may be absent. */
    public MockHttpServletRequestBuilder json(String uri, String csrf, @Nullable String body) {
        MockHttpServletRequestBuilder request = withClient(MockMvcRequestBuilders.post(uri))
                .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON).header("X-CSRF-TOKEN", csrf);
        return body == null ? request : request.content(body);
    }

    public ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request);
    }

    /** The CSRF token of the form of a page: what a browser would send back. */
    public String csrfOf(String pageUri) throws Exception {
        String html = perform(get(pageUri)).andReturn().getResponse().getContentAsString();
        Matcher matcher = CSRF_FIELD.matcher(html);
        if (!matcher.find()) {
            throw new AssertionError("no CSRF field in the page " + pageUri);
        }
        return matcher.group(1);
    }

    /** The fingerprint that the form of the page with this action carries: what a browser sends back with the values it showed. */
    public String shown(String pageUri, String action) throws Exception {
        return shownIn(perform(get(pageUri)).andReturn().getResponse().getContentAsString(), action);
    }

    /** The same from a page that was read before. */
    public static String shownIn(String html, String action) {
        Matcher matcher = Pattern.compile("<form[^>]* action=\"" + Pattern.quote(action) + "\"(?:(?!</form>).)*? name=\"shown\""
                + "(?:\\s+value=\"([^\"]*)\")?", Pattern.DOTALL).matcher(html);
        if (!matcher.find()) {
            throw new AssertionError("no form for " + action + " that says what it showed");
        }
        return Objects.requireNonNullElse(matcher.group(1), "");
    }

    /**
     * Asserts that a passkey does not sign this browser in: the options of a passkey sign-in and the sign-in itself are
     * refused, and the browser has no session after them.
     */
    public void assertPasskeySignInRefused() throws Exception {
        String csrf = csrfOf("/login");
        perform(json("/webauthn/authenticate/options", csrf, null)).andExpect(status().is4xxClientError());
        perform(json("/login/webauthn", csrf, "{}")).andExpect(status().is4xxClientError());
        perform(get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    /** The sign-in with the one-time code of the owner's shell: the login page first, then the code form. */
    public ResultActions signInWithCode(String code) throws Exception {
        String csrf = csrfOf("/login");
        return perform(form("/login/ott", Form.of("token", code), csrf));
    }

    private MockHttpServletRequestBuilder withClient(MockHttpServletRequestBuilder request) {
        return request.accept(MediaType.TEXT_HTML).session(session).with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
    }

    /** Form fields from alternating names and values; a name may repeat (check boxes). */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Form {

        /** What the grant form sends as {@code shownAlias} for a session that is not listed or has no name. */
        public static final String UNNAMED = Shown.of((Object) null);

        public static MultiValueMap<String, String> of(String... namesAndValues) {
            MultiValueMap<String, String> fields = new LinkedMultiValueMap<>();
            for (int i = 0; i < namesAndValues.length; i += 2) {
                fields.add(namesAndValues[i], namesAndValues[i + 1]);
            }
            return fields;
        }
    }
}
