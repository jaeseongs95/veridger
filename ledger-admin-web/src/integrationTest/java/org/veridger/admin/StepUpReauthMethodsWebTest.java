// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.veridger.admin.support.PasskeyCeremonies.post;

import com.jayway.jsonpath.JsonPath;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.veridger.admin.reauth.OidcReauthSupport;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.PasskeyCeremonies;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.SoftwarePasskey;

/**
 * Verifies passkey WebAuthn assertion step-up re-authentication (including method-downgrade refusal and bad-assertion
 * rejection) and OIDC forced re-login ({@code max_age=0}, {@code prompt=login}) step-up support.
 */
@AdminTest
class StepUpReauthMethodsWebTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private OwnerActorResolver ownerActors;

    @Test
    @DisplayName("Passkey-signed-in owner completes WebAuthn step-up re-auth, rejects bad assertions, and cannot downgrade to token re-auth")
    void passkeyStepUpAssertionAndNoMethodDowngrade() throws Exception {
        Browser passkeyOwner = PasskeyCeremonies.signIn(mvc, TestPasskeys.OWNER);
        String csrf = passkeyOwner.csrfOf("/oauth");

        // Cannot bypass passkey step-up by posting to /reauth/token
        passkeyOwner.perform(passkeyOwner.form("/reauth/token", Form.of(
                        "token", AdminTestSettings.TOKEN,
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());

        // Sensitive action is still blocked before passkey verification
        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Before passkey verify",
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // Wrong passkey assertion is refused with 401
        MvcResult badOptions = passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk())
                .andReturn();
        String badChallenge = JsonPath.read(badOptions.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion wrongAssertion = new SoftwarePasskey()
                .assertion(badChallenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/verify", csrf,
                        assertionJson(wrongAssertion)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PASSKEY_ASSERTION_INVALID"));

        // Valid owner passkey assertion completes step-up and unlocks revoke-all
        MvcResult goodOptions = passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/options", csrf, null))
                .andExpect(status().isOk())
                .andReturn();
        String goodChallenge = JsonPath.read(goodOptions.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion goodAssertion = TestPasskeys.OWNER
                .assertion(goodChallenge, TestPasskeys.RP_ID, TestPasskeys.ORIGIN);
        passkeyOwner.perform(post(passkeyOwner, "/reauth/passkey/verify", csrf,
                        assertionJson(goodAssertion)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Verified with passkey",
                        "returnTo", "/oauth?tab=connections"), csrf))
                .andExpect(redirectedUrl("/oauth?tab=connections&limit=50"));

        // the revocation spent the passkey re-authentication: the same action again needs a new one
        passkeyOwner.perform(passkeyOwner.form("/oauth/grants/revoke-all", Form.of(
                        "reason", "Second revocation on the same proof",
                        "returnTo", "/oauth?tab=connections"), csrf)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("OIDC step-up resolver appends max_age=0 and prompt=login only when pending, and success handler stamps step-up and blocks open redirects")
    void oidcStepUpAppendsForcedLoginParamsAndStampsSession() throws Exception {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-13T05:00:00Z"), ZoneOffset.UTC);
        OidcReauthSupport support = new OidcReauthSupport(ownerActors, fixedClock);
        ClientRegistration registration = ClientRegistration.withRegistrationId("corp-oidc")
                .clientId("cid")
                .clientSecret("csecret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example.test/authorize")
                .tokenUri("https://idp.example.test/token")
                .scope("openid", "email")
                .build();
        var resolver = support.authorizationRequestResolver(new InMemoryClientRegistrationRepository(registration));

        // Normal OIDC login does NOT attach max_age/prompt
        MockHttpServletRequest normalReq = new MockHttpServletRequest("GET", "/oauth2/authorization/corp-oidc");
        OAuth2AuthorizationRequest normalAuthReq = resolver.resolve(normalReq);
        assertThat(normalAuthReq).isNotNull();
        assertThat(normalAuthReq.getAdditionalParameters()).doesNotContainKeys("max_age", "prompt");

        // Step-up OIDC login attaches max_age=0 and prompt=login
        String expectedActor = "oidc:https://idp.example.test#sub-1";
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        session.setAttribute(ReauthSession.OIDC_RETURN_ATTR, "//evil.example/hijack");
        session.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, expectedActor);
        MockHttpServletRequest stepUpReq = new MockHttpServletRequest("GET", "/oauth2/authorization/corp-oidc");
        stepUpReq.setSession(session);
        OAuth2AuthorizationRequest stepUpAuthReq = resolver.resolve(stepUpReq);
        assertThat(stepUpAuthReq).isNotNull();
        assertThat(stepUpAuthReq.getAdditionalParameters())
                .containsEntry("max_age", "0")
                .containsEntry("prompt", "login");

        // Callback with matching OIDC owner and fresh auth_time stamps verified step-up and sanitizes unsafe returnTo to /oauth
        OidcIdToken idToken = new OidcIdToken("tok", fixedClock.instant(), fixedClock.instant().plusSeconds(300),
                Map.of("iss", "https://idp.example.test", "sub", "sub-1", "email", "owner@example.test",
                        "auth_time", fixedClock.instant()));
        DefaultOidcUser oidcUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), idToken,
                "email");
        OAuth2AuthenticationToken auth = new OAuth2AuthenticationToken(oidcUser, oidcUser.getAuthorities(), "corp-oidc");
        MockHttpServletRequest callbackReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp-oidc");
        callbackReq.setSession(session);
        MockHttpServletResponse callbackResp = new MockHttpServletResponse();

        support.successHandler().onAuthenticationSuccess(callbackReq, callbackResp, auth);
        assertThat(callbackResp.getRedirectedUrl()).isEqualTo("/oauth");
        StepUpState resolved = ReauthSession.resolve(callbackReq, OwnerIdentity.of(expectedActor), fixedClock);
        assertThat(resolved.verified()).isTrue();
        assertThat(resolved.signInMethod()).isEqualTo(StepUpState.METHOD_OIDC);

        // Callback with a DIFFERENT OIDC subject must NOT stamp step-up verification
        MockHttpSession otherSession = new MockHttpSession();
        otherSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        otherSession.setAttribute(ReauthSession.OIDC_RETURN_ATTR, "/oauth?tab=settings");
        otherSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:https://idp.example.test#other-sub");
        MockHttpServletRequest mismatchReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp-oidc");
        mismatchReq.setSession(otherSession);
        MockHttpServletResponse mismatchResp = new MockHttpServletResponse();
        support.successHandler().onAuthenticationSuccess(mismatchReq, mismatchResp, auth);
        assertThat(mismatchResp.getRedirectedUrl()).isEqualTo("/oauth?tab=settings");
        assertThat(ReauthSession.resolve(mismatchReq, OwnerIdentity.of(expectedActor), fixedClock).verified())
                .isFalse();
    }

    private static String assertionJson(SoftwarePasskey.Assertion assertion) {
        return "{\"id\":\"" + assertion.credentialId() + "\",\"rawId\":\"" + assertion.credentialId()
                + "\",\"response\":{\"authenticatorData\":\"" + assertion.authenticatorData()
                + "\",\"clientDataJSON\":\"" + assertion.clientDataJson()
                + "\",\"signature\":\"" + assertion.signature() + "\"}}";
    }
}
