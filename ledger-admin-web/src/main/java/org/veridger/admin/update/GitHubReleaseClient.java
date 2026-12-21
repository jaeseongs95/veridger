// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.release.SemVer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub Releases client backed by Spring's {@link RestClient}. Every download hop validates scheme, userinfo absence,
 * port, and host allowlist before following redirects so a compromised or misconfigured redirect can never perform SSRF.
 */
@Component
public final class GitHubReleaseClient implements ReleaseClient {

    private static final int MAX_REDIRECTS = 3;
    private static final int STREAM_BUFFER = 16_384;
    private static final int MAX_RELEASE_JSON_BYTES = 4 * 1024 * 1024;

    /** Raised when writing a downloaded release asset to its local destination fails. */
    static final class TargetWriteException extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        TargetWriteException(String message, IOException cause) {
            super(message, cause);
        }
    }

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

    private final RestClient client;
    private final JsonMapper mapper;
    private final URI latestUri;
    private final boolean requireHttps;
    private final Set<String> allowedHosts;

    public GitHubReleaseClient(LedgerAdminProperties properties, @Qualifier("updateRestClient") RestClient client,
            JsonMapper mapper) {
        this.client = client;
        this.mapper = mapper;
        LedgerAdminProperties.Update cfg = properties.update();
        String base = cfg.apiBaseUrl().endsWith("/")
                ? cfg.apiBaseUrl().substring(0, cfg.apiBaseUrl().length() - 1)
                : cfg.apiBaseUrl();
        this.latestUri = URI.create(base + "/repos/" + cfg.repository() + "/releases/latest");
        this.requireHttps = "https".equalsIgnoreCase(this.latestUri.getScheme());
        Set<String> hosts = new HashSet<>(cfg.allowedDownloadHosts());
        String apiHost = this.latestUri.getHost();
        if (apiHost != null) {
            hosts.add(apiHost.toLowerCase(Locale.ROOT));
        }
        this.allowedHosts = Set.copyOf(hosts);
    }

    @Override
    public ReleaseInfo fetchLatest() throws IOException {
        GitHubReleaseDto dto;
        try {
            dto = client.get().uri(latestUri)
                    .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                    .header(HttpHeaders.USER_AGENT, "Veridger-Admin-Updater")
                    .exchangeForRequiredValue((_, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (!status.is2xxSuccessful()) {
                            throw new IOException("release metadata request failed with HTTP " + status.value());
                        }
                        long contentLength = response.getHeaders().getContentLength();
                        if (contentLength > MAX_RELEASE_JSON_BYTES) {
                            throw new IOException("release metadata exceeds maximum allowed size");
                        }
                        byte[] raw = response.getBody().readNBytes(MAX_RELEASE_JSON_BYTES + 1);
                        if (raw.length > MAX_RELEASE_JSON_BYTES) {
                            throw new IOException("release metadata exceeded maximum allowed size while streaming");
                        }
                        try {
                            // the JSON value null reads as null (ObjectReader#readValue)
                            GitHubReleaseDto parsed = mapper.readerFor(GitHubReleaseDto.class)
                                    .<@Nullable GitHubReleaseDto>readValue(raw);
                            if (parsed == null) {
                                throw new IOException("latest release response is empty");
                            }
                            return parsed;
                        } catch (JacksonException malformed) {
                            throw new IOException("failed to parse latest release metadata", malformed);
                        }
                    });
        } catch (RestClientException e) {
            throw new IOException("failed to fetch latest release metadata", e);
        }
        if (dto.draft() || dto.prerelease()) {
            throw new IOException("latest release response is not a stable release");
        }
        String tag = dto.tag_name();
        if (tag == null) {
            throw new IOException("latest release tag is not a valid SemVer");
        }
        SemVer version = SemVer.parse(tag)
                .orElseThrow(() -> new IOException("latest release tag is not a valid SemVer"));
        List<ReleaseAsset> assets = new ArrayList<>();
        if (dto.assets() != null) {
            for (GitHubAssetDto item : dto.assets()) {
                if (item != null && item.name() != null && item.browser_download_url() != null) {
                    URI assetUri;
                    try {
                        assetUri = URI.create(item.browser_download_url().trim());
                    } catch (IllegalArgumentException invalid) {
                        throw new IOException("release asset has an invalid download URL", invalid);
                    }
                    assets.add(new ReleaseAsset(item.name(), assetUri, item.size()));
                }
            }
        }
        String htmlUrl = sanitizeHtmlUrl(dto.html_url());
        return new ReleaseInfo(tag, version, htmlUrl, assets);
    }

    @FunctionalInterface
    private interface OutputSupplier {
        OutputStream open() throws IOException;
    }

    @Override
    public byte[] downloadBytes(URI url, long maxBytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        downloadToOutput(url, () -> buffer, maxBytes);
        return buffer.toByteArray();
    }

    @Override
    public void downloadToFile(URI url, Path target, long maxBytes) throws IOException {
        downloadToOutput(url, () -> Files.newOutputStream(target), maxBytes);
    }

    private void downloadToOutput(URI url, OutputSupplier target, long maxBytes) throws IOException {
        URI current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateDownloadUri(current);
            URI next = fetchHop(current, target, maxBytes);
            if (next == null) {
                return;
            }
            current = current.resolve(next);
        }
        throw new IOException("too many redirects while downloading release asset");
    }

    /** Executes one HTTP GET hop; returns the redirect target URI if 3xx, or null when written to {@code target}. */
    private @Nullable URI fetchHop(URI uri, OutputSupplier target, long maxBytes) throws IOException {
        try {
            return client.get().uri(uri)
                    .header(HttpHeaders.USER_AGENT, "Veridger-Admin-Updater")
                    .exchange((_, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.is3xxRedirection()) {
                            URI location = response.getHeaders().getLocation();
                            if (location == null) {
                                throw new IOException("redirect response missing Location header");
                            }
                            return location;
                        }
                        if (!status.is2xxSuccessful()) {
                            throw new IOException("download failed with HTTP " + status.value());
                        }
                        long contentLength = response.getHeaders().getContentLength();
                        if (contentLength > maxBytes) {
                            throw new IOException("release asset exceeds maximum allowed size");
                        }
                        copyBounded(response.getBody(), target, maxBytes);
                        return null;
                    });
        } catch (RestClientException e) {
            if (e.getCause() instanceof TargetWriteException writeFailure) {
                throw writeFailure;
            }
            throw new IOException("failed to download release asset", e);
        }
    }

    private void validateDownloadUri(URI uri) throws IOException {
        if (!uri.isAbsolute()) {
            throw new IOException("download URL must be absolute");
        }
        String scheme = uri.getScheme();
        boolean schemeOk = requireHttps
                ? "https".equalsIgnoreCase(scheme)
                : ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme));
        if (!schemeOk) {
            throw new IOException("download URL scheme is not allowed");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IOException("download URL must not contain user information");
        }
        int port = uri.getPort();
        if (requireHttps && port != -1 && port != 443) {
            throw new IOException("download URL port is not allowed");
        }
        String host = uri.getHost();
        if (host == null || !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new IOException("download host is not in the configured allowlist");
        }
    }

    private static void copyBounded(InputStream in, OutputSupplier target, long maxBytes) throws IOException {
        long total = 0L;
        byte[] buffer = new byte[STREAM_BUFFER];
        OutputStream out;
        try {
            out = target.open();
        } catch (IOException e) {
            throw new TargetWriteException("could not open download target", e);
        }
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("release asset exceeded maximum allowed size while streaming");
                }
                try {
                    out.write(buffer, 0, read);
                } catch (IOException e) {
                    throw new TargetWriteException("could not write downloaded release asset", e);
                }
            }
        } catch (IOException | RuntimeException e) {
            try {
                out.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        try {
            out.close();
        } catch (IOException e) {
            throw new TargetWriteException("could not finish writing downloaded release asset", e);
        }
    }

    private static String sanitizeHtmlUrl(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            URI parsed = URI.create(raw.trim());
            String scheme = parsed.getScheme();
            return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && parsed.getRawUserInfo() == null ? parsed.toString() : "";
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }
}
