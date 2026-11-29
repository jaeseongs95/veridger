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
import java.net.URLDecoder;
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
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.files.FileKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.databind.json.JsonMapper;

class OAuthAccessTokenProviderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void persistsAndReusesAValidTokenAcrossProviderInstancesWithPrivateFiles() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("reuse");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();

            OAuthAccessTokenProvider first = provider(home, output, authorizationRequests, browserCalls);
            OAuthAccessTokenProvider second = provider(home, output, authorizationRequests, browserCalls);
            URI resource = server.endpoint("/mcp");

            assertThat(first.login(resource)).isEqualTo("access-one");
            assertThat(second.login(resource)).isEqualTo("access-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.refreshRequests()).isEmpty();
            assertThat(browserCalls).hasValue(1);
            assertThat(server.codeRequests().getFirst()).containsKeys("client_id", "code_verifier", "resource");
            assertPkce(authorizationRequests.getFirst(), server.codeRequests().getFirst());
            assertThat(server.registrationRequests().getFirst()).contains("refresh_token");
            assertThat(output).allSatisfy(line -> {
                assertThat(line).doesNotContain("access-one").doesNotContain("refresh-one");
            });
            assertPrivateCache(home);
        }
    }

    @Test
    void refreshesExpiredAccessAndPersistsRotatedRefreshTokensForLaterProcesses() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 0));
            server.tokenResponse(200, token("access-three", "refresh-three", 3600));
            Path home = profile("rotation");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-three");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-three");

            assertThat(server.refreshRequests()).hasSize(2);
            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-two");
            assertThat(server.registrations()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void invalidGrantStartsOneFreshBrowserLoginAndUsesTheNewRegistration() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(400, "{\"error\":\"invalid_grant\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("invalid-grant");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(server.registrations()).hasSize(2);
            assertThat(server.codeRequests()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

    @Test
    void transientRefreshFailurePreservesTheRefreshTokenAndDoesNotOpenTheBrowser() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(503, "{\"error\":\"temporarily_unavailable\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("transient");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThatThrownBy(() -> provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void simultaneousProviderInstancesSerializeRefreshAndReuseTheRotatedResult() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            server.tokenDelayMillis = 150;
            Path home = profile("parallel");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");

            OAuthAccessTokenProvider first = provider(home, output, authorizationRequests, browserCalls);
            OAuthAccessTokenProvider second = provider(home, output, authorizationRequests, browserCalls);
            CountDownLatch start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var firstResult = executor.submit(() -> {
                    start.await();
                    return first.login(resource);
                });
                var secondResult = executor.submit(() -> {
                    start.await();
                    return second.login(resource);
                });
                start.countDown();
                assertThat(firstResult.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");
                assertThat(secondResult.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");
            }

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void isolatesDifferentRequestPathsEvenWhenTheyShareAResourceMetadataOrigin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("paths");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            OAuthAccessTokenProvider provider = provider(home, output, authorizationRequests, browserCalls);

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(provider.login(server.endpoint("/other"))).isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

    @Test
    void rejectsAnotherOriginForgingMetadataForAResourceWithAnExistingCache() throws Exception {
        try (StubOAuthServer trusted = new StubOAuthServer();
                StubOAuthServer forged = new StubOAuthServer()) {
            trusted.tokenResponse(200, token("access-trusted", "refresh-trusted", 3600));
            Path home = profile("forged-origin");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            OAuthAccessTokenProvider provider = provider(home, output, authorizationRequests, browserCalls);
            assertThat(provider.login(trusted.endpoint("/mcp"))).isEqualTo("access-trusted");

            forged.resourceOverride = trusted.origin();
            assertThatThrownBy(() -> provider.login(forged.endpoint("/mcp")))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED));
            assertThat(forged.registrations()).isEmpty();
            assertThat(forged.tokenRequests).isEmpty();
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void corruptCacheEntryFallsBackToAProtectedBrowserLogin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("corrupt");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");

            Path cacheDirectory = cacheDirectory(home);
            Path entry;
            try (var entries = Files.list(cacheDirectory)) {
                entry = entries.filter(path -> path.getFileName().toString().startsWith("token-"))
                        .findFirst().orElseThrow();
            }
            Files.writeString(entry, "corrupt cache record", StandardCharsets.UTF_8);

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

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

    // I-0109: a Windows home is usually not owned by the account and its folders inherit entries for the system and the
    // administrators. The tests below choose by what the file system can say (its attribute views), never by the name of the OS.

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
     * I-0109: a process that runs elevated owns what it creates as the administrators group, not as its account, and the cache
     * refuses a folder or file that its account does not own. A test cannot run elevated, so it watches how the protection is
     * used: every path the cache creates must be settled with the owner taken over, never judged with the owner left as it is.
     */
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
                .filteredOn(name -> name.startsWith(".oauth-") && name.endsWith(".tmp")).hasSize(2);
        assertPrivateCache(home);
    }

    @Test
    void refusesALinkInPlaceOfTheCacheFolderOrItsParent() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path target = Files.createDirectory(temporaryDirectory.resolve("link-target"));

            Path linkedCacheHome = profile("linked-cache");
            Files.createDirectory(linkedCacheHome.resolve(".veridger"));
            link(cacheDirectory(linkedCacheHome), target);
            Path linkedParentHome = profile("linked-parent");
            link(linkedParentHome.resolve(".veridger"), target);
            RecordingOutput output = new RecordingOutput();

            assertThat(provider(linkedCacheHome, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(provider(linkedParentHome, output, new CopyOnWriteArrayList<>(), new AtomicInteger())
                    .login(server.endpoint("/mcp"))).isEqualTo("access-two");

            assertThat(output.warnings()).hasSize(2);
            assertThat(target).isEmptyDirectory();
        }
    }

    @Test
    void aParentFolderOpenToOthersStaysRefusedWhereTheFileSystemHasPosixPermissions() throws Exception {
        assumeTrue(FileKind.of(temporaryDirectory.getFileSystem()) == FileKind.POSIX,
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

    private OAuthAccessTokenProvider provider(Path home, List<String> output,
            List<Map<String, String>> authorizationRequests, AtomicInteger browserCalls) {
        return provider(home, (CliOutput) output::add, authorizationRequests, browserCalls);
    }

    private OAuthAccessTokenProvider provider(Path home, CliOutput output,
            List<Map<String, String>> authorizationRequests, AtomicInteger browserCalls) {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get(eq("mcp.oauth.open"), any(String[].class))).thenReturn("Opening authorization page");
        when(messages.get(eq("mcp.oauth.cache.unavailable"), any(String[].class))).thenAnswer(invocation ->
                "Private credential storage " + String.join(" | ", (String[]) invocation.getRawArguments()[1]));
        when(messages.get("mcp.oauth.done")).thenReturn("Sign-in complete");
        when(messages.get("mcp.oauth.failed")).thenReturn("Sign-in failed");
        JsonMapper mapper = JsonMapper.builder().build();
        OAuthTokenCache cache = new OAuthTokenCache(mapper, new SystemProcessUser(), cacheDirectory(home));
        return new OAuthAccessTokenProvider(mapper, output, messages, cache, authorizationUri -> {
            browserCalls.incrementAndGet();
            Map<String, String> parameters = query(authorizationUri.getRawQuery());
            authorizationRequests.add(parameters);
            URI callback = URI.create(parameters.get("redirect_uri") + "?code="
                    + URLEncoder.encode("one-time-code", StandardCharsets.UTF_8) + "&state="
                    + URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8));
            try {
                HttpResponse<Void> response = HttpClient.newHttpClient().send(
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
        if (FileKind.of(files) == FileKind.ACL) {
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

    private void assumeAclFileSystem() {
        assumeTrue(FileKind.of(temporaryDirectory.getFileSystem()) == FileKind.ACL,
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

    private static void link(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            assumeTrue(false, "symbolic links cannot be created here: " + unavailable);
        }
    }

    private static Path cacheDirectory(Path home) {
        return home.resolve(".veridger").resolve("oauth");
    }

    private static void assertPrivateCache(Path home) throws IOException {
        Path cacheDirectory = cacheDirectory(home);
        SystemProcessUser processUser = new SystemProcessUser();
        FileProtection protection = FileProtection.select(cacheDirectory.getFileSystem(), fileSystem ->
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

    private static String token(String accessToken, String refreshToken, long expiresInSeconds) {
        String refresh = refreshToken == null ? "" : ",\"refresh_token\":\"" + refreshToken + "\"";
        return "{\"access_token\":\"" + accessToken + "\",\"token_type\":\"Bearer\",\"expires_in\":"
                + expiresInSeconds + refresh + "}";
    }

    private static Map<String, String> query(String query) {
        Map<String, String> values = new java.util.LinkedHashMap<>();
        if (query == null) {
            return values;
        }
        for (String pair : query.split("&")) {
            int split = pair.indexOf('=');
            if (split > 0) {
                values.put(URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
            }
        }
        return values;
    }

    private record TokenResponse(int status, String body) {
    }

    private static final class StubOAuthServer implements AutoCloseable {

        private final HttpServer server;
        private final List<String> registrationRequests = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> tokenRequests = new CopyOnWriteArrayList<>();
        private final ConcurrentLinkedQueue<TokenResponse> tokenResponses = new ConcurrentLinkedQueue<>();
        private final List<String> scopesSupported;
        private volatile String resourceOverride;
        private volatile long tokenDelayMillis;
        private final AtomicInteger clientSequence = new AtomicInteger();

        private StubOAuthServer() throws IOException {
            this(null);
        }

        private StubOAuthServer(List<String> scopesSupported) throws IOException {
            this.scopesSupported = scopesSupported;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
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

        List<String> registrations() {
            return registrationRequests;
        }

        List<String> registrationRequests() {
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
            if (path.contains("oauth-protected-resource")) {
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
                if (tokenDelayMillis > 0) {
                    try {
                        Thread.sleep(tokenDelayMillis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Token endpoint interrupted", interrupted);
                    }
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
        }
    }
}
