// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies boundary and failure paths across {@link ChecksumVerifier}, {@link GitHubReleaseClient},
 * {@link UpdateService}, and {@link FileUpdateQueue}.
 */
class UpdateClientServiceQueueAndChecksumTest {

    private static final KeyPair TEST_KEY = TestSshSignatures.newKey();
    private static final Instant FIXED_NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static ChecksumVerifier testVerifier() {
        return TestSshSignatures.checksumsTrusting(TEST_KEY);
    }

    /** The build information of an installation of {@code version}. */
    private static BuildProperties build(String version) {
        Properties entries = new Properties();
        entries.setProperty("version", version);
        return new BuildProperties(entries);
    }

    /** The service on these settings, whose installed version is the configured one, staging on the calling thread. */
    private static UpdateService service(LedgerAdminProperties properties, ReleaseClient releases, UpdateQueue queue) {
        return new UpdateService(properties, () -> 12, releases, testVerifier(), queue, FIXED_CLOCK,
                build(properties.update().currentVersion()), Runnable::run);
    }

    private static LedgerAdminProperties props(boolean enabled, String apiBaseUrl, Path updateDir,
            String currentVersion, @Nullable Path migrationMarker) {
        return new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789",
                List.of("127.0.0.1", "localhost"), DataSize.ofKilobytes(64),
                updateDir.resolve("jdbc-driver.yaml"), updateDir.resolve("drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(enabled, "jaeseongs95/veridger", apiBaseUrl,
                        List.of("127.0.0.1", "localhost", "api.github.com"), updateDir, Duration.ofSeconds(5),
                        currentVersion, migrationMarker));
    }

    private static RestClient stubRestClient(Function<URI, MockClientHttpResponse> responder) {
        ClientHttpRequestFactory factory = (uri, method) -> {
            MockClientHttpRequest request = new MockClientHttpRequest(method, uri);
            request.setResponse(responder.apply(uri));
            return request;
        };
        return RestClient.builder().requestFactory(factory).build();
    }

    private static RestClient failingRestClient(String message) {
        ClientHttpRequestFactory factory = (_, _) -> {
            throw new IOException(message);
        };
        return RestClient.builder().requestFactory(factory).build();
    }

    @Test
    @DisplayName("Checksum verifier parses valid manifests, rejects malformed lines, and checks digests and release headers")
    void checksumVerifierManifestAndDigestBoundaries(@TempDir Path dir) throws IOException {
        ChecksumVerifier verifier = new ChecksumVerifier();

        assertThatThrownBy(() -> verifier.verifyManifestRelease("# veridger-release v4.3.0\n", "v4.3.1"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("v4.3.1");
        assertThatCode(() -> verifier.verifyManifestRelease("# veridger-release v4.3.1\n", "v4.3.1"))
                .doesNotThrowAnyException();


        Path emptyFile = dir.resolve("empty.jar");
        Files.write(emptyFile, new byte[0]);
        String emptyDigest = verifier.sha256(emptyFile);
        assertThat(emptyDigest).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

        Path dataFile = dir.resolve("sample.jar");
        Files.writeString(dataFile, "veridger-artifact", StandardCharsets.UTF_8);
        String dataDigest = verifier.sha256(dataFile);

        String manifest = "# veridger-release v4.3.1\n\n   \n"
                + emptyDigest.toUpperCase(Locale.ROOT) + " *empty.jar\n"
                + dataDigest + "  sample.jar\n";
        Map<String, String> parsed = verifier.parseManifest(manifest);
        assertThat(parsed).containsEntry("empty.jar", emptyDigest).containsEntry("sample.jar", dataDigest);

        assertThatThrownBy(() -> verifier.parseManifest("not-a-valid-sha256-line"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("malformed line");

        assertThat(verifier.verify(dataFile, dataDigest.toUpperCase(Locale.ROOT))).isEqualTo(dataDigest);
        assertThatThrownBy(() -> verifier.verify(dataFile, "abc"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or malformed");
        assertThatThrownBy(() -> verifier.verify(dataFile, "deadbeef"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or malformed");
        assertThatThrownBy(() -> verifier.verify(dataFile, "0".repeat(64)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("mismatch");
    }

    @Test
    @DisplayName("GitHub release client enforces metadata size caps, SemVer tags, asset filtering, and URL sanitization")
    void gitHubReleaseClientMetadataValidationBranches(@TempDir Path dir) throws IOException {
        LedgerAdminProperties p = props(true, "http://127.0.0.1:8080", dir, "4.3.0", null);

        // Content-Length header exceeding 4 MiB is rejected before streaming
        GitHubReleaseClient oversizedHeaderClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> {
                    MockClientHttpResponse response = new MockClientHttpResponse(new byte[0], HttpStatusCode.valueOf(200));
                    response.getHeaders().setContentLength(4L * 1024L * 1024L + 1L);
                    return response;
                }), MAPPER);
        assertThatThrownBy(oversizedHeaderClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("maximum allowed size");

        // Streamed body exceeding 4 MiB without Content-Length is rejected while streaming
        GitHubReleaseClient oversizedStreamClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> new MockClientHttpResponse(new byte[4 * 1024 * 1024 + 1], HttpStatusCode.valueOf(200))),
                MAPPER);
        assertThatThrownBy(oversizedStreamClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("while streaming");

        // Transport RestClientException is translated to IOException
        GitHubReleaseClient transportFailureClient = new GitHubReleaseClient(p, () -> 12,
                failingRestClient("connection reset"), MAPPER);
        assertThatThrownBy(transportFailureClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("failed to fetch latest release metadata");

        // the JSON value null is no release
        GitHubReleaseClient nullBodyClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> jsonResponse("null")), MAPPER);
        assertThatThrownBy(nullBodyClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("latest release response is empty");

        // Invalid SemVer tag
        GitHubReleaseClient invalidTagClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> jsonResponse(
                        "{\"tag_name\":\"nightly-build\",\"html_url\":\"\",\"body\":\"\",\"draft\":false,\"prerelease\":false,\"assets\":[]}")),
                MAPPER);
        assertThatThrownBy(invalidTagClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("valid SemVer");

        // Null assets list, null html_url, and blank body
        GitHubReleaseClient nullAssetsClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> jsonResponse(
                        "{\"tag_name\":\"v4.3.2\",\"html_url\":null,\"body\":\"   \",\"draft\":false,\"prerelease\":false,\"assets\":null}")),
                MAPPER);
        ReleaseInfo nullAssetsInfo = nullAssetsClient.fetchLatest();
        assertThat(nullAssetsInfo.assets()).isEmpty();
        assertThat(nullAssetsInfo.htmlUrl()).isEmpty();
        assertThat(nullAssetsInfo.requiredSchemaVersion()).isEqualTo(12);

        // Mixed asset entries (null entry, null name, null download URL, valid entry) and http html_url
        GitHubReleaseClient mixedAssetsClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> jsonResponse("""
                        {
                          "tag_name": "v4.3.2",
                          "html_url": "http://127.0.0.1/releases/v4.3.2",
                          "body": "Schema version = 14",
                          "draft": false,
                          "prerelease": false,
                          "assets": [
                            null,
                            {"name": null, "browser_download_url": "http://127.0.0.1/a.jar", "size": 1},
                            {"name": "missing-url.jar", "browser_download_url": null, "size": 1},
                            {"name": "ledger-cli.jar", "browser_download_url": "http://127.0.0.1/ledger-cli.jar", "size": 42}
                          ]
                        }
                        """)), MAPPER);
        ReleaseInfo mixedInfo = mixedAssetsClient.fetchLatest();
        assertThat(mixedInfo.htmlUrl()).isEqualTo("http://127.0.0.1/releases/v4.3.2");
        assertThat(mixedInfo.requiredSchemaVersion()).isEqualTo(14);
        assertThat(mixedInfo.assets()).singleElement().satisfies(asset -> {
            assertThat(asset.name()).isEqualTo("ledger-cli.jar");
            assertThat(asset.size()).isEqualTo(42L);
        });

        // html_url with userinfo is sanitized to empty string
        GitHubReleaseClient userInfoHtmlUrlClient = new GitHubReleaseClient(p, () -> 12,
                stubRestClient(_ -> jsonResponse(
                        "{\"tag_name\":\"v4.3.2\",\"html_url\":\"https://user:secret@github.com/r\",\"body\":\"\",\"draft\":false,\"prerelease\":false,\"assets\":[]}")),
                MAPPER);
        assertThat(userInfoHtmlUrlClient.fetchLatest().htmlUrl()).isEmpty();
    }

    @Test
    @DisplayName("GitHub release client validates download URIs across null, scheme, port, host, file output, and transport errors")
    void gitHubReleaseClientDownloadValidationAndFileOutput(@TempDir Path dir) throws IOException {
        byte[] payload = "downloaded-release-bytes".getBytes(StandardCharsets.UTF_8);
        RestClient okClient = stubRestClient(_ -> new MockClientHttpResponse(payload, HttpStatusCode.valueOf(200)));

        // API base URI without host covers null apiHost branch in constructor
        LedgerAdminProperties noHostProps = props(true, "http://", dir, "4.3.0", null);
        GitHubReleaseClient noHostClient = new GitHubReleaseClient(noHostProps, () -> 12, okClient, MAPPER);

        // a relative URI and a hostless absolute URI
        assertThatThrownBy(() -> noHostClient.downloadBytes(URI.create("/relative"), 128))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("absolute");
        assertThatThrownBy(() -> noHostClient.downloadBytes(URI.create("http:///no-host"), 128))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("allowlist");

        // HTTP API base permits HTTPS downloads too and writes to file via downloadToFile
        Path downloadedFile = dir.resolve("downloaded.jar");
        noHostClient.downloadToFile(URI.create("https://127.0.0.1/file.jar"), downloadedFile, 128);
        assertThat(downloadedFile).hasBinaryContent(payload);

        // HTTPS API base allows default port (-1) and explicit 443, and translates RestClientException on download
        LedgerAdminProperties httpsProps = props(true, "https://api.github.com", dir, "4.3.0", null);
        GitHubReleaseClient httpsClient = new GitHubReleaseClient(httpsProps, () -> 12, okClient, MAPPER);
        assertThat(httpsClient.downloadBytes(URI.create("https://api.github.com/asset.jar"), 128)).isEqualTo(payload);
        assertThat(httpsClient.downloadBytes(URI.create("https://api.github.com:443/asset.jar"), 128)).isEqualTo(payload);

        GitHubReleaseClient failingDownloadClient = new GitHubReleaseClient(httpsProps, () -> 12,
                failingRestClient("read timed out"), MAPPER);
        assertThatThrownBy(() -> failingDownloadClient.downloadBytes(URI.create("https://api.github.com/asset.jar"), 128))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("failed to download release asset");
    }

    @Test
    @DisplayName("Update service refuses to be made without any of its collaborators")
    void updateServiceRefusesAMissingCollaborator(@TempDir Path dir) {
        LedgerAdminProperties p = props(true, "https://api.github.com", dir, "4.3.0", null);
        SchemaVersionSource schema = () -> 12;
        ReleaseClient releases = new StubReleaseClient(null, Map.of());
        ChecksumVerifier verifier = new ChecksumVerifier();
        UpdateQueue queue = new StubUpdateQueue(UpdateStatus.idle(), dir);
        BuildProperties build = build("4.3.0");
        Executor executor = Runnable::run;

        assertThatThrownBy(() -> new UpdateService(null, schema, releases, verifier, queue, FIXED_CLOCK, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("properties");
        assertThatThrownBy(() -> new UpdateService(p, null, releases, verifier, queue, FIXED_CLOCK, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("schema");
        assertThatThrownBy(() -> new UpdateService(p, schema, null, verifier, queue, FIXED_CLOCK, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("releases");
        assertThatThrownBy(() -> new UpdateService(p, schema, releases, null, queue, FIXED_CLOCK, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("verifier");
        assertThatThrownBy(() -> new UpdateService(p, schema, releases, verifier, null, FIXED_CLOCK, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("queue");
        assertThatThrownBy(() -> new UpdateService(p, schema, releases, verifier, queue, null, build, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("clock");
        assertThatThrownBy(() -> new UpdateService(p, schema, releases, verifier, queue, FIXED_CLOCK, null, executor))
                .isInstanceOf(NullPointerException.class).hasMessage("build");
        assertThatThrownBy(() -> new UpdateService(p, schema, releases, verifier, queue, FIXED_CLOCK, build, null))
                .isInstanceOf(NullPointerException.class).hasMessage("backgroundExecutor");
    }

    @Test
    @DisplayName("Update service takes the installed version from the build information, the configured one only when the build names none")
    void updateServiceInstalledVersionComesFromTheBuild(@TempDir Path dir) {
        LedgerAdminProperties p = props(true, "https://api.github.com", dir, "4.3.0", null);
        ReleaseInfo release = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", List.of(), 12);
        UpdateService fromBuild = new UpdateService(p, () -> 12, new StubReleaseClient(release, Map.of()),
                new ChecksumVerifier(), new StubUpdateQueue(UpdateStatus.idle(), dir), FIXED_CLOCK, build("4.4.0"),
                Runnable::run);
        assertThat(fromBuild.statusSnapshot().currentVersion()).isEqualTo("4.4.0");
        assertThat(fromBuild.inspect().availability()).isEqualTo(UpdateService.Availability.UP_TO_DATE);

        UpdateService unnamed = new UpdateService(p, () -> 12, new StubReleaseClient(release, Map.of()),
                new ChecksumVerifier(), new StubUpdateQueue(UpdateStatus.idle(), dir), FIXED_CLOCK,
                new BuildProperties(new Properties()), Runnable::run);
        assertThat(unnamed.statusSnapshot().currentVersion()).isEqualTo("4.3.0");
        assertThat(unnamed.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
    }

    @Test
    @DisplayName("Update service gates disabled updates, major upgrades, pending queue state, missing assets, and temp cleanup errors")
    void updateServiceBoundaryAndFailurePaths(@TempDir Path dir) throws IOException {
        Path updateDir = dir.resolve("update");
        ReleaseInfo minorRelease = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0),
                "https://github.com/jaeseongs95/veridger/releases/tag/v4.4.0", List.of(), 12);
        ReleaseInfo majorRelease = new ReleaseInfo("v5.0.0", new SemVer(5, 0, 0),
                "https://github.com/jaeseongs95/veridger/releases/tag/v5.0.0", List.of(), 12);

        // Disabled updater refuses applyLatest immediately without calling ReleaseClient
        LedgerAdminProperties disabledProps = props(false, "https://api.github.com", updateDir, "4.3.0", null);
        UpdateService disabledService = service(disabledProps, new StubReleaseClient(minorRelease, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        UpdateService.ApplyResult disabledResult = disabledService.applyLatest(OWNER);
        assertThat(disabledResult.accepted()).isFalse();
        assertThat(disabledResult.flashKey()).isEqualTo("updates.error.disabled");

        // Major upgrade is always blocked as SCHEMA_MIGRATION_REQUIRED even when schema marker exists and schema version matches
        Path marker = dir.resolve(".schema-updates");
        Files.createFile(marker);
        LedgerAdminProperties enabledProps = props(true, "https://api.github.com", updateDir, "4.3.0", marker);
        UpdateService majorService = service(enabledProps, new StubReleaseClient(majorRelease, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        UpdateService.UpdateView majorView = majorService.inspect();
        assertThat(majorView.availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);
        assertThat(majorView.canApply()).isFalse();

        // Pending status sets canApply=false even when update is available
        UpdateStatus pending = new UpdateStatus(UpdateStatus.State.PENDING, "4.4.0", FIXED_NOW.toString(), "");
        UpdateService pendingService = service(enabledProps, new StubReleaseClient(minorRelease, Map.of()),
                new StubUpdateQueue(pending, dir));
        assertThat(pendingService.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        assertThat(pendingService.inspect().canApply()).isFalse();

        // Unparseable currentVersion falls back to 0.0.0 and null migration marker blocks schema bump
        LedgerAdminProperties nullMarkerProps = props(true, "https://api.github.com", updateDir, "dev-snapshot", null);
        ReleaseInfo schemaBump = new ReleaseInfo("v0.1.0", new SemVer(0, 1, 0), "", List.of(), 13);
        UpdateService nullMarkerService = service(nullMarkerProps, new StubReleaseClient(schemaBump, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(nullMarkerService.inspect().availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);

        // applyLatest when fetchLatest throws IOException
        UpdateService fetchFailService = service(enabledProps, new StubReleaseClient(null, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        UpdateService.ApplyResult fetchFail = fetchFailService.applyLatest(OWNER);
        assertThat(fetchFail.accepted()).isFalse();
        assertThat(fetchFail.flashKey()).isEqualTo("updates.error.checkFailed");

        // applyLatest when SHA256SUMS asset is missing
        UpdateService noSumsService = service(enabledProps, new StubReleaseClient(minorRelease, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(noSumsService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.missingAssets");

        // applyLatest when one of SERVER_JARS is missing
        URI base = URI.create("https://api.github.com/dl/");
        ReleaseInfo partialJarsRelease = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "",
                List.of(
                        new ReleaseAsset("SHA256SUMS", base.resolve("SHA256SUMS"), 10),
                        new ReleaseAsset("SHA256SUMS.sig", base.resolve("SHA256SUMS.sig"), 10),
                        new ReleaseAsset("ledger-cli.jar", base.resolve("ledger-cli.jar"), 10)),
                12);
        UpdateService partialJarsService = service(enabledProps, new StubReleaseClient(partialJarsRelease, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(partialJarsService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.missingAssets");

        // applyLatest when signed SHA256SUMS omits a required JAR
        ReleaseInfo fullAssetsRelease = fullRelease440(base);

        String incompleteSums = "# veridger-release v4.4.0\n" + "a".repeat(64) + "  ledger-admin-web.jar\n";
        byte[] incompleteSig = TestSshSignatures.sign(TEST_KEY, incompleteSums.getBytes(StandardCharsets.UTF_8));
        Path nonExistentTempDir = dir.resolve("never-created-verify-dir");
        UpdateService missingHashService = service(enabledProps,
                new StubReleaseClient(fullAssetsRelease, Map.of(
                        base.resolve("SHA256SUMS"), incompleteSums.getBytes(StandardCharsets.UTF_8),
                        base.resolve("SHA256SUMS.sig"), incompleteSig)),
                new StubUpdateQueue(UpdateStatus.idle(), nonExistentTempDir));
        assertThat(missingHashService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.checksumFailed");

        // applyLatest when signed SHA256SUMS has a malformed line -> IllegalArgumentException caught
        String malformedSums = "# veridger-release v4.4.0\nbad-manifest-entry\n";
        byte[] malformedSig = TestSshSignatures.sign(TEST_KEY, malformedSums.getBytes(StandardCharsets.UTF_8));
        UpdateService malformedManifestService = service(enabledProps,
                new StubReleaseClient(fullAssetsRelease, Map.of(
                        base.resolve("SHA256SUMS"), malformedSums.getBytes(StandardCharsets.UTF_8),
                        base.resolve("SHA256SUMS.sig"), malformedSig)),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(malformedManifestService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.checksumFailed");

        // cleanupTempDir tolerates non-empty directory entries (DirectoryNotEmptyException) during failure cleanup
        String validSums = "# veridger-release v4.4.0\n"
                + "a".repeat(64) + "  ledger-cli.jar\n"
                + "b".repeat(64) + "  ledger-mcp-server.jar\n"
                + "c".repeat(64) + "  ledger-admin-web.jar\n";
        byte[] validSig = TestSshSignatures.sign(TEST_KEY, validSums.getBytes(StandardCharsets.UTF_8));
        Path dirtyTempDir = Files.createDirectory(dir.resolve("dirty-verify"));
        Path blockingSubdir = Files.createDirectory(dirtyTempDir.resolve("ledger-cli.jar"));
        Files.writeString(blockingSubdir.resolve("keep.txt"), "non-empty", StandardCharsets.UTF_8);
        UpdateService cleanupFailureService = service(enabledProps,
                new StubReleaseClient(fullAssetsRelease, Map.of(
                        base.resolve("SHA256SUMS"), validSums.getBytes(StandardCharsets.UTF_8),
                        base.resolve("SHA256SUMS.sig"), validSig)),
                new StubUpdateQueue(UpdateStatus.idle(), dirtyTempDir));
        UpdateService.ApplyResult cleanupResult = cleanupFailureService.applyLatest(OWNER);
        assertThat(cleanupResult.accepted()).isFalse();
        assertThat(cleanupResult.flashKey()).isEqualTo("updates.error.checksumFailed");
        assertThat(blockingSubdir).isDirectory();
    }

    @Test
    @DisplayName("File update queue handles empty or malformed state files, directory collisions, and full atomic staging")
    void fileUpdateQueueEdgeCasesAndAtomicStaging(@TempDir Path dir) throws IOException {
        // Update directory is a regular file -> UNKNOWN on read, IOException on create/stage
        Path regularFileAsDir = dir.resolve("not-a-dir");
        Files.writeString(regularFileAsDir, "file", StandardCharsets.UTF_8);
        FileUpdateQueue fileDirQueue = new FileUpdateQueue(props(true, "https://api.github.com", regularFileAsDir, "4.3.0", null));
        assertThat(fileDirQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        assertThatThrownBy(fileDirQueue::createVerificationDirectory).isInstanceOf(IOException.class);
        ReleaseInfo release = new ReleaseInfo("v4.3.1", new SemVer(4, 3, 1), "", List.of(), 12);
        assertThatThrownBy(() -> fileDirQueue.stageAndRequest(release, Map.of(), Map.of(), "", "owner", FIXED_NOW))
                .isInstanceOf(IOException.class);

        // Empty status.properties, invalid UTF-8 status.properties, exact 64KiB boundary, and directories named status/request
        Path updateDir = Files.createDirectory(dir.resolve("queue"));
        FileUpdateQueue queue = new FileUpdateQueue(props(true, "https://api.github.com", updateDir, "4.3.0", null));

        Path statusFile = updateDir.resolve("status.properties");
        Files.write(statusFile, new byte[0]);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        Files.write(statusFile, new byte[] { (byte) 0xFF, (byte) 0xFE, (byte) 0xC0 });
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        String header = "state=RECOVERY_REQUIRED\ntargetVersion=4.3.1\ndetail=";
        Files.writeString(statusFile, header + "x".repeat(65_536 - header.length()));
        UpdateStatus boundaryStatus = queue.readStatus();
        assertThat(boundaryStatus.state()).isEqualTo(UpdateStatus.State.RECOVERY_REQUIRED);
        assertThat(boundaryStatus.targetVersion()).isEqualTo("4.3.1");

        Files.delete(statusFile);
        Files.createDirectory(statusFile);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        Files.delete(statusFile);

        // Request file with BOM returns PENDING with targetVersion and requestedAt
        Path requestFile = updateDir.resolve("request.properties");
        Files.writeString(requestFile, "\uFEFFtargetVersion=4.3.2\nrequestedAt=2026-11-30T12:00:00Z\n",
                StandardCharsets.UTF_8);
        UpdateStatus pendingFromRequest = queue.readStatus();
        assertThat(pendingFromRequest.state()).isEqualTo(UpdateStatus.State.PENDING);
        assertThat(pendingFromRequest.targetVersion()).isEqualTo("4.3.2");
        assertThat(pendingFromRequest.updatedAt()).isEqualTo("2026-11-30T12:00:00Z");
        Files.delete(requestFile);

        // Regular file at staged path stops stageAndRequest
        Path staged = updateDir.resolve("staged");
        Files.writeString(staged, "blocking-file", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of(), Map.of(), "", "owner", FIXED_NOW))
                .isInstanceOf(IOException.class);
        Files.delete(staged);

        // Full stageAndRequest writes JARs, SHA256SUMS, and request.properties
        Path sourceJar = dir.resolve("ledger-cli.jar");
        Files.writeString(sourceJar, "jar-content", StandardCharsets.UTF_8);
        queue.stageAndRequest(release, Map.of("ledger-cli.jar", sourceJar),
                Map.of("ledger-cli.jar", "a".repeat(64)), "# veridger-release v4.3.1\n", "passkey:owner", FIXED_NOW);
        assertThat(updateDir.resolve("staged/ledger-cli.jar")).hasContent("jar-content");
        assertThat(updateDir.resolve("staged/SHA256SUMS")).hasContent("# veridger-release v4.3.1\n");
        Properties written = new Properties();
        try (var reader = Files.newBufferedReader(requestFile, StandardCharsets.UTF_8)) {
            written.load(reader);
        }
        assertThat(written.getProperty("tagName")).isEqualTo("v4.3.1");
        assertThat(written.getProperty("requestedBy")).isEqualTo("passkey:owner");
        assertThat(written.getProperty("sha256.ledger-cli.jar")).isEqualTo("a".repeat(64));
    }

    @Test
    @DisplayName("A damaged update state file is UNKNOWN, not an empty PENDING or IDLE, and no update starts from it")
    void damagedUpdateStateIsUnknownAndRefusesTheUpdate(@TempDir Path dir) throws IOException {
        Path updateDir = Files.createDirectory(dir.resolve("queue"));
        FileUpdateQueue queue = new FileUpdateQueue(props(true, "https://api.github.com", updateDir, "4.3.0", null));
        Path requestFile = updateDir.resolve("request.properties");
        Path statusFile = updateDir.resolve("status.properties");
        Map<String, byte[]> damaged = new java.util.LinkedHashMap<>();
        damaged.put("larger than 64 KiB",
                ("state=SUCCEEDED\ntargetVersion=4.3.1\ndetail=" + "x".repeat(70_000)).getBytes(StandardCharsets.UTF_8));
        damaged.put("a malformed escape", "state=SUCCEEDED\ntargetVersion=\\uZZZZ\n".getBytes(StandardCharsets.UTF_8));
        damaged.put("not UTF-8", new byte[] { 's', 't', 'a', 't', 'e', '=', (byte) 0xFF, (byte) 0xFE, (byte) 0xC0 });

        // a damaged request.properties was an empty PENDING; a damaged status.properties was IDLE
        for (Map.Entry<String, byte[]> entry : damaged.entrySet()) {
            Files.write(requestFile, entry.getValue());
            assertThat(queue.readStatus().state()).as("request.properties %s", entry.getKey())
                    .isEqualTo(UpdateStatus.State.UNKNOWN);
            Files.delete(requestFile);
            Files.write(statusFile, entry.getValue());
            assertThat(queue.readStatus().state()).as("status.properties %s", entry.getKey())
                    .isEqualTo(UpdateStatus.State.UNKNOWN);
            Files.delete(statusFile);
        }
        // a request.properties that is not a plain file hid behind the status
        Files.createDirectory(requestFile);
        Files.writeString(statusFile, "state=SUCCEEDED\ntargetVersion=4.3.1\n", StandardCharsets.UTF_8);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        Files.delete(requestFile);
        // a status without a state of this version was IDLE
        for (String status : List.of("targetVersion=4.3.1\n", "state=\n", "state=REPLACING\n")) {
            Files.writeString(statusFile, status, StandardCharsets.UTF_8);
            assertThat(queue.readStatus().state()).as(status).isEqualTo(UpdateStatus.State.UNKNOWN);
        }

        ReleaseInfo minorRelease = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", List.of(), 12);
        UpdateService service = service(props(true, "https://api.github.com", updateDir, "4.3.0", null),
                new StubReleaseClient(minorRelease, Map.of()), queue);
        Files.write(statusFile, damaged.get("a malformed escape"));
        UpdateService.UpdateView view = service.inspect();
        assertThat(view.availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        assertThat(view.queueStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        assertThat(view.canApply()).isFalse();
        UpdateService.StatusSnapshot snapshot = service.statusSnapshot();
        assertThat(snapshot.state()).isEqualTo("UNKNOWN");
        assertThat(snapshot.inProgress()).isFalse();
        assertThat(service.startApplyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.queue.UNKNOWN", ""));
        assertThat(service.applyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.queue.UNKNOWN", ""));
        assertThat(requestFile).doesNotExist();
        assertThat(updateDir.resolve("staged")).doesNotExist();

        // the same service may update once the state can be read again
        Files.delete(statusFile);
        assertThat(service.inspect().canApply()).isTrue();
    }

    private static MockClientHttpResponse jsonResponse(String json) {
        MockClientHttpResponse response = new MockClientHttpResponse(json.getBytes(StandardCharsets.UTF_8),
                HttpStatusCode.valueOf(200));
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response;
    }

    /** Release 4.4.0 (schema 12) with SHA256SUMS, its signature and the three jars, all below {@code base}. */
    private static ReleaseInfo fullRelease440(URI base) {
        List<ReleaseAsset> allAssets = List.of(
                new ReleaseAsset("SHA256SUMS", base.resolve("SHA256SUMS"), 100),
                new ReleaseAsset("SHA256SUMS.sig", base.resolve("SHA256SUMS.sig"), 100),
                new ReleaseAsset("ledger-cli.jar", base.resolve("ledger-cli.jar"), 10),
                new ReleaseAsset("ledger-mcp-server.jar", base.resolve("ledger-mcp-server.jar"), 10),
                new ReleaseAsset("ledger-admin-web.jar", base.resolve("ledger-admin-web.jar"), 10));
        return new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", allAssets, 12);
    }

    /** A release feed that answers {@code latest} (none: unreachable) and serves {@code downloads}. */
    private record StubReleaseClient(@Nullable ReleaseInfo latest, Map<URI, byte[]> downloads) implements ReleaseClient {

        @Override
        public ReleaseInfo fetchLatest() throws IOException {
            if (latest == null) {
                throw new IOException("release endpoint unreachable");
            }
            return latest;
        }

        @Override
        public byte[] downloadBytes(URI url, long maxBytes) throws IOException {
            byte[] data = downloads.get(url);
            if (data == null) {
                throw new IOException("missing download " + url);
            }
            return data;
        }

        @Override
        public void downloadToFile(URI url, Path target, long maxBytes) throws IOException {
            byte[] data = downloads.get(url);
            if (data == null) {
                throw new IOException("download failed for " + url);
            }
            Files.write(target, data);
        }
    }

    /** A queue in {@code status} whose verification directory is {@code verificationDir}. */
    private record StubUpdateQueue(UpdateStatus status, Path verificationDir) implements UpdateQueue {

        @Override
        public UpdateStatus readStatus() {
            return status;
        }

        @Override
        public Path createVerificationDirectory() {
            return verificationDir;
        }

        @Override
        public void stageAndRequest(ReleaseInfo release, Map<String, Path> verifiedJars, Map<String, String> sha256ByName,
                String sha256SumsContent, String requestedBy, Instant requestedAt) {
            // No-op for failure-path stubbing.
        }
    }
}
