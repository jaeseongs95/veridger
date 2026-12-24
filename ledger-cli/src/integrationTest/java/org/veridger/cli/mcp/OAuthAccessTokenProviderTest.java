// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.files.FileKind;
import org.veridger.files.FileLocks;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.databind.json.JsonMapper;
import org.veridger.testing.Waits;
import java.time.Duration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("INT")
class OAuthAccessTokenProviderTest {

    @TempDir
    Path temporaryDirectory;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9231")
    @Test
    void persistsAndReusesAValidTokenAcrossProviderInstancesWithPrivateFiles() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Client client = new Client("reuse");

            OAuthAccessTokenProvider first = client.provider();
            OAuthAccessTokenProvider second = client.provider();
            URI resource = server.endpoint("/mcp");

            assertThat(first.login(resource)).isEqualTo("access-one");
            assertThat(second.login(resource)).isEqualTo("access-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.refreshRequests()).isEmpty();
            assertThat(client.browserCalls).hasValue(1);
            assertThat(server.codeRequests().getFirst()).containsKeys("client_id", "code_verifier", "resource");
            assertPkce(client.authorizationRequests.getFirst(), server.codeRequests().getFirst());
            assertThat(server.registrationRequests().getFirst()).contains("refresh_token");
            assertThat(client.output).allSatisfy(line ->
                    assertThat(line).doesNotContain("access-one").doesNotContain("refresh-one"));
            assertPrivateCache(client.home);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9232")
    @Test
    void refreshesExpiredAccessAndPersistsRotatedRefreshTokensForLaterProcesses() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 0));
            server.tokenResponse(200, token("access-three", "refresh-three", 3600));
            Client client = new Client("rotation");
            URI resource = server.endpoint("/mcp");

            assertThat(client.provider().login(resource))
                    .isEqualTo("access-one");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-two");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-three");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-three");

            assertThat(server.refreshRequests()).hasSize(2);
            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-two");
            assertThat(server.registrations()).hasSize(1);
            assertThat(client.browserCalls).hasValue(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9233")
    @Test
    void invalidGrantStartsOneFreshBrowserLoginAndUsesTheNewRegistration() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(400, "{\"error\":\"invalid_grant\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Client client = new Client("invalid-grant");
            URI resource = server.endpoint("/mcp");

            assertThat(client.provider().login(resource))
                    .isEqualTo("access-one");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-two");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(server.registrations()).hasSize(2);
            assertThat(server.codeRequests()).hasSize(2);
            assertThat(client.browserCalls).hasValue(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9234")
    @Test
    void transientRefreshFailurePreservesTheRefreshTokenAndDoesNotOpenTheBrowser() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(503, "{\"error\":\"temporarily_unavailable\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Client client = new Client("transient");
            URI resource = server.endpoint("/mcp");

            assertThat(client.provider().login(resource))
                    .isEqualTo("access-one");
            assertThatThrownBy(() -> client.provider().login(resource))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(client.browserCalls).hasValue(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9235")
    @Test
    void simultaneousProviderInstancesSerializeRefreshAndReuseTheRotatedResult() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Client client = new Client("parallel");
            URI resource = server.endpoint("/mcp");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-one");

            CountDownLatch release = new CountDownLatch(1);
            server.tokenGate = release;
            FutureTask<String> first = new FutureTask<>(() -> client.provider().login(resource));
            FutureTask<String> second = new FutureTask<>(() -> client.provider().login(resource));
            Thread.ofPlatform().daemon().start(first);
            try {
                Waits.untilOrFail("the first sign-in asks for a new token", Duration.ofSeconds(10),
                        () -> server.refreshRequests().size() == 1);
                Thread waiting = Thread.ofPlatform().daemon().start(second);
                Waits.untilOrFail("the second sign-in waits for the lock of the token file", Duration.ofSeconds(10),
                        () -> waitsForAFileLock(waiting));
            } finally {
                release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(client.browserCalls).hasValue(1);
        }
    }

    /** Whether the thread sleeps in {@link FileLocks} until another thread of this process gives its turn at the file back. */
    private static boolean waitsForAFileLock(Thread thread) {
        return thread.getState() == Thread.State.TIMED_WAITING && Stream.of(thread.getStackTrace())
                .map(StackTraceElement::getClassName).collect(Collectors.toSet())
                .containsAll(List.of(FileLocks.class.getName(), Semaphore.class.getName()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9236")
    @Test
    void isolatesDifferentRequestPathsEvenWhenTheyShareAResourceMetadataOrigin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Client client = new Client("paths");
            OAuthAccessTokenProvider provider = client.provider();

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(provider.login(server.endpoint("/other"))).isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(client.browserCalls).hasValue(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9237")
    @Test
    void rejectsAnotherOriginForgingMetadataForAResourceWithAnExistingCache() throws Exception {
        try (StubOAuthServer trusted = new StubOAuthServer();
                StubOAuthServer forged = new StubOAuthServer()) {
            trusted.tokenResponse(200, token("access-trusted", "refresh-trusted", 3600));
            Client client = new Client("forged-origin");
            OAuthAccessTokenProvider provider = client.provider();
            assertThat(provider.login(trusted.endpoint("/mcp"))).isEqualTo("access-trusted");

            forged.resourceOverride = trusted.origin();
            assertThatThrownBy(() -> provider.login(forged.endpoint("/mcp")))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED));
            assertThat(forged.registrations()).isEmpty();
            assertThat(forged.tokenRequests).isEmpty();
            assertThat(client.browserCalls).hasValue(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9238")
    @Test
    void corruptCacheEntryFallsBackToAProtectedBrowserLogin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Client client = new Client("corrupt");
            URI resource = server.endpoint("/mcp");
            assertThat(client.provider().login(resource))
                    .isEqualTo("access-one");

            Path cacheDirectory = cacheDirectory(client.home);
            Path entry;
            try (var entries = Files.list(cacheDirectory)) {
                entry = entries.filter(path -> path.getFileName().toString().startsWith("token-"))
                        .findFirst().orElseThrow();
            }
            Files.writeString(entry, "corrupt cache record", StandardCharsets.UTF_8);

            assertThat(client.provider().login(resource))
                    .isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(client.browserCalls).hasValue(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9239")
    @Test
    void requestsOfflineAccessOnlyWhenAuthorizationMetadataAdvertisesIt() throws Exception {
        Path supportedHome = profile("offline-supported");
        Path unsupportedHome = profile("offline-unsupported");
        List<String> supportedOutput = new CopyOnWriteArrayList<>();
        List<String> unsupportedOutput = new CopyOnWriteArrayList<>();
        List<Map<String, String>> supportedRequests = new CopyOnWriteArrayList<>();
        List<Map<String, String>> unsupportedRequests = new CopyOnWriteArrayList<>();
        AtomicInteger supportedBrowser = new AtomicInteger();
        AtomicInteger unsupportedBrowser = new AtomicInteger();

        try (StubOAuthServer supported = new StubOAuthServer(List.of("offline_access"));
                StubOAuthServer unsupported = new StubOAuthServer(null)) {
            supported.tokenResponse(200, token("access-supported", "refresh-supported", 3600));
            unsupported.tokenResponse(200, token("access-unsupported", null, 3600));
            provider(supportedHome, supportedOutput, supportedRequests, supportedBrowser)
                    .login(supported.endpoint("/mcp"));
            provider(unsupportedHome, unsupportedOutput, unsupportedRequests, unsupportedBrowser)
                    .login(unsupported.endpoint("/mcp"));

            assertThat(supportedRequests.getFirst().get("scope")).isEqualTo("offline_access");
            assertThat(unsupportedRequests.getFirst()).doesNotContainKey("scope");
        }
    }

    // a Windows home is usually not owned by the account and its folders inherit entries for the system and the
    // administrators. The tests below choose by what the file system can say (its attribute views), never by the name of the OS.

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9240")
    @Test
    void keepsTheCacheWhenTheParentFolderIsNotPrivateAndAnotherAccountMayOnlyRead() throws Exception {
        assumeAclFileSystem();
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("shared-parent");
            Path parent = Files.createDirectory(home.resolve(".veridger"));
            UserPrincipal reader = otherAccount();
            List<AclEntry> before = allow(parent, reader, ServicePrincipalAcl.READ_FOLDER);
            RecordingOutput output = new RecordingOutput();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), browserCalls).login(resource))
                    .isEqualTo("access-one");

            assertThat(output.warnings()).isEmpty();
            assertThat(browserCalls).hasValue(1);
            assertThat(server.codeRequests()).hasSize(1);
            assertPrivateCache(home);
            assertThat(Files.getFileAttributeView(parent, AclFileAttributeView.class).getAcl()).isEqualTo(before);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9241")
    @Test
    void signsInWithoutCacheAndWritesNothingWhenAnotherAccountMayChangeTheParentFolder() throws Exception {
        assumeAclFileSystem();
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("writable-parent");
            Path parent = Files.createDirectory(home.resolve(".veridger"));
            allow(parent, otherAccount(), EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA,
                    AclEntryPermission.APPEND_DATA, AclEntryPermission.DELETE_CHILD));
            RecordingOutput output = new RecordingOutput();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), browserCalls).login(resource))
                    .isEqualTo("access-two");

            assertThat(browserCalls).hasValue(2);
            assertThat(output.warnings()).hasSize(2).allSatisfy(warning -> {
                assertThat(warning).contains(cacheDirectory(home).toString()).contains("another account");
                assertThat(warning).doesNotContain("access-").doesNotContain("refresh-");
            });
            assertThat(cacheDirectory(home)).doesNotExist();
            assertThat(parent).isEmptyDirectory();
            assertThat(output.info()).doesNotContain("access-").doesNotContain("refresh-");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9242")
    @Test
    void signsInWithoutCacheWhenAnotherAccountMayChangeTheHome() throws Exception {
        assumeAclFileSystem();
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("writable-home");
            allow(home, otherAccount(), EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.DELETE_CHILD));
            RecordingOutput output = new RecordingOutput();

            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp"))).isEqualTo("access-one");

            assertThat(output.warnings()).hasSize(1);
            assertThat(home.resolve(".veridger")).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9243")
    @Test
    void doesNotUseOrWriteIntoAnExistingCacheFolderThatAnotherAccountMayRead() throws Exception {
        assumeAclFileSystem();
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("exposed-cache");
            Path cache = Files.createDirectories(cacheDirectory(home));
            allow(cache, otherAccount(), ServicePrincipalAcl.READ_FOLDER);
            RecordingOutput output = new RecordingOutput();

            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp"))).isEqualTo("access-one");

            assertThat(output.warnings()).hasSize(1);
            assertThat(cache).isEmptyDirectory();
        }
    }

    /**
     * a process that runs elevated owns what it creates as the administrators group, not as its account, and the cache
     * refuses a folder or file that its account does not own. A test cannot run elevated, so it watches how the protection is
     * used: every path the cache creates must be settled with the owner taken over, never judged with the owner left as it is.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9244")
    @Test
    void takesOverTheOwnerOfEveryFolderAndFileItCreatesBeforeJudgingThem() throws Exception {
        Path home = profile("takes-owner");
        List<FileProtection> watched = new ArrayList<>();
        OAuthTokenCache cache = new OAuthTokenCache(JsonMapper.builder().build(), new SystemProcessUser(),
                cacheDirectory(home), WellKnownAccounts.host(), protection -> {
                    FileProtection spy = mock(protection.getClass(), delegatesTo(protection));
                    watched.add(spy);
                    return spy;
                });
        String resource = "https://mcp.example/mcp";

        try (OAuthTokenCache.Locked locked = cache.lock(resource, resource, "https://issuer.example")) {
            locked.write(new OAuthTokenCache.Entry(resource, resource, "https://issuer.example", "client",
                    "http://127.0.0.1/callback", "https://issuer.example/token", "access", "refresh", 1L));
            assertThat(locked.read()).isPresent();
        }

        assertThat(watched).hasSize(1);
        List<String> settledWithOwner = new ArrayList<>();
        List<String> settledAsItIs = new ArrayList<>();
        for (var invocation : mockingDetails(watched.getFirst()).getInvocations()) {
            if ("settle".equals(invocation.getMethod().getName())) {
                String name = ((Path) invocation.getArgument(0)).getFileName().toString();
                ((Boolean) invocation.getArgument(1) ? settledWithOwner : settledAsItIs).add(name);
            }
        }
        assertThat(settledAsItIs).isEmpty();
        assertThat(settledWithOwner).contains(".veridger", "oauth")
                .anyMatch(name -> name.startsWith("lock-") && name.endsWith(".lck"))
                .filteredOn(name -> name.startsWith("..pinned-") && name.endsWith(".tmp")).hasSize(2);
        assertPrivateCache(home);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9245")
    @Test
    void refusesALinkInPlaceOfTheCacheFolderOrItsParent() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path target = Files.createDirectory(temporaryDirectory.resolve("link-target"));

            Path linkedCacheHome = profile("linked-cache");
            Files.createDirectory(linkedCacheHome.resolve(".veridger"));
            Path linkedCacheDir = cacheDirectory(linkedCacheHome);
            link(linkedCacheDir, target);
            Path linkedParentHome = profile("linked-parent");
            Path linkedParentDir = linkedParentHome.resolve(".veridger");
            link(linkedParentDir, target);
            Path linkedHome = temporaryDirectory.resolve("linked-home");
            link(linkedHome, target);
            RecordingOutput output = new RecordingOutput();
            try {
                assertThat(provider(linkedCacheHome, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                        .login(server.endpoint("/mcp"))).isEqualTo("access-one");
                assertThat(provider(linkedParentHome, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                        .login(server.endpoint("/mcp"))).isEqualTo("access-two");
                server.tokenResponse(200, token("access-three", "refresh-three", 3600));
                assertThat(provider(linkedHome, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                        .login(server.endpoint("/mcp"))).isEqualTo("access-three");

                assertThat(output.warnings()).hasSize(3);
                assertThat(target).isEmptyDirectory();
            } finally {
                Files.deleteIfExists(linkedCacheDir);
                Files.deleteIfExists(linkedParentDir);
                Files.deleteIfExists(linkedHome);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9246")
    @Test
    void callbackServerExplicitlyBindsIpv4LoopbackMatchingRedirectUri() throws IOException {
        java.net.InetSocketAddress address = OAuthAccessTokenProvider.callbackBindAddress();
        assertThat(address.getAddress()).isInstanceOf(java.net.Inet4Address.class);
        assertThat(address.getAddress().getHostAddress()).isEqualTo("127.0.0.1");
        assertThat(address.getPort()).isZero();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(address, 0);
        try {
            assertThat(server.getAddress().getAddress().getHostAddress()).isEqualTo("127.0.0.1");
            assertThat(server.getAddress().getPort()).isPositive();
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9247")
    @Test
    void aParentFolderOpenToOthersStaysRefusedWhereTheFileSystemHasPosixPermissions() throws Exception {
        assumeTrue(FileKind.of(temporaryDirectory) == FileKind.POSIX,
                "needs a file system with POSIX permissions");
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("posix-open-parent");
            Path parent = Files.createDirectory(home.resolve(".veridger"));
            Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwxr-xr-x"));
            RecordingOutput output = new RecordingOutput();

            assertThat(provider(home, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp"))).isEqualTo("access-one");

            assertThat(output.warnings()).hasSize(1);
            assertThat(cacheDirectory(home)).doesNotExist();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9248")
    @Test
    void unusableServerMetadataIsToldApartFromAFailedBrowserSignIn() throws Exception {
        Path home = profile("failure-kinds");
        RecordingOutput output = new RecordingOutput();
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> provider(home, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                .login(URI.create("http://127.0.0.1:" + closedPort + "/mcp")))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED));
        try (StubOAuthServer server = new StubOAuthServer()) {
            // No token response is queued: the token endpoint answers 500.
            assertThatThrownBy(() -> provider(home, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp")))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
        }
        assertThat(output.warnings()).isEmpty();
    }

    // --- metadata that cannot be used, a registration that is refused, a sign-in that is not completed ---

    private static org.veridger.cli.ErrorKey loginFailure(OAuthAccessTokenProvider provider, URI resource) {
        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() -> provider.login(resource));
        assertThat(failure).isInstanceOf(FailureException.class);
        return ((FailureException) failure).code();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9249")
    @Test
    void resourceMetadataThatIsMissingOrNamesNoResourceIsUnusable() throws Exception {
        try (StubOAuthServer missing = new StubOAuthServer(); StubOAuthServer noResource = new StubOAuthServer()) {
            missing.override("/.well-known/oauth-protected-resource/mcp", 404, "{}");
            String servers = "{\"authorization_servers\":[\"" + noResource.origin() + "\"]}";
            noResource.override("/.well-known/oauth-protected-resource/mcp", 200, servers);

            assertThat(loginFailure(provider(profile("missing"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new AtomicInteger()), missing.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
            assertThat(loginFailure(provider(profile("no-resource"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new AtomicInteger()), noResource.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9250")
    @Test
    void theMetadataOfTheOriginIsUsedWhenTheOneOfThePathNamesNoAuthorizationServer() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + server.origin() + "\",\"authorization_servers\":[]}");
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));

            assertThat(provider(profile("origin-metadata"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new AtomicInteger()).login(server.endpoint("/mcp")))
                    .isEqualTo("access-one");
            assertThat(server.requestedPaths()).contains("/.well-known/oauth-protected-resource/mcp",
                    "/.well-known/oauth-protected-resource");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9251")
    @Test
    void theAuthorizationMetadataOfTheIssuerIsUsedWhenTheOneOfTheResourceIsIncomplete() throws Exception {
        try (StubOAuthServer resource = new StubOAuthServer(); StubOAuthServer issuer = new StubOAuthServer()) {
            resource.override("/.well-known/oauth-protected-resource/mcp", 200, "{\"resource\":\"" + resource.origin()
                    + "\",\"authorization_servers\":[\"" + issuer.origin() + "\"]}");
            resource.override("/.well-known/oauth-authorization-server", 200, "{}");
            issuer.tokenResponse(200, token("access-issuer", "refresh-issuer", 3600));

            assertThat(provider(profile("issuer-metadata"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new AtomicInteger()).login(resource.endpoint("/mcp")))
                    .isEqualTo("access-issuer");
            assertThat(issuer.registrations()).hasSize(1);
            assertThat(resource.registrations()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9252")
    @Test
    void authorizationMetadataWithoutAnIssuerTakesTheAuthorizationServerOfTheResource() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            String origin = server.origin();
            server.override("/.well-known/oauth-authorization-server", 200, "{\"authorization_endpoint\":\"" + origin
                    + "/authorize\",\"token_endpoint\":\"" + origin + "/token\",\"registration_endpoint\":\"" + origin
                    + "/register\"}");
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));

            assertThat(provider(profile("no-issuer"), new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(),
                    new AtomicInteger()).login(server.endpoint("/mcp"))).isEqualTo("access-one");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9253")
    @Test
    void authorizationMetadataThatStaysIncompleteOrNamesAnIssuerNobodyListedIsUnusable() throws Exception {
        try (StubOAuthServer incomplete = new StubOAuthServer(); StubOAuthServer foreign = new StubOAuthServer();
                StubOAuthServer broken = new StubOAuthServer()) {
            incomplete.override("/.well-known/oauth-authorization-server", 200, "{}");
            String endpoints = "\"authorization_endpoint\":\"" + foreign.origin() + "/authorize\",\"token_endpoint\":\""
                    + foreign.origin() + "/token\",\"registration_endpoint\":\"" + foreign.origin() + "/register\"";
            foreign.override("/.well-known/oauth-authorization-server", 200,
                    "{\"issuer\":\"https://somebody-else.example\"," + endpoints + "}");
            broken.override("/.well-known/oauth-authorization-server", 500, "{}");

            int number = 0;
            for (StubOAuthServer server : List.of(incomplete, foreign, broken)) {
                assertThat(loginFailure(provider(profile("unusable-" + number++),
                        new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(), new AtomicInteger()),
                        server.endpoint("/mcp"))).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9254")
    @Test
    void aResourceThatIsNotAnHttpAddressWithoutUserInformationOrFragmentIsUnusable() throws Exception {
        int number = 0;
        for (String resource : List.of("ftp://example.test/mcp", "mcp-resource", "http://user@example.test/mcp",
                "http://example.test/mcp#fragment")) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                server.override("/.well-known/oauth-protected-resource/mcp", 200,
                        "{\"resource\":\"" + resource + "\",\"authorization_servers\":[\"" + server.origin() + "\"]}");

                assertThat(loginFailure(provider(profile("resource-" + number++),
                        new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(), new AtomicInteger()),
                        server.endpoint("/mcp"))).as(resource).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9255")
    @Test
    void aRegistrationThatIsRefusedOrGivesNoClientEndsTheSignIn() throws Exception {
        try (StubOAuthServer refused = new StubOAuthServer(); StubOAuthServer noClient = new StubOAuthServer()) {
            refused.override("/register", 500, "{}");
            noClient.override("/register", 201, "{\"client_id\":\" \"}");
            AtomicInteger browserCalls = new AtomicInteger();

            assertThat(loginFailure(provider(profile("refused"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), browserCalls), refused.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_FAILED);
            assertThat(loginFailure(provider(profile("no-client"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), browserCalls), noClient.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_FAILED);
            assertThat(browserCalls).hasValue(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9256")
    @Test
    @DisplayName("a redirect with the right state that carries an error, no code, or an error and a code ends the sign-in and nothing is stored")
    void aCallbackWithAnErrorOrWithoutACodeEndsTheSignInAndNothingIsStored() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            Path home = profile("bad-callback");
            for (Function<String, String> query : List.<Function<String, String>>of(
                    state -> "error=access_denied&state=" + state, state -> "state=" + state,
                    state -> "code=one-time-code&error=access_denied&state=" + state)) {
                OAuthAccessTokenProvider provider = providerWith(new OAuthTokenCache(JsonMapper.builder().build(),
                        new SystemProcessUser(), cacheDirectory(home)), new CopyOnWriteArrayList<String>()::add,
                        callbackWith(query), Clock.systemUTC());

                assertThat(loginFailure(provider, server.endpoint("/mcp"))).isEqualTo(ErrorCode.MCP_OAUTH_FAILED);
            }
            assertThat(server.codeRequests()).isEmpty();
        }
    }

    // --- every address of the metadata is held to the address rule, the redirects and the bodies are bounded, and a
    // stray request to the loopback address does not end the sign-in ---

    private static String protectedResource(String resource, String authorizationServer) {
        return "{\"resource\":\"" + resource + "\",\"authorization_servers\":[\"" + authorizationServer + "\"]}";
    }

    private static String authorizationMetadata(String issuer, String authorize, String token, String register) {
        return "{\"issuer\":\"" + issuer + "\",\"authorization_endpoint\":\"" + authorize + "\",\"token_endpoint\":\"" + token
                + "\",\"registration_endpoint\":\"" + register + "\"}";
    }

    /** The JSON text with spaces added to be exactly {@code size} bytes long: as long as asked and still valid. */
    private static String padded(String json, int size) {
        return json + " ".repeat(size - json.length());
    }

    /** One request to a loopback address, as the browser or a program of this machine would make it. */
    private static HttpResponse<Void> send(String method, String address) throws IOException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create(address)).timeout(java.time.Duration.ofSeconds(5))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during loopback callback", interrupted);
        }
    }

    private OAuthAccessTokenProvider providerFor(String name, OAuthAccessTokenProvider.AuthorizationBrowser browser)
            throws IOException {
        return providerWith(new OAuthTokenCache(JsonMapper.builder().build(), new SystemProcessUser(),
                cacheDirectory(profile(name))), new CopyOnWriteArrayList<String>()::add, browser, Clock.systemUTC());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9257")
    @Test
    @DisplayName("an authorization endpoint that is a file, a share, a script, ftp or plain http of a remote host is unusable metadata, the browser is not opened and nothing is registered")
    void anAuthorizationEndpointThatBreaksTheAddressRuleIsUnusableMetadata() throws Exception {
        int number = 0;
        for (String endpoint : List.of("file:///C:/Windows/System32/calc.exe", "smb://server/share/authorize",
                "javascript:alert(1)", "ftp://example.test/authorize", "http://0.0.0.0:9/authorize",
                "https://user:secret@example.test/authorize", "https://example.test/authorize#fragment")) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                String origin = server.origin();
                server.override("/.well-known/oauth-authorization-server", 200,
                        authorizationMetadata(origin, endpoint, origin + "/token", origin + "/register"));
                AtomicInteger browserCalls = new AtomicInteger();

                assertThat(loginFailure(provider(profile("authorize-" + number++), new CopyOnWriteArrayList<>(),
                        new CopyOnWriteArrayList<>(), browserCalls), server.endpoint("/mcp"))).as(endpoint)
                        .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
                assertThat(browserCalls).as(endpoint).hasValue(0);
                assertThat(server.registrations()).as(endpoint).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9258")
    @Test
    @DisplayName("a registration endpoint, a token endpoint or an issuer that is plain http of a remote host is unusable metadata, and nothing is registered or asked for a token")
    void aRegistrationTokenOrIssuerAddressOfARemoteHostInPlainHttpIsUnusableMetadata() throws Exception {
        String remote = "http://0.0.0.0:9";
        int number = 0;
        for (String which : List.of("registration", "token", "issuer")) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                String origin = server.origin();
                server.tokenResponse(200, token("access-one", "refresh-one", 3600));
                if ("issuer".equals(which)) {
                    server.override("/.well-known/oauth-protected-resource/mcp", 200, protectedResource(origin, remote));
                }
                server.override("/.well-known/oauth-authorization-server", 200, authorizationMetadata(
                        "issuer".equals(which) ? remote : origin, origin + "/authorize",
                        "token".equals(which) ? remote + "/token" : origin + "/token",
                        "registration".equals(which) ? remote + "/register" : origin + "/register"));
                AtomicInteger browserCalls = new AtomicInteger();

                assertThat(loginFailure(provider(profile("remote-" + number++), new CopyOnWriteArrayList<>(),
                        new CopyOnWriteArrayList<>(), browserCalls), server.endpoint("/mcp"))).as(which)
                        .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
                assertThat(browserCalls).as(which).hasValue(0);
                assertThat(server.registrations()).as(which).isEmpty();
                assertThat(server.codeRequests()).as(which).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9259")
    @Test
    @DisplayName("a metadata document behind up to three redirects (of any of the five statuses, relative or loopback addresses) is read, a fourth redirect is not followed")
    void metadataRedirectsAreFollowedUpToThreeTimes() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            String origin = server.origin();
            server.redirect("/.well-known/oauth-protected-resource/mcp", 301, "/r1");
            server.redirect("/r1", 302, origin + "/r2");
            server.redirect("/r2", 307, "/r3");
            server.override("/r3", 200, protectedResource(origin, origin));
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));

            assertThat(provider(profile("redirect-3"), new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(),
                    new AtomicInteger()).login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(server.requestedPaths()).contains("/r1", "/r2", "/r3");
        }
        int number = 0;
        for (int status : List.of(301, 302, 303, 307, 308)) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                server.redirect("/.well-known/oauth-protected-resource/mcp", status, "/moved");
                server.override("/moved", 200, protectedResource(server.origin(), server.origin()));
                server.tokenResponse(200, token("access-one", "refresh-one", 3600));

                assertThat(provider(profile("redirect-status-" + number++), new CopyOnWriteArrayList<>(),
                        new CopyOnWriteArrayList<>(), new AtomicInteger()).login(server.endpoint("/mcp")))
                        .as("status %d", status).isEqualTo("access-one");
            }
        }
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.redirect("/.well-known/oauth-protected-resource/mcp", 302, "/r1");
            server.redirect("/r1", 302, "/r2");
            server.redirect("/r2", 302, "/r3");
            server.redirect("/r3", 302, "/r4");
            server.override("/r4", 200, protectedResource(server.origin(), server.origin()));

            assertThat(loginFailure(provider(profile("redirect-4"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new AtomicInteger()), server.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
            assertThat(server.requestedPaths()).doesNotContain("/r4");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9260")
    @Test
    @DisplayName("a metadata redirect to an address that breaks the rule (user information, ftp, a file, plain http of a remote host) or without a target is not followed")
    void aMetadataRedirectThatBreaksTheAddressRuleIsNotFollowed() throws Exception {
        int number = 0;
        for (String target : java.util.Arrays.asList("USERINFO", "ftp://127.0.0.1/r1", "file:///C:/Windows/win.ini",
                "http://0.0.0.0:9/r1", null)) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                String location = "USERINFO".equals(target)
                        ? server.origin().replace("://", "://user:secret@") + "/r1"
                        : target;
                server.redirect("/.well-known/oauth-protected-resource/mcp", 302, location);
                server.override("/r1", 200, protectedResource(server.origin(), server.origin()));
                // AssertJ refuses a null description: the redirect without a target is named in words
                String described = location == null ? "a redirect without a Location" : location;

                assertThat(loginFailure(provider(profile("redirect-rule-" + number++), new CopyOnWriteArrayList<>(),
                        new CopyOnWriteArrayList<>(), new AtomicInteger()), server.endpoint("/mcp"))).as(described)
                        .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
                assertThat(server.requestedPaths()).as(described).doesNotContain("/r1");
                assertThat(server.registrations()).as(described).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9261")
    @Test
    @DisplayName("a metadata document of exactly 256 KiB is read, one byte more is unusable metadata")
    void aMetadataDocumentLongerThanTheLimitIsUnusable() throws Exception {
        int limit = 256 * 1024;
        try (StubOAuthServer server = new StubOAuthServer()) {
            String origin = server.origin();
            server.override("/.well-known/oauth-protected-resource/mcp", 200,
                    padded(protectedResource(origin, origin), limit));
            server.override("/.well-known/oauth-authorization-server", 200, padded(authorizationMetadata(origin,
                    origin + "/authorize", origin + "/token", origin + "/register"), limit));
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));

            assertThat(provider(profile("limit-met"), new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(),
                    new AtomicInteger()).login(server.endpoint("/mcp"))).isEqualTo("access-one");
        }
        int number = 0;
        for (String document : List.of("/.well-known/oauth-protected-resource/mcp",
                "/.well-known/oauth-authorization-server")) {
            try (StubOAuthServer server = new StubOAuthServer()) {
                String origin = server.origin();
                String json = document.contains("protected") ? protectedResource(origin, origin)
                        : authorizationMetadata(origin, origin + "/authorize", origin + "/token", origin + "/register");
                server.override(document, 200, padded(json, limit + 1));
                AtomicInteger browserCalls = new AtomicInteger();

                assertThat(loginFailure(provider(profile("limit-over-" + number++), new CopyOnWriteArrayList<>(),
                        new CopyOnWriteArrayList<>(), browserCalls), server.endpoint("/mcp"))).as(document)
                        .isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED);
                assertThat(browserCalls).as(document).hasValue(0);
                assertThat(server.registrations()).as(document).isEmpty();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9262")
    @Test
    @DisplayName("the answer to a client registration of exactly 256 KiB is read, one byte more ends the sign-in before the browser is opened")
    void aRegistrationAnswerLongerThanTheLimitEndsTheSignIn() throws Exception {
        int limit = 256 * 1024;
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.override("/register", 201, padded("{\"client_id\":\"client-big\"}", limit));
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));

            assertThat(provider(profile("registration-met"), new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(),
                    new AtomicInteger()).login(server.endpoint("/mcp"))).isEqualTo("access-one");
        }
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.override("/register", 201, padded("{\"client_id\":\"client-big\"}", limit + 1));
            AtomicInteger browserCalls = new AtomicInteger();

            assertThat(loginFailure(provider(profile("registration-over"), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), browserCalls), server.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_FAILED);
            assertThat(browserCalls).hasValue(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9263")
    @Test
    @DisplayName("a redirect to the loopback address with a wrong state, or none, is answered 400 and ignored, and the sign-in finishes with the redirect that carries the right state")
    void aRequestWithAWrongOrMissingStateDoesNotEndTheSignIn() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                String state = URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
                statuses.add(send("GET", redirect + "?code=stolen&state=forged").statusCode());
                statuses.add(send("GET", redirect + "?code=stolen").statusCode());
                statuses.add(send("GET", redirect).statusCode());
                statuses.add(send("GET", redirect + "?code=one-time-code&state=" + state).statusCode());
            };

            assertThat(providerFor("wrong-state", browser).login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(statuses).containsExactly(400, 400, 400, 200);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.codeRequests().getFirst()).containsEntry("code", "one-time-code");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9264")
    @Test
    @DisplayName("a request of another method than GET, also with the right state, is answered 405 with Allow: GET and ignored")
    void aRequestOfAnotherMethodIsRefusedAndIgnored() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            List<String> allowed = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                String state = URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
                for (String method : List.of("POST", "PUT", "DELETE", "HEAD", "OPTIONS")) {
                    HttpResponse<Void> response = send(method, redirect + "?code=stolen&state=" + state);
                    statuses.add(response.statusCode());
                    allowed.add(response.headers().firstValue("Allow").orElse(""));
                }
                statuses.add(send("GET", redirect + "?code=one-time-code&state=" + state).statusCode());
            };

            assertThat(providerFor("other-method", browser).login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(statuses).containsExactly(405, 405, 405, 405, 405, 200);
            assertThat(allowed).containsOnly("GET");
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.codeRequests().getFirst()).containsEntry("code", "one-time-code");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9265")
    @Test
    @DisplayName("once the sign-in is decided, a later request with the right state is answered with that result and changes nothing")
    void aLaterRequestDoesNotChangeTheDecidedResult() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                String state = URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
                statuses.add(send("GET", redirect + "?code=one-time-code&state=" + state).statusCode());
                statuses.add(send("GET", redirect + "?error=access_denied&state=" + state).statusCode());
            };

            assertThat(providerFor("decided-success", browser).login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(statuses).containsExactly(200, 200);
            assertThat(server.codeRequests()).hasSize(1);
        }
        try (StubOAuthServer server = new StubOAuthServer()) {
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                String state = URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
                statuses.add(send("GET", redirect + "?error=access_denied&state=" + state).statusCode());
                statuses.add(send("GET", redirect + "?code=one-time-code&state=" + state).statusCode());
            };

            assertThat(loginFailure(providerFor("decided-failure", browser), server.endpoint("/mcp")))
                    .isEqualTo(ErrorCode.MCP_OAUTH_FAILED);
            assertThat(statuses).containsExactly(400, 400);
            assertThat(server.codeRequests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9266")
    @Test
    @DisplayName("a state that is shorter, longer, empty, differs in its first or last character, or carries an encoded NUL is refused, and the right one is accepted")
    void everyStateThatIsNotTheRightOneIsRefused() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                String right = parameters.get("state");
                String front = right.substring(0, right.length() - 1);
                String first = right.charAt(0) == 'A' ? "B" : "A";
                String last = right.endsWith("A") ? "B" : "A";
                for (String state : List.of(front, right + "x", "", first + right.substring(1), front + last, "%00",
                        right + "%00")) {
                    statuses.add(send("GET", redirect + "?code=stolen&state=" + state).statusCode());
                }
                statuses.add(send("GET", redirect + "?code=one-time-code&state="
                        + URLEncoder.encode(right, StandardCharsets.UTF_8)).statusCode());
            };

            assertThat(providerFor("state-forms", browser).login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(statuses).containsExactly(400, 400, 400, 400, 400, 400, 400, 200);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.codeRequests().getFirst()).containsEntry("code", "one-time-code");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9267")
    @Test
    @DisplayName("the endpoints of the metadata are used in their normal form: an authorization endpoint in upper case with a query is opened in lower case with the query kept")
    void anAuthorizationEndpointWithAQueryIsOpenedInItsNormalForm() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            String origin = server.origin();
            server.override("/.well-known/oauth-authorization-server", 200, authorizationMetadata(origin,
                    "HTTP" + origin.substring(4) + "/authorize?tenant=acme", origin + "/token", origin + "/register"));
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<URI> opened = new CopyOnWriteArrayList<>();

            assertThat(providerFor("normal-form", authorizationUri -> {
                opened.add(authorizationUri);
                completeSignIn(authorizationUri);
            }).login(server.endpoint("/mcp"))).isEqualTo("access-one");

            assertThat(opened).hasSize(1);
            URI address = opened.getFirst();
            assertThat(address.getScheme()).isEqualTo("http");
            assertThat(address.getRawAuthority()).isEqualTo(URI.create(origin).getRawAuthority());
            assertThat(address.getPath()).isEqualTo("/authorize");
            assertThat(query(address.getRawQuery())).containsEntry("tenant", "acme").containsEntry("response_type", "code");
        }
    }

    // --- a credential cache that fails: the sign-in goes on without it and says so ---

    private OAuthTokenCache failingCache(OAuthTokenCache.Locked locked) throws IOException {
        OAuthTokenCache cache = mock(OAuthTokenCache.class);
        when(cache.directory()).thenReturn(temporaryDirectory.resolve("unusable-cache"));
        when(cache.lock(any(), any(), any())).thenReturn(locked);
        return cache;
    }

    private static OAuthTokenCache.Entry cached(StubOAuthServer server, String tokenEndpoint, @Nullable String refreshToken,
            long expiresAt) {
        String resource = server.origin();
        return new OAuthTokenCache.Entry(server.origin() + "/mcp", resource, resource, "client-cached",
                "http://127.0.0.1:9/oauth/callback", tokenEndpoint, "access-cached", refreshToken, expiresAt);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9268")
    @Test
    void aCacheThatCannotBeReadOrReleasedIsToldAndTheSignInGoesOnWithoutIt() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenThrow(new IOException("read denied"));
            org.mockito.Mockito.doThrow(new IOException("release denied")).when(locked).close();
            RecordingOutput output = new RecordingOutput();

            String access = signInWith(locked, output, server);

            assertThat(access).isEqualTo("access-one");
            assertThat(output.warnings()).hasSize(1);
            assertThat(output.warnings().getFirst()).contains("read denied");
            org.mockito.Mockito.verify(locked, org.mockito.Mockito.never()).write(any());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9269")
    @Test
    void aCacheThatCannotBeWrittenIsToldWithTheKindOfTheFailureWhenItHasNoMessage() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenReturn(java.util.Optional.empty());
            org.mockito.Mockito.doThrow(new IOException()).when(locked).write(any());
            RecordingOutput output = new RecordingOutput();

            String access = signInWith(locked, output, server);

            assertThat(access).isEqualTo("access-one");
            assertThat(output.warnings()).hasSize(1);
            assertThat(output.warnings().getFirst()).contains("IOException");
            org.mockito.Mockito.verify(locked).close();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9270")
    @Test
    void aCacheThatCannotBeReleasedAfterASuccessfulSignInIsToldOnce() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenReturn(java.util.Optional.empty());
            org.mockito.Mockito.doThrow(new IOException("release denied")).when(locked).close();
            RecordingOutput output = new RecordingOutput();

            String access = signInWith(locked, output, server);

            assertThat(access).isEqualTo("access-one");
            assertThat(output.warnings()).hasSize(1);
            assertThat(output.warnings().getFirst()).contains("release denied");
            org.mockito.Mockito.verify(locked).write(any());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9271")
    @Test
    void aCacheThatCannotDropARejectedCredentialIsToldAndAFreshSignInFollows() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(400, "{\"error\":\"invalid_grant\"}");
            server.tokenResponse(200, token("access-fresh", "refresh-fresh", 3600));
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenReturn(java.util.Optional.of(cached(server, server.origin() + "/token", "refresh-old", 1L)));
            org.mockito.Mockito.doThrow(new IOException("drop denied")).when(locked).invalidate();
            RecordingOutput output = new RecordingOutput();

            String access = signInWith(locked, output, server);

            assertThat(access).isEqualTo("access-fresh");
            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(output.warnings()).hasSize(1);
            assertThat(output.warnings().getFirst()).contains("drop denied");
            org.mockito.Mockito.verify(locked, org.mockito.Mockito.never()).write(any());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9272")
    @Test
    void aCredentialThatCannotBeJudgedExpiredIsRefreshed() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-refreshed", "refresh-two", 3600));
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenReturn(java.util.Optional.of(cached(server, server.origin() + "/token", "refresh-one",
                    Long.MAX_VALUE)));
            RecordingOutput output = new RecordingOutput();

            // a clock at the end of time: 30 seconds on top of it do not exist, so the expiry cannot be compared
            String access = providerWith(failingCache(locked), output, _ -> {
                throw new IOException("no browser expected");
            }, Clock.fixed(java.time.Instant.MAX, java.time.ZoneOffset.UTC)).login(server.endpoint("/mcp"));

            assertThat(access).isEqualTo("access-refreshed");
            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(output.warnings()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9273")
    @Test
    void aCredentialOfAnotherTokenEndpointOrWithoutARefreshTokenStartsAFreshSignIn() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            for (int i = 0; i < 3; i++) {
                server.tokenResponse(200, token("access-" + i, "refresh-" + i, 3600));
            }
            long later = System.currentTimeMillis() + 3_600_000L;
            List<OAuthTokenCache.Entry> unusable = List.of(
                    cached(server, server.origin() + "/elsewhere", "refresh-old", later),
                    cached(server, "not a valid endpoint", "refresh-old", later),
                    cached(server, server.origin() + "/token", null, 1L));
            AtomicInteger browserCalls = new AtomicInteger();

            for (int i = 0; i < unusable.size(); i++) {
                OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
                when(locked.read()).thenReturn(java.util.Optional.of(unusable.get(i)));
                String access = providerWith(failingCache(locked), new RecordingOutput(), authorizationUri -> {
                    browserCalls.incrementAndGet();
                    completeSignIn(authorizationUri);
                }, Clock.systemUTC()).login(server.endpoint("/mcp"));

                assertThat(access).isEqualTo("access-" + i);
            }
            assertThat(browserCalls).hasValue(unusable.size());
            assertThat(server.refreshRequests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9274")
    @Test
    @DisplayName("metadata validation rejects plain http loopback targets when https is required and a malformed callback query returns 400")
    void metadataRejectsLoopbackHttpWhenHttpsRequiredAndMalformedCallbackReturns400() throws Exception {
        for (String loopback : List.of("http://127.0.0.1:8080/x", "http://localhost:8080/x", "http://[::1]:8080/x")) {
            assertThatThrownBy(() -> invokeNormalizeUriRequiringHttps(loopback))
                    .isInstanceOfSatisfying(FailureException.class,
                            refused -> assertThat(refused.code()).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED));
        }
        assertThat(invokeNormalizeUriRequiringHttps("https://auth.example.test/authorize?tenant=acme"))
                .isEqualTo("https://auth.example.test/authorize?tenant=acme");

        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            List<Integer> statuses = new CopyOnWriteArrayList<>();
            OAuthAccessTokenProvider.AuthorizationBrowser browser = authorizationUri -> {
                Map<String, String> parameters = query(authorizationUri.getRawQuery());
                String redirect = parameters.get("redirect_uri");
                URI redirectUri = URI.create(redirect);
                String state = URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
                try (var socket = new java.net.Socket(redirectUri.getHost(), redirectUri.getPort());
                        var reader = new java.io.BufferedReader(
                                new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
                    var out = socket.getOutputStream();
                    String raw = "GET " + redirectUri.getRawPath() + "?state=%ZZ HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(raw.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    String statusLine = reader.readLine();
                    assertThat(statusLine).isNotNull();
                    statuses.add(Integer.parseInt(statusLine.split(" ")[1]));
                }
                statuses.add(send("GET", redirect + "?code=one-time-code&state=" + state).statusCode());
            };

            assertThat(providerFor("malformed-callback", browser).login(server.endpoint("/mcp")))
                    .isEqualTo("access-one");
            assertThat(statuses).containsExactly(400, 200);
            assertThat(server.codeRequests()).hasSize(1);
        }
    }

    /** The provider's address check for an address that must use https (its private {@code normalizeUri}). */
    private static String invokeNormalizeUriRequiringHttps(String value) {
        try {
            var method = OAuthAccessTokenProvider.class.getDeclaredMethod("normalizeUri", String.class, boolean.class);
            method.setAccessible(true);
            return (String) method.invoke(null, value, true);
        } catch (java.lang.reflect.InvocationTargetException target) {
            if (target.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(target.getCause());
        } catch (ReflectiveOperationException reflection) {
            throw new IllegalStateException(reflection);
        }
    }

    private OAuthAccessTokenProvider providerWith(OAuthTokenCache cache, CliOutput output,
            OAuthAccessTokenProvider.AuthorizationBrowser browser, Clock clock) {
        return new OAuthAccessTokenProvider(JsonMapper.builder().build(), output, messages(), cache, browser, clock);
    }

    /** The messages the provider prints, as plain English lines (the arguments of the cache warning joined). */
    private static CliMessages messages() {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get(eq("mcp.oauth.open"), any(String[].class))).thenReturn("Opening authorization page");
        when(messages.get(eq("mcp.oauth.cache.unavailable"), any(String[].class))).thenAnswer(invocation ->
                "Private credential storage " + String.join(" | ", (String[]) invocation.getRawArguments()[1]));
        when(messages.get("mcp.oauth.done")).thenReturn("Sign-in complete");
        when(messages.get("mcp.oauth.failed")).thenReturn("Sign-in failed");
        when(messages.get("mcp.oauth.ignored")).thenReturn("Request ignored");
        return messages;
    }

    /** One home and what the providers made on it record: the console lines, the authorization requests and browser opens. */
    private final class Client {

        private final Path home;
        private final List<String> output = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
        private final AtomicInteger browserCalls = new AtomicInteger();

        private Client(String name) throws IOException {
            home = profile(name);
        }

        /** A new provider (as a new process would make) on this home, whose browser signs in at once. */
        private OAuthAccessTokenProvider provider() {
            return OAuthAccessTokenProviderTest.this.provider(home, output, authorizationRequests, browserCalls);
        }
    }

    /** The sign-in through a cache whose lock is {@code locked}, with a browser that signs in, told on {@code output}. */
    private String signInWith(OAuthTokenCache.Locked locked, RecordingOutput output, StubOAuthServer server)
            throws IOException {
        return providerWith(failingCache(locked), output, OAuthAccessTokenProviderTest::completeSignIn, Clock.systemUTC())
                .login(server.endpoint("/mcp"));
    }

    /** The browser of a user who signs in: the authorization server sends them back to the loopback address with a code. */
    private static void completeSignIn(URI authorizationUri) throws IOException {
        callbackWith(state -> "code=one-time-code&state=" + URLEncoder.encode(state, StandardCharsets.UTF_8))
                .open(authorizationUri);
    }

    private static OAuthAccessTokenProvider.AuthorizationBrowser callbackWith(Function<String, String> queryFor) {
        return authorizationUri -> {
            Map<String, String> parameters = query(authorizationUri.getRawQuery());
            URI callback = URI.create(parameters.get("redirect_uri") + "?" + queryFor.apply(parameters.get("state")));
            try (HttpClient client = HttpClient.newHttpClient()) {
                client.send(HttpRequest.newBuilder(callback).timeout(java.time.Duration.ofSeconds(5))
                        .GET().build(), HttpResponse.BodyHandlers.discarding());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted during loopback callback", interrupted);
            }
        };
    }

    private OAuthAccessTokenProvider provider(Path home, List<String> output,
            List<Map<String, String>> authorizationRequests, AtomicInteger browserCalls) {
        return provider(home, output::add, authorizationRequests, browserCalls);
    }

    private OAuthAccessTokenProvider provider(Path home, CliOutput output,
            List<Map<String, String>> authorizationRequests, AtomicInteger browserCalls) {
        JsonMapper mapper = JsonMapper.builder().build();
        OAuthTokenCache cache = new OAuthTokenCache(mapper, new SystemProcessUser(), cacheDirectory(home));
        return new OAuthAccessTokenProvider(mapper, output, messages(), cache, authorizationUri -> {
            browserCalls.incrementAndGet();
            Map<String, String> parameters = query(authorizationUri.getRawQuery());
            authorizationRequests.add(parameters);
            URI callback = URI.create(parameters.get("redirect_uri") + "?code="
                    + URLEncoder.encode("one-time-code", StandardCharsets.UTF_8) + "&state="
                    + URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8));
            try (HttpClient client = HttpClient.newHttpClient()) {
                HttpResponse<Void> response = client.send(
                        HttpRequest.newBuilder(callback).timeout(java.time.Duration.ofSeconds(5)).GET().build(),
                        HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() != 200) {
                    throw new IOException("Loopback callback was rejected");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted during loopback callback", interrupted);
            }
        }, Clock.systemUTC());
    }

    /**
     * A home as Windows makes one: full control for the account, the system and the administrators, inherited by what is created
     * in it, and nothing else (the entries of the temporary folder of this machine, which other accounts may write, are not
     * inherited). A home of a file system without ACLs is made as it is.
     */
    private Path profile(String name) throws IOException {
        Path home = temporaryDirectory.resolve(name);
        Files.createDirectory(home);
        FileSystem files = home.getFileSystem();
        if (FileKind.of(home) == FileKind.ACL) {
            UserPrincipal account = new SystemProcessUser().current(files);
            WellKnownAccounts host = WellKnownAccounts.host();
            List<AclEntry> acl = new java.util.ArrayList<>(ServicePrincipalAcl.ownerOnly(account, true));
            for (WellKnownAccount builtIn : List.of(WellKnownAccount.SYSTEM, WellKnownAccount.ADMINISTRATORS)) {
                acl.addAll(ServicePrincipalAcl.ownerOnly(ServicePrincipalAcl.principal(files, builtIn, host), true));
            }
            Files.getFileAttributeView(home, AclFileAttributeView.class).setAcl(acl);
        }
        return home;
    }

    private void assumeAclFileSystem() throws IOException {
        assumeTrue(FileKind.of(temporaryDirectory) == FileKind.ACL,
                "needs a file system with ACLs and without POSIX permissions");
    }

    private UserPrincipal otherAccount() throws IOException {
        return ServicePrincipalAcl.principal(temporaryDirectory.getFileSystem());
    }

    /** Adds an ALLOW entry for {@code who} to the ACL of {@code path} and returns the ACL as the file system holds it. */
    private static List<AclEntry> allow(Path path, UserPrincipal who,
            java.util.Set<AclEntryPermission> permissions) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
        List<AclEntry> acl = new java.util.ArrayList<>(view.getAcl());
        acl.add(AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(who)
                .setPermissions(permissions).build());
        view.setAcl(acl);
        return view.getAcl();
    }

    private static void link(Path link, Path target) throws IOException {
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, target);
    }

    private static Path cacheDirectory(Path home) {
        return home.resolve(".veridger").resolve("oauth");
    }

    private static void assertPrivateCache(Path home) throws IOException {
        Path cacheDirectory = cacheDirectory(home);
        SystemProcessUser processUser = new SystemProcessUser();
        FileProtection protection = FileProtection.select(cacheDirectory, fileSystem ->
                        new FileProtection.Acl(processUser.current(fileSystem)))
                .orElseThrow();
        assertThat(Files.isDirectory(cacheDirectory, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(protection.openExposure(cacheDirectory)).isEmpty();
        try (var entries = Files.list(cacheDirectory)) {
            List<Path> paths = entries.toList();
            assertThat(paths).isNotEmpty();
            for (Path path : paths) {
                assertThat(Files.isSymbolicLink(path)).isFalse();
                assertThat(protection.openExposure(path)).isEmpty();
                assertThat(Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))
                        .isEqualTo(processUser.current(path.getFileSystem()));
            }
        }
    }

    private static void assertPkce(Map<String, String> authorization, Map<String, String> tokenRequest)
            throws Exception {
        assertThat(authorization.get("code_challenge_method")).isEqualTo("S256");
        String verifier = tokenRequest.get("code_verifier");
        String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        assertThat(authorization.get("code_challenge")).isEqualTo(expected);
    }

    private static String token(String accessToken, @Nullable String refreshToken, long expiresInSeconds) {
        String refresh = refreshToken == null ? "" : ",\"refresh_token\":\"" + refreshToken + "\"";
        return "{\"access_token\":\"" + accessToken + "\",\"token_type\":\"Bearer\",\"expires_in\":"
                + expiresInSeconds + refresh + "}";
    }

    private static Map<String, String> query(String query) {
        return QueryParameters.parse(query);
    }

    private record Redirect(int status, @Nullable String location) {
    }

    private record TokenResponse(int status, String body) {
    }

    private static final class StubOAuthServer implements AutoCloseable {

        private final HttpServer server;
        /** A thread for each request, so a token request that is held keeps no other request waiting. */
        private final ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
        @Getter(AccessLevel.PACKAGE)
        private final List<String> registrationRequests = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> tokenRequests = new CopyOnWriteArrayList<>();
        private final ConcurrentLinkedQueue<TokenResponse> tokenResponses = new ConcurrentLinkedQueue<>();
        private final @Nullable List<String> scopesSupported;
        private volatile @Nullable String resourceOverride;
        /** What a request of a token waits for before it is answered; open unless a test sets another one. */
        private volatile CountDownLatch tokenGate = new CountDownLatch(0);
        private final AtomicInteger clientSequence = new AtomicInteger();
        private final Map<String, TokenResponse> overrides = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<String, Redirect> redirects = new java.util.concurrent.ConcurrentHashMap<>();
        @Getter(AccessLevel.PACKAGE)
        private final List<String> requestedPaths = new CopyOnWriteArrayList<>();

        private StubOAuthServer() throws IOException {
            this(null);
        }

        private StubOAuthServer(@Nullable List<String> scopesSupported) throws IOException {
            this.scopesSupported = scopesSupported;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(requests);
            server.createContext("/", this::handle);
            server.start();
        }

        URI endpoint(String path) {
            return URI.create(origin() + path);
        }

        String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void tokenResponse(int status, String body) {
            tokenResponses.add(new TokenResponse(status, body));
        }

        /** Answers {@code path} with this status and body instead of what the server would say. */
        void override(String path, int status, String body) {
            overrides.put(path, new TokenResponse(status, body));
        }

        /** Answers {@code path} with a redirect of this status to {@code location} (no {@code Location} header when null). */
        void redirect(String path, int status, @Nullable String location) {
            redirects.put(path, new Redirect(status, location));
        }

        List<String> registrations() {
            return registrationRequests;
        }

        List<Map<String, String>> codeRequests() {
            return tokenRequests.stream().filter(request -> "authorization_code".equals(request.get("grant_type")))
                    .toList();
        }

        List<Map<String, String>> refreshRequests() {
            return tokenRequests.stream().filter(request -> "refresh_token".equals(request.get("grant_type")))
                    .toList();
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            requestedPaths.add(path);
            TokenResponse overridden = overrides.get(path);
            Redirect redirect = redirects.get(path);
            if (redirect != null) {
                if (redirect.location() != null) {
                    exchange.getResponseHeaders().set("Location", redirect.location());
                }
                exchange.sendResponseHeaders(redirect.status(), -1);
                exchange.close();
            } else if (overridden != null) {
                respond(exchange, overridden.status(), overridden.body());
            } else if (path.contains("oauth-protected-resource")) {
                String resource = resourceOverride == null ? origin() : resourceOverride;
                respond(exchange, 200, "{\"resource\":\"" + resource + "\",\"authorization_servers\":[\""
                        + origin() + "\"]}");
            } else if (path.endsWith("oauth-authorization-server")) {
                String scopes = scopesSupported == null ? "" : ",\"scopes_supported\":[\""
                        + String.join("\",\"", scopesSupported) + "\"]";
                respond(exchange, 200, "{\"issuer\":\"" + origin() + "\",\"authorization_endpoint\":\""
                        + origin() + "/authorize\",\"token_endpoint\":\"" + origin()
                        + "/token\",\"registration_endpoint\":\"" + origin() + "/register\"" + scopes + "}");
            } else if ("/register".equals(path)) {
                registrationRequests.add(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString());
                String clientId = "client-" + clientSequence.incrementAndGet();
                respond(exchange, 201, "{\"client_id\":\"" + clientId + "\"}");
            } else if ("/token".equals(path)) {
                tokenRequests.add(form(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString()));
                TokenResponse response = tokenResponses.poll();
                try {
                    if (!tokenGate.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("Token endpoint was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Token endpoint interrupted", interrupted);
                }
                if (response == null) {
                    respond(exchange, 500, "{\"error\":\"server_error\"}");
                } else {
                    respond(exchange, response.status(), response.body());
                }
            } else {
                respond(exchange, 404, "{}");
            }
        }

        private static Map<String, String> form(String encoded) {
            return query(encoded);
        }

        private static void respond(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var response = exchange.getResponseBody()) {
                response.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
            requests.shutdownNow();
        }
    }
}
