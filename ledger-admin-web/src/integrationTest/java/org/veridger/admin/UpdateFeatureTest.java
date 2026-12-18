// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.View;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.update.ChecksumVerifier;
import org.veridger.admin.update.FileUpdateQueue;
import org.veridger.admin.update.GitHubReleaseClient;
import org.veridger.admin.update.ReleaseSignatureVerifier;
import org.veridger.admin.update.SchemaVersionSource;
import org.veridger.admin.update.SemVer;
import org.veridger.admin.update.TestSshSignatures;
import org.veridger.admin.update.UpdateService;
import org.veridger.admin.update.UpdateStatus;
import org.veridger.testing.TestOwners;

/**
 * Verifies the Admin Web self-update feature: SemVer comparison, SHA256SUMS verification, SSRF host-allowlist blocking,
 * schema-migration safety blocking, atomic staging of {@code request.properties}, rollback status rendering, and CSRF /
 * owner-session protection on {@code /updates} and {@code /updates/apply}.
 */
@AdminTest
class UpdateFeatureTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ThymeleafViewResolver viewResolver;
    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private tools.jackson.databind.json.JsonMapper mapper;

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static final java.security.KeyPair TEST_RELEASE_KEY = TestSshSignatures.newKey();

    /** The verifier of the tests: it trusts the key of the test, because the private release key is not in any test. */
    private static ChecksumVerifier signedByTestKey() {
        return new ChecksumVerifier(new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(TEST_RELEASE_KEY)));
    }

    private static byte[] signature(String sums) {
        return TestSshSignatures.sign(TEST_RELEASE_KEY, sums.getBytes(StandardCharsets.UTF_8));
    }

    private static SchemaVersionSource schema(int version) {
        return () -> version;
    }

    private static LedgerAdminProperties props(String apiBaseUrl, Path updateDir, String currentVersion) {
        return new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789",
                List.of("127.0.0.1", "localhost"),
                org.springframework.util.unit.DataSize.ofKilobytes(64),
                updateDir.resolve("jdbc-driver.yaml"), updateDir.resolve("drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                org.veridger.admin.app.SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", apiBaseUrl,
                        List.of("127.0.0.1", "localhost"), updateDir, Duration.ofSeconds(5),
                        currentVersion, updateDir.resolve(".schema-updates")));
    }

    private static final RestClient SHARED_REST_CLIENT = buildTestRestClient();

    private static RestClient testRestClient() {
        return SHARED_REST_CLIENT;
    }

    private static RestClient buildTestRestClient() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder()
                        .version(java.net.http.HttpClient.Version.HTTP_1_1)
                        .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(factory).build();
    }

    private HttpServer startReleaseServer(AtomicReference<String> releaseJson, Map<String, byte[]> files)
            throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/repos/jaeseongs95/veridger/releases/latest", exchange -> {
            byte[] body = releaseJson.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        http.createContext("/download/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring("/download/".length());
            byte[] data = files.get(name);
            if (data == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        });
        http.start();
        this.server = http;
        return http;
    }

    @Test
    @DisplayName("UPD-01: UpdateService verifies SHA256SUMS and atomically stages server JARs + request.properties")
    void upd01_verifyAndStageHappyPath(@TempDir Path tempDir) throws Exception {
        byte[] cliBytes = "cli-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        byte[] mcpBytes = "mcp-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        byte[] adminBytes = "admin-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        String sums = "# veridger-release v4.1.1\n" + sha256Hex(cliBytes) + "  ledger-cli.jar\n"
                + sha256Hex(mcpBytes) + "  ledger-mcp-server.jar\n"
                + sha256Hex(adminBytes) + "  ledger-admin-web.jar\n";
        Map<String, byte[]> files = Map.of(
                "ledger-cli.jar", cliBytes,
                "ledger-mcp-server.jar", mcpBytes,
                "ledger-admin-web.jar", adminBytes,
                "SHA256SUMS", sums.getBytes(StandardCharsets.UTF_8),
                "SHA256SUMS.sig", signature(sums));
        AtomicReference<String> json = new AtomicReference<>("");
        HttpServer http = startReleaseServer(json, files);
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        json.set("""
                {
                  "tag_name": "v4.1.1",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.1",
                  "body": "Patch release. Schema-Version: V11",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {"name":"ledger-cli.jar","browser_download_url":"%s/download/ledger-cli.jar","size":13},
                    {"name":"ledger-mcp-server.jar","browser_download_url":"%s/download/ledger-mcp-server.jar","size":13},
                    {"name":"ledger-admin-web.jar","browser_download_url":"%s/download/ledger-admin-web.jar","size":15},
                    {"name":"SHA256SUMS","browser_download_url":"%s/download/SHA256SUMS","size":260},
                    {"name":"SHA256SUMS.sig","browser_download_url":"%s/download/SHA256SUMS.sig","size":300}
                  ]
                }
                """.formatted(base, base, base, base, base));

        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), fixed);

        UpdateService.UpdateView before = service.inspect();
        assertThat(before.availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        assertThat(before.canApply()).isTrue();
        assertThat(before.latestVersion()).isEqualTo("4.1.1");

        UpdateService.ApplyResult result = service.applyLatest(TestOwners.OWNER);
        assertThat(result.accepted()).isTrue();
        assertThat(result.flashKey()).isEqualTo("updates.flash.queued");

        Path requestFile = updateDir.resolve("request.properties");
        assertThat(requestFile).isRegularFile();
        assertThat(updateDir.resolve("staged/ledger-cli.jar")).hasBinaryContent(cliBytes);
        assertThat(updateDir.resolve("staged/ledger-mcp-server.jar")).hasBinaryContent(mcpBytes);
        assertThat(updateDir.resolve("staged/ledger-admin-web.jar")).hasBinaryContent(adminBytes);
        assertThat(updateDir.resolve("staged/SHA256SUMS")).isRegularFile();

        Properties req = new Properties();
        try (var reader = Files.newBufferedReader(requestFile, StandardCharsets.UTF_8)) {
            req.load(reader);
        }
        assertThat(req.getProperty("targetVersion")).isEqualTo("4.1.1");
        assertThat(req.getProperty("sha256.ledger-cli.jar")).isEqualTo(sha256Hex(cliBytes));

        // Second apply while pending is rejected cleanly
        UpdateService.ApplyResult second = service.applyLatest(TestOwners.OWNER);
        assertThat(second.accepted()).isFalse();
        assertThat(second.flashKey()).isEqualTo("updates.error.alreadyPending");
    }

    @Test
    @DisplayName("UPD-02: Tampered JAR fails SHA-256 verification and stages nothing")
    void upd02_checksumMismatchFailsClosed(@TempDir Path tempDir) throws Exception {
        byte[] goodCli = "cli-good".getBytes(StandardCharsets.UTF_8);
        byte[] tamperedCli = "cli-TAMPERED".getBytes(StandardCharsets.UTF_8);
        byte[] mcpBytes = "mcp".getBytes(StandardCharsets.UTF_8);
        byte[] adminBytes = "admin".getBytes(StandardCharsets.UTF_8);
        String sums = "# veridger-release v4.1.2\n" + sha256Hex(goodCli) + "  ledger-cli.jar\n"
                + sha256Hex(mcpBytes) + "  ledger-mcp-server.jar\n"
                + sha256Hex(adminBytes) + "  ledger-admin-web.jar\n";
        Map<String, byte[]> files = Map.of(
                "ledger-cli.jar", tamperedCli,
                "ledger-mcp-server.jar", mcpBytes,
                "ledger-admin-web.jar", adminBytes,
                "SHA256SUMS", sums.getBytes(StandardCharsets.UTF_8),
                "SHA256SUMS.sig", signature(sums));
        AtomicReference<String> json = new AtomicReference<>("");
        HttpServer http = startReleaseServer(json, files);
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        json.set("""
                {
                  "tag_name": "v4.1.2",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.2",
                  "body": "Patch",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {"name":"ledger-cli.jar","browser_download_url":"%s/download/ledger-cli.jar","size":12},
                    {"name":"ledger-mcp-server.jar","browser_download_url":"%s/download/ledger-mcp-server.jar","size":3},
                    {"name":"ledger-admin-web.jar","browser_download_url":"%s/download/ledger-admin-web.jar","size":5},
                    {"name":"SHA256SUMS","browser_download_url":"%s/download/SHA256SUMS","size":260},
                    {"name":"SHA256SUMS.sig","browser_download_url":"%s/download/SHA256SUMS.sig","size":300}
                  ]
                }
                """.formatted(base, base, base, base, base));

        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), Clock.systemUTC());

        UpdateService.ApplyResult result = service.applyLatest(TestOwners.OWNER);
        assertThat(result.accepted()).isFalse();
        assertThat(result.flashKey()).isEqualTo("updates.error.checksumFailed");
        assertThat(updateDir.resolve("request.properties")).doesNotExist();
    }

    /**
     * Applies release 4.1.1 whose assets are the three jars and the given SHA256SUMS; the signature asset is listed when
     * {@code listSignature} is set, and the server holds it only when {@code signatureBytes} is not null.
     */
    private UpdateService.ApplyResult applyWithSignature(Path updateDir, String sums, boolean listSignature,
            byte[] signatureBytes, ChecksumVerifier verifier) throws Exception {
        Map<String, byte[]> files = new java.util.HashMap<>();
        files.put("ledger-cli.jar", "cli".getBytes(StandardCharsets.UTF_8));
        files.put("ledger-mcp-server.jar", "mcp".getBytes(StandardCharsets.UTF_8));
        files.put("ledger-admin-web.jar", "admin".getBytes(StandardCharsets.UTF_8));
        files.put("SHA256SUMS", sums.getBytes(StandardCharsets.UTF_8));
        if (signatureBytes != null) {
            files.put("SHA256SUMS.sig", signatureBytes);
        }
        AtomicReference<String> json = new AtomicReference<>("");
        HttpServer http = startReleaseServer(json, files);
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        String signatureAsset = listSignature
                ? ",{\"name\":\"SHA256SUMS.sig\",\"browser_download_url\":\"" + base + "/download/SHA256SUMS.sig\",\"size\":300}"
                : "";
        json.set("{\"tag_name\":\"v4.1.1\",\"html_url\":\"https://github.com/jaeseongs95/veridger/releases/tag/v4.1.1\","
                + "\"body\":\"Schema-Version: V11\",\"draft\":false,\"prerelease\":false,\"assets\":["
                + "{\"name\":\"ledger-cli.jar\",\"browser_download_url\":\"" + base + "/download/ledger-cli.jar\",\"size\":3},"
                + "{\"name\":\"ledger-mcp-server.jar\",\"browser_download_url\":\"" + base + "/download/ledger-mcp-server.jar\",\"size\":3},"
                + "{\"name\":\"ledger-admin-web.jar\",\"browser_download_url\":\"" + base + "/download/ledger-admin-web.jar\",\"size\":5},"
                + "{\"name\":\"SHA256SUMS\",\"browser_download_url\":\"" + base + "/download/SHA256SUMS\",\"size\":260}"
                + signatureAsset + "]}");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, schema(11), testRestClient(), mapper),
                verifier, new FileUpdateQueue(p), Clock.systemUTC());
        return service.applyLatest(TestOwners.OWNER);
    }

    @Test
    @DisplayName("UPD-SIG-01: a release without the signature, with a signature that is missing, forged, of another key, "
            + "of other contents or of the test key under the pinned release key stages nothing, and no jar is downloaded")
    void upd07_unsignedOrForgedReleaseStagesNothing(@TempDir Path tempDir) throws Exception {
        String sums = "# veridger-release v4.1.1\n" + sha256Hex("cli".getBytes(StandardCharsets.UTF_8)) + "  ledger-cli.jar\n"
                + sha256Hex("mcp".getBytes(StandardCharsets.UTF_8)) + "  ledger-mcp-server.jar\n"
                + sha256Hex("admin".getBytes(StandardCharsets.UTF_8)) + "  ledger-admin-web.jar\n";
        byte[] genuine = signature(sums);
        byte[] forged = genuine.clone();
        forged[forged.length / 2] = (byte) (forged[forged.length / 2] == 'A' ? 'B' : 'A');
        byte[] otherKey = TestSshSignatures.sign(TestSshSignatures.newKey(), sums.getBytes(StandardCharsets.UTF_8));
        byte[] otherContents = signature(sums + sha256Hex(new byte[0]) + "  extra.jar\n");
        byte[] otherNamespace = TestSshSignatures.sign(TEST_RELEASE_KEY, "other", "sha512", sums.getBytes(StandardCharsets.UTF_8));
        String olderRelease = sums.replace("v4.1.1", "v4.1.0");
        String noReleaseLine = sums.substring(sums.indexOf('\n') + 1);
        record Case(String name, boolean listed, byte[] served, ChecksumVerifier verifier) {
        }
        List<Case> cases = List.of(
                new Case("no signature asset", false, null, signedByTestKey()),
                new Case("listed but not downloadable", true, null, signedByTestKey()),
                new Case("empty", true, new byte[0], signedByTestKey()),
                new Case("garbage", true, "garbage".getBytes(StandardCharsets.US_ASCII), signedByTestKey()),
                new Case("forged", true, forged, signedByTestKey()),
                new Case("other key", true, otherKey, signedByTestKey()),
                new Case("other contents", true, otherContents, signedByTestKey()),
                new Case("other namespace", true, otherNamespace, signedByTestKey()),
                new Case("pinned release key", true, genuine, new ChecksumVerifier()));
        for (Case each : cases) {
            Path updateDir = tempDir.resolve(each.name().replace(' ', '-'));
            UpdateService.ApplyResult result = applyWithSignature(updateDir, sums, each.listed(), each.served(), each.verifier());
            assertThat(result.accepted()).as(each.name()).isFalse();
            assertThat(result.flashKey()).as(each.name()).isEqualTo("updates.error.signatureFailed");
            assertThat(updateDir.resolve("request.properties")).as(each.name()).doesNotExist();
            assertThat(updateDir.resolve("staged")).as(each.name()).doesNotExist();
            stopServer();
        }
        // the files and the signature of an older release, put into this one (a rollback), and a manifest that names no release
        for (String manifest : List.of(olderRelease, noReleaseLine, sums.replace("# veridger-release", "#veridger-release"))) {
            Path updateDir = tempDir.resolve("manifest-" + Math.abs(manifest.hashCode()));
            UpdateService.ApplyResult result = applyWithSignature(updateDir, manifest, true, signature(manifest), signedByTestKey());
            assertThat(result.accepted()).as(manifest).isFalse();
            assertThat(result.flashKey()).as(manifest).isEqualTo("updates.error.signatureFailed");
            assertThat(updateDir.resolve("request.properties")).as(manifest).doesNotExist();
            stopServer();
        }
        // and the same release with the signature of the key that the service trusts is staged
        Path accepted = tempDir.resolve("accepted");
        assertThat(applyWithSignature(accepted, sums, true, genuine, signedByTestKey()).accepted()).isTrue();
        assertThat(accepted.resolve("request.properties")).isRegularFile();
    }

    @Test
    @DisplayName("UPD-03: Major version upgrade or higher Schema-Version blocks one-click update")
    void upd03_schemaMigrationBlocksOneClickUpdate(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> json = new AtomicReference<>("""
                {
                  "tag_name": "v4.2.0",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.2.0",
                  "body": "Requires Schema-Version: V12",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = startReleaseServer(json, Map.of());
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), Clock.systemUTC());

        UpdateService.UpdateView view = service.inspect();
        assertThat(view.availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);
        assertThat(view.canApply()).isFalse();

        UpdateService.ApplyResult apply = service.applyLatest(TestOwners.OWNER);
        assertThat(apply.accepted()).isFalse();
        assertThat(apply.flashKey()).isEqualTo("updates.error.schemaRequired");
        assertThat(updateDir.resolve("request.properties")).doesNotExist();
    }

    @Test
    @DisplayName("UPD-03: A provisioned host may stage a schema update until recovery is required")
    void configuredHostAllowsSchemaUpdatesUntilRecoveryIsRequired(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> json = new AtomicReference<>("""
                {
                  "tag_name": "v4.2.0",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.2.0",
                  "body": "Requires Schema-Version: V12",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = startReleaseServer(json, Map.of());
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        var properties = props(base, tempDir, "4.1.0");
        var service = new UpdateService(properties, schema(11), new GitHubReleaseClient(properties, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(properties), Clock.systemUTC());

        Files.createFile(properties.update().schemaMigrationMarker());
        assertThat(service.inspect().canApply()).isTrue();

        Files.writeString(tempDir.resolve("status.properties"), "state=RECOVERY_REQUIRED\ntargetVersion=4.2.0\n");
        assertThat(service.inspect().canApply()).isFalse();
        assertThat(service.applyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.queue.RECOVERY_REQUIRED");
        assertThat(tempDir.resolve("request.properties")).doesNotExist();
    }

    @Test
    @DisplayName("UPD-04: SSRF protection rejects external hosts, HTTPS-to-HTTP downgrade, schema overflow, and malformed asset URLs")
    void upd04_ssrfDownloadHostRejected(@TempDir Path tempDir) throws Exception {
        LedgerAdminProperties p = props("https://api.github.com", tempDir.resolve("update"), "4.1.0");
        GitHubReleaseClient client = new GitHubReleaseClient(p, schema(11), testRestClient(), mapper);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> client.downloadBytes(URI.create("https://169.254.169.254/latest/meta-data/"), 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("allowlist");
        // HTTPS API base refuses plaintext HTTP download downgrade even for an allowed host
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> client.downloadBytes(URI.create("http://localhost/ledger-cli.jar"), 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("scheme");
        assertThat(SemVer.parse("v4.1.0")).isPresent();
        assertThat(SemVer.parse("v4.1.0-rc1")).isEmpty();

        // Schema-Version integer overflow fails closed (blocks one-click update)
        AtomicReference<String> overflowJson = new AtomicReference<>("""
                {
                  "tag_name": "v4.1.9",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.9",
                  "body": "Schema-Version: V99999999999999999999",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = startReleaseServer(overflowJson, Map.of());
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        LedgerAdminProperties localProps = props(base, tempDir.resolve("overflow"), "4.1.0");
        UpdateService service = new UpdateService(localProps, schema(11), new GitHubReleaseClient(localProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(localProps), Clock.systemUTC());
        assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);

        // Malformed asset URL degrades gracefully to CHECK_FAILED instead of uncaught exception (fresh instance bypasses 5-min cache)
        overflowJson.set("""
                {
                  "tag_name": "v4.1.9",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.9",
                  "body": "Schema-Version: V11",
                  "draft": false,
                  "prerelease": false,
                  "assets": [{"name":"ledger-cli.jar","browser_download_url":"http://[::1","size":10}]
                }
                """);
        UpdateService freshService = new UpdateService(localProps, schema(11), new GitHubReleaseClient(localProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(localProps), Clock.systemUTC());
        assertThat(freshService.inspect().availability()).isEqualTo(UpdateService.Availability.CHECK_FAILED);
    }

    @Test
    @DisplayName("UPD-06: inspect() caches release metadata for 5 minutes via injected Clock while applyLatest() always fetches live")
    void upd06_inspectCacheTtlAndApplyBypass(@TempDir Path tempDir) throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        AtomicReference<String> json = new AtomicReference<>("""
                {
                  "tag_name": "v4.2.1",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.2.1",
                  "body": "Schema-Version: V12",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/repos/jaeseongs95/veridger/releases/latest", ex -> {
            hits.incrementAndGet();
            byte[] body = json.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        http.start();
        try {
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            LedgerAdminProperties p = props(base, tempDir.resolve("cache"), "4.2.0");

            AtomicReference<java.time.Instant> now = new AtomicReference<>(java.time.Instant.parse("2026-11-26T00:00:00Z"));
            Clock mutableClock = new Clock() {
                @Override
                public java.time.ZoneId getZone() {
                    return java.time.ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(java.time.ZoneId zone) {
                    return this;
                }

                @Override
                public java.time.Instant instant() {
                    return now.get();
                }
            };
            UpdateService service = new UpdateService(p, schema(12), new GitHubReleaseClient(p, schema(12), testRestClient(), mapper),
                    signedByTestKey(), new FileUpdateQueue(p), mutableClock);

            // First inspect fetches once; second inspect within 5 minutes hits cache
            assertThat(service.inspect().latestVersion()).isEqualTo("4.2.1");
            assertThat(service.inspect().latestVersion()).isEqualTo("4.2.1");
            assertThat(hits.get()).isEqualTo(1);

            // Advancing clock past 5 minutes expires cache and re-fetches
            now.set(now.get().plus(java.time.Duration.ofMinutes(5).plusSeconds(1)));
            assertThat(service.inspect().latestVersion()).isEqualTo("4.2.1");
            assertThat(hits.get()).isEqualTo(2);

            // applyLatest always bypasses cache and performs a live fetch
            service.applyLatest(TestOwners.OWNER);
            assertThat(hits.get()).isEqualTo(3);
        } finally {
            http.stop(0);
        }
    }

    @Test
    @DisplayName("UPD-05: /updates and POST /updates/apply enforce owner authentication, CSRF, and render EN/KO")
    void upd05_webEndpointSecurityAndRendering() throws Exception {
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.form("/updates/apply", Form.of(), anonymous.csrfOf("/login"))
                .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        Browser browser = Browser.signedIn(mvc);
        String enHtml = browser.perform(browser.get("/updates").header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("System updates", "Host updater status", "jaeseongs95/veridger");

        String koHtml = browser.perform(browser.get("/updates").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("시스템 업데이트", "호스트 업데이터 상태");

        // Non-idle queue timestamp uses <time datetime="..."> for browser time-zone localization
        MvcResult updatesResult = browser.perform(browser.get("/updates")).andExpect(status().isOk()).andReturn();
        Map<String, Object> updatesModel = new LinkedHashMap<>(updatesResult.getModelAndView().getModel());
        UpdateService.UpdateView originalCheck = (UpdateService.UpdateView) updatesModel.get("update");
        updatesModel.put("update", new UpdateService.UpdateView(
                originalCheck.currentVersion(), originalCheck.currentSchemaVersion(), originalCheck.repository(),
                originalCheck.availability(), originalCheck.latestVersion(), originalCheck.releaseUrl(),
                originalCheck.requiredSchemaVersion(), originalCheck.canApply(),
                new UpdateStatus(UpdateStatus.State.ROLLED_BACK, "4.1.2", "2026-11-26T12:05:00Z", "healthz timeout")));
        MockHttpServletRequest updatesReq = updatesResult.getRequest();
        updatesReq.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, webApplicationContext);
        MockHttpServletResponse updatesRes = new MockHttpServletResponse();
        View updatesView = viewResolver.resolveViewName("updates", Locale.ENGLISH);
        assertThat(updatesView).isNotNull();
        updatesView.render(updatesModel, updatesReq, updatesRes);
        assertThat(updatesRes.getContentAsString())
                .contains("<time datetime=\"2026-11-26T12:05:00Z\">2026-11-26T12:05:00Z</time>");

        // POST without CSRF token is rejected with 403
        browser.perform(browser.form("/updates/apply", Form.of(), null).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // FileUpdateQueue reads ROLLED_BACK status cleanly even with UTF-8 BOM, and survives malformed unicode escapes
        Path statusDir = Files.createTempDirectory("veridger-status-test-");
        try {
            Files.writeString(statusDir.resolve("status.properties"),
                    "\uFEFFstate=ROLLED_BACK\ntargetVersion=4.1.2\nupdatedAt=2026-11-26T12:05:00Z\ndetail=healthz timeout\n",
                    StandardCharsets.UTF_8);
            UpdateStatus read = new FileUpdateQueue(props("https://api.github.com", statusDir, "4.1.0"))
                    .readStatus();
            assertThat(read.state()).isEqualTo(UpdateStatus.State.ROLLED_BACK);
            assertThat(read.targetVersion()).isEqualTo("4.1.2");
            assertThat(read.detail()).isEqualTo("healthz timeout");

            Files.writeString(statusDir.resolve("status.properties"),
                    "state=FAILED\ndetail=C:\\ProgramData\\veridger\\etc\\update\\bad\n",
                    StandardCharsets.UTF_8);
            UpdateStatus malformed = new FileUpdateQueue(props("https://api.github.com", statusDir, "4.1.0"))
                    .readStatus();
            assertThat(malformed.state()).isEqualTo(UpdateStatus.State.IDLE);
        } finally {
            Files.deleteIfExists(statusDir.resolve("status.properties"));
            Files.deleteIfExists(statusDir);
        }
    }

    @Test
    @DisplayName("UPD-07: FileUpdateQueue creates verification directories inside its private update dir (never /tmp) and GitHubReleaseClient.downloadBytes enforces maxBytes in memory")
    void upd07_privateVerificationDirectoryAndBoundedMemoryDownload(@TempDir Path workDir) throws Exception {
        Path updateDir = workDir.resolve("update");
        FileUpdateQueue queue = new FileUpdateQueue(props("https://api.github.com", updateDir, "4.3.1"));
        Path verifyDir = queue.createVerificationDirectory();
        try {
            assertThat(verifyDir.getParent()).isEqualTo(updateDir.toAbsolutePath().normalize());
            assertThat(verifyDir.getFileName().toString()).startsWith(".verify-");
            assertThat(Files.isDirectory(verifyDir)).isTrue();
        } finally {
            Files.deleteIfExists(verifyDir);
        }

        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            byte[] small = "ok-manifest".getBytes(StandardCharsets.UTF_8);
            byte[] huge = new byte[256];
            http.createContext("/small", ex -> {
                ex.sendResponseHeaders(200, small.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(small);
                }
            });
            http.createContext("/huge", ex -> {
                ex.sendResponseHeaders(200, huge.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(huge);
                }
            });
            http.start();
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            LedgerAdminProperties localProps = props(base, updateDir, "4.3.1");
            GitHubReleaseClient client = new GitHubReleaseClient(localProps, schema(13), testRestClient(), mapper);
            assertThat(client.downloadBytes(URI.create(base + "/small"), 64)).isEqualTo(small);
            assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/huge"), 64))
                    .isInstanceOf(IOException.class)
                    .hasRootCauseMessage("release asset exceeds maximum allowed size");
        } finally {
            http.stop(0);
        }
    }

    @Test
    @DisplayName("UPD-08: startApplyLatest returns immediately, exposes STAGING/PENDING/FAILED snapshots, blocks duplicates, and /updates/status enforces owner auth")
    void upd08_asyncStagingImmediateFeedbackAndStatusEndpoint(@TempDir Path tempDir) throws Exception {
        byte[] cliBytes = "cli-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        byte[] mcpBytes = "mcp-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        byte[] adminBytes = "admin-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
        String sums = "# veridger-release v4.1.1\n" + sha256Hex(cliBytes) + "  ledger-cli.jar\n"
                + sha256Hex(mcpBytes) + "  ledger-mcp-server.jar\n"
                + sha256Hex(adminBytes) + "  ledger-admin-web.jar\n";
        Map<String, byte[]> files = Map.of(
                "ledger-cli.jar", cliBytes,
                "ledger-mcp-server.jar", mcpBytes,
                "ledger-admin-web.jar", adminBytes,
                "SHA256SUMS", sums.getBytes(StandardCharsets.UTF_8),
                "SHA256SUMS.sig", signature(sums));
        AtomicReference<String> json = new AtomicReference<>("");
        HttpServer http = startReleaseServer(json, files);
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        json.set("""
                {
                  "tag_name": "v4.1.1",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.1",
                  "body": "Patch release. Schema-Version: V11",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {"name":"ledger-cli.jar","browser_download_url":"%s/download/ledger-cli.jar","size":13},
                    {"name":"ledger-mcp-server.jar","browser_download_url":"%s/download/ledger-mcp-server.jar","size":13},
                    {"name":"ledger-admin-web.jar","browser_download_url":"%s/download/ledger-admin-web.jar","size":15},
                    {"name":"SHA256SUMS","browser_download_url":"%s/download/SHA256SUMS","size":260},
                    {"name":"SHA256SUMS.sig","browser_download_url":"%s/download/SHA256SUMS.sig","size":300}
                  ]
                }
                """.formatted(base, base, base, base, base));

        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        AtomicReference<Runnable> queuedTask = new AtomicReference<>();
        UpdateService service = new UpdateService(p, schema(11),
                new GitHubReleaseClient(p, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), fixed, queuedTask::set);

        assertThat(service.inspect().latestVersion()).isEqualTo("4.1.1");

        // Returns immediately before the background download/verification runs
        UpdateService.ApplyResult started = service.startApplyLatest(TestOwners.OWNER);
        assertThat(started.accepted()).isTrue();
        assertThat(started.flashKey()).isEqualTo("updates.flash.started");
        assertThat(started.targetVersion()).isEqualTo("4.1.1");
        assertThat(queuedTask.get()).isNotNull();
        assertThat(updateDir.resolve("request.properties")).doesNotExist();

        // While staging is active, inspect and statusSnapshot report STAGING and block duplicate requests
        UpdateService.UpdateView whileStaging = service.inspect();
        assertThat(whileStaging.queueStatus().state()).isEqualTo(UpdateStatus.State.STAGING);
        assertThat(whileStaging.canApply()).isFalse();
        UpdateService.StatusSnapshot stagingSnap = service.statusSnapshot();
        assertThat(stagingSnap.state()).isEqualTo("STAGING");
        assertThat(stagingSnap.inProgress()).isTrue();
        assertThat(service.startApplyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.alreadyPending");

        // Completing the background task clears in-memory staging and surfaces PENDING from request.properties
        queuedTask.get().run();
        UpdateService.StatusSnapshot pendingSnap = service.statusSnapshot();
        assertThat(pendingSnap.state()).isEqualTo("PENDING");
        assertThat(pendingSnap.inProgress()).isTrue();
        assertThat(pendingSnap.targetVersion()).isEqualTo("4.1.1");

        // Background failure surfaces stagingErrorKey and allows retry
        Path failDir = tempDir.resolve("update-fail");
        LedgerAdminProperties failProps = props(base, failDir, "4.1.0");
        AtomicReference<Runnable> failTask = new AtomicReference<>();
        UpdateService failing = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, schema(11), testRestClient(), mapper),
                new ChecksumVerifier(new ReleaseSignatureVerifier(TestSshSignatures.authorizedKey(TestSshSignatures.newKey()))),
                new FileUpdateQueue(failProps), fixed, failTask::set);
        assertThat(failing.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        failTask.get().run();
        UpdateService.UpdateView afterFail = failing.inspect();
        assertThat(afterFail.queueStatus().state()).isEqualTo(UpdateStatus.State.FAILED);
        assertThat(afterFail.stagingErrorKey()).isEqualTo("updates.error.signatureFailed");
        assertThat(afterFail.canApply()).isTrue();
        assertThat(failing.statusSnapshot().errorKey()).isEqualTo("updates.error.signatureFailed");

        // Rejected executor fails cleanly without getting stuck in STAGING
        UpdateService rejected = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(failProps), fixed, task -> {
                    throw new java.util.concurrent.RejectedExecutionException("shutting down");
                });
        UpdateService.ApplyResult rejectedResult = rejected.startApplyLatest(TestOwners.OWNER);
        assertThat(rejectedResult.accepted()).isFalse();
        assertThat(rejectedResult.flashKey()).isEqualTo("updates.error.checkFailed");
        assertThat(rejected.statusSnapshot().inProgress()).isFalse();

        // Newer host status overrides stale staging error; malformed/blank updatedAt keeps staging error
        Files.createDirectories(failDir);
        Files.writeString(failDir.resolve("status.properties"),
                "state=SUCCEEDED\ntargetVersion=4.1.1\nupdatedAt=2026-11-26T12:05:00Z\ndetail=ok\n",
                StandardCharsets.UTF_8);
        assertThat(failing.statusSnapshot().state()).isEqualTo("SUCCEEDED");
        assertThat(failing.statusSnapshot().errorKey()).isEmpty();

        Files.writeString(failDir.resolve("status.properties"),
                "state=FAILED\ntargetVersion=4.1.1\nupdatedAt=not-a-timestamp\ndetail=old\n",
                StandardCharsets.UTF_8);
        assertThat(failing.statusSnapshot().errorKey()).isEqualTo("updates.error.signatureFailed");

        // Host PENDING or RECOVERY_REQUIRED takes precedence over a stale staging error
        Files.writeString(failDir.resolve("status.properties"),
                "state=PENDING\ntargetVersion=4.1.1\nupdatedAt=2026-11-26T11:59:00Z\ndetail=queued\n",
                StandardCharsets.UTF_8);
        assertThat(failing.statusSnapshot().state()).isEqualTo("PENDING");
        assertThat(failing.statusSnapshot().errorKey()).isEmpty();

        Files.writeString(failDir.resolve("status.properties"),
                "state=RECOVERY_REQUIRED\ntargetVersion=4.1.1\nupdatedAt=2026-11-26T11:59:00Z\ndetail=recover\n",
                StandardCharsets.UTF_8);
        assertThat(failing.statusSnapshot().state()).isEqualTo("RECOVERY_REQUIRED");
        assertThat(failing.statusSnapshot().errorKey()).isEmpty();

        // Retrying startApplyLatest after a previous staging failure succeeds cleanly
        Files.delete(failDir.resolve("status.properties"));
        assertThat(failing.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        failTask.get().run();
        assertThat(failing.statusSnapshot().errorKey()).isEqualTo("updates.error.signatureFailed");

        // Guard branches: disabled, file-pending, recovery-required, and unexpected runtime error in background
        LedgerAdminProperties disabledProps = new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789",
                List.of("127.0.0.1", "localhost"),
                org.springframework.util.unit.DataSize.ofKilobytes(64),
                failDir.resolve("jdbc-driver.yaml"), failDir.resolve("drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                org.veridger.admin.app.SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(false, "jaeseongs95/veridger", base,
                        List.of("127.0.0.1", "localhost"), failDir, Duration.ofSeconds(5),
                        "4.1.0", failDir.resolve(".schema-updates")));
        UpdateService disabledService = new UpdateService(disabledProps, schema(11),
                new GitHubReleaseClient(disabledProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(disabledProps), fixed);
        assertThat(disabledService.startApplyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.disabled");

        assertThat(service.startApplyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.alreadyPending");

        Path recoveryDir = tempDir.resolve("update-recovery");
        Files.createDirectories(recoveryDir);
        Files.writeString(recoveryDir.resolve("status.properties"),
                "state=RECOVERY_REQUIRED\ntargetVersion=4.1.1\nupdatedAt=2026-11-26T12:00:00Z\ndetail=recover\n",
                StandardCharsets.UTF_8);
        LedgerAdminProperties recoveryProps = props(base, recoveryDir, "4.1.0");
        UpdateService recoveryService = new UpdateService(recoveryProps, schema(11),
                new GitHubReleaseClient(recoveryProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(recoveryProps), fixed);
        assertThat(recoveryService.startApplyLatest(TestOwners.OWNER).flashKey())
                .isEqualTo("updates.queue.RECOVERY_REQUIRED");

        UpdateService throwingService = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new org.veridger.admin.update.UpdateQueue() {
                    private int reads = 0;

                    @Override
                    public UpdateStatus readStatus() {
                        if (++reads == 2) {
                            throw new IllegalStateException("boom");
                        }
                        return UpdateStatus.idle();
                    }

                    @Override
                    public Path createVerificationDirectory() {
                        throw new IllegalStateException("unused");
                    }

                    @Override
                    public void stageAndRequest(org.veridger.admin.update.ReleaseInfo release,
                            Map<String, Path> verifiedJars, Map<String, String> sha256ByName,
                            String sha256SumsContent, String requestedBy, Instant requestedAt) {
                        throw new IllegalStateException("unused");
                    }
                }, fixed, Runnable::run);
        assertThat(throwingService.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        assertThat(throwingService.statusSnapshot().errorKey()).isEqualTo("updates.error.checksumFailed");

        // The service of the application stages on the task executor of Spring, a virtual thread per task, and owns no thread
        Properties buildProps = new Properties();
        buildProps.setProperty("version", "4.1.0");
        java.util.concurrent.CountDownLatch ranInBackground = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Boolean> threadVirtual = new AtomicReference<>();
        AtomicReference<Thread> caller = new AtomicReference<>(Thread.currentThread());
        AtomicReference<Thread> stager = new AtomicReference<>();
        UpdateService wired = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new org.veridger.admin.update.UpdateQueue() {
                    private int reads = 0;

                    @Override
                    public UpdateStatus readStatus() {
                        if (++reads == 2) {
                            stager.set(Thread.currentThread());
                            threadVirtual.set(Thread.currentThread().isVirtual());
                            ranInBackground.countDown();
                            return new UpdateStatus(UpdateStatus.State.PENDING, "4.1.1", "2026-11-26T12:00:00Z", "");
                        }
                        return UpdateStatus.idle();
                    }

                    @Override
                    public Path createVerificationDirectory() {
                        throw new IllegalStateException("unused");
                    }

                    @Override
                    public void stageAndRequest(org.veridger.admin.update.ReleaseInfo release,
                            Map<String, Path> verifiedJars, Map<String, String> sha256ByName,
                            String sha256SumsContent, String requestedBy, Instant requestedAt) {
                        throw new IllegalStateException("unused");
                    }
                }, fixed, new org.springframework.boot.info.BuildProperties(buildProps),
                webApplicationContext.getBean("applicationTaskExecutor", java.util.concurrent.Executor.class));
        assertThat(wired.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        assertThat(ranInBackground.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(stager.get()).as("staged in the background, not on the calling thread").isNotSameAs(caller.get());
        assertThat(threadVirtual.get()).as("the executor of Spring runs the staging on a virtual thread").isTrue();
        assertThat(webApplicationContext.getBean(UpdateService.class)).as("the service of the application is wired").isNotNull();

        // Web endpoints: /updates/status requires owner auth, and UpdateController POST /updates/apply flashes and redirects
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/updates/status").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
        Browser browser = Browser.signedIn(mvc);
        String snapJson = browser.perform(browser.get("/updates/status").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(snapJson).contains("\"state\"", "\"currentVersion\"", "\"inProgress\"");

        org.springframework.web.method.support.HandlerMethodArgumentResolver ownerResolver =
                new org.springframework.web.method.support.HandlerMethodArgumentResolver() {
                    @Override
                    public boolean supportsParameter(org.springframework.core.MethodParameter parameter) {
                        return parameter.getParameterType().equals(org.veridger.domain.value.OwnerIdentity.class);
                    }

                    @Override
                    public Object resolveArgument(org.springframework.core.MethodParameter parameter,
                            org.springframework.web.method.support.ModelAndViewContainer mavContainer,
                            org.springframework.web.context.request.NativeWebRequest webRequest,
                            org.springframework.web.bind.support.WebDataBinderFactory binderFactory) {
                        return TestOwners.OWNER;
                    }
                };
        MockMvc disabledControllerMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new org.veridger.admin.update.UpdateController(disabledService))
                .setCustomArgumentResolvers(ownerResolver)
                .build();
        disabledControllerMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/updates/apply"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/updates"))
                .andExpect(flash().attribute("updateErrorKey", "updates.error.disabled"));

        AtomicReference<Runnable> webApplyTask = new AtomicReference<>();
        UpdateService webApplyService = new UpdateService(props(base, tempDir.resolve("web-apply"), "4.1.0"),
                schema(11), new GitHubReleaseClient(props(base, tempDir.resolve("web-apply"), "4.1.0"),
                        schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(props(base, tempDir.resolve("web-apply"), "4.1.0")),
                fixed, webApplyTask::set);
        MockMvc activeControllerMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new org.veridger.admin.update.UpdateController(webApplyService))
                .setCustomArgumentResolvers(ownerResolver)
                .build();
        activeControllerMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/updates/apply"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/updates"))
                .andExpect(flash().attribute("flashKey", "updates.flash.started"));
        assertThat(webApplyTask.get()).isNotNull();

        // Rendering STAGING view includes polling metadata, busy text, and progress notice
        MvcResult updatesResult = browser.perform(browser.get("/updates")).andExpect(status().isOk()).andReturn();
        Map<String, Object> updatesModel = new LinkedHashMap<>(updatesResult.getModelAndView().getModel());
        UpdateService.UpdateView originalCheck = (UpdateService.UpdateView) updatesModel.get("update");
        updatesModel.put("update", new UpdateService.UpdateView(
                originalCheck.currentVersion(), originalCheck.currentSchemaVersion(), originalCheck.repository(),
                UpdateService.Availability.UPDATE_AVAILABLE, "4.1.1", originalCheck.releaseUrl(),
                originalCheck.requiredSchemaVersion(), false,
                new UpdateStatus(UpdateStatus.State.STAGING, "4.1.1", "2026-11-26T12:00:00Z", ""),
                ""));
        MockHttpServletRequest updatesReq = updatesResult.getRequest();
        updatesReq.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, webApplicationContext);
        MockHttpServletResponse updatesRes = new MockHttpServletResponse();
        View updatesView = viewResolver.resolveViewName("updates", Locale.KOREAN);
        assertThat(updatesView).isNotNull();
        updatesView.render(updatesModel, updatesReq, updatesRes);
        assertThat(updatesRes.getContentAsString())
                .contains("data-update-status-url=\"/updates/status\"",
                        "data-update-state=\"STAGING\"",
                        "data-busy-text=",
                        "data-update-progress");
    }

    @Test
    @DisplayName("startApplyLatest rejects up-to-date, schema-migration-required, and check-failed preconditions synchronously without polluting host status to FAILED")
    void startApplyLatestRejectsPreconditionsSynchronouslyWithoutFailedPollution(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> releaseJson = new AtomicReference<>("""
                {
                  "tag_name": "v4.1.1",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.1",
                  "body": "Required schema version: V12",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = startReleaseServer(releaseJson, Map.of());
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        java.util.concurrent.atomic.AtomicInteger spawned = new java.util.concurrent.atomic.AtomicInteger();

        // 1. Up-to-date: rejected synchronously, no background task spawned, status stays IDLE (not FAILED)
        Path upToDateDir = tempDir.resolve("up-to-date");
        LedgerAdminProperties upToDateProps = props(base, upToDateDir, "4.1.1");
        UpdateService upToDate = new UpdateService(upToDateProps, schema(12),
                new GitHubReleaseClient(upToDateProps, schema(12), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(upToDateProps), fixed, r -> spawned.incrementAndGet());
        UpdateService.ApplyResult upToDateRes = upToDate.startApplyLatest(TestOwners.OWNER);
        assertThat(upToDateRes.accepted()).isFalse();
        assertThat(upToDateRes.flashKey()).isEqualTo("updates.error.upToDate");
        assertThat(spawned.get()).isZero();
        assertThat(upToDate.statusSnapshot().state()).isEqualTo("IDLE");
        assertThat(upToDate.statusSnapshot().errorKey()).isEmpty();

        // 2. Schema migration required (current schema 11 < required 12): rejected synchronously, status stays IDLE
        Path schemaDir = tempDir.resolve("schema-req");
        LedgerAdminProperties schemaProps = props(base, schemaDir, "4.1.0");
        UpdateService schemaReq = new UpdateService(schemaProps, schema(11),
                new GitHubReleaseClient(schemaProps, schema(11), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(schemaProps), fixed, r -> spawned.incrementAndGet());
        UpdateService.ApplyResult schemaRes = schemaReq.startApplyLatest(TestOwners.OWNER);
        assertThat(schemaRes.accepted()).isFalse();
        assertThat(schemaRes.flashKey()).isEqualTo("updates.error.schemaRequired");
        assertThat(spawned.get()).isZero();
        assertThat(schemaReq.statusSnapshot().state()).isEqualTo("IDLE");
        assertThat(schemaReq.statusSnapshot().errorKey()).isEmpty();

        // 3. Release feed unreachable: rejected synchronously with checkFailed, status stays IDLE
        http.stop(0);
        this.server = null;
        Path offlineDir = tempDir.resolve("offline");
        LedgerAdminProperties offlineProps = props(base, offlineDir, "4.1.0");
        UpdateService offline = new UpdateService(offlineProps, schema(12),
                new GitHubReleaseClient(offlineProps, schema(12), testRestClient(), mapper),
                signedByTestKey(), new FileUpdateQueue(offlineProps), fixed, r -> spawned.incrementAndGet());
        UpdateService.ApplyResult offlineRes = offline.startApplyLatest(TestOwners.OWNER);
        assertThat(offlineRes.accepted()).isFalse();
        assertThat(offlineRes.flashKey()).isEqualTo("updates.error.checkFailed");
        assertThat(spawned.get()).isZero();
        assertThat(offline.statusSnapshot().state()).isEqualTo("IDLE");
        assertThat(offline.statusSnapshot().errorKey()).isEmpty();
    }
}
