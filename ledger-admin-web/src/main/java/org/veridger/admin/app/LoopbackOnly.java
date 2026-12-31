// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import java.net.InetAddress;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.web.LoopbackListener;

/**
 * The administration web listens on loopback only, and no setting changes it, the forwarded-header settings included (PCS-011,
 * PCS-012, PCS-014).
 * The rule is {@link LoopbackListener}; this component names its refusal.
 */
@Component
public final class LoopbackOnly extends LoopbackListener {

    public LoopbackOnly(Environment environment) {
        super(environment);
    }

    @Override
    protected RuntimeException separateManagementPort(String management, String server) {
        return new InfrastructureException(InfrastructureCode.MANAGEMENT_PORT_SEPARATE, List.of(management, server));
    }

    /** The address the server listens on: {@code 127.0.0.1}. */
    public static InetAddress address() {
        return loopback();
    }
}
