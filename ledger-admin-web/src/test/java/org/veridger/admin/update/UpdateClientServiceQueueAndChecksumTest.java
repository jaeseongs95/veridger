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
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.info.BuildProperties;
import org.springframework.util.unit.DataSize;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloadException;
import org.veridger.release.SemVer;
import org.veridger.release.TargetWriteException;
import org.veridger.release.TestSshSignatures;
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
        return TestChecksums.trusting(TEST_KEY);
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
        assertThatThrownBy(() -> verifier.verify(dataFile, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or malformed");
        assertThatThrownBy(() -> verifier.verify(dataFile, "Z".repeat(64)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("missing or malformed");
        assertThatThrownBy(() -> verifier.verify(dataFile, "0".repeat(63) + "g"))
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
        GitHubReleaseClient oversizedHeaderClient = new GitHubReleaseClient(p,
                new StubHttpClient(_ -> new StubHttpClient.Reply(200,
                        Map.of("Content-Length", List.of(Long.toString(4L * 1024L * 1024L + 1L))), new byte[0])), MAPPER);
        assertThatThrownBy(oversizedHeaderClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("maximum allowed size");

        // Streamed body exceeding 4 MiB without Content-Length is rejected while streaming
        GitHubReleaseClient oversizedStreamClient = new GitHubReleaseClient(p,
                new StubHttpClient(_ -> StubHttpClient.Reply.ok(new byte[4 * 1024 * 1024 + 1])),
                MAPPER);
        assertThatThrownBy(oversizedStreamClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("while streaming");

        // A transport failure keeps its cause
        GitHubReleaseClient transportFailureClient = new GitHubReleaseClient(p,
                failingHttpClient("connection reset"), MAPPER);
        assertThatThrownBy(transportFailureClient::fetchLatest)
                .isInstanceOfSatisfying(ReleaseDownloadException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(ReleaseDownloadException.Reason.NETWORK_ERROR))
                .hasRootCauseMessage("connection reset");

        // the JSON value null is no release
        GitHubReleaseClient nullBodyClient = new GitHubReleaseClient(p,
                releaseJson("null"), MAPPER);
        assertThatThrownBy(nullBodyClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasStackTraceContaining("latest release response is empty");

        // Invalid SemVer tag
        GitHubReleaseClient invalidTagClient = new GitHubReleaseClient(p,
                releaseJson(
                        "{\"tag_name\":\"nightly-build\",\"html_url\":\"\",\"body\":\"\",\"draft\":false,\"prerelease\":false,\"assets\":[]}"),
                MAPPER);
        assertThatThrownBy(invalidTagClient::fetchLatest)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("valid SemVer");

        // Null assets list, null html_url, and blank body
        GitHubReleaseClient nullAssetsClient = new GitHubReleaseClient(p,
                releaseJson(
                        "{\"tag_name\":\"v4.3.2\",\"html_url\":null,\"body\":\"   \",\"draft\":false,\"prerelease\":false,\"assets\":null}"),
                MAPPER);
        ReleaseInfo nullAssetsInfo = nullAssetsClient.fetchLatest();
        assertThat(nullAssetsInfo.assets()).isEmpty();
        assertThat(nullAssetsInfo.htmlUrl()).isEmpty();

        // Mixed asset entries (null entry, null name, null download URL, valid entry) and http html_url; the text of the
        // release names a schema version, which is not read
        GitHubReleaseClient mixedAssetsClient = new GitHubReleaseClient(p,
                releaseJson("""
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
                        """), MAPPER);
        ReleaseInfo mixedInfo = mixedAssetsClient.fetchLatest();
        assertThat(mixedInfo.htmlUrl()).isEqualTo("http://127.0.0.1/releases/v4.3.2");
        assertThat(mixedInfo.assets()).singleElement().satisfies(asset -> {
            assertThat(asset.name()).isEqualTo("ledger-cli.jar");
            assertThat(asset.size()).isEqualTo(42L);
        });

        // html_url with userinfo is sanitized to empty string
        GitHubReleaseClient userInfoHtmlUrlClient = new GitHubReleaseClient(p,
                releaseJson(
                        "{\"tag_name\":\"v4.3.2\",\"html_url\":\"https://user:secret@github.com/r\",\"body\":\"\",\"draft\":false,\"prerelease\":false,\"assets\":[]}"),
                MAPPER);
        assertThat(userInfoHtmlUrlClient.fetchLatest().htmlUrl()).isEmpty();
    }

    @Test
    @DisplayName("A release that lists a file name twice, also in another case, is refused instead of taking the last file")
    void aReleaseThatListsAFileTwiceIsRefused(@TempDir Path dir) {
        for (String second : List.of("ledger-cli.jar", "Ledger-CLI.jar")) {
            GitHubReleaseClient client = new GitHubReleaseClient(props(true, "http://127.0.0.1:8080", dir, "4.3.0", null),
                    releaseJson("""
                            {"tag_name": "v4.3.2", "assets": [
                              {"name": "ledger-cli.jar", "browser_download_url": "http://127.0.0.1/1", "size": 1},
                              {"name": "%s", "browser_download_url": "http://127.0.0.1/2", "size": 1}
                            ], "draft": false, "prerelease": false}
                            """.formatted(second)), MAPPER);
            assertThatThrownBy(client::fetchLatest).as(second)
                    .isInstanceOf(IOException.class)
                    .hasMessage("latest release lists a file name twice");
        }
    }

    @Test
    @DisplayName("GitHub release client validates download URIs across null, scheme, port, host, file output, and transport errors")
    void gitHubReleaseClientDownloadValidationAndFileOutput(@TempDir Path dir) throws IOException {
        byte[] payload = "downloaded-release-bytes".getBytes(StandardCharsets.UTF_8);
        StubHttpClient okClient = new StubHttpClient(_ -> StubHttpClient.Reply.ok(payload));

        // API base URI without host covers null apiHost branch in constructor
        LedgerAdminProperties noHostProps = props(true, "http://", dir, "4.3.0", null);
        GitHubReleaseClient noHostClient = new GitHubReleaseClient(noHostProps, okClient, MAPPER);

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

        // HTTPS API base allows default port (-1) and explicit 443, and names a transport failure
        LedgerAdminProperties httpsProps = props(true, "https://api.github.com", dir, "4.3.0", null);
        GitHubReleaseClient httpsClient = new GitHubReleaseClient(httpsProps, okClient, MAPPER);
        assertThat(httpsClient.downloadBytes(URI.create("https://api.github.com/asset.jar"), 128)).isEqualTo(payload);
        assertThat(httpsClient.downloadBytes(URI.create("https://api.github.com:443/asset.jar"), 128)).isEqualTo(payload);

        GitHubReleaseClient failingDownloadClient = new GitHubReleaseClient(httpsProps,
                failingHttpClient("read timed out"), MAPPER);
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
        ReleaseInfo release = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", List.of());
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
                "https://github.com/jaeseongs95/veridger/releases/tag/v4.4.0", List.of());
        ReleaseInfo majorRelease = new ReleaseInfo("v5.0.0", new SemVer(5, 0, 0),
                "https://github.com/jaeseongs95/veridger/releases/tag/v5.0.0", List.of());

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

        // Unparseable currentVersion falls back to 0.0.0: a 0.x release is no major upgrade from it, and a 1.x one is
        LedgerAdminProperties unparsedProps = props(true, "https://api.github.com", updateDir, "dev-snapshot", null);
        UpdateService unparsedService = service(unparsedProps,
                new StubReleaseClient(new ReleaseInfo("v0.1.0", new SemVer(0, 1, 0), "", List.of()), Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(unparsedService.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        UpdateService unparsedMajorService = service(unparsedProps,
                new StubReleaseClient(new ReleaseInfo("v1.0.0", new SemVer(1, 0, 0), "", List.of()), Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(unparsedMajorService.inspect().availability()).isEqualTo(UpdateService.Availability.SCHEMA_MIGRATION_REQUIRED);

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
                        new ReleaseAsset("ledger-cli.jar", base.resolve("ledger-cli.jar"), 10)));
        UpdateService partialJarsService = service(enabledProps, new StubReleaseClient(partialJarsRelease, Map.of()),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(partialJarsService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.missingAssets");

        // applyLatest when signed SHA256SUMS omits a required JAR
        ReleaseInfo fullAssetsRelease = fullRelease440(base);

        String incompleteSums = "# veridger-release v4.4.0\n# veridger-required-schema V12\n"
                + "a".repeat(64) + "  ledger-admin-web.jar\n";
        byte[] incompleteSig = TestSshSignatures.sign(TEST_KEY, incompleteSums.getBytes(StandardCharsets.UTF_8));
        Path nonExistentTempDir = dir.resolve("never-created-verify-dir");
        UpdateService missingHashService = service(enabledProps,
                new StubReleaseClient(fullAssetsRelease, Map.of(
                        base.resolve("SHA256SUMS"), incompleteSums.getBytes(StandardCharsets.UTF_8),
                        base.resolve("SHA256SUMS.sig"), incompleteSig)),
                new StubUpdateQueue(UpdateStatus.idle(), nonExistentTempDir));
        assertThat(missingHashService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.manifestInvalid");

        // applyLatest when signed SHA256SUMS has a malformed line -> IllegalArgumentException caught
        String malformedSums = "# veridger-release v4.4.0\n# veridger-required-schema V12\nbad-manifest-entry\n";
        byte[] malformedSig = TestSshSignatures.sign(TEST_KEY, malformedSums.getBytes(StandardCharsets.UTF_8));
        UpdateService malformedManifestService = service(enabledProps,
                new StubReleaseClient(fullAssetsRelease, Map.of(
                        base.resolve("SHA256SUMS"), malformedSums.getBytes(StandardCharsets.UTF_8),
                        base.resolve("SHA256SUMS.sig"), malformedSig)),
                new StubUpdateQueue(UpdateStatus.idle(), dir));
        assertThat(malformedManifestService.applyLatest(OWNER).flashKey()).isEqualTo("updates.error.manifestInvalid");

        // cleanupTempDir tolerates non-empty directory entries (DirectoryNotEmptyException) during failure cleanup; the
        // directory in the place of the jar is a failure of the disk, which the client of the application tells from one of
        // the download
        Path dirtyTempDir = Files.createDirectory(dir.resolve("dirty-verify"));
        Path blockingSubdir = Files.createDirectory(dirtyTempDir.resolve("ledger-cli.jar"));
        Files.writeString(blockingSubdir.resolve("keep.txt"), "non-empty", StandardCharsets.UTF_8);
        UpdateService cleanupFailureService = service(enabledProps,
                new GitHubReleaseClient(enabledProps, releaseFeed("", base, sums440("# veridger-required-schema V12")), MAPPER),
                new StubUpdateQueue(UpdateStatus.idle(), dirtyTempDir));
        UpdateService.ApplyResult cleanupResult = cleanupFailureService.applyLatest(OWNER);
        assertThat(cleanupResult.accepted()).isFalse();
        assertThat(cleanupResult.flashKey()).isEqualTo("updates.error.stagingFailed");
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
        ReleaseInfo release = new ReleaseInfo("v4.3.1", new SemVer(4, 3, 1), "", List.of());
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

        ReleaseInfo minorRelease = new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", List.of());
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

    @Test
    @DisplayName("The schema line of a signed manifest is its second line, # veridger-required-schema V<n>; any other form is no schema version")
    void checksumVerifierReadsTheRequiredSchemaLine() throws IOException {
        ChecksumVerifier verifier = new ChecksumVerifier();

        assertThat(verifier.requiredSchema("# veridger-release v4.4.0\n# veridger-required-schema V58\n")).isEqualTo(58);
        assertThat(verifier.requiredSchema("# veridger-release v4.4.0\r\n# veridger-required-schema V999999999\r\n"))
                .isEqualTo(999_999_999);
        for (String manifest : List.of(
                "# veridger-release v4.4.0\n",
                "# veridger-release v4.4.0",
                "# veridger-release v4.4.0\n# veridger-required-schema 58\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V0\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V058\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V1234567890\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V58 \n",
                "# veridger-release v4.4.0\n#veridger-required-schema V58\n",
                "# veridger-release v4.4.0\n" + "a".repeat(64) + "  ledger-cli.jar\n# veridger-required-schema V58\n")) {
            assertThatThrownBy(() -> verifier.requiredSchema(manifest)).as(manifest)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("schema version");
        }
    }

    @Test
    @DisplayName("A signed manifest that needs a newer schema refuses the update on a host without schema updates, and stages it on one with them")
    void theSignedRequiredSchemaGatesTheUpdate(@TempDir Path dir) throws IOException {
        URI base = URI.create("https://api.github.com/dl/");
        String newer = sums440("# veridger-required-schema V13");

        RecordingQueue refused = new RecordingQueue(dir.resolve("refused"));
        UpdateService withoutSchemaUpdates = service(props(true, "https://api.github.com", dir, "4.3.0", null),
                new StubReleaseClient(fullRelease440(base), signedDownloads(base, newer)), refused);
        assertThat(withoutSchemaUpdates.applyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.schemaRequired", "4.4.0"));
        assertThat(refused.staged).isFalse();

        Path marker = Files.createFile(dir.resolve(".schema-updates"));
        RecordingQueue migrating = new RecordingQueue(dir.resolve("migrating"));
        UpdateService withSchemaUpdates = service(props(true, "https://api.github.com", dir, "4.3.0", marker),
                new StubReleaseClient(fullRelease440(base), signedDownloads(base, newer)), migrating);
        assertThat(withSchemaUpdates.applyLatest(OWNER).accepted()).isTrue();
        assertThat(migrating.staged).isTrue();

        // the installed schema (V12) or an older one needs no schema update
        for (String line : List.of("# veridger-required-schema V12", "# veridger-required-schema V11")) {
            RecordingQueue notNewer = new RecordingQueue(dir.resolve("not-newer-" + line.substring(line.lastIndexOf(' ') + 1)));
            UpdateService notNewerSchema = service(props(true, "https://api.github.com", dir, "4.3.0", null),
                    new StubReleaseClient(fullRelease440(base), signedDownloads(base, sums440(line))), notNewer);
            assertThat(notNewerSchema.applyLatest(OWNER).accepted()).as(line).isTrue();
            assertThat(notNewer.staged).as(line).isTrue();
        }
    }

    @Test
    @DisplayName("A signed manifest that does not name the schema version of the release refuses the update with its own message")
    void aSignedManifestWithoutTheSchemaVersionRefusesTheUpdate(@TempDir Path dir) throws IOException {
        URI base = URI.create("https://api.github.com/dl/");
        Path marker = Files.createFile(dir.resolve(".schema-updates"));
        for (String line : java.util.Arrays.<@Nullable String>asList(null, "# veridger-required-schema", "# veridger-required-schema 12",
                "# veridger-required-schema V99999999999999999999", "Schema-Version: V12")) {
            RecordingQueue queue = new RecordingQueue(dir.resolve("queue-" + Math.abs(java.util.Objects.hashCode(line))));
            // a host with schema updates refuses it too: the version of the schema is unknown, not only newer
            UpdateService service = service(props(true, "https://api.github.com", dir, "4.3.0", marker),
                    new StubReleaseClient(fullRelease440(base), signedDownloads(base, sums440(line))), queue);
            assertThat(service.applyLatest(OWNER)).as("%s", line)
                    .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.schemaUnknown", "4.4.0"));
            assertThat(queue.staged).as("%s", line).isFalse();
        }
    }

    @Test
    @DisplayName("The schema version in the text of the GitHub Release is ignored; only the signed manifest decides")
    void theTextOfTheReleaseDoesNotDecideTheSchema(@TempDir Path dir) {
        LedgerAdminProperties p = props(true, "http://127.0.0.1:8080", dir, "4.3.0", null);
        String dl = "http://127.0.0.1:8080/dl/";

        // the text asks for a schema far above the installed one; the signed manifest asks for the installed one
        RecordingQueue staged = new RecordingQueue(dir.resolve("staged"));
        UpdateService highText = service(p, new GitHubReleaseClient(p,
                releaseFeed("Schema-Version: V99", URI.create(dl), sums440("# veridger-required-schema V12")), MAPPER), staged);
        assertThat(highText.inspect().availability()).isEqualTo(UpdateService.Availability.UPDATE_AVAILABLE);
        assertThat(highText.applyLatest(OWNER).accepted()).isTrue();
        assertThat(staged.staged).isTrue();

        // the text asks for an older schema; the signed manifest asks for a newer one
        RecordingQueue refused = new RecordingQueue(dir.resolve("refused"));
        UpdateService lowText = service(p, new GitHubReleaseClient(p,
                releaseFeed("Schema-Version: V11", URI.create(dl), sums440("# veridger-required-schema V13")), MAPPER), refused);
        assertThat(lowText.applyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.schemaRequired", "4.4.0"));
        assertThat(refused.staged).isFalse();

        // the text names the installed schema; the signed manifest names none
        RecordingQueue unknown = new RecordingQueue(dir.resolve("unknown"));
        UpdateService noLine = service(p, new GitHubReleaseClient(p,
                releaseFeed("Schema-Version: V12", URI.create(dl), sums440(null)), MAPPER), unknown);
        assertThat(noLine.applyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.schemaUnknown", "4.4.0"));
        assertThat(unknown.staged).isFalse();
    }

    @Test
    @DisplayName("A manifest whose schema line was changed after it was signed fails the signature and stages nothing")
    void aTamperedSchemaLineFailsTheSignature(@TempDir Path dir) {
        URI base = URI.create("https://api.github.com/dl/");
        String signedSums = sums440("# veridger-required-schema V13");
        byte[] signature = TestSshSignatures.sign(TEST_KEY, signedSums.getBytes(StandardCharsets.UTF_8));
        for (String tampered : List.of(signedSums.replace("V13", "V12"), signedSums.replace("V13", "V1"),
                sums440(null))) {
            Map<URI, byte[]> downloads = new java.util.HashMap<>(signedDownloads(base, signedSums));
            downloads.put(base.resolve("SHA256SUMS"), tampered.getBytes(StandardCharsets.UTF_8));
            downloads.put(base.resolve("SHA256SUMS.sig"), signature);
            RecordingQueue queue = new RecordingQueue(dir.resolve("queue-" + Math.abs(tampered.hashCode())));
            UpdateService service = service(props(true, "https://api.github.com", dir, "4.3.0", null),
                    new StubReleaseClient(fullRelease440(base), downloads), queue);
            assertThat(service.applyLatest(OWNER)).as(tampered)
                    .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.signatureFailed", "4.4.0"));
            assertThat(queue.staged).as(tampered).isFalse();
        }
    }

    @Test
    @DisplayName("Each kind of failure of the update has its own message key and keeps the version of the release")
    void eachFailureKindHasItsOwnKey(@TempDir Path dir) {
        URI base = URI.create("https://api.github.com/dl/");
        String sums = sums440("# veridger-required-schema V12");
        LedgerAdminProperties p = props(true, "https://api.github.com", dir, "4.3.0", null);
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        Map<String, UpdateService> services = new java.util.LinkedHashMap<>();

        Map<URI, byte[]> noSums = new java.util.HashMap<>(signedDownloads(base, sums));
        noSums.remove(base.resolve("SHA256SUMS"));
        services.put("SHA256SUMS not downloadable", service(p, new StubReleaseClient(fullRelease440(base), noSums),
                new RecordingQueue(dir.resolve("a"))));
        expected.put("SHA256SUMS not downloadable", "updates.error.downloadFailed");

        Map<URI, byte[]> noSignature = new java.util.HashMap<>(signedDownloads(base, sums));
        noSignature.remove(base.resolve("SHA256SUMS.sig"));
        services.put("signature not downloadable", service(p, new StubReleaseClient(fullRelease440(base), noSignature),
                new RecordingQueue(dir.resolve("b"))));
        expected.put("signature not downloadable", "updates.error.downloadFailed");

        Map<URI, byte[]> noJar = new java.util.HashMap<>(signedDownloads(base, sums));
        noJar.remove(base.resolve("ledger-mcp-server.jar"));
        services.put("jar not downloadable", service(p, new StubReleaseClient(fullRelease440(base), noJar),
                new RecordingQueue(dir.resolve("c"))));
        expected.put("jar not downloadable", "updates.error.downloadFailed");

        RecordingQueue noDirectory = new RecordingQueue(dir.resolve("d"));
        noDirectory.createFailure = new IOException("disk full");
        services.put("verification directory not writable", service(p,
                new StubReleaseClient(fullRelease440(base), signedDownloads(base, sums)), noDirectory));
        expected.put("verification directory not writable", "updates.error.stagingFailed");

        RecordingQueue notStaged = new RecordingQueue(dir.resolve("e"));
        notStaged.stageFailure = new IOException("disk full");
        services.put("request not writable", service(p,
                new StubReleaseClient(fullRelease440(base), signedDownloads(base, sums)), notStaged));
        expected.put("request not writable", "updates.error.stagingFailed");

        String malformed = "# veridger-release v4.4.0\n# veridger-required-schema V12\nnot a digest line\n";
        services.put("malformed manifest", service(p,
                new StubReleaseClient(fullRelease440(base), signedDownloads(base, malformed)), new RecordingQueue(dir.resolve("f"))));
        expected.put("malformed manifest", "updates.error.manifestInvalid");

        for (String second : List.of("ledger-cli.jar", "Ledger-CLI.jar")) {
            String step = "manifest that lists a jar twice, the second time as " + second;
            String twice = sums + sha256Hex(CLI_440) + "  " + second + "\n";
            services.put(step, service(p, new StubReleaseClient(fullRelease440(base), signedDownloads(base, twice)),
                    new RecordingQueue(dir.resolve("twice-" + services.size()))));
            expected.put(step, "updates.error.manifestInvalid");
        }

        Map<URI, byte[]> tamperedJar = new java.util.HashMap<>(signedDownloads(base, sums));
        tamperedJar.put(base.resolve("ledger-cli.jar"), "cli-TAMPERED".getBytes(StandardCharsets.UTF_8));
        services.put("tampered jar", service(p, new StubReleaseClient(fullRelease440(base), tamperedJar),
                new RecordingQueue(dir.resolve("g"))));
        expected.put("tampered jar", "updates.error.checksumFailed");

        Map<URI, byte[]> otherKey = new java.util.HashMap<>(signedDownloads(base, sums));
        otherKey.put(base.resolve("SHA256SUMS.sig"),
                TestSshSignatures.sign(TestSshSignatures.newKey(), sums.getBytes(StandardCharsets.UTF_8)));
        services.put("signature of another key", service(p, new StubReleaseClient(fullRelease440(base), otherKey),
                new RecordingQueue(dir.resolve("h"))));
        expected.put("signature of another key", "updates.error.signatureFailed");

        for (Map.Entry<String, UpdateService> each : services.entrySet()) {
            assertThat(each.getValue().applyLatest(OWNER)).as(each.getKey())
                    .isEqualTo(new UpdateService.ApplyResult(false, expected.get(each.getKey()), "4.4.0"));
        }
    }

    @Test
    @DisplayName("A failure of the background staging keeps the target version, and an unexpected error or a refused task is an internal error")
    void backgroundFailuresKeepTheTargetAndTheirKey(@TempDir Path dir) {
        URI base = URI.create("https://api.github.com/dl/");
        LedgerAdminProperties p = props(true, "https://api.github.com", dir, "4.3.0", null);
        Map<URI, byte[]> downloads = signedDownloads(base, sums440("# veridger-required-schema V12"));

        RecordingQueue throwing = new RecordingQueue(dir.resolve("a"));
        throwing.stageRuntime = new IllegalStateException("unexpected");
        UpdateService unexpected = new UpdateService(p, () -> 12, new StubReleaseClient(fullRelease440(base), downloads),
                testVerifier(), throwing, FIXED_CLOCK, build("4.3.0"), Runnable::run);
        assertThat(unexpected.startApplyLatest(OWNER).accepted()).isTrue();
        assertThat(unexpected.statusSnapshot()).satisfies(snapshot -> {
            assertThat(snapshot.state()).isEqualTo("FAILED");
            assertThat(snapshot.errorKey()).isEqualTo("updates.error.internal");
            assertThat(snapshot.targetVersion()).isEqualTo("4.4.0");
        });

        Executor refusing = _ -> {
            throw new java.util.concurrent.RejectedExecutionException("no thread");
        };
        UpdateService refused = new UpdateService(p, () -> 12, new StubReleaseClient(fullRelease440(base), downloads),
                testVerifier(), new RecordingQueue(dir.resolve("b")), FIXED_CLOCK, build("4.3.0"), refusing);
        assertThat(refused.startApplyLatest(OWNER))
                .isEqualTo(new UpdateService.ApplyResult(false, "updates.error.internal", "4.4.0"));
        assertThat(refused.statusSnapshot().errorKey()).isEqualTo("updates.error.internal");
        assertThat(refused.statusSnapshot().targetVersion()).isEqualTo("4.4.0");

        Map<URI, byte[]> noJar = new java.util.HashMap<>(downloads);
        noJar.remove(base.resolve("ledger-admin-web.jar"));
        UpdateService downloadFails = new UpdateService(p, () -> 12, new StubReleaseClient(fullRelease440(base), noJar),
                testVerifier(), new RecordingQueue(dir.resolve("c")), FIXED_CLOCK, build("4.3.0"), Runnable::run);
        assertThat(downloadFails.startApplyLatest(OWNER).accepted()).isTrue();
        assertThat(downloadFails.statusSnapshot().errorKey()).isEqualTo("updates.error.downloadFailed");
        assertThat(downloadFails.statusSnapshot().targetVersion()).isEqualTo("4.4.0");

        // the feed answers the check before staging and not the one of the staging: the failure names the accepted version
        java.util.concurrent.atomic.AtomicInteger fetches = new java.util.concurrent.atomic.AtomicInteger();
        ReleaseClient onceOnly = new StubReleaseClient(fullRelease440(base), downloads);
        ReleaseClient feedGoesAway = new ReleaseClient() {
            @Override
            public ReleaseInfo fetchLatest() throws IOException {
                if (fetches.getAndIncrement() > 0) {
                    throw new IOException("release endpoint unreachable");
                }
                return onceOnly.fetchLatest();
            }

            @Override
            public byte[] downloadBytes(URI url, long maxBytes) throws IOException {
                return onceOnly.downloadBytes(url, maxBytes);
            }

            @Override
            public void downloadToFile(URI url, Path target, long maxBytes) throws IOException {
                onceOnly.downloadToFile(url, target, maxBytes);
            }
        };
        UpdateService feedFails = new UpdateService(p, () -> 12, feedGoesAway, testVerifier(),
                new RecordingQueue(dir.resolve("d")), FIXED_CLOCK, build("4.3.0"), Runnable::run);
        assertThat(feedFails.startApplyLatest(OWNER).accepted()).isTrue();
        assertThat(feedFails.statusSnapshot().errorKey()).isEqualTo("updates.error.checkFailed");
        assertThat(feedFails.statusSnapshot().targetVersion()).isEqualTo("4.4.0");
    }

    @Test
    @DisplayName("An Error of the staging, or of the executor that should run it, goes on to its caller and leaves no staging active")
    void anErrorDoesNotLeaveTheStagingActive(@TempDir Path dir) {
        URI base = URI.create("https://api.github.com/dl/");
        LedgerAdminProperties p = props(true, "https://api.github.com", dir, "4.3.0", null);
        Map<URI, byte[]> downloads = signedDownloads(base, sums440("# veridger-required-schema V12"));
        Error failure = new OutOfMemoryError("no memory in this test");

        RecordingQueue throwing = new RecordingQueue(dir.resolve("a"));
        throwing.stageError = failure;
        AtomicReference<@Nullable Runnable> task = new AtomicReference<>();
        UpdateService staging = new UpdateService(p, () -> 12, new StubReleaseClient(fullRelease440(base), downloads),
                testVerifier(), throwing, FIXED_CLOCK, build("4.3.0"), task::set);
        assertThat(staging.startApplyLatest(OWNER).accepted()).isTrue();
        assertThatThrownBy(() -> java.util.Objects.requireNonNull(task.get()).run()).isSameAs(failure);
        assertFailedInternally(staging);
        // the owner can try again
        assertThat(staging.startApplyLatest(OWNER).accepted()).isTrue();

        UpdateService noThread = new UpdateService(p, () -> 12, new StubReleaseClient(fullRelease440(base), downloads),
                testVerifier(), new RecordingQueue(dir.resolve("b")), FIXED_CLOCK, build("4.3.0"), _ -> {
                    throw failure;
                });
        assertThatThrownBy(() -> noThread.startApplyLatest(OWNER)).isSameAs(failure);
        assertFailedInternally(noThread);
    }

    private static void assertFailedInternally(UpdateService service) {
        UpdateService.StatusSnapshot snapshot = service.statusSnapshot();
        assertThat(snapshot.state()).isEqualTo("FAILED");
        assertThat(snapshot.inProgress()).isFalse();
        assertThat(snapshot.errorKey()).isEqualTo("updates.error.internal");
        assertThat(snapshot.targetVersion()).isEqualTo("4.4.0");
    }

    @Test
    @DisplayName("Local target write failures during download are reported as stagingFailed rather than downloadFailed")
    void targetWriteFailureMapsToStagingFailed(@TempDir Path dir) throws IOException {
        byte[] payload = "jar-bytes".getBytes(StandardCharsets.UTF_8);
        StubHttpClient okClient = new StubHttpClient(_ -> StubHttpClient.Reply.ok(payload));
        LedgerAdminProperties p = props(true, "http://127.0.0.1:8080", dir, "4.3.0", null);
        GitHubReleaseClient client = new GitHubReleaseClient(p, okClient, MAPPER);
        Path directoryTarget = Files.createDirectory(dir.resolve("not-a-file"));
        assertThatThrownBy(() -> client.downloadToFile(URI.create("http://127.0.0.1/file.jar"), directoryTarget, 128))
                .isInstanceOf(TargetWriteException.class);

        URI base = URI.create("http://127.0.0.1/releases/v4.4.0/");
        Map<URI, byte[]> downloads = signedDownloads(base, sums440("# veridger-required-schema V12"));
        ReleaseClient delegate = new StubReleaseClient(fullRelease440(base), downloads);
        ReleaseClient writeFailing = new ReleaseClient() {
            @Override
            public ReleaseInfo fetchLatest() throws IOException {
                return delegate.fetchLatest();
            }

            @Override
            public byte[] downloadBytes(URI url, long maxBytes) throws IOException {
                return delegate.downloadBytes(url, maxBytes);
            }

            @Override
            public void downloadToFile(URI url, Path target, long maxBytes) throws IOException {
                throw new TargetWriteException("disk full", new IOException("disk full"));
            }
        };
        UpdateService svc = service(p, writeFailing, new RecordingQueue(dir.resolve("stage")));
        UpdateService.ApplyResult result = svc.applyLatest(OWNER);
        assertThat(result.accepted()).isFalse();
        assertThat(result.flashKey()).isEqualTo("updates.error.stagingFailed");
    }

    private static final byte[] CLI_440 = "cli-4.4.0".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MCP_440 = "mcp-4.4.0".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ADMIN_440 = "admin-4.4.0".getBytes(StandardCharsets.UTF_8);

    /** The SHA256SUMS of release 4.4.0 for the jars of the test, with {@code schemaLine} as its second line (none: no line). */
    private static String sums440(@Nullable String schemaLine) {
        return "# veridger-release v4.4.0\n" + (schemaLine == null ? "" : schemaLine + "\n")
                + sha256Hex(CLI_440) + "  ledger-cli.jar\n"
                + sha256Hex(MCP_440) + "  ledger-mcp-server.jar\n"
                + sha256Hex(ADMIN_440) + "  ledger-admin-web.jar\n";
    }

    /** The files of release 4.4.0 below {@code base}: the jars of the test, {@code sums} and its signature with the test key. */
    private static Map<URI, byte[]> signedDownloads(URI base, String sums) {
        byte[] sumsBytes = sums.getBytes(StandardCharsets.UTF_8);
        return Map.of(
                base.resolve("SHA256SUMS"), sumsBytes,
                base.resolve("SHA256SUMS.sig"), TestSshSignatures.sign(TEST_KEY, sumsBytes),
                base.resolve("ledger-cli.jar"), CLI_440,
                base.resolve("ledger-mcp-server.jar"), MCP_440,
                base.resolve("ledger-admin-web.jar"), ADMIN_440);
    }

    /** A GitHub API that answers release 4.4.0 with {@code text} as the text of the release and serves its signed files. */
    private static StubHttpClient releaseFeed(String text, URI base, String sums) {
        Map<String, byte[]> files = new java.util.HashMap<>();
        signedDownloads(base, sums).forEach((uri, bytes) -> files.put(uri.getPath(), bytes));
        String assets = String.join(",", java.util.stream.Stream.of("SHA256SUMS", "SHA256SUMS.sig", "ledger-cli.jar",
                        "ledger-mcp-server.jar", "ledger-admin-web.jar")
                .map(name -> "{\"name\":\"" + name + "\",\"browser_download_url\":\"" + base.resolve(name) + "\",\"size\":10}")
                .toList());
        String release = "{\"tag_name\":\"v4.4.0\",\"html_url\":\"\",\"body\":\"" + text
                + "\",\"draft\":false,\"prerelease\":false,\"assets\":[" + assets + "]}";
        byte[] releaseBytes = release.getBytes(StandardCharsets.UTF_8);
        return new StubHttpClient(uri -> StubHttpClient.Reply.ok(files.getOrDefault(uri.getPath(), releaseBytes)));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A GitHub API that answers {@code json} to every request. */
    private static StubHttpClient releaseJson(String json) {
        return new StubHttpClient(_ -> StubHttpClient.Reply.ok(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static StubHttpClient failingHttpClient(String message) {
        return new StubHttpClient(_ -> {
            throw new IOException(message);
        });
    }

    /** Release 4.4.0 (schema 12) with SHA256SUMS, its signature and the three jars, all below {@code base}. */
    private static ReleaseInfo fullRelease440(URI base) {
        List<ReleaseAsset> allAssets = List.of(
                new ReleaseAsset("SHA256SUMS", base.resolve("SHA256SUMS"), 100),
                new ReleaseAsset("SHA256SUMS.sig", base.resolve("SHA256SUMS.sig"), 100),
                new ReleaseAsset("ledger-cli.jar", base.resolve("ledger-cli.jar"), 10),
                new ReleaseAsset("ledger-mcp-server.jar", base.resolve("ledger-mcp-server.jar"), 10),
                new ReleaseAsset("ledger-admin-web.jar", base.resolve("ledger-admin-web.jar"), 10));
        return new ReleaseInfo("v4.4.0", new SemVer(4, 4, 0), "", allAssets);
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
            try {
                Files.write(target, data);
            } catch (IOException notWritten) {
                throw new TargetWriteException("could not write " + target.getFileName(), notWritten);
            }
        }
    }

    /**
     * An idle queue whose verification directory is {@code verificationDir}, which records whether an update was staged and
     * fails the steps that a test sets a failure for.
     */
    private static final class RecordingQueue implements UpdateQueue {

        private final Path verificationDir;
        private @Nullable IOException createFailure;
        private @Nullable IOException stageFailure;
        private @Nullable RuntimeException stageRuntime;
        private @Nullable Error stageError;
        private boolean staged;

        RecordingQueue(Path verificationDir) {
            this.verificationDir = verificationDir;
        }

        @Override
        public UpdateStatus readStatus() {
            return UpdateStatus.idle();
        }

        @Override
        public Path createVerificationDirectory() throws IOException {
            if (createFailure != null) {
                throw createFailure;
            }
            return Files.createDirectories(verificationDir);
        }

        @Override
        public void stageAndRequest(ReleaseInfo release, Map<String, Path> verifiedJars, Map<String, String> sha256ByName,
                String sha256SumsContent, String requestedBy, Instant requestedAt) throws IOException {
            if (stageFailure != null) {
                throw stageFailure;
            }
            if (stageRuntime != null) {
                throw stageRuntime;
            }
            if (stageError != null) {
                throw stageError;
            }
            staged = true;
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
