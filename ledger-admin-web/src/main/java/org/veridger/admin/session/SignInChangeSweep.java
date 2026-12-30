// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.AdminSessionService;

/**
 * When the admin web starts, revokes every live persistent session family that the configured sign-in no longer admits
 * (another sign-in method, or a credential that is no longer the configured one), with one row of the owner's audit trail
 * ({@link AdminSessionService#revokeFamiliesOfOtherSignIns}). Such a family could never be restored again; without this
 * it would stay listed as active on the sessions page until somebody tried to restore it. It runs when the
 * application starts its lifecycle beans, in a phase before that of the web server, so no restore of this server runs
 * beside it. A start that ends once the beans are made ({@code spring.context.exit=onRefresh}, the training start of an
 * AOT cache, which runs beside the serving admin web) takes no requests and reaches no lifecycle: it revokes nothing. In
 * setup mode (no database) there is no session service and nothing to do.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public final class SignInChangeSweep implements SmartLifecycle {

    private final ObjectProvider<AdminSessionService> sessions;
    private final SessionSignIn signIn;

    private volatile boolean running;

    @Override
    public void start() {
        sweep();
        running = true;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1;
    }

    /**
     * Revokes the families of another sign-in now.
     *
     * @return how many it revoked (0 in setup mode)
     */
    public int sweep() {
        AdminSessionService service = sessions.getIfAvailable();
        if (service == null) {
            return 0;
        }
        int revoked = service.revokeFamiliesOfOtherSignIns(signIn.configured());
        if (revoked > 0) {
            LOG.info("Revoked {} admin session families whose sign-in is no longer the configured one", revoked);
        }
        return revoked;
    }
}
