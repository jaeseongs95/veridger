// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Injectable loopback probe for a service {@code /healthz} endpoint. */
@FunctionalInterface
public interface HostUpdateHealthProbe extends AutoCloseable {

    Pattern UP_STATUS = Pattern.compile("\"status\"\\s*:\\s*\"UP\"");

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

    /** Returns {@code true} when a 200 OK {@code /healthz} body declares {@code "status":"UP"}. */
    static boolean isUpBody(@Nullable String body) {
        return body != null && UP_STATUS.matcher(body).find();
    }
}
