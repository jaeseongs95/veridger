// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import java.time.Duration;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.application.admin.PasskeyService;
import org.veridger.domain.error.AdminCode;

@VeridgerKind("UNIT")
class LoginPageUnitTest {

    /** A provider of {@code repo}, or of no repository when it is {@code null}. */
    private static ObjectProvider<ClientRegistrationRepository> provider(@Nullable ClientRegistrationRepository repo) {
        return new ObjectProvider<>() {
            @Override
            public ClientRegistrationRepository getObject(@Nullable Object... args) {
                return getObject();
            }

            @Override
            public ClientRegistrationRepository getObject() {
                if (repo == null) {
                    throw new NoSuchBeanDefinitionException(ClientRegistrationRepository.class);
                }
                return repo;
            }

            @Override
            public @Nullable ClientRegistrationRepository getIfAvailable() {
                return repo;
            }

            @Override
            public @Nullable ClientRegistrationRepository getIfUnique() {
                return repo;
            }
        };
    }

    private static ObjectProvider<PasskeyService> passkeys(boolean registered) {
        PasskeyService service = mock(PasskeyService.class);
        when(service.registered()).thenReturn(registered);
        ObjectProvider<PasskeyService> provider = mock();
        when(provider.getObject()).thenReturn(service);
        return provider;
    }

    private static ObjectProvider<PasskeyService> noPasskeys() {
        ObjectProvider<PasskeyService> provider = mock();
        when(provider.getObject()).thenThrow(new NoSuchBeanDefinitionException(PasskeyService.class));
        return provider;
    }

    /** The settings of the admin web with the defaults of its binding and the given sign-in. */
    private static LedgerAdminProperties properties(SignInMethod signIn) {
        return new LedgerAdminProperties(null, null, List.of("localhost"), DataSize.ofKilobytes(64),
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null), new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                signIn, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com", List.of("github.com"),
                        Path.of("update"), Duration.ofSeconds(10), "0.0.0", null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5818")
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
        LedgerAdminProperties oidcProps = properties(SignInMethod.OIDC);
        LoginPage oidcPage = new LoginPage(provider(new InMemoryClientRegistrationRepository(reg)), oidcProps,
                AdminMode.CONSOLE, passkeys(false));

        MockHttpServletRequest reqLogoutQs = new MockHttpServletRequest("GET", "/login");
        reqLogoutQs.setQueryString("foo=1&logout");
        Map<String, ?> cancelled = oidcPage.model("OIDC_CANCELLED", reqLogoutQs);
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
        assertThat(oidcPage.model("AGENT_TOKEN_FORBIDDEN", reqLogoutVal).get("errorKey"))
                .isEqualTo(AdminCode.AGENT_TOKEN_FORBIDDEN.messageKey());
        assertThat(oidcPage.model("TOO_MANY_AUTH_FAILURES", reqLogoutVal).get("errorKey"))
                .isEqualTo(AdminCode.TOO_MANY_AUTH_FAILURES.messageKey());
        assertThat(oidcPage.model("PASSKEY_CODE_INVALID", reqLogoutVal).get("errorKey"))
                .isEqualTo(AdminCode.PASSKEY_CODE_INVALID.messageKey());
        assertThat(oidcPage.model("CSRF_REJECTED", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.generic");
        assertThat(oidcPage.model("PASSKEY_NONE_REGISTERED", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.generic");
        assertThat(oidcPage.model("UNKNOWN_CODE", reqLogoutVal).get("errorKey"))
                .isEqualTo("login.error.generic");

        MockHttpServletRequest noFlag = new MockHttpServletRequest("GET", "/login");
        noFlag.setQueryString("a=1&b=2");
        assertThat(oidcPage.model("   ", noFlag).get("errorKey")).isNull();
        assertThat(oidcPage.model(null, noFlag).get("loggedOut")).isEqualTo(false);
        assertThat(oidcPage.model("UNAUTHORIZED", reqLogoutVal).get("loggedOut")).isEqualTo(true);

        // Setup mode suppresses UNAUTHORIZED error key
        LedgerAdminProperties setupProps = properties(SignInMethod.PASSKEY);
        // the setup mode has no database: the page must not ask for the passkeys
        LoginPage setupPage = new LoginPage(provider(null), setupProps, AdminMode.SETUP, noPasskeys());
        assertThat(setupPage.model(null, noFlag).get("enrollment")).isEqualTo(false);
        assertThat(setupPage.model("UNAUTHORIZED", noFlag).get("errorKey")).isNull();
        assertThat(setupPage.model("OIDC_CANCELLED", noFlag).get("errorKey")).isEqualTo("login.error.oidcCancelled");
    }
}
