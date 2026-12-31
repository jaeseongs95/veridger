// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.LifecycleProcessor;
import org.springframework.context.SmartLifecycle;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.session.SignInChangeSweep;
import org.veridger.application.admin.AdminSessionService;

/** FUP-12: the revocation of the families of another sign-in when the admin web starts, without a database. */
@VeridgerKind("UNIT")
class SignInChangeSweepUnitTest {

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0163")
    @Test
    @DisplayName("FUP-12: in setup mode (no session service) the start revokes nothing and asks the sign-in for no digest; the sweep runs "
            + "when the lifecycle starts, in a phase before the web server, and not when the beans are only made")
    void fup12_withoutASessionServiceNothingIsDone() {
        AtomicInteger saltAsked = new AtomicInteger();
        SessionSignIn signIn = signIn(salted(() -> {
            saltAsked.incrementAndGet();
            return "00".repeat(16);
        }));
        SignInChangeSweep sweep = sweep(signIn, null);

        // a training start of an AOT cache ends once the beans are made: what runs then would write beside the serving admin web
        assertThat(sweep).isInstanceOf(SmartLifecycle.class).isNotInstanceOf(SmartInitializingSingleton.class);
        assertThat(sweep.getPhase()).isLessThan(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE);
        sweep.start();
        assertThat(sweep.isRunning()).isTrue();
        assertThat(sweep.sweep()).isZero();
        assertThat(saltAsked).hasValue(0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8764")
    @Test
    @DisplayName("the start of the admin web revokes the session families of another sign-in than the configured one")
    void theStartRevokesTheFamiliesOfOtherSignIns() {
        SessionSignIn signIn = signIn(salted(() -> "00".repeat(16)));
        AdminSessionService sessions = mock(AdminSessionService.class);

        sweep(signIn, sessions).start();

        verify(sessions).revokeFamiliesOfOtherSignIns(signIn.configured());
    }

    /** A session service of an installation whose salt is what {@code salt} gives. */
    private static AdminSessionService salted(Supplier<String> salt) {
        AdminSessionService service = mock(AdminSessionService.class);
        when(service.credentialSalt()).thenAnswer(_ -> salt.get());
        return service;
    }

    private SessionSignIn signIn(AdminSessionService sessions) {
        return beans.open(givens -> {
            givens.registerBean(LedgerAdminProperties.class,
                    () -> SessionSignInTest.properties(SignInMethod.TOKEN, null, null));
            givens.registerBean(AdminSessionService.class, () -> sessions);
        }, SessionSignIn.class).getBean(SessionSignIn.class);
    }

    /** The sweep as Spring makes it, not started: the lifecycle of the container is a double that starts nothing. */
    private SignInChangeSweep sweep(SessionSignIn signIn, @Nullable AdminSessionService sessions) {
        return beans.open(givens -> {
            givens.registerBean("lifecycleProcessor", LifecycleProcessor.class, () -> mock(LifecycleProcessor.class));
            givens.registerBean(SessionSignIn.class, () -> signIn);
            if (sessions != null) {
                givens.registerBean(AdminSessionService.class, () -> sessions);
            }
        }, SignInChangeSweep.class).getBean(SignInChangeSweep.class);
    }
}
