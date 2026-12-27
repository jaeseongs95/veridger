// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.StringNode;

/** Injectable loopback probe for a service {@code /healthz} endpoint. */
@FunctionalInterface
public interface HostUpdateHealthProbe extends AutoCloseable {

    JsonMapper JSON = JsonMapper.shared();

    /** Result of one {@code /healthz} check. */
    record ProbeResult(boolean up, String detail) {

        public ProbeResult {
            Objects.requireNonNull(detail, "detail");
        }

        static ProbeResult healthy() {
            return new ProbeResult(true, "UP");
        }

        static ProbeResult unhealthy(String detail) {
            return new ProbeResult(false, detail);
        }
    }

    /** Probes {@code http://127.0.0.1:<port>/healthz} once without following redirects. */
    ProbeResult probe(int port) throws InterruptedException;

    /** Ends what the probe holds; a probe without anything of its own has nothing to end. */
    @Override
    default void close() {
    }

    /** Whether the {@code status} of a {@code /healthz} answer itself is {@code UP}; that of a component of it does not count. */
    static boolean isUpBody(@Nullable String body) {
        if (body == null) {
            return false;
        }
        try {
            return JSON.readTree(body).path("status") instanceof StringNode status && "UP".equals(status.stringValue());
        } catch (JacksonException notJson) {
            return false;
        }
    }
}
