// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.session.SignInChangeSweep;
import org.veridger.application.admin.AdminSessionService;

/** FUP-12: the revocation of the families of another sign-in when the admin web starts, without a database. */
@VeridgerKind("UNIT")
class SignInChangeSweepUnitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0163")
    @Test
    @DisplayName("FUP-12: in setup mode (no session service) the start revokes nothing and asks the sign-in for no digest; the sweep runs "
            + "when the lifecycle starts, in a phase before the web server, and not when the beans are only made")
    void fup12_withoutASessionServiceNothingIsDone() {
        AtomicInteger saltAsked = new AtomicInteger();
        SessionSignIn signIn = new SessionSignIn(SessionSignInTest.properties(SignInMethod.TOKEN, null, null),
                SessionSignInTest.sessions(() -> {
                    saltAsked.incrementAndGet();
                    return "00".repeat(16);
                }));
        SignInChangeSweep sweep = new SignInChangeSweep(
                new StaticListableBeanFactory().getBeanProvider(AdminSessionService.class), signIn);

        // a training start of an AOT cache ends once the beans are made: what runs then would write beside the serving admin web
        assertThat(sweep).isInstanceOf(SmartLifecycle.class).isNotInstanceOf(SmartInitializingSingleton.class);
        assertThat(sweep.getPhase()).isLessThan(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE);
        sweep.start();
        assertThat(sweep.isRunning()).isTrue();
        assertThat(sweep.sweep()).isZero();
        assertThat(saltAsked).hasValue(0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-9803")
    @Test
    @DisplayName("the start of the admin web revokes the session families of another sign-in than the configured one")
    void theStartRevokesTheFamiliesOfOtherSignIns() {
        SessionSignIn signIn = new SessionSignIn(SessionSignInTest.properties(SignInMethod.TOKEN, null, null),
                SessionSignInTest.sessions(() -> "00".repeat(16)));
        AdminSessionService sessions = mock(AdminSessionService.class);
        StaticListableBeanFactory beans = new StaticListableBeanFactory(Map.of("sessions", sessions));

        new SignInChangeSweep(beans.getBeanProvider(AdminSessionService.class), signIn).start();

        verify(sessions).revokeFamiliesOfOtherSignIns(signIn.configured());
    }
}
