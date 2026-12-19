// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.support.TestRestClient;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exhaustive unit tests for {@link GitHubReleaseClient} and {@link FileUpdateQueue} covering redirect hops, SSRF guards,
 * size caps, schema marker parsing, HTML URL sanitization, and queue state/error branches.
 */
class GitHubReleaseAndQueueUnitTest {

    private @Nullable HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private static LedgerAdminProperties props(String apiBaseUrl, Path updateDir) {
        return new LedgerAdminProperties("admin-token-0123456789", "agent-token-0123456789",
                List.of("127.0.0.1", "localhost"), DataSize.ofKilobytes(64),
                updateDir.resolve("jdbc-driver.yaml"), updateDir.resolve("drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", apiBaseUrl,
                        List.of("127.0.0.1", "localhost"), updateDir, Duration.ofSeconds(5), "4.3.0", null));
    }

    @Test
    @DisplayName("UPD-GH-01 GitHubReleaseClient handles trailing slash, redirects, SSRF/URI guards, non-2xx, draft/prerelease, and size caps")
    void gitHubReleaseClientFailureAndRedirectBranches(@TempDir Path dir) throws IOException {
        AtomicInteger latestStatus = new AtomicInteger(200);
        String[] latestBody = { "{\"tag_name\":\"v4.3.1\",\"html_url\":\"javascript:alert(1)\",\"body\":\"\",\"draft\":false,\"prerelease\":false,\"assets\":[]}" };
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/repos/jaeseongs95/veridger/releases/latest", exchange -> {
            try (exchange) {
                byte[] b = latestBody[0].getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(latestStatus.get(), b.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(b);
                }
            }
        });
        server.createContext("/redir-ok", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().add("Location", "/final");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/final", exchange -> {
            try (exchange) {
                byte[] b = "hello-bytes".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, b.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(b);
                }
            }
        });
        server.createContext("/redir-no-loc", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/redir-loop", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().add("Location", "/redir-loop");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/chunked-big", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
                }
            }
        });
        server.createContext("/err500", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(500, -1);
            }
        });
        server.start();

        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        JsonMapper mapper = JsonMapper.builder().build();
        GitHubReleaseClient client = new GitHubReleaseClient(props(base + "/", dir), () -> 7, TestRestClient.shared(), mapper);

        // sanitizeHtmlUrl rejects javascript: and blank body falls back to the schema version of the product
        ReleaseInfo info = client.fetchLatest();
        assertThat(info.htmlUrl()).isEmpty();
        assertThat(info.requiredSchemaVersion()).isEqualTo(7);

        // Malformed html_url and valid https html_url
        latestBody[0] = "{\"tag_name\":\"v4.3.1\",\"html_url\":\"not a uri\",\"body\":\"Schema-Version: 99999999999999999\",\"draft\":false,\"prerelease\":false,\"assets\":[]}";
        ReleaseInfo overflow = client.fetchLatest();
        assertThat(overflow.htmlUrl()).isEmpty();
        assertThat(overflow.requiredSchemaVersion()).isEqualTo(Integer.MAX_VALUE);

        // Draft, prerelease, invalid JSON, non-2xx
        latestBody[0] = "{\"tag_name\":\"v4.3.1\",\"html_url\":\"\",\"body\":\"\",\"draft\":true,\"prerelease\":false,\"assets\":[]}";
        assertThatThrownBy(client::fetchLatest).isInstanceOf(IOException.class).hasMessageContaining("stable");

        latestBody[0] = "{\"tag_name\":\"v4.3.1\",\"html_url\":\"\",\"body\":\"\",\"draft\":false,\"prerelease\":true,\"assets\":[]}";
        assertThatThrownBy(client::fetchLatest).isInstanceOf(IOException.class).hasMessageContaining("stable");

        latestBody[0] = "{not-json";
        assertThatThrownBy(client::fetchLatest).isInstanceOf(IOException.class).hasStackTraceContaining("parse");

        latestStatus.set(503);
        assertThatThrownBy(client::fetchLatest).isInstanceOf(IOException.class).hasStackTraceContaining("503");

        // Redirect success, missing Location, redirect loop, HTTP 500, streaming cap
        assertThat(client.downloadBytes(URI.create(base + "/redir-ok"), 64))
                .asString(StandardCharsets.UTF_8).isEqualTo("hello-bytes");
        assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/redir-no-loc"), 64))
                .isInstanceOf(IOException.class).hasStackTraceContaining("Location");
        assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/redir-loop"), 64))
                .isInstanceOf(IOException.class).hasMessageContaining("too many redirects");
        assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/err500"), 64))
                .isInstanceOf(IOException.class).hasStackTraceContaining("500");
        assertThatThrownBy(() -> client.downloadBytes(URI.create(base + "/chunked-big"), 8))
                .isInstanceOf(IOException.class).hasStackTraceContaining("while streaming");

        // URI validation: relative, disallowed scheme, userinfo, non-443 HTTPS port
        assertThatThrownBy(() -> client.downloadBytes(URI.create("/relative"), 64))
                .isInstanceOf(IOException.class).hasMessageContaining("absolute");
        assertThatThrownBy(() -> client.downloadBytes(URI.create("ftp://127.0.0.1/file"), 64))
                .isInstanceOf(IOException.class).hasMessageContaining("scheme");
        assertThatThrownBy(() -> client.downloadBytes(URI.create("http://user:pass@127.0.0.1/file"), 64))
                .isInstanceOf(IOException.class).hasMessageContaining("user information");

        GitHubReleaseClient httpsClient = new GitHubReleaseClient(props("https://api.github.com", dir), () -> 7, TestRestClient.shared(), mapper);
        assertThatThrownBy(() -> httpsClient.downloadBytes(URI.create("https://api.github.com:8443/x"), 64))
                .isInstanceOf(IOException.class).hasMessageContaining("port");

        assertThat(GitHubReleaseClient.parseRequiredSchema(null, 5)).isEqualTo(5);
        assertThat(GitHubReleaseClient.parseRequiredSchema("no marker here", 5)).isEqualTo(5);
        assertThat(GitHubReleaseClient.parseRequiredSchema("schema-version: V12", 5)).isEqualTo(12);
    }

    @Test
    @DisplayName("UPD-FQ-01 FileUpdateQueue handles all status states, BOM/oversized status files, duplicate pending, and path escape")
    void fileUpdateQueueStateAndValidationBranches(@TempDir Path dir) throws IOException {
        Path updateDir = dir.resolve("update");
        FileUpdateQueue queue = new FileUpdateQueue(props("http://127.0.0.1:8080", updateDir));

        // Missing directory -> IDLE
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.IDLE);

        // Empty directory -> IDLE
        Files.createDirectories(updateDir);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.IDLE);

        // Status states including BOM prefix and unknown state
        for (String[] pair : new String[][] {
            { "\uFEFFstate=PENDING\ntargetVersion=4.3.1\nupdatedAt=2026-11-27T00:00:00Z\n", "PENDING" },
            { "state=SUCCEEDED\ntargetVersion=4.3.1\n", "SUCCEEDED" },
            { "state=ROLLED_BACK\ntargetVersion=4.3.0\n", "ROLLED_BACK" },
            { "state=FAILED\ndetail=boom\n", "FAILED" },
            { "state=UNKNOWN_VALUE\n", "UNKNOWN" }
        }) {
            Files.writeString(updateDir.resolve("status.properties"), pair[0], StandardCharsets.UTF_8);
            assertThat(queue.readStatus().state().name()).isEqualTo(pair[1]);
        }

        // Oversized status.properties is refused safely -> UNKNOWN
        Files.writeString(updateDir.resolve("status.properties"), "x=" + "a".repeat(70_000), StandardCharsets.UTF_8);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // Path traversal in verifiedJars is refused
        Path sample = dir.resolve("sample.jar");
        Files.writeString(sample, "jar", StandardCharsets.UTF_8);
        ReleaseInfo release = new ReleaseInfo("v4.3.1", SemVer.parse("4.3.1").orElseThrow(), "", List.of(), 7);
        assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of("../escape.jar", sample),
                Map.of(), "", "owner", Instant.parse("2026-11-27T00:00:00Z")))
                .isInstanceOf(IOException.class).hasMessageContaining("escaped");

        // Duplicate request.properties is refused
        Files.writeString(updateDir.resolve("request.properties"), "targetVersion=4.3.1\n", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of(), Map.of(), "", "owner",
                Instant.parse("2026-11-27T00:00:00Z")))
                .isInstanceOf(IOException.class).hasMessageContaining("already pending");
    }

    @Test
    @DisplayName("FileUpdateQueue refuses symbolic links and directory junctions at staged, update root, and ancestor segments")
    void fileUpdateQueueRefusesLinksAndJunctionsAtEverySegment(@TempDir Path dir) throws IOException {
        Path sample = dir.resolve("sample.jar");
        Files.writeString(sample, "jar-bytes", StandardCharsets.UTF_8);
        ReleaseInfo release = new ReleaseInfo("v4.3.1", SemVer.parse("4.3.1").orElseThrow(), "", List.of(), 7);
        Instant now = Instant.parse("2026-11-27T00:00:00Z");

        // 1. Staged subdirectory replaced by a directory link/junction pointing outside
        Path updateDir = Files.createDirectory(dir.resolve("update-with-linked-staged"));
        Path outside = Files.createDirectory(dir.resolve("outside-staged"));
        Path stagedLink = updateDir.resolve("staged");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(stagedLink, outside);
        try {
            FileUpdateQueue queue = new FileUpdateQueue(props("http://127.0.0.1:8080", updateDir));
            assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of("ledger-cli.jar", sample),
                    Map.of("ledger-cli.jar", "abc"), "abc  ledger-cli.jar\n", "owner", now))
                    .isInstanceOf(IOException.class).hasMessageContaining("refusing symbolic link or reparse point");
            assertThat(outside).isEmptyDirectory();
            assertThat(updateDir.resolve("request.properties")).doesNotExist();
        } finally {
            Files.deleteIfExists(stagedLink);
        }

        // 2. Update root itself is a directory link/junction
        Path realUpdate = Files.createDirectory(dir.resolve("real-update"));
        Files.writeString(realUpdate.resolve("status.properties"), "state=SUCCEEDED\ntargetVersion=4.3.1\n",
                StandardCharsets.UTF_8);
        Path linkedUpdate = dir.resolve("linked-update");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(linkedUpdate, realUpdate);
        try {
            FileUpdateQueue queue = new FileUpdateQueue(props("http://127.0.0.1:8080", linkedUpdate));
            assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
            assertThatThrownBy(queue::createVerificationDirectory).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of("ledger-cli.jar", sample),
                    Map.of("ledger-cli.jar", "abc"), "abc  ledger-cli.jar\n", "owner", now))
                    .isInstanceOf(IOException.class);
            assertThat(realUpdate.resolve("staged")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedUpdate);
        }

        // 3. Ancestor above update directory is a directory link/junction
        Path realParent = Files.createDirectory(dir.resolve("real-parent"));
        Path nestedUpdate = Files.createDirectory(realParent.resolve("update"));
        Files.writeString(nestedUpdate.resolve("status.properties"), "state=FAILED\ndetail=old\n",
                StandardCharsets.UTF_8);
        Path linkedParent = dir.resolve("linked-parent");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(linkedParent, realParent);
        try {
            FileUpdateQueue queue = new FileUpdateQueue(props("http://127.0.0.1:8080", linkedParent.resolve("update")));
            assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
            assertThatThrownBy(queue::createVerificationDirectory).isInstanceOf(IOException.class)
                    .hasMessageContaining("ancestor");
            assertThatThrownBy(() -> queue.stageAndRequest(release, Map.of("ledger-cli.jar", sample),
                    Map.of("ledger-cli.jar", "abc"), "abc  ledger-cli.jar\n", "owner", now))
                    .isInstanceOf(IOException.class).hasMessageContaining("ancestor");
            assertThat(nestedUpdate.resolve("staged")).doesNotExist();
        } finally {
            Files.deleteIfExists(linkedParent);
        }
    }

    @Test
    @DisplayName("FileUpdateQueue reads pending request files and reports UNKNOWN for non-regular, corrupt, or unreadable state paths")
    void fileUpdateQueueReadStatusHandlesPendingRequestCorruptAndUnreadableStates(@TempDir Path dir) throws IOException {
        Path fileAsDir = Files.writeString(dir.resolve("not-a-directory"), "plain file", StandardCharsets.UTF_8);
        FileUpdateQueue fileQueue = new FileUpdateQueue(props("http://127.0.0.1:8080", fileAsDir));
        assertThat(fileQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        Path updateDir = Files.createDirectory(dir.resolve("update-states"));
        FileUpdateQueue queue = new FileUpdateQueue(props("http://127.0.0.1:8080", updateDir));

        // Valid request.properties reports PENDING with targetVersion and requestedAt
        Path requestFile = updateDir.resolve("request.properties");
        Files.writeString(requestFile, "targetVersion=4.4.0\nrequestedAt=2026-12-08T12:00:00Z\n", StandardCharsets.UTF_8);
        UpdateStatus pending = queue.readStatus();
        assertThat(pending.state()).isEqualTo(UpdateStatus.State.PENDING);
        assertThat(pending.targetVersion()).isEqualTo("4.4.0");
        assertThat(pending.updatedAt()).isEqualTo("2026-12-08T12:00:00Z");
        Files.delete(requestFile);

        // Directory masquerading as request.properties is refused: whether a request is pending is not known -> UNKNOWN
        Files.createDirectory(requestFile);
        Path statusFile = updateDir.resolve("status.properties");
        Files.writeString(statusFile, "state=SUCCEEDED\ntargetVersion=4.4.0\n", StandardCharsets.UTF_8);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        Files.delete(requestFile);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.SUCCEEDED);

        // I/O failure reading request.properties -> UNKNOWN, not an empty PENDING
        Files.writeString(requestFile, "targetVersion=4.4.0\n", StandardCharsets.UTF_8);
        FaultFileSystem requestReadFailFs = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.READ, p -> p.equals(requestFile));
        FileUpdateQueue unreadableRequestQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", requestReadFailFs.wrap(updateDir)));
        assertThat(unreadableRequestQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        Files.delete(requestFile);

        // Empty status.properties (the updaters always write a state) -> UNKNOWN
        Files.writeString(statusFile, "", StandardCharsets.UTF_8);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // Malformed unicode escape in status.properties -> caught IllegalArgumentException -> UNKNOWN
        Files.writeString(statusFile, "state=\\uZZZZ\n", StandardCharsets.UTF_8);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // Directory masquerading as status.properties -> UNKNOWN
        Files.delete(statusFile);
        Files.createDirectory(statusFile);
        assertThat(queue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        Files.delete(statusFile);

        // I/O failure verifying update directory -> UNKNOWN
        FaultFileSystem attrFailFs = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.READ_ATTRIBUTES, p -> p.equals(updateDir));
        FileUpdateQueue unreadableDirQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", attrFailFs.wrap(updateDir)));
        assertThat(unreadableDirQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // I/O failure verifying status.properties -> UNKNOWN
        Files.writeString(statusFile, "state=SUCCEEDED\ntargetVersion=4.4.0\n", StandardCharsets.UTF_8);
        FaultFileSystem statusAttrFailFs = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.READ_ATTRIBUTES, p -> p.equals(statusFile));
        FileUpdateQueue unreadableStatusQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", statusAttrFailFs.wrap(updateDir)));
        assertThat(unreadableStatusQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // I/O failure opening status.properties channel -> UNKNOWN
        FaultFileSystem readFailFs = new FaultFileSystem(FileSystems.getDefault())
                .failing(Operation.READ, p -> p.equals(statusFile));
        FileUpdateQueue unreadableReadQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", readFailFs.wrap(updateDir)));
        assertThat(unreadableReadQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);

        // Canonical path mismatch on status.properties -> refused -> UNKNOWN
        Path outsideDir = Files.createDirectory(dir.resolve("outside-status"));
        FaultFileSystem escapeStatusFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, _) -> p.equals(statusFile) ? outsideDir.resolve("status.properties") : null);
        FileUpdateQueue escapedStatusQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", escapeStatusFs.wrap(updateDir)));
        assertThat(escapedStatusQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
    }

    @Test
    @DisplayName("FileUpdateQueue rejects non-directory and canonical-path-escaping update, verification, and staged paths")
    void fileUpdateQueueRejectsNonDirectoryAndCanonicalEscapePaths(@TempDir Path dir) throws IOException {
        Path outside = Files.createDirectory(dir.resolve("outside-target"));
        Path sample = Files.writeString(dir.resolve("sample.jar"), "jar-bytes", StandardCharsets.UTF_8);
        ReleaseInfo release = new ReleaseInfo("v4.4.0", SemVer.parse("4.4.0").orElseThrow(), "", List.of(), 7);
        Instant now = Instant.parse("2026-12-08T12:00:00Z");

        // 1. Update directory appears as non-directory after createDirectories
        Path nonDirUpdate = dir.resolve("non-dir-update");
        FaultFileSystem nonDirUpdateFs = new FaultFileSystem(FileSystems.getDefault())
                .nonDirectories(p -> p.equals(nonDirUpdate));
        FileUpdateQueue nonDirUpdateQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", nonDirUpdateFs.wrap(nonDirUpdate)));
        assertThatThrownBy(nonDirUpdateQueue::createVerificationDirectory)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("update directory is not a real directory");

        // 2. Update directory canonical path differs from parent.toRealPath().resolve(name)
        Path swappedUpdate = Files.createDirectory(dir.resolve("swapped-update"));
        FaultFileSystem swappedUpdateFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, _) -> p.equals(swappedUpdate) ? outside : null);
        FileUpdateQueue swappedUpdateQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", swappedUpdateFs.wrap(swappedUpdate)));
        assertThat(swappedUpdateQueue.readStatus().state()).isEqualTo(UpdateStatus.State.UNKNOWN);
        assertThatThrownBy(swappedUpdateQueue::createVerificationDirectory)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("refusing symbolic link or reparse point");

        // 3. Verification directory appears non-directory after creation
        Path verifyNonDirRoot = Files.createDirectory(dir.resolve("verify-nondir-root"));
        FaultFileSystem verifyNonDirFs = new FaultFileSystem(FileSystems.getDefault())
                .nonDirectories(p -> p.getFileName() != null && p.getFileName().toString().startsWith(".verify-"));
        FileUpdateQueue verifyNonDirQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", verifyNonDirFs.wrap(verifyNonDirRoot)));
        assertThatThrownBy(verifyNonDirQueue::createVerificationDirectory)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("verification directory is not a real directory");

        // 4. Verification directory resolves outside update directory
        Path verifyEscapeRoot = Files.createDirectory(dir.resolve("verify-escape-root"));
        FaultFileSystem verifyEscapeFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, _) -> p.getFileName() != null && p.getFileName().toString().startsWith(".verify-")
                        ? outside : null);
        FileUpdateQueue verifyEscapeQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", verifyEscapeFs.wrap(verifyEscapeRoot)));
        assertThatThrownBy(verifyEscapeQueue::createVerificationDirectory)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("verification directory resolved outside update directory");

        // 5. Staged artifact resolves outside staging directory after atomic move
        Path stageEscapeRoot = Files.createDirectory(dir.resolve("stage-escape-root"));
        FaultFileSystem stageEscapeFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, _) -> p.getFileName() != null && "ledger-cli.jar".equals(p.getFileName().toString())
                        ? outside.resolve("ledger-cli.jar") : null);
        FileUpdateQueue stageEscapeQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", stageEscapeFs.wrap(stageEscapeRoot)));
        assertThatThrownBy(() -> stageEscapeQueue.stageAndRequest(release, Map.of("ledger-cli.jar", sample),
                Map.of("ledger-cli.jar", "abc"), "abc  ledger-cli.jar\n", "owner", now))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("staged artifact resolved outside staging directory");
        assertThat(stageEscapeRoot.resolve("request.properties")).doesNotExist();

        // 6. Staged directory resolves outside update directory
        Path stageDirEscapeRoot = Files.createDirectory(dir.resolve("staged-dir-escape-root"));
        FaultFileSystem stageDirEscapeFs = new FaultFileSystem(FileSystems.getDefault())
                .realPaths((p, _) -> p.getFileName() != null && "staged".equals(p.getFileName().toString())
                        ? outside : null);
        FileUpdateQueue stageDirEscapeQueue = new FileUpdateQueue(
                props("http://127.0.0.1:8080", stageDirEscapeFs.wrap(stageDirEscapeRoot)));
        assertThatThrownBy(() -> stageDirEscapeQueue.stageAndRequest(release, Map.of("ledger-cli.jar", sample),
                Map.of("ledger-cli.jar", "abc"), "abc  ledger-cli.jar\n", "owner", now))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("staged directory resolved outside update directory");
        assertThat(stageDirEscapeRoot.resolve("request.properties")).doesNotExist();
    }
}
