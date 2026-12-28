// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.client.mcp.OAuthCallbacks;

/**
 * Which requests may come without a secret because a browser brings them back from a sign-in: those to the redirect address, while a
 * sign-in waits. What they are worth is for {@link OAuthCallbacks} to say, which the commands make; before the commands are made no
 * sign-in can wait.
 */
@Component
public final class SignInAccess {

    private final AtomicReference<@Nullable OAuthCallbacks> callbacks = new AtomicReference<>();

    /** The sign-ins of the commands, once they are made. */
    void open(OAuthCallbacks ofTheCommands) {
        callbacks.set(ofTheCommands);
    }

    /** The sign-ins of the commands, if they are made. */
    Optional<OAuthCallbacks> callbacks() {
        return Optional.ofNullable(callbacks.get());
    }

    /** Whether a sign-in waits for a request like this one. */
    public boolean awaits(HttpServletRequest request) {
        return Objects.equals(request.getServletPath(), OAuthCallbacks.PATH) && callbacks().filter(OAuthCallbacks::expected).isPresent();
    }
}
