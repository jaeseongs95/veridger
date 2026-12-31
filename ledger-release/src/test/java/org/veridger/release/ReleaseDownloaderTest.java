// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.net.http.HttpResponse.ResponseInfo;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.release.ReleaseDownloadException.Reason;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.Waits;

@VeridgerKind("UNIT")
class ReleaseDownloaderTest {

    private static final byte[] PAYLOAD = "verified-release-artifact-bytes".getBytes(StandardCharsets.UTF_8);

    private @Nullable HttpServer server;
    private String baseUrl = "";
    private final CountDownLatch testEnded = new CountDownLatch(1);

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> sendFixed(ex, PAYLOAD));
        server.createContext("/empty", ex -> sendFixed(ex, new byte[0]));
        server.createContext("/err404", ex -> sendEmpty(ex, 404));
        server.createContext("/err500", ex -> sendEmpty(ex, 500));
        server.createContext("/status204", ex -> sendEmpty(ex, 204));
        server.createContext("/redir-301", ex -> sendRedirect(ex, 301, "/ok"));
        server.createContext("/redir-302", ex -> sendRedirect(ex, 302, "/ok"));
        server.createContext("/redir-303", ex -> sendRedirect(ex, 303, "/ok"));
        server.createContext("/redir-307", ex -> sendRedirect(ex, 307, "/ok"));
        server.createContext("/redir-308", ex -> sendRedirect(ex, 308, "/ok"));
        server.createContext("/redir-abs", ex -> sendRedirect(ex, 302, baseUrl + "/ok"));
        server.createContext("/redir-evil-host", ex -> sendRedirect(ex, 302, "http://evil.example/ok"));
        server.createContext("/redir-userinfo", ex -> sendRedirect(ex, 302, "http://user:pass@127.0.0.1/ok"));
        server.createContext("/redir-no-loc", ex -> sendEmpty(ex, 302));
        server.createContext("/redir-blank-loc", ex -> sendRedirect(ex, 302, "   "));
        server.createContext("/redir-bad-loc", ex -> sendRedirect(ex, 302, "https://[::1"));
        server.createContext("/redir-dup-loc", ex -> {
            try (ex) {
                ex.getResponseHeaders().add("Location", "/ok");
                ex.getResponseHeaders().add("Location", "/empty");
                ex.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/redir-chain", ex -> {
            String path = ex.getRequestURI().getPath();
            int hop = Integer.parseInt(path.substring("/redir-chain/".length()));
            if (hop == 0) {
                sendRedirect(ex, 302, "/ok");
            } else {
                sendRedirect(ex, 302, "/redir-chain/" + (hop - 1));
            }
        });
        server.createContext("/chunked-big", ex -> {
            try (ex) {
                ex.sendResponseHeaders(200, 0);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
                }
            }
        });
        server.createContext("/trickle", this::sendTrickle);
        server.createContext("/slow-chain", this::sendSlowRedirect);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        testEnded.countDown();
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private static ReleaseDownloader loopbackDownloader(int maxRedirects) {
        return new ReleaseDownloader(directClient(), Set.of("127.0.0.1"), false, maxRedirects, Waits.STUCK);
    }

    /** A client that follows no redirect, as the downloader asks for; the downloader closes it. */
    private static HttpClient directClient() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Waits.STUCK).build();
    }

    private static void sendFixed(com.sun.net.httpserver.HttpExchange ex, byte[] body) throws IOException {
        try (ex) {
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static void sendEmpty(com.sun.net.httpserver.HttpExchange ex, int status) throws IOException {
        try (ex) {
            ex.sendResponseHeaders(status, -1);
        }
    }

    private static void sendRedirect(com.sun.net.httpserver.HttpExchange ex, int status, String location)
            throws IOException {
        try (ex) {
            ex.getResponseHeaders().add("Location", location);
            ex.sendResponseHeaders(status, -1);
        }
    }

    /** Sends the headers at once and then one byte every 20 ms for ten seconds, or until the client is gone or the test ends. */
    private void sendTrickle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
        try (ex) {
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                boolean ended = false;
                for (int i = 0; i < 500 && !ended; i++) {
                    out.write('x');
                    out.flush();
                    ended = testEnded.await(20, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Redirects to the next address of the chain after 200 ms, unless the test ends first; {@code /slow-chain/0} leads to the file. */
    private void sendSlowRedirect(com.sun.net.httpserver.HttpExchange ex) throws IOException {
        int hop = Integer.parseInt(ex.getRequestURI().getPath().substring("/slow-chain/".length()));
        try (ex) {
            if (!testEnded.await(200, TimeUnit.MILLISECONDS)) {
                sendRedirect(ex, 302, hop == 0 ? "/ok" : "/slow-chain/" + (hop - 1));
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7962")
    @Test
    @DisplayName("Redirects that each answer within the time limit, but not all of them together, are given up at the limit of the whole "
            + "download")
    void limitsTheTimeOfAllRedirectsTogether() {
        try (ReleaseDownloader downloader = new ReleaseDownloader(directClient(), Set.of("127.0.0.1"), false, 10,
                Duration.ofMillis(600))) {
            assertDownloadReason(() -> downloader.downloadBytes(URI.create(baseUrl + "/slow-chain/8"), 10_000), Reason.TIMEOUT);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7105")
    @Test
    @DisplayName("A body that keeps arriving slowly is given up at the time limit of the whole download and leaves no file")
    void limitsTheTimeOfTheWholeBody(@TempDir Path dir) {
        try (ReleaseDownloader downloader = new ReleaseDownloader(directClient(), Set.of("127.0.0.1"), false, 1,
                Duration.ofMillis(600))) {
            URI slow = URI.create(baseUrl + "/trickle");
            assertDownloadReason(() -> downloader.downloadBytes(slow, 10_000), Reason.TIMEOUT);
            assertDownloadReason(() -> downloader.downloadToFile(slow, dir.resolve("slow.jar")), Reason.TIMEOUT);
            assertThat(dir).isEmptyDirectory();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7106")
    @ParameterizedTest
    @ValueSource(strings = { "99999999999999999999", "9223372036854775808", "abc" })
    @DisplayName("A Content-Length that is no long is a refusal of the header and not an unchecked failure of the HTTP client")
    void refusesContentLengthThatTheClientCannotParse(String contentLength) throws IOException {
        try (ServerSocket raw = new ServerSocket()) {
            raw.bind(new InetSocketAddress("127.0.0.1", 0));
            CompletableFuture<Void> answered = CompletableFuture.runAsync(() -> answerOnce(raw, contentLength));
            try (ReleaseDownloader downloader = loopbackDownloader(0)) {
                URI url = URI.create("http://127.0.0.1:" + raw.getLocalPort() + "/a.jar");
                assertDownloadReason(() -> downloader.downloadBytes(url, 128), Reason.INVALID_CONTENT_LENGTH);
            }
            answered.join();
        }
    }

    private static void answerOnce(ServerSocket raw, String contentLength) {
        try (Socket client = raw.accept();
                BufferedReader request = new BufferedReader(
                        new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))) {
            assertThat(request.lines().takeWhile(line -> !line.isEmpty()).toList()).first().asString().startsWith("GET /a.jar ");
            client.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + contentLength + "\r\n\r\nbody")
                    .getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7107")
    @Test
    @DisplayName("Refuses a target below a directory link, also when a parent step follows the link, and writes nothing behind it")
    void refusesTargetsReachedThroughALink(@TempDir Path dir) throws Exception {
        Path outside = Files.createDirectories(dir.resolve("outside/inner"));
        Path inside = Files.createDirectory(dir.resolve("inside"));
        Path link = inside.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);

        try (ReleaseDownloader downloader = loopbackDownloader(0)) {
            URI url = URI.create(baseUrl + "/ok");
            String linked = "symbolic link or reparse point";
            Map<Path, String> reasons = Map.of(link.resolve("a.jar"), linked, link, linked,
                    link.resolve("../a.jar"), "steps back over a link");
            reasons.forEach((target, reason) -> assertThatThrownBy(() -> downloader.downloadToFile(url, target))
                        .as(target.toString())
                        .isInstanceOf(TargetWriteException.class)
                        .cause().isNotInstanceOf(NoSuchFileException.class).hasMessageContaining(reason));
        }
        assertThat(outside).isEmptyDirectory();
        assertThat(dir.resolve("outside/a.jar")).doesNotExist();
        assertThat(inside.resolve("a.jar")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7108")
    @ParameterizedTest
    @ValueSource(strings = { "NUL", "con.jar", "COM1.jar", "C:relative.jar", "..", "." })
    @DisplayName("Refuses a target that is a device name, a path relative to a drive, or no file name, before anything is requested")
    void refusesTargetsThatAreNoPlainFilePath(String target) {
        HttpClient unreachable = new StubFixedResponseClient(500, Map.of(), new byte[0]);
        try (ReleaseDownloader downloader = new ReleaseDownloader(unreachable, Set.of("github.com"), true, 0,
                Waits.STUCK)) {
            assertThatThrownBy(() -> downloader.downloadToFile(URI.create("https://github.com/a.jar"), Path.of(target)))
                    .isInstanceOf(TargetWriteException.class)
                    .hasMessage("download target is not a plain file path");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7109")
    @Test
    @DisplayName("Downloads bytes and files atomically, including replacing an existing file and leaving no sibling temp files")
    void downloadsBytesAndFilesAtomically(@TempDir Path dir) throws Exception {
        try (ReleaseDownloader downloader = loopbackDownloader(3)) {
            assertThat(downloader.downloadBytes(URI.create(baseUrl + "/ok"), 128)).isEqualTo(PAYLOAD);
            assertThat(downloader.downloadBytes(URI.create(baseUrl + "/empty"), 0)).isEmpty();

            Path target = dir.resolve("artifact.jar");
            downloader.downloadToFile(URI.create(baseUrl + "/ok"), target);
            assertThat(target).hasBinaryContent(PAYLOAD);

            downloader.downloadToFile(URI.create(baseUrl + "/empty"), target);
            assertThat(target).hasBinaryContent(new byte[0]);

            try (Stream<Path> entries = Files.list(dir)) {
                assertThat(entries.map(p -> p.getFileName().toString())).containsExactly("artifact.jar");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7110")
    @ParameterizedTest
    @ValueSource(strings = { "/redir-301", "/redir-302", "/redir-303", "/redir-307", "/redir-308", "/redir-abs" })
    @DisplayName("Follows allowed relative and absolute redirects across 301, 302, 303, 307, and 308")
    void followsAllowedRedirects(String path) throws Exception {
        try (ReleaseDownloader downloader = loopbackDownloader(3)) {
            assertThat(downloader.downloadBytes(URI.create(baseUrl + path), 128)).isEqualTo(PAYLOAD);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7111")
    @Test
    @DisplayName("Enforces redirect hop limit and rejects missing, blank, duplicate, malformed, disallowed-host, and userinfo redirects")
    void enforcesRedirectRules() throws Exception {
        try (ReleaseDownloader downloader = loopbackDownloader(2)) {
            assertThat(downloader.downloadBytes(URI.create(baseUrl + "/redir-chain/1"), 128)).isEqualTo(PAYLOAD);

            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/redir-chain/2"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .extracting(e -> ((ReleaseDownloadException) e).reason())
                    .isEqualTo(Reason.TOO_MANY_REDIRECTS);

            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/redir-evil-host"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .extracting(e -> ((ReleaseDownloadException) e).reason())
                    .isEqualTo(Reason.DISALLOWED_HOST);

            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/redir-userinfo"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .extracting(e -> ((ReleaseDownloadException) e).reason())
                    .isEqualTo(Reason.USER_INFO_FORBIDDEN);

            for (String path : List.of("/redir-no-loc", "/redir-blank-loc", "/redir-dup-loc")) {
                assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + path), 128))
                        .as(path)
                        .isInstanceOf(ReleaseDownloadException.class)
                        .extracting(e -> ((ReleaseDownloadException) e).reason())
                        .isEqualTo(Reason.MISSING_LOCATION);
            }

            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/redir-bad-loc"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .extracting(e -> ((ReleaseDownloadException) e).reason())
                    .isEqualTo(Reason.INVALID_URL);
        }
        try (ReleaseDownloader noHops = loopbackDownloader(0)) {
            assertThatThrownBy(() -> noHops.downloadBytes(URI.create(baseUrl + "/redir-302"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .extracting(e -> ((ReleaseDownloadException) e).reason())
                    .isEqualTo(Reason.TOO_MANY_REDIRECTS);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7112")
    @Test
    @DisplayName("Default HTTPS-only policy rejects http, non-443 ports, userinfo, opaque/relative URLs, disallowed hosts, and HTTPS-to-HTTP redirect downgrades")
    void enforcesHttpsOnlyPolicyAndBlocksDowngradeRedirect() {
        try (ReleaseDownloader strict = ReleaseDownloader.defaultDownloader()) {
            assertDownloadReason(() -> strict.downloadBytes(URI.create("/relative"), 128), Reason.INVALID_URL);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("mailto:ops@example.com"), 128), Reason.INVALID_URL);
            assertDownloadReason(() -> strict.downloadBytes(withoutTls("https://github.com/a.jar"), 128),
                    Reason.DISALLOWED_SCHEME);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("ftp://github.com/a.jar"), 128),
                    Reason.DISALLOWED_SCHEME);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("https://user:pass@github.com/a.jar"), 128),
                    Reason.USER_INFO_FORBIDDEN);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("https://github.com:8443/a.jar"), 128),
                    Reason.DISALLOWED_PORT);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("https://evil.github.com/a.jar"), 128),
                    Reason.DISALLOWED_HOST);
            assertDownloadReason(() -> strict.downloadBytes(URI.create("https:///no-host"), 128),
                    Reason.DISALLOWED_HOST);
        }

        HttpClient downgradeStub = new StubFixedResponseClient(302,
                Map.of("Location", List.of(withoutTls("https://github.com/downgraded.jar").toString())), new byte[0]);
        try (ReleaseDownloader downloader = new ReleaseDownloader(downgradeStub,
                Set.of("github.com"), true, 3, Waits.STUCK)) {
            assertDownloadReason(() -> downloader.downloadBytes(URI.create("https://github.com/release.jar"), 128),
                    Reason.DISALLOWED_SCHEME);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7113")
    @Test
    @DisplayName("Refuses non-200 HTTP statuses and malformed Content-Length headers")
    void refusesNon200AndMalformedContentLength() {
        try (ReleaseDownloader downloader = loopbackDownloader(2)) {
            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/err404"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .satisfies(e -> {
                        ReleaseDownloadException ex = (ReleaseDownloadException) e;
                        assertThat(ex.reason()).isEqualTo(Reason.HTTP_STATUS);
                        assertThat(ex.statusCode()).isEqualTo(404);
                    });
            assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/err500"), 128))
                    .isInstanceOf(ReleaseDownloadException.class)
                    .satisfies(e -> {
                        ReleaseDownloadException ex = (ReleaseDownloadException) e;
                        assertThat(ex.reason()).isEqualTo(Reason.HTTP_STATUS);
                        assertThat(ex.statusCode()).isEqualTo(500);
                    });
            assertDownloadReason(() -> downloader.downloadBytes(URI.create(baseUrl + "/status204"), 128),
                    Reason.HTTP_STATUS);
        }

        HttpClient badLengthStub = new StubFixedResponseClient(200,
                Map.of("Content-Length", List.of("not-a-number")), new byte[0]);
        HttpClient negativeLengthStub = new StubFixedResponseClient(200,
                Map.of("Content-Length", List.of("-5")), new byte[0]);
        HttpClient plusLengthStub = new StubFixedResponseClient(200,
                Map.of("Content-Length", List.of("+5")), new byte[0]);
        HttpClient conflictLengthStub = new StubFixedResponseClient(200,
                Map.of("Content-Length", List.of("5", "6")), new byte[0]);
        for (HttpClient stub : List.of(badLengthStub, negativeLengthStub, plusLengthStub, conflictLengthStub)) {
            try (ReleaseDownloader downloader = new ReleaseDownloader(stub,
                    Set.of("github.com"), true, 2, Waits.STUCK)) {
                assertDownloadReason(() -> downloader.downloadBytes(URI.create("https://github.com/a.jar"), 128),
                        Reason.INVALID_CONTENT_LENGTH);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7114")
    @Test
    @DisplayName("Enforces byte caps on what is read into memory, takes a file of any length, and leaves no part of a file that broke off")
    void capsOnlyWhatIsReadIntoMemory(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("big.jar");
        Objects.requireNonNull(server).createContext("/broken-off", ex -> {
            ex.sendResponseHeaders(200, PAYLOAD.length + 1L);
            ex.getResponseBody().write(PAYLOAD);
            ex.close();
        });
        try (ReleaseDownloader downloader = loopbackDownloader(2)) {
            assertDownloadReason(() -> downloader.downloadBytes(URI.create(baseUrl + "/ok"), 8),
                    Reason.SIZE_LIMIT_EXCEEDED);
            assertDownloadReason(() -> downloader.downloadBytes(URI.create(baseUrl + "/chunked-big"), 8),
                    Reason.SIZE_LIMIT_EXCEEDED);

            assertDownloadReason(() -> downloader.downloadToFile(URI.create(baseUrl + "/broken-off"), target),
                    Reason.NETWORK_ERROR);
            assertThat(dir).isEmptyDirectory();
            Files.writeString(target, "keep", StandardCharsets.UTF_8);
            assertDownloadReason(() -> downloader.downloadToFile(URI.create(baseUrl + "/broken-off"), target),
                    Reason.NETWORK_ERROR);
            assertThat(target).hasContent("keep");
            try (Stream<Path> entries = Files.list(dir)) {
                assertThat(entries.map(p -> p.getFileName().toString())).containsExactly("big.jar");
            }
        }

        // the length that a server names refuses no file: the digest of the signed list decides about it
        HttpClient terabyte = new StubFixedResponseClient(200, Map.of("Content-Length", List.of("1099511627776")), PAYLOAD);
        try (ReleaseDownloader downloader = new ReleaseDownloader(terabyte, Set.of("github.com"), true, 2, Waits.STUCK)) {
            downloader.downloadToFile(URI.create("https://github.com/large.jar"), target);
        }
        assertThat(target).hasBinaryContent(PAYLOAD);

        // Server declaring a smaller Content-Length than the actual body is still capped while streaming.
        HttpClient liarStub = new StubFixedResponseClient(200,
                Map.of("Content-Length", List.of("4")), "0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        try (ReleaseDownloader downloader = new ReleaseDownloader(liarStub,
                Set.of("github.com"), true, 2, Waits.STUCK)) {
            assertDownloadReason(() -> downloader.downloadBytes(URI.create("https://github.com/liar.jar"), 8),
                    Reason.SIZE_LIMIT_EXCEEDED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7115")
    @Test
    @DisplayName("Reports local destination failures as TargetWriteException distinct from ReleaseDownloadException")
    void reportsTargetWriteExceptionsDistinctly(@TempDir Path dir) throws Exception {
        try (ReleaseDownloader downloader = loopbackDownloader(2)) {
            Path directoryTarget = Files.createDirectory(dir.resolve("already-a-dir"));
            assertThatThrownBy(() -> downloader.downloadToFile(URI.create(baseUrl + "/ok"), directoryTarget))
                    .isInstanceOf(TargetWriteException.class)
                    .isNotInstanceOf(ReleaseDownloadException.class);

            Path missingParentTarget = dir.resolve("missing-parent/file.jar");
            assertThatThrownBy(() -> downloader.downloadToFile(URI.create(baseUrl + "/ok"), missingParentTarget))
                    .isInstanceOf(TargetWriteException.class)
                    .isNotInstanceOf(ReleaseDownloadException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8091")
    @Test
    @DisplayName("A target that the host would not let be replaced at the end, because the file has a second name, is refused before "
            + "anything is requested")
    void refusesATargetWithASecondNameBeforeTheRequest(@TempDir Path dir) throws Exception {
        try (DirectoryStream<Path> folder = Files.newDirectoryStream(dir)) {
            Assumptions.assumeFalse(folder instanceof SecureDirectoryStream, "this host does not tell the names of a file");
        }
        Path target = Files.writeString(dir.resolve("artifact.jar"), "installed");
        Path second = Files.createLink(dir.resolve("second.jar"), target);
        AtomicInteger requests = new AtomicInteger();
        Objects.requireNonNull(server).createContext("/counted", ex -> {
            requests.incrementAndGet();
            sendFixed(ex, PAYLOAD);
        });

        try (ReleaseDownloader downloader = loopbackDownloader(0)) {
            assertThatThrownBy(() -> downloader.downloadToFile(URI.create(baseUrl + "/counted"), target))
                    .isInstanceOf(TargetWriteException.class).hasMessage("download target is not a regular file");
        }
        assertThat(requests).hasValue(0);
        assertThat(second).hasContent("installed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7116")
    @Test
    @DisplayName("Validates constructor and method arguments strictly")
    void validatesConfigurationArguments() {
        try (HttpClient unreachable = new StubFixedResponseClient(500, Map.of(), new byte[0])) {
            assertThatThrownBy(() -> {
                try (ReleaseDownloader _ = new ReleaseDownloader(unreachable, Set.of(), true, 1, Duration.ofSeconds(1))) {
                    throw new AssertionError("expected IllegalArgumentException");
                }
            }).isInstanceOf(IllegalArgumentException.class).hasMessage("allowedHosts must not be empty");
            assertThatThrownBy(() -> {
                try (ReleaseDownloader _ = new ReleaseDownloader(unreachable, Set.of("  "), true, 1, Duration.ofSeconds(1))) {
                    throw new AssertionError("expected IllegalArgumentException");
                }
            }).isInstanceOf(IllegalArgumentException.class).hasMessage("allowedHosts must not contain blank entries");
            assertThatThrownBy(() -> {
                try (ReleaseDownloader _ = new ReleaseDownloader(unreachable, Set.of("github.com"), true, -1,
                        Duration.ofSeconds(1))) {
                    throw new AssertionError("expected IllegalArgumentException");
                }
            }).isInstanceOf(IllegalArgumentException.class).hasMessage("maxRedirects must not be negative");
            assertThatThrownBy(() -> {
                try (ReleaseDownloader _ = new ReleaseDownloader(unreachable, Set.of("github.com"), true, 1,
                        Duration.ofSeconds(-1))) {
                    throw new AssertionError("expected IllegalArgumentException");
                }
            }).isInstanceOf(IllegalArgumentException.class).hasMessage("requestTimeout must be positive");

            try (HttpClient autoRedirect = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
                assertThatThrownBy(() -> new ReleaseDownloader(autoRedirect, Set.of("github.com"), true, 1,
                        Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class)
                                .hasMessage("httpClient must use Redirect.NEVER");
            }

            try (ReleaseDownloader downloader = loopbackDownloader(1)) {
                assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/ok"), -1))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("maxBytes must be between 0 and ");
                assertThatThrownBy(() -> downloader.downloadBytes(URI.create(baseUrl + "/ok"), Integer.MAX_VALUE))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("maxBytes must be between 0 and ");
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws IOException;
    }

    /** An address that the policy allows but for its scheme: the same one over plain HTTP. */
    private static URI withoutTls(String https) {
        return URI.create(https.replaceFirst("^https:", "http:"));
    }

    private static void assertDownloadReason(ThrowingCall call, Reason expected) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ReleaseDownloadException.class)
                .extracting(e -> ((ReleaseDownloadException) e).reason())
                .isEqualTo(expected);
    }

    private static final class StubFixedResponseClient extends HttpClient {
        private final int status;
        private final HttpHeaders headers;
        private final byte[] body;

        StubFixedResponseClient(int status, Map<String, List<String>> headers, byte[] body) {
            this.status = status;
            this.headers = HttpHeaders.of(headers, (_, _) -> true);
            this.body = body;
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLParameters sslParameters() {
            return new SSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> responseHandler) {
            ResponseInfo info = new ResponseInfo() {
                @Override
                public int statusCode() {
                    return status;
                }

                @Override
                public HttpHeaders headers() {
                    return headers;
                }

                @Override
                public Version version() {
                    return Version.HTTP_1_1;
                }
            };
            BodySubscriber<T> subscriber = responseHandler.apply(info);
            AtomicBoolean delivered = new AtomicBoolean();
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                    if (delivered.compareAndSet(false, true)) {
                        if (body.length > 0) {
                            subscriber.onNext(List.of(ByteBuffer.wrap(body)));
                        }
                        subscriber.onComplete();
                    }
                }

                @Override
                public void cancel() {
                    delivered.set(true);
                }
            });
            T value = subscriber.getBody().toCompletableFuture().join();
            return new HttpResponse<>() {
                @Override
                public int statusCode() {
                    return status;
                }

                @Override
                public HttpRequest request() {
                    return request;
                }

                @Override
                public Optional<HttpResponse<T>> previousResponse() {
                    return Optional.empty();
                }

                @Override
                public HttpHeaders headers() {
                    return headers;
                }

                @Override
                public T body() {
                    return value;
                }

                @Override
                public Optional<SSLSession> sslSession() {
                    return Optional.empty();
                }

                @Override
                public URI uri() {
                    return request.uri();
                }

                @Override
                public Version version() {
                    return Version.HTTP_1_1;
                }
            };
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, BodyHandler<T> responseHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, BodyHandler<T> responseHandler,
                PushPromiseHandler<T> pushPromiseHandler) {
            throw new UnsupportedOperationException();
        }
    }
}
