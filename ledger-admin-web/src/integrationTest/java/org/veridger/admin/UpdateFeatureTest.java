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
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.View;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.TestHttpClient;
import org.veridger.admin.update.FileUpdateQueue;
import org.veridger.admin.update.GitHubReleaseClient;
import org.veridger.admin.update.SchemaVersionSource;
import org.veridger.admin.update.TestChecksums;
import org.veridger.admin.update.UpdateService;
import org.veridger.admin.update.UpdateStatus;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.SemVer;
import org.veridger.release.TestSshSignatures;
import org.veridger.testing.TestOwners;

/**
 * Verifies the Admin Web self-update feature: SemVer comparison, SHA256SUMS verification, SSRF host-allowlist blocking,
 * schema-migration safety blocking, atomic staging of {@code request.properties}, rollback status rendering, and CSRF /
 * owner-session protection on {@code /updates} and {@code /updates/apply}.
 */
@VeridgerKind("INT")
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

    private @Nullable HttpServer server;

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
        return TestChecksums.trusting(TEST_RELEASE_KEY);
    }

    /** The build information of an installation of the version that {@code properties} configure. */
    private static org.springframework.boot.info.BuildProperties build(LedgerAdminProperties properties) {
        Properties entries = new Properties();
        entries.setProperty("version", properties.update().currentVersion());
        return new org.springframework.boot.info.BuildProperties(entries);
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

    /** A copy of the model of the page that {@code result} rendered. */
    private static Map<String, Object> modelOf(MvcResult result) {
        return new LinkedHashMap<>(Objects.requireNonNull(result.getModelAndView()).getModel());
    }

    private static final byte[] CLI_411 = "cli-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MCP_411 = "mcp-4.1.1-jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ADMIN_411 = "admin-4.1.1-jar".getBytes(StandardCharsets.UTF_8);

    /** Serves release 4.1.1 (its three jars, SHA256SUMS and the signature of the test key) and returns the address of the feed. */
    private String serveRelease411() throws Exception {
        return serveSignedRelease("# veridger-required-schema V11", "Patch release. Schema-Version: V11");
    }

    /**
     * Serves release v4.1.1 with its three jars, a SHA256SUMS whose second line is {@code schemaLine} and its
     * signature with the test key, and {@code body} as the text of the release; returns the address of the feed.
     */
    private String serveSignedRelease(String schemaLine, String body) throws Exception {
        String tag = "v4.1.1";
        String sums = "# veridger-release " + tag + "\n" + schemaLine + "\n" + sha256Hex(CLI_411) + "  ledger-cli.jar\n"
                + sha256Hex(MCP_411) + "  ledger-mcp-server.jar\n"
                + sha256Hex(ADMIN_411) + "  ledger-admin-web.jar\n";
        Map<String, byte[]> files = Map.of(
                "ledger-cli.jar", CLI_411,
                "ledger-mcp-server.jar", MCP_411,
                "ledger-admin-web.jar", ADMIN_411,
                "SHA256SUMS", sums.getBytes(StandardCharsets.UTF_8),
                "SHA256SUMS.sig", signature(sums));
        AtomicReference<String> json = new AtomicReference<>("");
        String base = "http://127.0.0.1:" + startReleaseServer(json, files).getAddress().getPort();
        json.set("""
                {
                  "tag_name": "%s",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/%s",
                  "body": "%s",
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
                """.formatted(tag, tag, body, base, base, base, base, base));
        return base;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7908")
    @Test
    @DisplayName("UPD-01: UpdateService verifies SHA256SUMS and atomically stages server JARs + request.properties")
    void upd01_verifyAndStageHappyPath(@TempDir Path tempDir) throws Exception {
        String base = serveRelease411();

        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), fixed, build(p), Runnable::run);

        UpdateService.UpdateView before = service.inspect();
        assertThat(before.availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        assertThat(before.canApply()).isTrue();
        assertThat(before.latestVersion()).isEqualTo("4.1.1");

        UpdateService.ApplyResult result = service.applyLatest(TestOwners.OWNER);
        assertThat(result.accepted()).isTrue();
        assertThat(result.flashKey()).isEqualTo("updates.flash.queued");

        Path requestFile = updateDir.resolve("request.properties");
        assertThat(requestFile).isRegularFile();
        assertThat(updateDir.resolve("staged/ledger-cli.jar")).hasBinaryContent(CLI_411);
        assertThat(updateDir.resolve("staged/ledger-mcp-server.jar")).hasBinaryContent(MCP_411);
        assertThat(updateDir.resolve("staged/ledger-admin-web.jar")).hasBinaryContent(ADMIN_411);
        assertThat(updateDir.resolve("staged/SHA256SUMS")).isRegularFile();

        Properties req = new Properties();
        try (var reader = Files.newBufferedReader(requestFile, StandardCharsets.UTF_8)) {
            req.load(reader);
        }
        assertThat(req.getProperty("targetVersion")).isEqualTo("4.1.1");
        assertThat(req.getProperty("sha256.ledger-cli.jar")).isEqualTo(sha256Hex(CLI_411));

        // Second apply while pending is rejected cleanly
        UpdateService.ApplyResult second = service.applyLatest(TestOwners.OWNER);
        assertThat(second.accepted()).isFalse();
        assertThat(second.flashKey()).isEqualTo("updates.error.alreadyPending");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7909")
    @Test
    @DisplayName("UPD-02: Tampered JAR fails SHA-256 verification and stages nothing")
    void upd02_checksumMismatchFailsClosed(@TempDir Path tempDir) throws Exception {
        byte[] goodCli = "cli-good".getBytes(StandardCharsets.UTF_8);
        byte[] tamperedCli = "cli-TAMPERED".getBytes(StandardCharsets.UTF_8);
        byte[] mcpBytes = "mcp".getBytes(StandardCharsets.UTF_8);
        byte[] adminBytes = "admin".getBytes(StandardCharsets.UTF_8);
        String sums = "# veridger-release v4.1.2\n# veridger-required-schema V11\n" + sha256Hex(goodCli) + "  ledger-cli.jar\n"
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
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), Clock.systemUTC(), build(p), Runnable::run);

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
            byte @Nullable [] signatureBytes, ChecksumVerifier verifier) throws Exception {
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
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                verifier, new FileUpdateQueue(p), Clock.systemUTC(), build(p), Runnable::run);
        return service.applyLatest(TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7910")
    @Test
    @DisplayName("UPD-SIG-01: a release without the signature, with a signature that is missing, forged, of another key, "
            + "of other contents or of the test key under the pinned release key stages nothing, and no jar is downloaded")
    void upd07_unsignedOrForgedReleaseStagesNothing(@TempDir Path tempDir) throws Exception {
        String sums = "# veridger-release v4.1.1\n# veridger-required-schema V11\n" + sha256Hex("cli".getBytes(StandardCharsets.UTF_8)) + "  ledger-cli.jar\n"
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
        record Case(String name, boolean listed, byte @Nullable [] served, ChecksumVerifier verifier, String expectedKey) {
        }
        String signatureFailed = "updates.error.signatureFailed";
        List<Case> cases = List.of(
                new Case("no signature asset", false, null, signedByTestKey(), signatureFailed),
                // a signature that is listed but cannot be fetched is a failed download, not a bad signature
                new Case("listed but not downloadable", true, null, signedByTestKey(), "updates.error.downloadFailed"),
                new Case("empty", true, new byte[0], signedByTestKey(), signatureFailed),
                new Case("garbage", true, "garbage".getBytes(StandardCharsets.US_ASCII), signedByTestKey(), signatureFailed),
                new Case("forged", true, forged, signedByTestKey(), signatureFailed),
                new Case("other key", true, otherKey, signedByTestKey(), signatureFailed),
                new Case("other contents", true, otherContents, signedByTestKey(), signatureFailed),
                new Case("other namespace", true, otherNamespace, signedByTestKey(), signatureFailed),
                new Case("pinned release key", true, genuine, new ChecksumVerifier(), signatureFailed));
        for (Case each : cases) {
            Path updateDir = tempDir.resolve(each.name().replace(' ', '-'));
            UpdateService.ApplyResult result = applyWithSignature(updateDir, sums, each.listed(), each.served(), each.verifier());
            assertThat(result.accepted()).as(each.name()).isFalse();
            assertThat(result.flashKey()).as(each.name()).isEqualTo(each.expectedKey());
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7911")
    @Test
    @DisplayName("UPD-03: a major upgrade is refused at once; a release whose signed SHA256SUMS needs a newer schema is refused after the signature is verified, whatever the text of the release says")
    void upd03_schemaMigrationBlocksOneClickUpdate(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> json = new AtomicReference<>("""
                {
                  "tag_name": "v5.0.0",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v5.0.0",
                  "body": "Schema-Version: V11",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
                """);
        HttpServer http = startReleaseServer(json, Map.of());
        String majorBase = "http://127.0.0.1:" + http.getAddress().getPort();
        LedgerAdminProperties majorProps = props(majorBase, tempDir.resolve("major"), "4.1.0");
        UpdateService major = new UpdateService(majorProps, schema(11), new GitHubReleaseClient(majorProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(majorProps), Clock.systemUTC(), build(majorProps), Runnable::run);
        assertThat(major.inspect().availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);
        assertThat(major.inspect().canApply()).isFalse();
        assertThat(major.applyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.schemaRequired");
        stopServer();

        // the text of the release names the installed schema; the signed SHA256SUMS needs V12
        String base = serveSignedRelease("# veridger-required-schema V12", "Schema-Version: V11");
        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        UpdateService service = new UpdateService(p, schema(11), new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), Clock.systemUTC(), build(p), Runnable::run);

        // the page knows the release by its version; the schema it needs is read from the signed file when it is applied
        assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        UpdateService.ApplyResult apply = service.applyLatest(TestOwners.OWNER);
        assertThat(apply).isEqualTo(new UpdateService.ApplyResult(false, "updates.error.schemaRequired", "4.1.1"));
        assertThat(updateDir.resolve("request.properties")).doesNotExist();
        assertThat(updateDir.resolve("staged")).doesNotExist();

        // in the background the refusal is the failed state of that version
        assertThat(service.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        assertThat(service.statusSnapshot().state()).isEqualTo("FAILED");
        assertThat(service.statusSnapshot().errorKey()).isEqualTo("updates.error.schemaRequired");
        assertThat(service.statusSnapshot().targetVersion()).isEqualTo("4.1.1");

        // a host set up for schema updates stages the same release
        Files.createDirectories(updateDir);
        Files.createFile(Objects.requireNonNull(p.update().schemaMigrationMarker()));
        assertThat(service.applyLatest(TestOwners.OWNER).accepted()).isTrue();
        assertThat(updateDir.resolve("request.properties")).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7912")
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
        var service = new UpdateService(properties, schema(11), new GitHubReleaseClient(properties, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(properties), Clock.systemUTC(), build(properties), Runnable::run);

        Files.createFile(Objects.requireNonNull(properties.update().schemaMigrationMarker()));
        assertThat(service.inspect().canApply()).isTrue();

        Files.writeString(tempDir.resolve("status.properties"), "state=RECOVERY_REQUIRED\ntargetVersion=4.2.0\n");
        assertThat(service.inspect().canApply()).isFalse();
        assertThat(service.applyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.queue.RECOVERY_REQUIRED");
        assertThat(tempDir.resolve("request.properties")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7913")
    @Test
    @DisplayName("UPD-04: SSRF protection rejects external hosts, HTTPS-to-HTTP downgrade, and malformed asset URLs; the text of the release is not read")
    void upd04_ssrfDownloadHostRejected(@TempDir Path tempDir) throws Exception {
        LedgerAdminProperties p = props("https://api.github.com", tempDir.resolve("update"), "4.1.0");
        GitHubReleaseClient client = new GitHubReleaseClient(p, TestHttpClient.shared(), mapper);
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

        // the text of the release is not read: a schema version in it, even one too large for a number, changes nothing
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
        UpdateService service = new UpdateService(localProps, schema(11), new GitHubReleaseClient(localProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(localProps), Clock.systemUTC(), build(localProps), Runnable::run);
        assertThat(service.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);

        // Malformed asset URL degrades gracefully to CHECK_FAILED instead of uncaught exception (fresh instance bypasses 5-min cache)
        overflowJson.set("""
                {
                  "tag_name": "v4.1.9",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.9",
                  "body": "Schema-Version: V11",
                  "draft": false,
                  "prerelease": false,
                  "assets": [{"name":"ledger-cli.jar","browser_download_url":"https://[::1","size":10}]
                }
                """);
        UpdateService freshService = new UpdateService(localProps, schema(11), new GitHubReleaseClient(localProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(localProps), Clock.systemUTC(), build(localProps), Runnable::run);
        assertThat(freshService.inspect().availability()).isEqualTo(UpdateService.Availability.CHECK_FAILED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7914")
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
            UpdateService service = new UpdateService(p, schema(12), new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                    signedByTestKey(), new FileUpdateQueue(p), mutableClock, build(p), Runnable::run);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7915")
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
        Map<String, Object> updatesModel = modelOf(updatesResult);
        UpdateService.UpdateView originalCheck = (UpdateService.UpdateView) updatesModel.get("update");
        updatesModel.put("update", new UpdateService.UpdateView(
                originalCheck.currentVersion(), originalCheck.currentSchemaVersion(), originalCheck.repository(),
                originalCheck.availability(), originalCheck.latestVersion(), originalCheck.releaseUrl(),
                originalCheck.canApply(),
                new UpdateStatus(UpdateStatus.State.ROLLED_BACK, "4.1.2", "2026-11-26T12:05:00Z", "healthz timeout"),
                ""));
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

        // FileUpdateQueue reads ROLLED_BACK status cleanly even with UTF-8 BOM, and survives malformed Unicode escapes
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
            assertThat(malformed.state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        } finally {
            Files.deleteIfExists(statusDir.resolve("status.properties"));
            Files.deleteIfExists(statusDir);
        }
    }

    /** The page of {@code /updates} with the host updater in {@code state}, in {@code locale}. */
    private String updatesPageIn(UpdateStatus.State state, Locale locale) throws Exception {
        Browser browser = Browser.signedIn(mvc);
        // the view renders in the locale of the request it is given
        MvcResult result = browser.perform(browser.get("/updates").header(HttpHeaders.ACCEPT_LANGUAGE,
                locale.toLanguageTag())).andExpect(status().isOk()).andReturn();
        Map<String, Object> model = modelOf(result);
        UpdateService.UpdateView shown = (UpdateService.UpdateView) model.get("update");
        model.put("update", new UpdateService.UpdateView(shown.currentVersion(), shown.currentSchemaVersion(),
                shown.repository(), shown.availability(), shown.latestVersion(), shown.releaseUrl(), shown.canApply(),
                new UpdateStatus(state, "4.1.2", "2026-11-26T12:05:00Z", "the detail of the updater"), ""));
        MockHttpServletRequest request = result.getRequest();
        request.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, webApplicationContext);
        MockHttpServletResponse response = new MockHttpServletResponse();
        View view = viewResolver.resolveViewName("updates", locale);
        assertThat(view).isNotNull();
        view.render(model, request, response);
        return response.getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9787")
    @Test
    @DisplayName("ADM-UPD: every failed state of the host updater tells the operator what to do next; RECOVERY_REQUIRED names "
            + "the marker file, the backup logs, the log of the updater on Linux and on Windows, and when the marker may go")
    void everyFailedUpdateStateSaysWhatToDoNext() throws Exception {
        String recovery = updatesPageIn(UpdateStatus.State.RECOVERY_REQUIRED, Locale.ENGLISH);
        assertThat(recovery).contains("Host recovery required", ".schema-update-in-progress", "backup.log",
                "migration.log", "journalctl -u &lt;name&gt;-updater", "VeridgerUpdater-&lt;name&gt;",
                "Delete the marker file only when both services are up", "the detail of the updater")
                .doesNotContain("Windows updater log");
        String recoveryKo = updatesPageIn(UpdateStatus.State.RECOVERY_REQUIRED, Locale.KOREAN);
        assertThat(recoveryKo).contains("호스트 수동 복구 필요", ".schema-update-in-progress", "backup.log", "migration.log",
                "journalctl -u &lt;name&gt;-updater", "VeridgerUpdater-&lt;name&gt;");

        for (UpdateStatus.State failed : List.of(UpdateStatus.State.FAILED, UpdateStatus.State.ROLLED_BACK)) {
            assertThat(updatesPageIn(failed, Locale.ENGLISH)).as(failed.name())
                    .contains("Review the detail below and the log of the updater", "journalctl -u &lt;name&gt;-updater",
                            "VeridgerUpdater-&lt;name&gt;")
                    .doesNotContain(".schema-update-in-progress");
        }
        assertThat(updatesPageIn(UpdateStatus.State.UNKNOWN, Locale.ENGLISH))
                .contains("Update state cannot be read", "repair or remove the damaged file");
        assertThat(updatesPageIn(UpdateStatus.State.IDLE, Locale.ENGLISH)).doesNotContain("Host recovery required",
                "Review the detail below", "Update state cannot be read");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7916")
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
            GitHubReleaseClient client = new GitHubReleaseClient(localProps, TestHttpClient.shared(), mapper);
            assertThat(client.downloadBytes(URI.create(base + "/small"), 64)).isEqualTo(small);
            assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/huge"), 64))
                    .isInstanceOf(IOException.class)
                    .hasMessage("release asset exceeds maximum allowed size");
        } finally {
            http.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7917")
    @Test
    @DisplayName("UPD-08: startApplyLatest returns immediately, exposes STAGING/PENDING/FAILED snapshots, blocks duplicates, and /updates/status enforces owner auth")
    void upd08_asyncStagingImmediateFeedbackAndStatusEndpoint(@TempDir Path tempDir) throws Exception {
        String base = serveRelease411();

        Path updateDir = tempDir.resolve("update");
        LedgerAdminProperties p = props(base, updateDir, "4.1.0");
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        AtomicReference<@Nullable Runnable> queuedTask = new AtomicReference<>();
        UpdateService service = new UpdateService(p, schema(11),
                new GitHubReleaseClient(p, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(p), fixed, build(p), queuedTask::set);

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
        Objects.requireNonNull(queuedTask.get()).run();
        UpdateService.StatusSnapshot pendingSnap = service.statusSnapshot();
        assertThat(pendingSnap.state()).isEqualTo("PENDING");
        assertThat(pendingSnap.inProgress()).isTrue();
        assertThat(pendingSnap.targetVersion()).isEqualTo("4.1.1");

        // Background failure surfaces stagingErrorKey and allows retry
        Path failDir = tempDir.resolve("update-fail");
        LedgerAdminProperties failProps = props(base, failDir, "4.1.0");
        AtomicReference<@Nullable Runnable> failTask = new AtomicReference<>();
        UpdateService failing = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, TestHttpClient.shared(), mapper),
                TestChecksums.trusting(TestSshSignatures.newKey()),
                new FileUpdateQueue(failProps), fixed, build(failProps), failTask::set);
        assertThat(failing.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        Objects.requireNonNull(failTask.get()).run();
        UpdateService.UpdateView afterFail = failing.inspect();
        assertThat(afterFail.queueStatus().state()).isEqualTo(UpdateStatus.State.FAILED);
        assertThat(afterFail.stagingErrorKey()).isEqualTo("updates.error.signatureFailed");
        assertThat(afterFail.canApply()).isTrue();
        assertThat(failing.statusSnapshot().errorKey()).isEqualTo("updates.error.signatureFailed");

        // Rejected executor fails cleanly without getting stuck in STAGING
        UpdateService rejected = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(failProps), fixed, build(failProps), _ -> {
                    throw new java.util.concurrent.RejectedExecutionException("shutting down");
                });
        UpdateService.ApplyResult rejectedResult = rejected.startApplyLatest(TestOwners.OWNER);
        assertThat(rejectedResult.accepted()).isFalse();
        assertThat(rejectedResult.flashKey()).isEqualTo("updates.error.internal");
        assertThat(rejectedResult.targetVersion()).isEqualTo("4.1.1");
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
        Objects.requireNonNull(failTask.get()).run();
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
                new GitHubReleaseClient(disabledProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(disabledProps), fixed, build(disabledProps), Runnable::run);
        assertThat(disabledService.startApplyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.disabled");

        assertThat(service.startApplyLatest(TestOwners.OWNER).flashKey()).isEqualTo("updates.error.alreadyPending");

        Path recoveryDir = tempDir.resolve("update-recovery");
        Files.createDirectories(recoveryDir);
        Files.writeString(recoveryDir.resolve("status.properties"),
                "state=RECOVERY_REQUIRED\ntargetVersion=4.1.1\nupdatedAt=2026-11-26T12:00:00Z\ndetail=recover\n",
                StandardCharsets.UTF_8);
        LedgerAdminProperties recoveryProps = props(base, recoveryDir, "4.1.0");
        UpdateService recoveryService = new UpdateService(recoveryProps, schema(11),
                new GitHubReleaseClient(recoveryProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(recoveryProps), fixed, build(recoveryProps), Runnable::run);
        assertThat(recoveryService.startApplyLatest(TestOwners.OWNER).flashKey())
                .isEqualTo("updates.queue.RECOVERY_REQUIRED");

        UpdateService throwingService = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, TestHttpClient.shared(), mapper),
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
                }, fixed, build(failProps), Runnable::run);
        assertThat(throwingService.startApplyLatest(TestOwners.OWNER).accepted()).isTrue();
        assertThat(throwingService.statusSnapshot().errorKey()).isEqualTo("updates.error.internal");
        assertThat(throwingService.statusSnapshot().targetVersion()).isEqualTo("4.1.1");

        // The service of the application stages on the task executor of Spring, a virtual thread per task, and owns no thread
        Properties buildProps = new Properties();
        buildProps.setProperty("version", "4.1.0");
        java.util.concurrent.CountDownLatch ranInBackground = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<@Nullable Boolean> threadVirtual = new AtomicReference<>();
        AtomicReference<Thread> caller = new AtomicReference<>(Thread.currentThread());
        AtomicReference<@Nullable Thread> stager = new AtomicReference<>();
        UpdateService wired = new UpdateService(failProps, schema(11),
                new GitHubReleaseClient(failProps, TestHttpClient.shared(), mapper),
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
                            org.springframework.web.method.support.@Nullable ModelAndViewContainer mavContainer,
                            org.springframework.web.context.request.NativeWebRequest webRequest,
                            org.springframework.web.bind.support.@Nullable WebDataBinderFactory binderFactory) {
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

        AtomicReference<@Nullable Runnable> webApplyTask = new AtomicReference<>();
        UpdateService webApplyService = new UpdateService(props(base, tempDir.resolve("web-apply"), "4.1.0"),
                schema(11), new GitHubReleaseClient(props(base, tempDir.resolve("web-apply"), "4.1.0"),
                        TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(props(base, tempDir.resolve("web-apply"), "4.1.0")),
                fixed, build(props(base, tempDir.resolve("web-apply"), "4.1.0")), webApplyTask::set);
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
        Map<String, Object> updatesModel = modelOf(updatesResult);
        UpdateService.UpdateView originalCheck = (UpdateService.UpdateView) updatesModel.get("update");
        updatesModel.put("update", new UpdateService.UpdateView(
                originalCheck.currentVersion(), originalCheck.currentSchemaVersion(), originalCheck.repository(),
                UpdateService.Availability.UPDATE_AVAILABLE, "4.1.1", originalCheck.releaseUrl(),
                false,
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7918")
    @Test
    @DisplayName("startApplyLatest rejects up-to-date, schema-migration-required, and check-failed preconditions synchronously without polluting host status to FAILED")
    void startApplyLatestRejectsPreconditionsSynchronouslyWithoutFailedPollution(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> releaseJson = new AtomicReference<>("""
                {
                  "tag_name": "v4.1.1",
                  "html_url": "https://github.com/jaeseongs95/veridger/releases/tag/v4.1.1",
                  "body": "",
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
                new GitHubReleaseClient(upToDateProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(upToDateProps), fixed, build(upToDateProps), _ -> spawned.incrementAndGet());
        UpdateService.ApplyResult upToDateRes = upToDate.startApplyLatest(TestOwners.OWNER);
        assertThat(upToDateRes.accepted()).isFalse();
        assertThat(upToDateRes.flashKey()).isEqualTo("updates.error.upToDate");
        assertThat(spawned.get()).isZero();
        assertThat(upToDate.statusSnapshot().state()).isEqualTo("IDLE");
        assertThat(upToDate.statusSnapshot().errorKey()).isEmpty();

        // 2. A major upgrade (schema migration required): rejected synchronously, status stays IDLE
        releaseJson.set(releaseJson.get().replace("v4.1.1", "v5.0.0"));
        Path schemaDir = tempDir.resolve("schema-req");
        LedgerAdminProperties schemaProps = props(base, schemaDir, "4.1.0");
        UpdateService schemaReq = new UpdateService(schemaProps, schema(11),
                new GitHubReleaseClient(schemaProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(schemaProps), fixed, build(schemaProps), _ -> spawned.incrementAndGet());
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
                new GitHubReleaseClient(offlineProps, TestHttpClient.shared(), mapper),
                signedByTestKey(), new FileUpdateQueue(offlineProps), fixed, build(offlineProps), _ -> spawned.incrementAndGet());
        UpdateService.ApplyResult offlineRes = offline.startApplyLatest(TestOwners.OWNER);
        assertThat(offlineRes.accepted()).isFalse();
        assertThat(offlineRes.flashKey()).isEqualTo("updates.error.checkFailed");
        assertThat(spawned.get()).isZero();
        assertThat(offline.statusSnapshot().state()).isEqualTo("IDLE");
        assertThat(offline.statusSnapshot().errorKey()).isEmpty();
    }
}
