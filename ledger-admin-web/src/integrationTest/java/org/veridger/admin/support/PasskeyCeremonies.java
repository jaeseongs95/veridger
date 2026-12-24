// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.net.URI;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.SoftwarePasskey;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The browser side of the passkey ceremonies of the admin tests, as the script of the passkey page plays them against the
 * endpoints of Spring Security's WebAuthn support: the JSON posts with the CSRF token in the header, the body of the sign-in
 * and of the registration, and the two whole ceremonies with a {@link SoftwarePasskey}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PasskeyCeremonies {

    /**
     * A JSON post of a browser (its session and client address, the CSRF token in the header); the body may be absent. The
     * path is sent as it is written (a {@link URI}, not a template that would encode its percent signs again).
     */
    public static MockHttpServletRequestBuilder post(Browser browser, String path, String csrf, @Nullable String json) {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post(URI.create(path)).session(browser.session())
                .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON).header("X-CSRF-TOKEN", csrf)
                .with(r -> {
                    r.setRemoteAddr(browser.address());
                    return r;
                });
        return json == null ? request : request.content(json);
    }

    /** The body the script sends to /login/webauthn (the same shape as the script of Spring Security). */
    public static String loginBody(SoftwarePasskey.Assertion assertion) {
        return "{\"id\":\"" + assertion.credentialId() + "\",\"rawId\":\"" + assertion.credentialId()
                + "\",\"response\":{\"authenticatorData\":\"" + assertion.authenticatorData() + "\",\"clientDataJSON\":\""
                + assertion.clientDataJson() + "\",\"signature\":\"" + assertion.signature()
                + "\"},\"credType\":\"public-key\",\"clientExtensionResults\":{}}";
    }

    /** The body the script sends to /webauthn/register. */
    public static String registrationBody(SoftwarePasskey.Registration registration, String label) {
        return "{\"publicKey\":{\"credential\":{\"id\":\"" + registration.credentialId() + "\",\"rawId\":\""
                + registration.credentialId() + "\",\"response\":{\"attestationObject\":\"" + registration.attestationObject()
                + "\",\"clientDataJSON\":\"" + registration.clientDataJson() + "\",\"transports\":[]},\"type\":\"public-key\","
                + "\"clientExtensionResults\":{}},\"label\":\"" + label + "\"}}";
    }

    /** The registration of {@code passkey} in an enrolment session: the options, then the credential; both must succeed. */
    public static void register(Browser enrolling, SoftwarePasskey passkey, String label) throws Exception {
        String csrf = enrolling.csrfOf("/passkeys");
        MvcResult options = enrolling.perform(post(enrolling, "/webauthn/register/options", csrf, null))
                .andExpect(status().isOk()).andReturn();
        String challenge = JsonPath.read(options.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Registration registration = passkey.registration(challenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        enrolling.perform(post(enrolling, "/webauthn/register", csrf, registrationBody(registration, label)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
    }

    /** The passkey sign-in of a new browser with {@code passkey} (signature counter 0): the browser, signed in. */
    public static Browser signIn(MockMvc mvc, SoftwarePasskey passkey) throws Exception {
        Browser browser = new Browser(mvc);
        String csrf = browser.csrfOf("/login");
        MvcResult options = browser.perform(post(browser, "/webauthn/authenticate/options", csrf, null))
                .andExpect(status().isOk()).andReturn();
        String challenge = JsonPath.read(options.getResponse().getContentAsString(), "$.challenge");
        browser.perform(post(browser, "/login/webauthn", csrf,
                loginBody(passkey.assertion(challenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(true));
        return browser;
    }
}
