// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.WebAddress;
import org.veridger.release.ReleaseDownloader;
import org.veridger.release.SemVer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub Releases client on the {@link ReleaseDownloader} that the host updater uses too. The downloader makes every request
 * of this class, so the rules on the scheme, the port, the user information, the host, the redirects and the sizes are its
 * own; this class only reads the metadata of the release.
 */
@Component
public final class GitHubReleaseClient implements ReleaseClient {

    private static final long MAX_RELEASE_JSON_BYTES = 4L * 1024L * 1024L;

    /**
     * Typed projection of the GitHub Releases API response (no JSON tree model). The text of the release is not read: it is
     * not signed, so nothing of the update depends on it.
     */
    record GitHubReleaseDto(@Nullable String tag_name, @Nullable String html_url, boolean draft, boolean prerelease,
            @Nullable List<@Nullable GitHubAssetDto> assets) {
    }

    /** Typed projection of one GitHub release asset entry. */
    record GitHubAssetDto(@Nullable String name, @Nullable String browser_download_url, long size) {
    }

    private final JsonMapper mapper;
    private final URI latestUri;
    private final ReleaseDownloader documents;
    private final ReleaseDownloader jars;

    public GitHubReleaseClient(LedgerAdminProperties properties,
            @Qualifier("releaseDocuments") ReleaseDownloader documents, @Qualifier("releaseJars") ReleaseDownloader jars,
            JsonMapper mapper) {
        this.mapper = mapper;
        this.latestUri = ReleaseDownloadConfiguration.latestRelease(properties.update());
        this.documents = documents;
        this.jars = jars;
    }

    @Override
    public ReleaseInfo fetchLatest() throws IOException {
        GitHubReleaseDto dto = parsedRelease(documents.downloadBytes(latestUri, MAX_RELEASE_JSON_BYTES));
        if (dto.draft() || dto.prerelease()) {
            throw new IOException("latest release response is not a stable release");
        }
        String tag = dto.tag_name();
        if (tag == null) {
            throw new IOException("latest release tag is not a valid SemVer");
        }
        SemVer version = SemVer.parse(tag)
                .orElseThrow(() -> new IOException("latest release tag is not a valid SemVer"));
        return new ReleaseInfo(tag, version, sanitizeHtmlUrl(dto.html_url()), assetsOf(dto));
    }

    private GitHubReleaseDto parsedRelease(byte[] raw) throws IOException {
        try {
            // the JSON value null reads as null (ObjectReader#readValue)
            GitHubReleaseDto parsed = mapper.readerFor(GitHubReleaseDto.class).<@Nullable GitHubReleaseDto>readValue(raw);
            if (parsed == null) {
                throw new IOException("latest release response is empty");
            }
            return parsed;
        } catch (JacksonException malformed) {
            throw new IOException("failed to parse latest release metadata", malformed);
        }
    }

    /** The files of the release. A name that is listed twice is refused: which of the two files is meant is not known. */
    private static List<ReleaseAsset> assetsOf(GitHubReleaseDto dto) throws IOException {
        List<ReleaseAsset> assets = new ArrayList<>();
        if (dto.assets() == null) {
            return assets;
        }
        Set<String> names = new HashSet<>();
        for (GitHubAssetDto item : dto.assets()) {
            if (item == null || item.name() == null || item.browser_download_url() == null) {
                continue;
            }
            if (!names.add(item.name().toLowerCase(Locale.ROOT))) {
                throw new IOException("latest release lists a file name twice");
            }
            URI assetUri;
            try {
                assetUri = URI.create(item.browser_download_url().trim());
            } catch (IllegalArgumentException invalid) {
                throw new IOException("release asset has an invalid download URL", invalid);
            }
            assets.add(new ReleaseAsset(item.name(), assetUri, item.size()));
        }
        return assets;
    }

    @Override
    public byte[] downloadBytes(URI url, long maxBytes) throws IOException {
        return documents.downloadBytes(url, maxBytes);
    }

    @Override
    public void downloadToFile(URI url, Path target, long maxBytes) throws IOException {
        jars.downloadToFile(url, target, maxBytes);
    }

    private static String sanitizeHtmlUrl(@Nullable String raw) {
        return raw == null ? "" : WebAddress.requestTarget(raw.strip()).map(URI::toString).orElse("");
    }
}
