// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.files.FileProtection;
import org.veridger.files.WellKnownAccounts;
import org.veridger.testing.Waits;
import tools.jackson.databind.json.JsonMapper;

/** Boundary, metadata fallback, expiry, normalization, and error-path tests for {@link OAuthAccessTokenProvider}. */
@VeridgerKind("INT")
class OAuthAccessTokenProviderBoundaryTest {

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9218")
    @Test
    @DisplayName("default autowired constructor reuses a valid cached token without opening the browser")
    void defaultConstructorReusesCachedToken() throws IOException {
        try (StubServer server = new StubServer()) {
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            long futureExpiry = Instant.now().plus(Duration.ofHours(1)).toEpochMilli();
            when(locked.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "cached-token", "refresh-1", futureExpiry)));
            OAuthTokenCache cache = mockCache(locked);

            OAuthAccessTokenProvider provider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), cache);

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("cached-token");
            assertThat(server.registrations()).isEmpty();
            assertThat(server.tokenRequests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9219")
    @Test
    @DisplayName("root and empty resource paths resolve origin protected resource metadata directly")
    void rootAndEmptyResourcePathsUseOriginMetadata() throws IOException {
        try (StubServer server = new StubServer()) {
            server.tokenResponse(200, token("access-root", "refresh-root"));
            server.tokenResponse(200, token("access-empty", "refresh-empty"));

            OAuthAccessTokenProvider first = provider("root-path", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback);
            OAuthAccessTokenProvider second = provider("empty-path", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback);

            assertThat(first.login(server.endpoint("/"))).isEqualTo("access-root");
            assertThat(second.login(URI.create(server.origin()))).isEqualTo("access-empty");
            assertThat(server.requestedPaths()).contains("/.well-known/oauth-protected-resource");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9220")
    @Test
    @DisplayName("protected resource metadata falls back on null authorization servers and fails if fallback is also empty")
    void protectedResourceFallbackHandlesNullAndEmptyAuthorizationServers() throws IOException {
        try (StubServer server = new StubServer()) {
            server.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + server.origin() + "\"}");
            server.tokenResponse(200, token("access-fallback", "refresh-fallback"));

            OAuthAccessTokenProvider provider = provider("null-auth-servers", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback);
            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-fallback");
            assertThat(server.requestedPaths()).contains("/.well-known/oauth-protected-resource");
        }

        try (StubServer emptyFallback = new StubServer(); StubServer nullFallback = new StubServer()) {
            emptyFallback.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + emptyFallback.origin() + "\",\"authorization_servers\":[]}");
            emptyFallback.override("/.well-known/oauth-protected-resource", 200,
                    "{\"resource\":\"" + emptyFallback.origin() + "\",\"authorization_servers\":[]}");
            nullFallback.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + nullFallback.origin() + "\"}");
            nullFallback.override("/.well-known/oauth-protected-resource", 200,
                    "{\"resource\":\"" + nullFallback.origin() + "\"}");

            assertMetadataFailure(provider("empty-fallback", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), emptyFallback.endpoint("/mcp"));
            assertMetadataFailure(provider("null-fallback", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), nullFallback.endpoint("/mcp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9221")
    @Test
    @DisplayName("authorization metadata missing token or registration endpoint falls back to issuer and accepts secondary listed issuer")
    void authorizationMetadataFallbackAndSecondaryIssuer() throws IOException {
        try (StubServer resource = new StubServer(); StubServer issuer = new StubServer()) {
            String origin = resource.origin();
            String issuerOrigin = issuer.origin();
            resource.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + origin + "\",\"authorization_servers\":[\"" + issuerOrigin
                            + "\",\"https://secondary.example\"]}");
            resource.override("/.well-known/oauth-authorization-server", 200,
                    "{\"authorization_endpoint\":\"" + origin + "/authorize\"}");
            issuer.override("/.well-known/oauth-authorization-server", 200,
                    "{\"issuer\":\"https://secondary.example\",\"authorization_endpoint\":\"" + issuerOrigin
                            + "/authorize\",\"token_endpoint\":\"" + issuerOrigin
                            + "/token\",\"registration_endpoint\":\"" + issuerOrigin + "/register\"}");
            issuer.tokenResponse(200, token("access-secondary", "refresh-secondary"));

            OAuthAccessTokenProvider provider = provider("missing-token-ep", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback);
            assertThat(provider.login(resource.endpoint("/mcp"))).isEqualTo("access-secondary");
        }

        try (StubServer missingReg = new StubServer()) {
            String origin = missingReg.origin();
            missingReg.override("/.well-known/oauth-authorization-server", 200,
                    "{\"authorization_endpoint\":\"" + origin + "/authorize\",\"token_endpoint\":\"" + origin
                            + "/token\"}");

            assertMetadataFailure(provider("missing-reg-ep", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), missingReg.endpoint("/mcp"));
        }

        try (StubServer missingToken = new StubServer()) {
            String origin = missingToken.origin();
            missingToken.override("/.well-known/oauth-authorization-server", 200,
                    "{\"authorization_endpoint\":\"" + origin + "/authorize\",\"registration_endpoint\":\"" + origin
                            + "/register\"}");

            assertMetadataFailure(provider("missing-token-only", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), missingToken.endpoint("/mcp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9222")
    @Test
    @DisplayName("scopes supported without offline_access omits scope parameter from authorization request")
    void scopesSupportedWithoutOfflineAccessOmitsScope() throws IOException {
        try (StubServer server = new StubServer(List.of("openid", "profile"))) {
            server.tokenResponse(200, token("access-one", null));
            List<Map<String, String>> captured = new CopyOnWriteArrayList<>();

            OAuthAccessTokenProvider provider = provider("no-offline-scope", Clock.systemUTC(), uri -> {
                captured.add(parseQuery(uri.getRawQuery()));
                completeCallback(uri);
            });

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(captured).hasSize(1);
            assertThat(captured.getFirst()).doesNotContainKey("scope");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9223")
    @Test
    @DisplayName("refresh preserves prior refresh token when response omits it and honors null expiry and skew boundary")
    void refreshPreservesRefreshTokenAndHonorsExpiryBoundaries() throws IOException {
        try (StubServer server = new StubServer()) {
            // Initial response expires within the 30-second skew window
            server.tokenResponse(200,
                    "{\"access_token\":\"access-one\",\"token_type\":\"Bearer\",\"expires_in\":0,\"refresh_token\":\"refresh-keep\"}");
            // First refresh omits refresh_token and expires immediately -> must preserve refresh-keep
            server.tokenResponse(200,
                    "{\"access_token\":\"access-two\",\"token_type\":\"Bearer\",\"expires_in\":0}");
            // Second refresh succeeds with new token
            server.tokenResponse(200, token("access-three", "refresh-new"));

            OAuthTokenCache cache = plainCache("refresh-preserve");
            OAuthAccessTokenProvider provider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), cache,
                    OAuthAccessTokenProviderBoundaryTest::completeCallback, Clock.systemUTC());
            URI resource = server.endpoint("/mcp");

            assertThat(provider.login(resource)).isEqualTo("access-one");
            assertThat(provider.login(resource)).isEqualTo("access-two");
            assertThat(provider.login(resource)).isEqualTo("access-three");

            assertThat(server.refreshRequests()).hasSize(2);
            assertThat(server.refreshRequests())
                    .extracting(req -> req.get("refresh_token"))
                    .containsExactly("refresh-keep", "refresh-keep");
        }

        // Null expiresAtEpochMillis and exact 30-second skew boundary: at now + 30s must refresh; at now + 30s + 1ms must reuse
        Instant now = Instant.parse("2026-05-01T12:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        try (StubServer server = new StubServer()) {
            server.tokenResponse(200, token("access-from-null-expiry", "refresh-null-next"));
            server.tokenResponse(200, token("access-refreshed", "refresh-2"));

            OAuthTokenCache.Locked nullExpiry = mock(OAuthTokenCache.Locked.class);
            when(nullExpiry.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "access-no-expiry", "refresh-null", null)));
            OAuthAccessTokenProvider nullExpiryProvider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), mockCache(nullExpiry),
                    _ -> {
                        throw new IOException("browser not expected");
                    }, fixedClock);
            assertThat(nullExpiryProvider.login(server.endpoint("/mcp"))).isEqualTo("access-from-null-expiry");
            assertThat(server.refreshRequests()).hasSize(1);

            OAuthTokenCache.Locked atSkew = mock(OAuthTokenCache.Locked.class);
            when(atSkew.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "access-old", "refresh-1", now.plusSeconds(30).toEpochMilli())));

            OAuthAccessTokenProvider refreshProvider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), mockCache(atSkew),
                    _ -> {
                        throw new IOException("browser not expected");
                    }, fixedClock);
            assertThat(refreshProvider.login(server.endpoint("/mcp"))).isEqualTo("access-refreshed");
            assertThat(server.refreshRequests()).hasSize(2);

            OAuthTokenCache.Locked pastSkew = mock(OAuthTokenCache.Locked.class);
            when(pastSkew.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "access-still-valid", "refresh-1", now.plusSeconds(30).plusMillis(1).toEpochMilli())));

            OAuthAccessTokenProvider reuseProvider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), mockCache(pastSkew),
                    _ -> {
                        throw new IOException("browser not expected");
                    }, fixedClock);
            assertThat(reuseProvider.login(server.endpoint("/mcp"))).isEqualTo("access-still-valid");
            assertThat(server.refreshRequests()).hasSize(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9224")
    @Test
    @DisplayName("blank refresh token falls back to browser login and non invalid_grant oauth error fails without invalidating")
    void blankRefreshTokenAndNonInvalidGrantError() throws IOException {
        try (StubServer server = new StubServer()) {
            server.tokenResponse(200, token("access-browser", "refresh-browser"));
            OAuthTokenCache.Locked blankRefresh = mock(OAuthTokenCache.Locked.class);
            when(blankRefresh.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "access-expired", "   ", 1L)));

            AtomicInteger browserCalls = new AtomicInteger();
            OAuthAccessTokenProvider provider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), mockCache(blankRefresh),
                    uri -> {
                        browserCalls.incrementAndGet();
                        completeCallback(uri);
                    }, Clock.systemUTC());

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-browser");
            assertThat(browserCalls).hasValue(1);
            assertThat(server.refreshRequests()).isEmpty();
        }

        try (StubServer server = new StubServer()) {
            server.tokenResponse(400, "{\"error\":\"invalid_client\"}");
            OAuthTokenCache.Locked locked = mock(OAuthTokenCache.Locked.class);
            when(locked.read()).thenReturn(Optional.of(new OAuthTokenCache.Entry(
                    server.origin() + "/mcp", server.origin(), server.origin(),
                    "client-1", "http://127.0.0.1:9/oauth/callback", server.origin() + "/token",
                    "access-expired", "refresh-1", 1L)));

            OAuthAccessTokenProvider provider = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), new RecordingOutput(), messages(), mockCache(locked),
                    _ -> {
                        throw new IOException("browser must not open");
                    }, Clock.systemUTC());

            assertOAuthFailure(provider, server.endpoint("/mcp"));
            verify(locked, never()).invalidate();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9225")
    @Test
    @DisplayName("null client id, registration redirect, and blank or missing access token fail sign in")
    void registrationAndTokenResponseValidationFailures() throws IOException {
        try (StubServer nullClient = new StubServer(); StubServer redirectReg = new StubServer();
                StubServer missingToken = new StubServer(); StubServer blankToken = new StubServer()) {
            nullClient.override("/register", 201, "{}");
            redirectReg.override("/register", 302, "{}");
            missingToken.tokenResponse(200, "{\"token_type\":\"Bearer\",\"expires_in\":3600}");
            blankToken.tokenResponse(200, "{\"access_token\":\"   \",\"token_type\":\"Bearer\",\"expires_in\":3600}");

            assertOAuthFailure(provider("reg-null", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), nullClient.endpoint("/mcp"));
            assertOAuthFailure(provider("reg-302", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), redirectReg.endpoint("/mcp"));
            assertOAuthFailure(provider("tok-missing", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), missingToken.endpoint("/mcp"));
            assertOAuthFailure(provider("tok-blank", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), blankToken.endpoint("/mcp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9724")
    @Test
    @DisplayName("an answer that is the JSON text null is no document: the metadata or the registration fails the sign in")
    void anAnswerThatIsNullFailsTheSignIn() throws IOException {
        try (StubServer resource = new StubServer(); StubServer authorization = new StubServer();
                StubServer registration = new StubServer()) {
            resource.override("/.well-known/oauth-protected-resource/mcp", 200, "null");
            authorization.override("/.well-known/oauth-authorization-server", 200, "null");
            registration.override("/register", 201, "null");

            assertMetadataFailure(provider("null-resource", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), resource.endpoint("/mcp"));
            assertMetadataFailure(provider("null-authorization", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), authorization.endpoint("/mcp"));
            assertOAuthFailure(provider("null-registration", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), registration.endpoint("/mcp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9725")
    @Test
    @DisplayName("an answer whose body never ends fails the sign in when the time of a request is over, at every step of it")
    void anAnswerThatNeverEndsFailsTheSignIn() throws IOException {
        try (StubServer metadata = new StubServer(); StubServer registration = new StubServer();
                StubServer token = new StubServer()) {
            metadata.stall("/.well-known/oauth-protected-resource/mcp", 200);
            registration.stall("/register", 201);
            token.stall("/token", 200);

            OAuthAccessTokenProvider first = impatientProvider("slow-metadata");
            OAuthAccessTokenProvider second = impatientProvider("slow-registration");
            OAuthAccessTokenProvider third = impatientProvider("slow-token");
            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
                assertMetadataFailure(first, metadata.endpoint("/mcp"));
                assertOAuthFailure(second, registration.endpoint("/mcp"));
                assertOAuthFailure(third, token.endpoint("/mcp"));
            });
            assertThat(metadata.registrations()).isEmpty();
            assertThat(registration.requestedPaths()).endsWith("/register");
            assertThat(token.requestedPaths()).endsWith("/token");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9726")
    @Test
    @DisplayName("the redirects of one document share the time of one request")
    void redirectsShareTheTimeOfOneRequest() throws IOException {
        try (StubServer metadata = new StubServer()) {
            metadata.delayedRedirect("/.well-known/oauth-protected-resource/mcp", "/moved-once");
            metadata.delayedRedirect("/moved-once", "/moved/oauth-protected-resource");

            assertMetadataFailure(impatientProvider("slow-redirects"), metadata.endpoint("/mcp"));
            assertThat(metadata.requestedPaths()).doesNotContain("/moved/oauth-protected-resource");
        }
    }

    /** A provider that gives every request two seconds. */
    private OAuthAccessTokenProvider impatientProvider(String name) throws IOException {
        return new OAuthAccessTokenProvider(JsonMapper.builder().build(), new RecordingOutput(), messages(),
                plainCache(name), OAuthAccessTokenProviderBoundaryTest::completeCallback, Clock.systemUTC(),
                Duration.ofSeconds(2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9226")
    @Test
    @DisplayName("interrupting the thread while waiting for browser callback preserves interrupt status and fails")
    void interruptedBrowserWaitRestoresInterruptFlag() throws IOException {
        try (StubServer server = new StubServer()) {
            OAuthAccessTokenProvider provider = provider("interrupted", Clock.systemUTC(),
                    _ -> Thread.currentThread().interrupt());

            boolean restored;
            try {
                assertOAuthFailure(provider, server.endpoint("/mcp"));
            } finally {
                // reads and clears the flag, so that no later test runs on an interrupted thread
                restored = Thread.interrupted();
            }
            assertThat(restored).as("the interrupt flag was restored").isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9227")
    @Test
    @DisplayName("callback query ignores flag parameters without equals and empty parameter names")
    void callbackQueryIgnoresFlagsAndEmptyKeys() throws IOException {
        try (StubServer server = new StubServer()) {
            server.tokenResponse(200, token("access-query", "refresh-query"));
            OAuthAccessTokenProvider provider = provider("query-edge", Clock.systemUTC(), uri -> {
                Map<String, String> params = parseQuery(uri.getRawQuery());
                String callbackUrl = params.get("redirect_uri") + "?flag&=empty&code=good-code&state="
                        + URLEncoder.encode(params.get("state"), StandardCharsets.UTF_8);
                sendGet(callbackUrl);
            });

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-query");
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.codeRequests().getFirst()).containsEntry("code", "good-code");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9228")
    @Test
    @DisplayName("non-redirect 3xx metadata status and scheme mismatch with requested origin are rejected")
    void nonRedirect3xxAndSchemeMismatchOriginAreRejected() throws IOException {
        try (StubServer notModified = new StubServer(); StubServer schemeMismatch = new StubServer()) {
            notModified.override("/.well-known/oauth-protected-resource/mcp", 304, "");
            String httpsSameAuthority = "https://" + URI.create(schemeMismatch.origin()).getRawAuthority();
            schemeMismatch.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + httpsSameAuthority + "\",\"authorization_servers\":[\""
                            + schemeMismatch.origin() + "\"]}");

            assertMetadataFailure(provider("status-304", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), notModified.endpoint("/mcp"));
            assertMetadataFailure(provider("scheme-mismatch", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), schemeMismatch.endpoint("/mcp"));
        }

        try (StubServer nullAuthServer = new StubServer(); StubServer malformedJson = new StubServer()) {
            nullAuthServer.override("/.well-known/oauth-protected-resource/mcp", 200,
                    "{\"resource\":\"" + nullAuthServer.origin() + "\",\"authorization_servers\":[null]}");
            malformedJson.override("/.well-known/oauth-protected-resource/mcp", 200, "{broken-json");

            assertMetadataFailure(provider("null-auth-entry", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), nullAuthServer.endpoint("/mcp"));
            assertMetadataFailure(provider("malformed-meta-json", Clock.systemUTC(),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback), malformedJson.endpoint("/mcp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9229")
    @Test
    @DisplayName("security and unsupported operation cache errors degrade with a warning and allow login to finish")
    void cacheSecurityAndUnsupportedOperationErrorsDegradeGracefully() throws IOException {
        try (StubServer server = new StubServer()) {
            server.tokenResponse(200, token("access-lock-sec", "refresh-1"));
            server.tokenResponse(200, token("access-read-uoe", "refresh-2"));

            OAuthTokenCache lockDenied = mock(OAuthTokenCache.class);
            when(lockDenied.directory()).thenReturn(tempDir.resolve("denied-cache"));
            when(lockDenied.lock(any(), any(), any())).thenThrow(new SecurityException("lock forbidden"));
            RecordingOutput out1 = new RecordingOutput();
            OAuthAccessTokenProvider provider1 = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), out1, messages(), lockDenied,
                    OAuthAccessTokenProviderBoundaryTest::completeCallback, Clock.systemUTC());
            assertThat(provider1.login(server.endpoint("/mcp"))).isEqualTo("access-lock-sec");
            assertThat(out1.warnings()).hasSize(1);
            assertThat(out1.warnings().getFirst()).contains("lock forbidden");

            OAuthTokenCache.Locked readUnsupported = mock(OAuthTokenCache.Locked.class);
            when(readUnsupported.read()).thenThrow(new UnsupportedOperationException("read-only fs"));
            RecordingOutput out2 = new RecordingOutput();
            OAuthAccessTokenProvider provider2 = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), out2, messages(), mockCache(readUnsupported),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback, Clock.systemUTC());
            assertThat(provider2.login(server.endpoint("/mcp"))).isEqualTo("access-read-uoe");
            assertThat(out2.warnings()).hasSize(1);
            assertThat(out2.warnings().getFirst()).contains("read-only fs");
            verify(readUnsupported).close();

            OAuthTokenCache.Locked writeUnsupported = mock(OAuthTokenCache.Locked.class);
            when(writeUnsupported.read()).thenReturn(Optional.empty());
            doThrow(new SecurityException("write blocked")).when(writeUnsupported).write(any());
            server.tokenResponse(200, token("access-write-sec", "refresh-3"));
            RecordingOutput out3 = new RecordingOutput();
            OAuthAccessTokenProvider provider3 = new OAuthAccessTokenProvider(
                    JsonMapper.builder().build(), out3, messages(), mockCache(writeUnsupported),
                    OAuthAccessTokenProviderBoundaryTest::completeCallback, Clock.systemUTC());
            assertThat(provider3.login(server.endpoint("/mcp"))).isEqualTo("access-write-sec");
            assertThat(out3.warnings()).hasSize(1);
            assertThat(out3.warnings().getFirst()).contains("write blocked");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9230")
    @Test
    @DisplayName("authorization endpoints normalize default ports for http and https and preserve non-default ports and ipv6 brackets")
    void authorizationEndpointsNormalizePortsAndIpv6Host() throws IOException {
        record Case(String rawEndpoint, String expectedPrefix) {
        }
        List<Case> cases = List.of(
                new Case("https://auth.example.test:443/authorize", "https://auth.example.test/authorize?"),
                new Case("https://auth.example.test:8443/authorize", "https://auth.example.test:8443/authorize?"),
                new Case("https://auth.example.test:80/authorize", "https://auth.example.test:80/authorize?"),
                new Case("http://127.0.0.1:80/authorize", "http://127.0.0.1/authorize?"),
                new Case("http://127.0.0.1:443/authorize", "http://127.0.0.1:443/authorize?"),
                new Case("http://[::1]:80/authorize", "http://[::1]/authorize?"));

        int idx = 0;
        for (Case testCase : cases) {
            try (StubServer server = new StubServer()) {
                String origin = server.origin();
                server.override("/.well-known/oauth-authorization-server", 200,
                        "{\"issuer\":\"" + origin + "\",\"authorization_endpoint\":\"" + testCase.rawEndpoint()
                                + "\",\"token_endpoint\":\"" + origin + "/token\",\"registration_endpoint\":\""
                                + origin + "/register\"}");
                server.tokenResponse(200, token("access-norm-" + idx, "refresh-norm"));
                List<URI> opened = new CopyOnWriteArrayList<>();

                OAuthAccessTokenProvider provider = provider("norm-" + idx++, Clock.systemUTC(), uri -> {
                    opened.add(uri);
                    completeCallback(uri);
                });

                assertThat(provider.login(server.endpoint("/mcp"))).startsWith("access-norm-");
                assertThat(opened).hasSize(1);
                assertThat(opened.getFirst().toASCIIString()).as(testCase.rawEndpoint())
                        .startsWith(testCase.expectedPrefix());
            }
        }
    }

    private OAuthTokenCache plainCache(String name) throws IOException {
        Path home = Files.createDirectory(tempDir.resolve(name));
        return new OAuthTokenCache(JsonMapper.builder().build(), _ -> Files.getOwner(home),
                home.resolve(".veridger").resolve("oauth"), WellKnownAccounts.host(),
                _ -> new FileProtection.Unprotected());
    }

    private OAuthAccessTokenProvider provider(String name, Clock clock,
            OAuthAccessTokenProvider.AuthorizationBrowser browser) throws IOException {
        return new OAuthAccessTokenProvider(JsonMapper.builder().build(), new RecordingOutput(), messages(),
                plainCache(name), browser, clock);
    }

    private OAuthTokenCache mockCache(OAuthTokenCache.Locked locked) throws IOException {
        OAuthTokenCache cache = mock(OAuthTokenCache.class);
        when(cache.directory()).thenReturn(tempDir.resolve("mock-cache"));
        when(cache.lock(any(), any(), any())).thenReturn(locked);
        return cache;
    }

    private static CliMessages messages() {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get("mcp.oauth.done")).thenReturn("Sign-in complete");
        when(messages.get("mcp.oauth.failed")).thenReturn("Sign-in failed");
        when(messages.get("mcp.oauth.ignored")).thenReturn("Request ignored");
        when(messages.get(eq("mcp.oauth.open"), anyString())).thenReturn("Opening authorization page");
        when(messages.get(eq("mcp.oauth.cache.unavailable"), anyString(), anyString()))
                .thenAnswer(invocation -> "Cache unavailable: " + invocation.getArgument(1) + " | "
                        + invocation.getArgument(2));
        return messages;
    }

    private static void assertMetadataFailure(OAuthAccessTokenProvider provider, URI resource) {
        assertThatThrownBy(() -> provider.login(resource))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_METADATA_FAILED));
    }

    private static void assertOAuthFailure(OAuthAccessTokenProvider provider, URI resource) {
        assertThatThrownBy(() -> provider.login(resource))
                .isInstanceOfSatisfying(FailureException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
    }

    private static void completeCallback(URI authorizationUri) throws IOException {
        Map<String, String> parameters = parseQuery(authorizationUri.getRawQuery());
        String callback = parameters.get("redirect_uri") + "?code=one-time-code&state="
                + URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8);
        sendGet(callback);
    }

    private static void sendGet(String url) throws IOException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during loopback callback", interrupted);
        }
    }

    /** A token response with an access token valid for an hour and, unless {@code null}, a refresh token. */
    private static String token(String accessToken, @Nullable String refreshToken) {
        String refresh = refreshToken == null ? "" : ",\"refresh_token\":\"" + refreshToken + "\"";
        return "{\"access_token\":\"" + accessToken + "\",\"token_type\":\"Bearer\",\"expires_in\":3600"
                + refresh + "}";
    }

    private static Map<String, String> parseQuery(String query) {
        return QueryParameters.parse(query);
    }

    private record Reply(int status, String body) {
    }

    private static final class StubServer implements AutoCloseable {

        private final HttpServer server;
        private final @Nullable List<String> scopesSupported;
        private final Map<String, Reply> overrides = new ConcurrentHashMap<>();
        private final ConcurrentLinkedQueue<Reply> tokenResponses = new ConcurrentLinkedQueue<>();
        private final List<String> requestedPaths = new CopyOnWriteArrayList<>();
        private final List<String> registrations = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> tokenRequests = new CopyOnWriteArrayList<>();
        private final AtomicInteger clientSequence = new AtomicInteger();
        private final Map<String, Integer> stalled = new ConcurrentHashMap<>();
        private final Map<String, String> delayedRedirects = new ConcurrentHashMap<>();
        private final CountDownLatch closed = new CountDownLatch(1);

        StubServer() throws IOException {
            this(null);
        }

        StubServer(@Nullable List<String> scopesSupported) throws IOException {
            this.scopesSupported = scopesSupported;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/", this::handle);
            this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            this.server.start();
        }

        URI endpoint(String path) {
            return URI.create(origin() + path);
        }

        String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void override(String path, int status, String body) {
            overrides.put(path, new Reply(status, body));
        }

        void tokenResponse(int status, String body) {
            tokenResponses.add(new Reply(status, body));
        }

        /** The answer at {@code path} starts with this status and a first byte, and the rest of its body never comes. */
        void stall(String path, int status) {
            stalled.put(path, status);
        }

        /** The redirect at {@code path} takes more than half of the time of a request of an impatient provider. */
        void delayedRedirect(String path, String location) {
            delayedRedirects.put(path, location);
        }

        List<String> requestedPaths() {
            return requestedPaths;
        }

        List<String> registrations() {
            return registrations;
        }

        List<Map<String, String>> tokenRequests() {
            return tokenRequests;
        }

        List<Map<String, String>> codeRequests() {
            return tokenRequests.stream().filter(req -> "authorization_code".equals(req.get("grant_type"))).toList();
        }

        List<Map<String, String>> refreshRequests() {
            return tokenRequests.stream().filter(req -> "refresh_token".equals(req.get("grant_type"))).toList();
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            requestedPaths.add(path);
            Integer endless = stalled.get(path);
            if (endless != null) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(endless, 100);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                try {
                    closed.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                exchange.close();
                return;
            }
            String location = delayedRedirects.get(path);
            if (location != null) {
                try {
                    Waits.hang(Duration.ofMillis(1200));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                exchange.getResponseHeaders().set("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            Reply forced = overrides.get(path);
            if (forced != null) {
                respond(exchange, forced.status(), forced.body());
                return;
            }
            if (path.contains("oauth-protected-resource")) {
                respond(exchange, 200, "{\"resource\":\"" + origin() + "\",\"authorization_servers\":[\""
                        + origin() + "\"]}");
            } else if (path.endsWith("oauth-authorization-server")) {
                String scopes = scopesSupported == null ? "" : ",\"scopes_supported\":[\""
                        + String.join("\",\"", scopesSupported) + "\"]";
                respond(exchange, 200, "{\"issuer\":\"" + origin() + "\",\"authorization_endpoint\":\""
                        + origin() + "/authorize\",\"token_endpoint\":\"" + origin()
                        + "/token\",\"registration_endpoint\":\"" + origin() + "/register\"" + scopes + "}");
            } else if ("/register".equals(path)) {
                registrations.add(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString());
                respond(exchange, 201, "{\"client_id\":\"client-" + clientSequence.incrementAndGet() + "\"}");
            } else if ("/token".equals(path)) {
                tokenRequests.add(parseQuery(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString()));
                Reply next = tokenResponses.poll();
                if (next == null) {
                    respond(exchange, 500, "{\"error\":\"server_error\"}");
                } else {
                    respond(exchange, next.status(), next.body());
                }
            } else {
                respond(exchange, 404, "{}");
            }
        }

        private static void respond(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (bytes.length == 0) {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        @Override
        public void close() {
            closed.countDown();
            server.stop(0);
        }
    }
}
