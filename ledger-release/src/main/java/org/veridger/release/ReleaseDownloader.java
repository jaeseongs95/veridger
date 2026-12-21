// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.veridger.release.ReleaseDownloadException.Reason;

/**
 * Downloads release assets over {@link HttpClient} with manual redirect validation and strict byte caps. Every hop
 * (initial URL and every redirect target) must match the configured scheme, port, userinfo absence, and host
 * allowlist. File downloads stream into a sibling temporary file created with {@code CREATE_NEW} and atomically
 * replace the target on success, deleting the temporary file on any error or size overflow.
 */
public final class ReleaseDownloader implements AutoCloseable {

    /** Default allowlist of HTTPS release asset hosts. */
    public static final Set<String> DEFAULT_ALLOWED_HOSTS = Set.of(
            "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com");

    /** Default maximum number of redirect hops followed per download. */
    public static final int DEFAULT_MAX_REDIRECTS = 5;

    /** Default TCP/TLS connection timeout. */
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(15);

    /** Default per-hop HTTP request/response timeout. */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private static final int STREAM_BUFFER_SIZE = 16_384;
    private static final int HTTP_OK = 200;
    private static final int HTTPS_PORT = 443;
    private static final long MAX_MEMORY_BYTES = Integer.MAX_VALUE - 8L;
    private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);
    private static final String USER_AGENT = "Veridger-Release-Downloader";

    private final HttpClient httpClient;
    private final boolean ownsClient;
    private final Set<String> allowedHosts;
    private final boolean requireHttps;
    private final int maxRedirects;
    private final Duration requestTimeout;

    /** Creates a strict HTTPS-only downloader restricted to {@link #DEFAULT_ALLOWED_HOSTS}. */
    public static ReleaseDownloader defaultDownloader() {
        return new ReleaseDownloader(DEFAULT_ALLOWED_HOSTS, true, DEFAULT_MAX_REDIRECTS,
                DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * Creates a downloader that builds and owns an {@link HttpClient} configured with
     * {@link HttpClient.Redirect#NEVER} and {@code connectTimeout}.
     */
    public ReleaseDownloader(Set<String> allowedHosts, boolean requireHttps, int maxRedirects,
            Duration connectTimeout, Duration requestTimeout) {
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        requirePositive(connectTimeout, "connectTimeout");
        this.allowedHosts = normalizeHosts(allowedHosts);
        this.requireHttps = requireHttps;
        this.maxRedirects = requireNonNegativeRedirects(maxRedirects);
        this.requestTimeout = requirePositive(Objects.requireNonNull(requestTimeout, "requestTimeout"),
                "requestTimeout");
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
        this.ownsClient = true;
    }

    /**
     * Creates a downloader backed by a caller-owned {@link HttpClient}. The client must use
     * {@link HttpClient.Redirect#NEVER} so every redirect target passes URL policy validation before it is contacted.
     */
    public ReleaseDownloader(HttpClient httpClient, Set<String> allowedHosts, boolean requireHttps,
            int maxRedirects, Duration requestTimeout) {
        Objects.requireNonNull(httpClient, "httpClient");
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("httpClient must use Redirect.NEVER");
        }
        this.httpClient = httpClient;
        this.ownsClient = false;
        this.allowedHosts = normalizeHosts(allowedHosts);
        this.requireHttps = requireHttps;
        this.maxRedirects = requireNonNegativeRedirects(maxRedirects);
        this.requestTimeout = requirePositive(Objects.requireNonNull(requestTimeout, "requestTimeout"),
                "requestTimeout");
    }

    /**
     * Downloads a small asset into memory while enforcing {@code maxBytes} against both {@code Content-Length}
     * and the streamed body.
     */
    public byte[] downloadBytes(URI url, long maxBytes) throws ReleaseDownloadException {
        if (maxBytes < 0 || maxBytes > MAX_MEMORY_BYTES) {
            throw new IllegalArgumentException("maxBytes must be between 0 and " + MAX_MEMORY_BYTES);
        }
        HttpResponse<InputStream> response = openOkResponse(url, maxBytes);
        try (InputStream body = response.body()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            readBounded(body, buffer, maxBytes);
            return buffer.toByteArray();
        } catch (ReleaseDownloadException failure) {
            throw failure;
        } catch (IOException closeFailure) {
            throw new ReleaseDownloadException(Reason.NETWORK_ERROR,
                    "failed to close release response stream", closeFailure);
        }
    }

    /**
     * Downloads an asset to {@code target} through a sibling temporary file created with {@code CREATE_NEW},
     * enforcing {@code maxBytes} against both {@code Content-Length} and the streamed body. The temporary file
     * is deleted on any failure or overflow, and local filesystem failures raise {@link TargetWriteException}.
     */
    public void downloadToFile(URI url, Path target, long maxBytes)
            throws ReleaseDownloadException, TargetWriteException {
        Objects.requireNonNull(target, "target");
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must not be negative");
        }
        HttpResponse<InputStream> response = openOkResponse(url, maxBytes);
        try (InputStream body = response.body()) {
            Path normalizedTarget = target.toAbsolutePath().normalize();
            ensureTargetWritableFile(normalizedTarget);
            writeTempAndMove(body, normalizedTarget, maxBytes);
        } catch (ReleaseDownloadException | TargetWriteException failure) {
            throw failure;
        } catch (IOException closeFailure) {
            throw new ReleaseDownloadException(Reason.NETWORK_ERROR,
                    "failed to close release response stream", closeFailure);
        }
    }

    @Override
    public void close() {
        if (ownsClient) {
            httpClient.close();
        }
    }

    private HttpResponse<InputStream> openOkResponse(@Nullable URI url, long maxBytes)
            throws ReleaseDownloadException {
        URI current = url;
        for (int hop = 0; hop <= maxRedirects; hop++) {
            URI valid = validateUri(current);
            HttpRequest request = HttpRequest.newBuilder(valid)
                    .GET()
                    .timeout(requestTimeout)
                    .header("User-Agent", USER_AGENT)
                    .build();
            HttpResponse<InputStream> response = send(request);
            int status = response.statusCode();
            if (REDIRECT_STATUSES.contains(status)) {
                if (hop == maxRedirects) {
                    ReleaseDownloadException failure = new ReleaseDownloadException(Reason.TOO_MANY_REDIRECTS,
                            "too many redirects while downloading release asset");
                    closeBody(response.body(), failure);
                    throw failure;
                }
                URI next;
                try {
                    next = resolveRedirect(valid, response);
                } catch (ReleaseDownloadException invalidRedirect) {
                    closeBody(response.body(), invalidRedirect);
                    throw invalidRedirect;
                }
                closeBody(response.body(), null);
                current = next;
                continue;
            }
            if (status != HTTP_OK) {
                ReleaseDownloadException failure = new ReleaseDownloadException(Reason.HTTP_STATUS, status,
                        "release download failed with HTTP " + status);
                closeBody(response.body(), failure);
                throw failure;
            }
            try {
                validateContentLength(response, maxBytes);
            } catch (ReleaseDownloadException invalidLength) {
                closeBody(response.body(), invalidLength);
                throw invalidLength;
            }
            return response;
        }
        throw new ReleaseDownloadException(Reason.TOO_MANY_REDIRECTS,
                "too many redirects while downloading release asset");
    }

    private HttpResponse<InputStream> send(HttpRequest request) throws ReleaseDownloadException {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ReleaseDownloadException(Reason.INTERRUPTED, "release download was interrupted", interrupted);
        } catch (IOException ioFailure) {
            throw new ReleaseDownloadException(Reason.NETWORK_ERROR, "failed to download release asset", ioFailure);
        }
    }

    private URI validateUri(@Nullable URI uri) throws ReleaseDownloadException {
        if (uri == null || !uri.isAbsolute() || uri.isOpaque()) {
            throw new ReleaseDownloadException(Reason.INVALID_URL, "download URL must be an absolute hierarchical URI");
        }
        String scheme = uri.getScheme();
        boolean schemeOk = requireHttps
                ? "https".equalsIgnoreCase(scheme)
                : ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme));
        if (!schemeOk) {
            throw new ReleaseDownloadException(Reason.DISALLOWED_SCHEME, "download URL scheme is not allowed");
        }
        if (uri.getRawUserInfo() != null) {
            throw new ReleaseDownloadException(Reason.USER_INFO_FORBIDDEN,
                    "download URL must not contain user information");
        }
        int port = uri.getPort();
        if (requireHttps && port != -1 && port != HTTPS_PORT) {
            throw new ReleaseDownloadException(Reason.DISALLOWED_PORT, "download URL port is not allowed");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank() || !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new ReleaseDownloadException(Reason.DISALLOWED_HOST,
                    "download host is not in the configured allowlist");
        }
        return uri;
    }

    private static URI resolveRedirect(URI current, HttpResponse<InputStream> response)
            throws ReleaseDownloadException {
        List<String> locations = response.headers().allValues("Location");
        if (locations.size() != 1) {
            throw new ReleaseDownloadException(Reason.MISSING_LOCATION,
                    "redirect response must include exactly one Location header");
        }
        String raw = locations.getFirst().strip();
        if (raw.isEmpty()) {
            throw new ReleaseDownloadException(Reason.MISSING_LOCATION, "redirect Location header is blank");
        }
        try {
            return current.resolve(URI.create(raw));
        } catch (IllegalArgumentException invalid) {
            throw new ReleaseDownloadException(Reason.INVALID_URL, "redirect Location header is not a valid URI",
                    invalid);
        }
    }

    private static void validateContentLength(HttpResponse<InputStream> response, long maxBytes)
            throws ReleaseDownloadException {
        List<String> values = response.headers().allValues("Content-Length");
        if (values.isEmpty()) {
            return;
        }
        long declared = -1L;
        for (String raw : values) {
            long parsed = parseNonNegativeLong(raw.strip());
            if (declared == -1L) {
                declared = parsed;
            } else if (declared != parsed) {
                throw new ReleaseDownloadException(Reason.INVALID_CONTENT_LENGTH,
                        "response contains conflicting Content-Length headers");
            }
        }
        if (declared > maxBytes) {
            throw new ReleaseDownloadException(Reason.SIZE_LIMIT_EXCEEDED,
                    "release asset exceeds maximum allowed size");
        }
    }

    private static long parseNonNegativeLong(String text) throws ReleaseDownloadException {
        if (text.isEmpty() || !allAsciiDigits(text)) {
            throw new ReleaseDownloadException(Reason.INVALID_CONTENT_LENGTH,
                    "response contains an invalid Content-Length header");
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException overflow) {
            throw new ReleaseDownloadException(Reason.INVALID_CONTENT_LENGTH,
                    "response contains an invalid Content-Length header", overflow);
        }
    }

    private static boolean allAsciiDigits(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static void readBounded(InputStream body, ByteArrayOutputStream out, long maxBytes)
            throws ReleaseDownloadException {
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        long total = 0L;
        while (true) {
            int read = readNext(body, buffer);
            if (read == -1) {
                return;
            }
            if (read > maxBytes - total) {
                throw new ReleaseDownloadException(Reason.SIZE_LIMIT_EXCEEDED,
                        "release asset exceeded maximum allowed size while streaming");
            }
            total += read;
            out.write(buffer, 0, read);
        }
    }

    private static void writeTempAndMove(InputStream body, Path target, long maxBytes)
            throws ReleaseDownloadException, TargetWriteException {
        Path parent = target.getParent();
        if (parent == null) {
            throw new TargetWriteException("download target has no parent directory",
                    new IOException("missing parent directory"));
        }
        Path tempFile = parent.resolve(".veridger-dl-" + UUID.randomUUID() + ".tmp");
        boolean moved = false;
        IOException primaryFailure = null;
        try {
            writeToTempFile(body, tempFile, maxBytes);
            moveIntoPlace(tempFile, target);
            moved = true;
        } catch (ReleaseDownloadException | TargetWriteException failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            if (!moved) {
                deleteTempFile(tempFile, primaryFailure);
            }
        }
    }

    private static void writeToTempFile(InputStream body, Path tempFile, long maxBytes)
            throws ReleaseDownloadException, TargetWriteException {
        OutputStream out;
        try {
            out = Files.newOutputStream(tempFile, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException openFailure) {
            throw new TargetWriteException("could not create temporary download file", openFailure);
        }
        try (OutputStream stream = out) {
            copyStream(body, stream, maxBytes);
        } catch (ReleaseDownloadException | TargetWriteException failure) {
            throw failure;
        } catch (IOException closeFailure) {
            throw new TargetWriteException("could not finish writing downloaded release asset", closeFailure);
        }
    }

    private static void copyStream(InputStream body, OutputStream out, long maxBytes)
            throws ReleaseDownloadException, TargetWriteException {
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        long total = 0L;
        while (true) {
            int read = readNext(body, buffer);
            if (read == -1) {
                return;
            }
            if (read > maxBytes - total) {
                throw new ReleaseDownloadException(Reason.SIZE_LIMIT_EXCEEDED,
                        "release asset exceeded maximum allowed size while streaming");
            }
            total += read;
            try {
                out.write(buffer, 0, read);
            } catch (IOException writeFailure) {
                throw new TargetWriteException("could not write downloaded release asset", writeFailure);
            }
        }
    }

    private static int readNext(InputStream body, byte[] buffer) throws ReleaseDownloadException {
        try {
            return body.read(buffer);
        } catch (IOException readFailure) {
            throw new ReleaseDownloadException(Reason.NETWORK_ERROR,
                    "failed while reading release asset stream", readFailure);
        }
    }

    private static void ensureTargetWritableFile(Path target) throws TargetWriteException {
        Path parent = target.getParent();
        if (parent == null) {
            throw new TargetWriteException("download target has no parent directory",
                    new IOException("missing parent directory"));
        }
        if (!Files.isDirectory(parent)) {
            throw new TargetWriteException("download target parent directory does not exist",
                    new IOException("parent is not a directory"));
        }
        BasicFileAttributes attrs = readExistingAttributes(target);
        if (attrs != null && (attrs.isSymbolicLink() || attrs.isDirectory() || !attrs.isRegularFile())) {
            throw new TargetWriteException("download target is not a regular file",
                    new IOException("target is a directory, link, or special file"));
        }
    }

    private static @Nullable BasicFileAttributes readExistingAttributes(Path target) throws TargetWriteException {
        try {
            return Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException readFailure) {
            throw new TargetWriteException("could not inspect download target", readFailure);
        }
    }

    private static void moveIntoPlace(Path tempFile, Path target) throws TargetWriteException {
        try {
            Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            try {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException fallbackFailure) {
                fallbackFailure.addSuppressed(unsupported);
                throw new TargetWriteException("could not move downloaded release asset into place", fallbackFailure);
            }
        } catch (IOException moveFailure) {
            throw new TargetWriteException("could not move downloaded release asset into place", moveFailure);
        }
    }

    private static void deleteTempFile(Path tempFile, @Nullable IOException primaryFailure) {
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException deleteFailure) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(deleteFailure);
            } else {
                throw new UncheckedIOException("could not delete temporary download file", deleteFailure);
            }
        }
    }

    private static void closeBody(InputStream body, @Nullable ReleaseDownloadException primary)
            throws ReleaseDownloadException {
        try {
            body.close();
        } catch (IOException closeFailure) {
            if (primary != null) {
                primary.addSuppressed(closeFailure);
            } else {
                throw new ReleaseDownloadException(Reason.NETWORK_ERROR,
                        "failed to close release response stream", closeFailure);
            }
        }
    }

    private static Set<String> normalizeHosts(Set<? extends @Nullable String> hosts) {
        Objects.requireNonNull(hosts, "allowedHosts");
        if (hosts.isEmpty()) {
            throw new IllegalArgumentException("allowedHosts must not be empty");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String host : hosts) {
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("allowedHosts must not contain blank entries");
            }
            normalized.add(host.strip().toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(normalized);
    }

    private static int requireNonNegativeRedirects(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("maxRedirects must not be negative");
        }
        return value;
    }

    private static Duration requirePositive(Duration value, String name) {
        if (value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
