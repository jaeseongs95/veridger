// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

/** Injectable loopback probe for a service {@code /healthz} endpoint. */
@FunctionalInterface
public interface HostUpdateHealthProbe extends AutoCloseable {

    /** The commands of the host updater run without the application context, so there is no mapper of Spring to use. */
    JsonFactory JSON = new JsonFactory();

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
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return false;
            }
            boolean up = false;
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                boolean status = "status".equals(parser.currentName());
                JsonToken value = parser.nextToken();
                if (status) {
                    up = value == JsonToken.VALUE_STRING && "UP".equals(parser.getString());
                }
                parser.skipChildren();
            }
            return up && parser.nextToken() == null;
        } catch (JacksonException notJson) {
            return false;
        }
    }
}
