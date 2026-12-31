// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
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
    @DisplayName("FUP-12: in setup mode (no session service) the start revokes nothing and asks the sign-in for no digest; the sweep runs as a callback after the beans are made, before the web server takes requests")
    void fup12_withoutASessionServiceNothingIsDone() {
        AtomicInteger saltAsked = new AtomicInteger();
        SessionSignIn signIn = new SessionSignIn(SessionSignInTest.properties(SignInMethod.TOKEN, null, null),
                SessionSignInTest.sessions(() -> {
                    saltAsked.incrementAndGet();
                    return "00".repeat(16);
                }));
        SignInChangeSweep sweep = new SignInChangeSweep(
                new StaticListableBeanFactory().getBeanProvider(AdminSessionService.class), signIn);

        assertThat(sweep).isInstanceOf(SmartInitializingSingleton.class);
        sweep.afterSingletonsInstantiated();
        assertThat(sweep.sweep()).isZero();
        assertThat(saltAsked).hasValue(0);
    }
}
