// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.LocaleResolver;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.security.SecurityFailures;
import org.veridger.admin.web.AdminProblems;
import org.veridger.application.admin.PasskeyService;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.model.OwnerPasskey;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PSK-GATE-01 to PSK-GATE-04: the part of {@link PasskeyEndpointGate} that keeps the one-passkey rule at the registration
 * endpoints, without a database. The rule itself is {@code PasskeyService.save} (PSK-SVC-10, the race of two registrations in
 * {@code PasskeyRaceTest}); the gate answers it early, before the owner touches the authenticator, and answers the refusal of the
 * storage that the framework's registration filter lets out (the second of two registrations that passed the early check).
 */
@VeridgerKind("UNIT")
class PasskeyEndpointGateTest {

    private static final OwnerPasskey LIVE = new OwnerPasskey("credential", "user", "key", 0, 1, 0, 0, "", "attestation",
            "laptop", "0000-0000-0000-0001", "code:enroll", Instant.EPOCH);

    private final PasskeyService passkeys = mock(PasskeyService.class);
    private final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
    private final FilterChain chain = mock(FilterChain.class);
    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();
    private final PasskeyEndpointGate gate = beans.open(givens -> {
        givens.registerBean(LedgerAdminProperties.class, PasskeyEndpointGateTest::properties);
        givens.registerBean("handlerExceptionResolver", HandlerExceptionResolver.class, () -> resolver);
        givens.registerBean(LocaleResolver.class, () -> mock(LocaleResolver.class));
        givens.registerBean(AdminProblems.class, () -> mock(AdminProblems.class));
        givens.registerBean(AdminMode.class, () -> AdminMode.CONSOLE);
        givens.registerBean(PasskeyService.class, () -> passkeys);
    }, SecurityFailures.class, DefaultRedirectStrategy.class, PasskeyEndpointGate.class).getBean(PasskeyEndpointGate.class);

    @BeforeEach
    void enrolmentSession() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("enroll",
                null, List.of(new SimpleGrantedAuthority(OwnerAccounts.ENROLL_AUTHORITY))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static LedgerAdminProperties properties() {
        return new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789", List.of("localhost"),
                DataSize.ofKilobytes(64), Path.of("/tmp/driver.yaml"), Path.of("/tmp/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null), new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.PASSKEY, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/tmp/update"), Duration.ofSeconds(10), "4.3.1", null));
    }

    private static MockHttpServletRequest post(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRequestURI(path);
        return request;
    }

    private void refusedAs(MockHttpServletRequest request, MockHttpServletResponse response) {
        verify(resolver).resolveException(eq(request), eq(response), isNull(), argThat(failure -> failure instanceof AdminException
                admin && admin.code() == AdminCode.PASSKEY_ALREADY_REGISTERED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0370")
    @Test
    @DisplayName("PSK-GATE-01: with no live passkey the registration requests of the enrolment session go on to the framework")
    void noLivePasskeyTheRegistrationGoesOn() throws Exception {
        when(passkeys.live()).thenReturn(List.of());
        for (String path : new String[] {"/webauthn/register/options", "/webauthn/register"}) {
            MockHttpServletRequest request = post(path);
            MockHttpServletResponse response = new MockHttpServletResponse();

            gate.doFilter(request, response, chain);

            verify(chain).doFilter(request, response);
        }
        verify(resolver, never()).resolveException(any(), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0369")
    @Test
    @DisplayName("PSK-GATE-02: with a live passkey the options and the credential are refused before the framework (PASSKEY_ALREADY_REGISTERED), and a request that is not a registration is not asked")
    void aLivePasskeyRefusesTheRegistrationEarly() throws Exception {
        when(passkeys.live()).thenReturn(List.of(LIVE));
        for (String path : new String[] {"/webauthn/register/options", "/webauthn/register"}) {
            MockHttpServletRequest request = post(path);
            MockHttpServletResponse response = new MockHttpServletResponse();

            gate.doFilter(request, response, chain);

            refusedAs(request, response);
            verify(chain, never()).doFilter(request, response);
        }
        MockHttpServletRequest read = new MockHttpServletRequest("GET", "/passkeys");
        read.setRequestURI("/passkeys");
        MockHttpServletResponse readResponse = new MockHttpServletResponse();

        gate.doFilter(read, readResponse, chain);

        verify(chain).doFilter(read, readResponse);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0371")
    @Test
    @DisplayName("PSK-GATE-03: the refusal that the storage raises inside the framework's filter (the second of two registrations that both passed the early check), also when another exception wraps it, is answered as the same problem")
    void theRefusalOfTheStorageIsAnswered() throws Exception {
        when(passkeys.live()).thenReturn(List.of());
        AdminException refusal = new AdminException(AdminCode.PASSKEY_ALREADY_REGISTERED, List.of());
        for (RuntimeException failure : new RuntimeException[] {refusal, new IllegalStateException("wrapped", refusal)}) {
            MockHttpServletRequest request = post("/webauthn/register");
            MockHttpServletResponse response = new MockHttpServletResponse();
            org.mockito.Mockito.doThrow(failure).when(chain).doFilter(request, response);

            gate.doFilter(request, response, chain);

            refusedAs(request, response);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0368")
    @Test
    @DisplayName("PSK-GATE-04: any other failure of the registration, or another refusal of the ledger, is not answered here: it goes on as it was")
    void anotherFailureIsNotSwallowed() throws Exception {
        when(passkeys.live()).thenReturn(List.of());
        MockHttpServletRequest request = post("/webauthn/register");
        MockHttpServletResponse response = new MockHttpServletResponse();
        org.mockito.Mockito.doThrow(new IllegalStateException("broken")).when(chain).doFilter(request, response);

        assertThatThrownBy(() -> gate.doFilter(request, response, chain)).isInstanceOf(IllegalStateException.class)
                .hasMessage("broken");
        MockHttpServletRequest other = post("/webauthn/register");
        MockHttpServletResponse otherResponse = new MockHttpServletResponse();
        AdminException last = new AdminException(AdminCode.PASSKEY_LAST_KEY, List.of());
        org.mockito.Mockito.doThrow(last).when(chain).doFilter(other, otherResponse);

        assertThatThrownBy(() -> gate.doFilter(other, otherResponse, chain)).isSameAs(last);
        verify(resolver, never()).resolveException(any(), any(), any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }
}
