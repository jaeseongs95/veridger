// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.net.ProxySelector;
import java.net.http.HttpClient;
import org.springframework.stereotype.Component;

/** Opens the health probe of one run, on a direct, non-redirecting loopback {@link HttpClient} that the probe closes. */
@Component
public class HostUpdateHealthProbes {

    public SystemHostUpdateHealthProbe open() {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(ProxySelector.of(null))
                .connectTimeout(SystemHostUpdateHealthProbe.DEFAULT_TIMEOUT)
                .build();
        return new SystemHostUpdateHealthProbe(client, SystemHostUpdateHealthProbe.DEFAULT_TIMEOUT);
    }
}
