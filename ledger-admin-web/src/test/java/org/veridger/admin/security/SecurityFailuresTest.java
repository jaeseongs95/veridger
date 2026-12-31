// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import org.springframework.security.web.DefaultRedirectStrategy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.InvalidCsrfTokenException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.LocaleResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.web.AdminProblems;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;

/** What the refusals of the security chain hand to the error advice. */
@VeridgerKind("UNIT")
class SecurityFailuresTest {

    private final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
    private final SecurityFailures failures = new SecurityFailures(resolver, mock(LocaleResolver.class),
            mock(AdminProblems.class), AdminMode.CONSOLE, new DefaultRedirectStrategy());

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8023")
    @Test
    @DisplayName("a request without a valid sign-in is refused with the failure of the sign-in as the cause")
    void aFailedSignInIsTheCause() {
        BadCredentialsException failure = new BadCredentialsException("wrong");

        failures.commence(new MockHttpServletRequest(), new MockHttpServletResponse(), failure);

        assertThat(refusal()).hasCause(failure).extracting(AdminException::code).isEqualTo(AdminCode.UNAUTHORIZED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8024")
    @Test
    @DisplayName("a form without a valid CSRF token is refused with the failure of the check as the cause")
    void aFailedCsrfCheckIsTheCause() throws Exception {
        InvalidCsrfTokenException failure = new InvalidCsrfTokenException(
                new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "expected"), "sent");

        failures.handle(new MockHttpServletRequest(), new MockHttpServletResponse(), failure);

        assertThat(refusal()).hasCause(failure).extracting(AdminException::code).isEqualTo(AdminCode.CSRF_REJECTED);
    }

    private AdminException refusal() {
        ArgumentCaptor<AdminException> refusal = ArgumentCaptor.forClass(AdminException.class);
        verify(resolver).resolveException(any(), any(), any(), refusal.capture());
        return refusal.getValue();
    }
}
