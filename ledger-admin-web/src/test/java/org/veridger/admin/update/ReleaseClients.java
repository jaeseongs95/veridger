// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.net.http.HttpClient;
import org.veridger.admin.app.LedgerAdminProperties;
import tools.jackson.databind.json.JsonMapper;

/** The release client of the product, put together by its configuration, for the tests that hand in their own HTTP client. */
public final class ReleaseClients {

    private ReleaseClients() {
    }

    public static GitHubReleaseClient client(LedgerAdminProperties properties, HttpClient http, JsonMapper mapper) {
        ReleaseDownloadConfiguration configuration = new ReleaseDownloadConfiguration();
        return new GitHubReleaseClient(properties, configuration.releaseDocuments(properties, http),
                configuration.releaseJars(properties, http), mapper);
    }
}
