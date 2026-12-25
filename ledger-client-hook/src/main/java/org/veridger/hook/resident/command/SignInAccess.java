// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.client.mcp.OAuthCallbacks;

/**
 * Which requests may come without a secret because a browser brings them back from a sign-in: those to the redirect address, while a
 * sign-in waits. What they are worth is for {@link OAuthCallbacks} to say.
 */
@Component
@RequiredArgsConstructor
public final class SignInAccess {

    private final OAuthCallbacks callbacks;

    /** Whether a sign-in waits for a request like this one. */
    public boolean awaits(HttpServletRequest request) {
        return Objects.equals(request.getServletPath(), OAuthCallbacks.PATH) && callbacks.expected();
    }
}
