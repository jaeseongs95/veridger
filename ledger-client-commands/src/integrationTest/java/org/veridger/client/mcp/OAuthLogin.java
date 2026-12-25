// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.net.URI;
import org.veridger.commandline.CommandCall;

/** A provider with the call that it signs in for. */
record OAuthLogin(OAuthAccessTokenProvider provider, CommandCall call) {

    String login(URI resource) {
        return provider.login(call, resource);
    }
}
