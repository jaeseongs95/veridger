// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.AdminSessionService;

/**
 * When the admin web starts, revokes every live persistent session family that the configured sign-in no longer admits
 * (another sign-in method, or a credential that is no longer the configured one), with one row of the owner's audit trail
 * ({@link AdminSessionService#revokeFamiliesOfOtherSignIns}). Such a family could never be restored again; without this
 * it would stay listed as active on the sessions page until somebody tried to restore it. It runs once all beans are
 * made and before the web server takes requests, so no restore of this server runs beside it. In setup mode (no
 * database) there is no session service and nothing to do.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public final class SignInChangeSweep implements SmartInitializingSingleton {

    private final ObjectProvider<AdminSessionService> sessions;
    private final SessionSignIn signIn;

    @Override
    public void afterSingletonsInstantiated() {
        sweep();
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
