// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.util.List;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.SemVer;

/**
 * Metadata of one published Veridger release fetched from the release feed. None of it is signed: the schema version the
 * release needs is read from its signed {@code SHA256SUMS} (see {@link ChecksumVerifier#requiredSchema}), never from here.
 */
public record ReleaseInfo(String tagName, SemVer version, String htmlUrl, List<ReleaseAsset> assets) {

    public ReleaseInfo {
        assets = List.copyOf(assets);
    }
}
