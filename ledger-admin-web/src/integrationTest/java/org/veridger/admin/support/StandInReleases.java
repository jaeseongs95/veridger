// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import org.veridger.admin.update.ReleaseClient;
import org.veridger.admin.update.ReleaseInfo;
import org.veridger.release.SemVer;

/**
 * The published releases that the update check of the admin tests finds instead of those on GitHub: one release, older than
 * any build, so the installation is up to date and nothing is downloaded. The real client has tests of its own.
 */
final class StandInReleases implements ReleaseClient {

    private static final ReleaseInfo LATEST = new ReleaseInfo("v0.0.0", new SemVer(0, 0, 0),
            "https://releases.example.test/v0.0.0", List.of());

    @Override
    public ReleaseInfo fetchLatest() {
        return LATEST;
    }

    @Override
    public byte[] downloadBytes(URI url, long maxBytes) {
        throw new UnsupportedOperationException("the admin tests download no release: " + url);
    }

    @Override
    public void downloadToFile(URI url, Path target, long maxBytes) {
        throw new UnsupportedOperationException("the admin tests download no release: " + url);
    }
}
