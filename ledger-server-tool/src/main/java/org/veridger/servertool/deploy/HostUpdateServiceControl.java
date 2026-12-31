// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Injectable boundary for stopping, starting, and inspecting the two host services. */
public interface HostUpdateServiceControl {

    /** Normalized runtime phase reported by the host service manager. */
    enum Phase {
        ACTIVE,
        ACTIVATING,
        AUTO_RESTART,
        FAILED,
        INACTIVE,
        UNKNOWN
    }

    /**
     * Snapshot of one managed service.
     *
     * @param phase normalized phase determining whether health polling continues or aborts immediately
     * @param activeState raw active state label for diagnostics
     * @param subState raw substate label for diagnostics
     * @param restartCount cumulative restart count since the service started (used to detect crash loops)
     */
    record ServiceState(Phase phase, String activeState, String subState, long restartCount) {

        public ServiceState {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(activeState, "activeState");
            Objects.requireNonNull(subState, "subState");
            if (restartCount < 0) {
                throw new IllegalArgumentException("restartCount must not be negative");
            }
        }

        static ServiceState unknown() {
            return new ServiceState(Phase.UNKNOWN, "unknown", "unknown", 0L);
        }
    }

    /** Stops both services; throws if stopping fails. */
    void stopServices(String mcpService, String adminService) throws IOException, InterruptedException;

    /** Starts both services; throws if starting fails. */
    void startServices(String mcpService, String adminService) throws IOException, InterruptedException;

    /**
     * Gives the services that {@link #stopServices} keeps from starting their start type again, without starting them; nothing
     * is left to do after {@link #startServices}.
     */
    void releaseServices() throws IOException;

    /** Whether the operator had disabled {@code service}: it is neither started nor waited for. */
    default boolean keptOff(String service) {
        return false;
    }

    /**
     * The command that runs a program as the account of {@code service}: empty where the services have an account that cannot
     * be told or used, null where the host has no such command and the caller's account is the one to use.
     */
    default @Nullable List<String> serviceAccountCommand(String service) throws IOException {
        return null;
    }

    /** Queries the current runtime state of {@code serviceName}. */
    ServiceState queryState(String serviceName) throws IOException, InterruptedException;
}
