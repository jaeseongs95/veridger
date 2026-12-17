// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.domain.error.AdminCode;

class LoginPageUnitTest {

    private static ObjectProvider<ClientRegistrationRepository> provider(ClientRegistrationRepository repo) {
        return new ObjectProvider<>() {
            @Override
            public ClientRegistrationRepository getObject(Object... args) {
                return repo;
            }

            @Override
            public ClientRegistrationRepository getObject() {
                return repo;
            }

            @Override
            public ClientRegistrationRepository getIfAvailable() {
                return repo;
            }

            @Override
            public ClientRegistrationRepository getIfUnique() {
                return repo;
            }
        };
    }

    @Test
    @DisplayName("LoginPage resolves OIDC/AdminCode/unknown error keys, setup mode suppression, providers, and query flags")
    void loginPageModelAndQueryFlagBoundaries() {
        ClientRegistration reg = ClientRegistration.withRegistrationId("corp")
                .clientId("cid")
                .clientName("Corp SSO")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example/auth")
                .tokenUri("https://idp.example/token")
                .build();
        LedgerAdminProperties oidcProps = new LedgerAdminProperties(null, null, List.of("localhost"), null, null, null,
                null, null, null, SignInMethod.OIDC, null, null);
        LoginPage oidcPage = new LoginPage(provider(new InMemoryClientRegistrationRepository(reg)), oidcProps,
                AdminMode.CONSOLE);

        MockHttpServletRequest reqLogoutQs = new MockHttpServletRequest("GET", "/login");
        reqLogoutQs.setQueryString("foo=1&logout");
        Map<String, Object> cancelled = oidcPage.model("OIDC_CANCELLED", reqLogoutQs);
        assertThat(cancelled.get("errorKey")).isEqualTo("login.error.oidcCancelled");
        assertThat(cancelled.get("loggedOut")).isEqualTo(true);
        assertThat(cancelled.get("providers")).isEqualTo(List.of(new LoginPage.Provider("corp", "Corp SSO")));

        MockHttpServletRequest reqLogoutVal = new MockHttpServletRequest("GET", "/login");
        reqLogoutVal.setQueryString("logout=yes&other=2");
        assertThat(oidcPage.model("OIDC_EMAIL_UNVERIFIED", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.oidcEmailUnverified");
        assertThat(oidcPage.model("OIDC_NOT_OWNER", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.oidcNotOwner");
        assertThat(oidcPage.model("UNAUTHORIZED", reqLogoutVal).get("errorKey"))
                .isEqualTo(AdminCode.UNAUTHORIZED.messageKey());
        assertThat(oidcPage.model("UNKNOWN_CODE", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.generic");

        MockHttpServletRequest noFlag = new MockHttpServletRequest("GET", "/login");
        noFlag.setQueryString("a=1&b=2");
        assertThat(oidcPage.model("   ", noFlag).get("errorKey")).isNull();
        assertThat(oidcPage.model((String) null, noFlag).get("loggedOut")).isEqualTo(false);
        assertThat(oidcPage.model((AdminCode) null, null).get("errorKey")).isNull();
        assertThat(oidcPage.model(AdminCode.UNAUTHORIZED, "1").get("loggedOut")).isEqualTo(true);

        MockHttpServletRequest emptyQs = new MockHttpServletRequest("GET", "/login");
        emptyQs.setQueryString("");
        assertThat(LoginPage.hasQueryFlag(emptyQs, "logout")).isFalse();
        MockHttpServletRequest paramReq = new MockHttpServletRequest("GET", "/login");
        paramReq.setParameter("logout", "");
        assertThat(LoginPage.hasQueryFlag(paramReq, "logout")).isTrue();

        // Setup mode suppresses UNAUTHORIZED error key
        LedgerAdminProperties setupProps = new LedgerAdminProperties(null, null, List.of("localhost"), null, null, null,
                null, null, null, SignInMethod.PASSKEY, null, null);
        LoginPage setupPage = new LoginPage(provider(null), setupProps, AdminMode.SETUP);
        assertThat(setupPage.model(AdminCode.UNAUTHORIZED, null).get("errorKey")).isNull();
        assertThat(setupPage.model("OIDC_CANCELLED", noFlag).get("errorKey")).isEqualTo("login.error.oidcCancelled");
    }
}
