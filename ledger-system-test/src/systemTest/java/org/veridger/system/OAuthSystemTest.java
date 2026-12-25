// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestDatabaseSettings;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.veridger.testing.Waits;

/**
 * OAUTH-SYS-01: multi-process end-to-end verification of the built {@code ledger-mcp-server.jar},
 * {@code ledger-admin-web.jar}, and {@code ledger-cli.jar} binaries running OAuth 2.1 Discovery (RFC 9728 / RFC 8414 /
 * JWKS), Dynamic & CLI Client Registration, cross-site browser entry + owner sign-in + CSRF consent + plaintext-free
 * handoff, PKCE S256 token exchange, hook-free MCP writes/attachments/independent review, refresh rotation, and
 * immediate revocation across read and write tools.
 */
@VeridgerKind("E2E")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OAuthSystemTest {

    private static final int PROCESS_SECONDS = 180;
    private static final String PASSWORD_VARIABLE = "LEDGER_JDBC_PASSWORD";
    private static final Pattern CSRF_INPUT = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");
    private static final Pattern CONSENT_ID = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");
    private static final Pattern CONSENT_LINK = Pattern.compile("id=\"oauth-entry-continue\"[^>]*href=\"([^\"]+)\"");

    private final Path work;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TestDatabaseSettings database = TestDatabaseSettings.fromSystemProperties();
    private final OwnerDatabase owner = new OwnerDatabase(database);
    private final InstalledInstance instance;
    private final Path etc;
    private final Path runs;
    private final Path cliJar = Path.of(System.getProperty("ledger.cli.jar"));
    private final String schema = TestDatabase.shared().reserveSchemaName();
    private final int mcpPort = LoopbackPorts.next();
    private final int adminPort = LoopbackPorts.next();
    private final StepFact<String> adminToken = new StepFact<>("the preparation");
    /** The server processes in the order of their start. */
    private final List<Process> servers = new ArrayList<>();

    /** The one instance of the class (its lifecycle is that of the class), over one directory. */
    OAuthSystemTest(@TempDir Path work) throws IOException {
        this.work = work;
        instance = InstalledInstance.on(work);
        etc = instance.etc();
        runs = Files.createDirectories(work.resolve("runs"));
    }

    @BeforeAll
    void prepareAndStartProcesses() throws Exception {
        Path mcpJar = Path.of(System.getProperty("ledger.mcp.jar"));
        Path adminJar = Path.of(System.getProperty("ledger.admin.jar"));

        // 1. Render deployment, register JDBC driver, generate secrets, and run setup
        List<String> renderCmd = new ArrayList<>(List.of("render-deploy"));
        renderCmd.addAll(instance.renderArguments(InstalledInstance.slash(JavaProcess.java()), database.url(),
                database.appUser(), schema, mcpPort));
        assertZero(cli(false, null, renderCmd.toArray(String[]::new)));

        Path pgJar = Path.of(System.getProperty("ledger.test.postgres-jar"));
        Path drivers = Files.createDirectories(etc.resolve("drivers"));
        Path driverCopy = Files.createFile(drivers.resolve(pgJar.getFileName()));
        Files.write(driverCopy, Files.readAllBytes(pgJar));
        assertZero(cli(false, null, "driver-register", "--jar=" + driverCopy, "--class=org.postgresql.Driver"));

        assertZero(cli(false, null, "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token"));
        JavaProcess.Result adminTokenGen = cli(false, null, "token-generate", "ledger.admin.token", "--print");
        assertZero(adminTokenGen);
        adminToken.set(extractPrintedToken(adminTokenGen.out()));

        String ownerPw = database.ownerPassword().orElseThrow();
        assertZero(cli(true, ownerPw + "\n", "setup", "--owner-account=" + database.user(), "--stdin",
                "--app-account=" + database.appUser()));
        assertZero(cli(true, null, "project-add", "oauthproj", "OAP", "OAuth E2E Project"));

        // 2. Start packaged ledger-mcp-server.jar with OAuth 2.1 enabled
        Path oauthKeyDir = work.resolve("oauth-keys");
        String mcpPublicUrl = "http://127.0.0.1:" + mcpPort + "/mcp";
        String adminAuthUrl = "http://127.0.0.1:" + adminPort + "/oauth/authorize";

        List<String> mcpArgs = mappedUnitArgs(false, mcpJar);
        mcpArgs.add("--ledger.jdbc.pool-size=2");
        mcpArgs.addAll(instance.attachmentArguments());
        mcpArgs.addAll(instance.mcpChunkArguments());
        mcpArgs.add("--ledger.mcp.oauth.enabled=true");
        mcpArgs.add("--ledger.mcp.oauth.dcr-enabled=true");
        mcpArgs.add("--ledger.mcp.oauth.public-url=" + mcpPublicUrl);
        mcpArgs.add("--ledger.mcp.oauth.authorization-url=" + adminAuthUrl);
        mcpArgs.add("--ledger.mcp.oauth.key-directory=" + InstalledInstance.slash(oauthKeyDir));
        Path mcpLog = work.resolve("mcp-oauth.log");
        Process mcpServer = JavaProcess.start(runs, appEnvironment(), mcpLog, mcpArgs);
        servers.add(mcpServer);

        // 3. Start packaged ledger-admin-web.jar pointing at mcpPublicUrl
        List<String> adminArgs = mappedUnitArgs(true, adminJar);
        adminArgs.add("--server.port=" + adminPort);
        adminArgs.add("--server.servlet.session.cookie.secure=false");
        adminArgs.add("--ledger.admin.sign-in=token");
        adminArgs.add("--ledger.admin.oauth.enabled=true");
        adminArgs.add("--ledger.admin.oauth.mcp-resource-url=" + mcpPublicUrl);
        adminArgs.add("--ledger.jdbc.pool-size=2");
        adminArgs.addAll(instance.attachmentArguments());
        Path adminLog = work.resolve("admin-oauth.log");
        Process adminServer = JavaProcess.start(runs, appEnvironment(), adminLog, adminArgs);
        servers.add(adminServer);

        awaitHealthy(mcpServer, mcpPort, mcpLog);
        awaitHealthy(adminServer, adminPort, adminLog);
    }

    @AfterAll
    void cleanUp() {
        servers.reversed().forEach(JavaProcess::stop);
        owner.dropSchemaIfExists(schema);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0010")
    @Test
    @DisplayName("OAUTH-SYS-01: packaged MCP server, Admin Web, and CLI complete full RFC 9728/8414/7591/7636/8707/7009 OAuth 2.1 lifecycle without a client hook")
    void fullMultiProcessOAuthLifecycle() throws Exception {
        String mcpBase = "http://127.0.0.1:" + mcpPort;
        String mcpResource = mcpBase + "/mcp";
        String callbackUri = "http://127.0.0.1:58901/oauth/callback";
        HttpClient rawHttp = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        // 1. Unauthenticated /mcp returns 401 + WWW-Authenticate advertising RFC 9728 resource_metadata
        HttpResponse<String> unauthMcp = rawHttp.send(HttpRequest.newBuilder(URI.create(mcpResource))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(unauthMcp.statusCode()).isEqualTo(401);
        String expectedMetaUrl = mcpBase + "/.well-known/oauth-protected-resource";
        assertThat(unauthMcp.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(v -> assertThat(v).contains("resource_metadata=\"" + expectedMetaUrl + "\""));

        // 2. RFC 9728 Protected Resource Metadata -> RFC 8414 Authorization Server Metadata -> JWKS
        JsonNode prm = getJson(rawHttp, expectedMetaUrl);
        assertThat(prm.path("resource").asString()).isEqualTo(mcpResource);
        assertThat(prm.path("authorization_servers").get(0).asString()).isEqualTo(mcpBase);

        JsonNode asm = getJson(rawHttp, mcpBase + "/.well-known/oauth-authorization-server");
        assertThat(asm.path("issuer").asString()).isEqualTo(mcpBase);
        assertThat(asm.path("authorization_endpoint").asString())
                .isEqualTo("http://127.0.0.1:" + adminPort + "/oauth/authorize");
        assertThat(asm.path("code_challenge_methods_supported").get(0).asString()).isEqualTo("S256");

        JsonNode jwks = getJson(rawHttp, asm.path("jwks_uri").asString());
        assertThat(jwks.path("keys").get(0).path("alg").asString()).isEqualTo("EdDSA");
        assertThat(jwks.path("keys").get(0).path("crv").asString()).isEqualTo("Ed25519");

        // 3. Register Author 1 via RFC 7591 DCR (public PKCE) and Reviewer 2 via ledger-cli oauth-client-add (confidential Basic)
        HttpResponse<String> dcrResp = rawHttp.send(HttpRequest.newBuilder(URI.create(mcpBase + "/oauth/register"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of(
                                "client_name", "Cloud Agent 1",
                                "redirect_uris", List.of(callbackUri),
                                "grant_types", List.of("authorization_code", "refresh_token"),
                                "response_types", List.of("code"),
                                "token_endpoint_auth_method", "none"))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(dcrResp.statusCode()).isEqualTo(201);
        String client1Id = mapper.readTree(dcrResp.body()).path("client_id").asString();
        assertThat(owner.oauthClientIdByName(schema, "Cloud Agent 1")).as("the client that registered itself").isEqualTo(client1Id);

        JavaProcess.Result cliAdded = cli(true, null, "oauth-client-add", "Cloud Reviewer 2", callbackUri,
                "--auth-method=client_secret_basic");
        assertZero(cliAdded);
        String client2Id = owner.oauthClientIdByName(schema, "Cloud Reviewer 2");
        String client2Secret = extractSecret(cliAdded.out());
        JavaProcess.Result cliListed = cli(true, null, "oauth-client-list");
        assertZero(cliListed);
        assertThat(cliListed.out()).contains(client1Id, client2Id);

        // 4. Owner browser session: cross-site entry -> sign in at /login -> consent approval -> single-use handoff -> code
        CookieManager cookieJar = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient ownerBrowser = HttpClient.newBuilder()
                .cookieHandler(cookieJar)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        String verifier1 = "verifier-one-" + UUID.randomUUID() + "-0123456789abcdef";
        String code1 = authorizeInOwnerBrowser(ownerBrowser, asm.path("authorization_endpoint").asString(),
                client1Id, callbackUri, "state-dev", pkceS256(verifier1), mcpResource,
                "oauth:sys-dev", List.of("oauthproj:read", "oauthproj:issue_create", "oauthproj:issue_update",
                        "oauthproj:deliverable_create", "oauthproj:verification_record"), true);

        String verifier2 = "verifier-two-" + UUID.randomUUID() + "-0123456789abcdef";
        String code2 = authorizeInOwnerBrowser(ownerBrowser, asm.path("authorization_endpoint").asString(),
                client2Id, callbackUri, "state-rev", pkceS256(verifier2), mcpResource,
                "oauth:sys-rev", List.of("oauthproj:verify"), false);

        // Verify zero plaintext codes exist in PostgreSQL
        assertThat(owner.countOAuthAuthCodesByHash(schema, code1))
                .isEqualTo("0");

        // 5. Exchange PKCE codes at /oauth/token (public client + confidential client Basic auth)
        JsonNode tokens1 = postTokenForm(rawHttp, mcpBase + "/oauth/token", Map.of(
                "grant_type", "authorization_code",
                "code", code1,
                "redirect_uri", callbackUri,
                "client_id", client1Id,
                "code_verifier", verifier1,
                "resource", mcpResource), null);
        String access1 = tokens1.path("access_token").asString();
        String refresh1 = tokens1.path("refresh_token").asString();
        assertThat(access1).isNotBlank();
        assertThat(refresh1).isNotBlank();

        String basic2 = "Basic " + Base64.getEncoder().encodeToString(
                (URLEncoder.encode(client2Id, StandardCharsets.UTF_8) + ":"
                        + URLEncoder.encode(client2Secret, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
        JsonNode tokens2 = postTokenForm(rawHttp, mcpBase + "/oauth/token", Map.of(
                "grant_type", "authorization_code",
                "code", code2,
                "redirect_uri", callbackUri,
                "code_verifier", verifier2,
                "resource", mcpResource), basic2);
        String access2 = tokens2.path("access_token").asString();

        // 6. Connect real MCP Java SDK clients WITHOUT any hook jar or _hostAttestation!
        try (McpSyncClient agent1 = openOAuthMcpClient(access1);
                McpSyncClient reviewer2 = openOAuthMcpClient(access2)) {
            JsonNode who1 = callOk(agent1, "ledger_whoami", Map.of());
            assertThat(who1.path("author").asString()).isEqualTo("oauth:sys-dev");

            JsonNode saved = callOk(agent1, "ledger_issue_save", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "project_id", "oauthproj",
                    "title", "Remote OAuth E2E issue",
                    "category", "ARC",
                    "severity", "P2",
                    "symptom", "No local hook binary available on cloud agent",
                    "root_cause", "Needs standard MCP OAuth 2.1",
                    "reason", "Created over OAuth 2.1 Bearer JWT without _hostAttestation"));
            String issueId = saved.path("id").asString();

            JsonNode readIssue = callOk(agent1, "ledger_issue", Map.of("id", issueId));
            assertThat(readIssue.path("id").asString()).isEqualTo(issueId);
            CallToolResult deniedRead = callRaw(reviewer2, "ledger_issue", Map.of("id", issueId));
            assertThat(deniedRead.isError()).isTrue();
            assertThat(mapper.valueToTree(deniedRead.structuredContent()).path("error").path("code").asString())
                    .isEqualTo("SESSION_NOT_GRANTED");

            // Upload attachment via chunk tools over OAuth session
            byte[] payload = "remote-oauth-attachment-bytes".getBytes(StandardCharsets.UTF_8);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
            JsonNode begun = callOk(agent1, "artifact_begin", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "files", List.of(Map.of("fileName", "proof.txt", "mediaType", "text/plain",
                            "size", payload.length, "sha256", sha))));
            String uploadId = begun.path("files").get(0).path("uploadId").asString();
            String attachmentId = begun.path("attachmentId").asString();
            callOk(agent1, "artifact_chunk", Map.of(
                    "uploadId", uploadId,
                    "sequence", 0,
                    "data", Base64.getEncoder().encodeToString(payload),
                    "chunkSha256", sha));
            callOk(agent1, "artifact_finish", Map.of("attachmentId", attachmentId));

            // the project requires a passing verification record before the deliverable resolves the issue
            callOk(agent1, "ledger_record_verification", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "project_id", "oauthproj",
                    "targets", List.of(Map.of("entity", "issue", "id", issueId)),
                    "method_summary", "Opened the archived evidence and compared it with the report.",
                    "items", List.of(Map.of("what", "evidence archived", "outcome", "PASS")),
                    "result", "PASS",
                    "reason", "Checked the remote evidence before resolving"));

            callOk(agent1, "ledger_record_deliverable", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "target_entity", "issue",
                    "target_id", issueId,
                    "kind", "document",
                    "deliverable_ref", "oauth-e2e-ref-1",
                    "summary", "Remote evidence archived",
                    "mark_done", true,
                    "expected_version", 1,
                    "attachment_id", attachmentId,
                    "reason", "Deliverable attached over OAuth"));

            // Author 1 cannot self-verify (lacks verify grant); Reviewer 2 independently verifies!
            CallToolResult selfReview = callRaw(agent1, "ledger_review", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "entity", "issue",
                    "id", issueId,
                    "expected_version", 2,
                    "to", "VERIFIED",
                    "evidence_uri", "https://ci.example.test/self",
                    "reason", "Attempted self review"));
            assertThat(selfReview.isError()).isTrue();
            assertThat(mapper.valueToTree(selfReview.structuredContent()).path("error").path("code").asString())
                    .isEqualTo("SESSION_NOT_GRANTED");

            byte[] revPayload = "independent-reviewer-notes".getBytes(StandardCharsets.UTF_8);
            String revSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(revPayload));
            JsonNode revBegun = callOk(reviewer2, "artifact_begin", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "files", List.of(Map.of("fileName", "review.txt", "mediaType", "text/plain",
                            "size", revPayload.length, "sha256", revSha))));
            callOk(reviewer2, "artifact_chunk", Map.of(
                    "uploadId", revBegun.path("files").get(0).path("uploadId").asString(),
                    "sequence", 0,
                    "data", Base64.getEncoder().encodeToString(revPayload),
                    "chunkSha256", revSha));
            callOk(reviewer2, "artifact_finish", Map.of(
                    "attachmentId", revBegun.path("attachmentId").asString()));

            JsonNode verified = callOk(reviewer2, "ledger_review", Map.of(
                    "operationKey", UUID.randomUUID().toString(),
                    "entity", "issue",
                    "id", issueId,
                    "expected_version", 2,
                    "to", "VERIFIED",
                    "evidence_uri", "https://ci.example.test/verified",
                    "attachment_id", revBegun.path("attachmentId").asString(),
                    "reason", "Independently verified over second OAuth 2.1 session"));
            assertThat(verified.path("to").asString()).isEqualTo("VERIFIED");
        }

        // 7. Refresh token rotation + RFC 7009 revocation immediately cuts off read tools (401 on /mcp)
        JsonNode rotated = postTokenForm(rawHttp, mcpBase + "/oauth/token", Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refresh1,
                "client_id", client1Id,
                "resource", mcpResource), null);
        String rotatedAccess1 = rotated.path("access_token").asString();
        String rotatedRefresh1 = rotated.path("refresh_token").asString();
        assertThat(rotatedRefresh1).isNotBlank().isNotEqualTo(refresh1);

        HttpResponse<String> revokeResp = rawHttp.send(HttpRequest.newBuilder(URI.create(mcpBase + "/oauth/revoke"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(formBody(Map.of(
                                "client_id", client1Id,
                                "token", rotatedRefresh1))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(revokeResp.statusCode()).isEqualTo(200);

        HttpResponse<String> afterRevoke = rawHttp.send(HttpRequest.newBuilder(URI.create(mcpResource))
                        .header("Authorization", "Bearer " + rotatedAccess1)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"ledger_projects\",\"arguments\":{}}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(afterRevoke.statusCode()).isEqualTo(401);

        // CLI revocation of Reviewer 2 client also immediately cuts off access2!
        assertZero(cli(true, null, "oauth-client-revoke", client2Id));
        HttpResponse<String> afterCliRevoke = rawHttp.send(HttpRequest.newBuilder(URI.create(mcpResource))
                        .header("Authorization", "Bearer " + access2)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ping\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(afterCliRevoke.statusCode()).isEqualTo(401);
    }

    private String authorizeInOwnerBrowser(HttpClient browser, String authorizeEndpoint, String clientId,
            String redirectUri, String state, String challenge, String resource, String author,
            List<String> projectScopes, boolean needsSignIn) throws Exception {
        URI entryUri = URI.create(authorizeEndpoint + "?" + formBody(Map.of(
                "client_id", clientId,
                "redirect_uri", redirectUri,
                "response_type", "code",
                "state", state,
                "code_challenge", challenge,
                "code_challenge_method", "S256",
                "resource", resource,
                "scope", "mcp:tools offline_access")));
        HttpResponse<String> entryResp = browser.send(HttpRequest.newBuilder(entryUri)
                .header("Accept", "text/html").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(entryResp.statusCode()).isEqualTo(200);
        Matcher linkMatcher = CONSENT_LINK.matcher(entryResp.body());
        assertThat(linkMatcher.find()).isTrue();
        String consentPath = linkMatcher.group(1).replace("&amp;", "&");
        URI consentUri = entryUri.resolve(consentPath);

        HttpResponse<String> consentGet = browser.send(HttpRequest.newBuilder(consentUri)
                .header("Accept", "text/html").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (needsSignIn) {
            assertThat(consentGet.statusCode()).isEqualTo(302);
            URI loginUri = consentUri.resolve(consentGet.headers().firstValue("Location").orElseThrow());
            HttpResponse<String> loginPage = browser.send(HttpRequest.newBuilder(loginUri)
                    .header("Accept", "text/html").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(loginPage.statusCode()).isEqualTo(200);
            String loginCsrf = extractCsrf(loginPage.body());
            HttpResponse<String> loginPost = browser.send(HttpRequest.newBuilder(loginUri)
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .header("Accept", "text/html")
                            .POST(HttpRequest.BodyPublishers.ofString(formBody(Map.of(
                                    "username", "owner",
                                    "token", adminToken.get(),
                                    "_csrf", loginCsrf))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(loginPost.statusCode()).isEqualTo(302);
            URI postLoginTarget = loginUri.resolve(loginPost.headers().firstValue("Location").orElseThrow());
            consentGet = browser.send(HttpRequest.newBuilder(postLoginTarget)
                    .header("Accept", "text/html").GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        assertThat(consentGet.statusCode()).isEqualTo(200);
        String consentCsrf = extractCsrf(consentGet.body());
        String consentId = extractConsentId(consentGet.body());

        List<String[]> formPairs = new ArrayList<>();
        formPairs.add(new String[]{"clientId", clientId});
        formPairs.add(new String[]{"redirectUri", redirectUri});
        formPairs.add(new String[]{"responseType", "code"});
        formPairs.add(new String[]{"state", state});
        formPairs.add(new String[]{"codeChallenge", challenge});
        formPairs.add(new String[]{"codeChallengeMethod", "S256"});
        formPairs.add(new String[]{"resource", resource});
        formPairs.add(new String[]{"scope", "mcp:tools offline_access"});
        formPairs.add(new String[]{"consentId", consentId});
        formPairs.add(new String[]{"author", author});
        for (String ps : projectScopes) {
            formPairs.add(new String[]{"projectScopes", ps});
        }
        formPairs.add(new String[]{"decision", "approve"});
        formPairs.add(new String[]{"_csrf", consentCsrf});

        URI postConsentUri = entryUri.resolve("/oauth/authorize/consent");
        HttpResponse<String> consentPost = browser.send(HttpRequest.newBuilder(postConsentUri)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Accept", "text/html")
                        .POST(HttpRequest.BodyPublishers.ofString(formPairsBody(formPairs)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(consentPost.statusCode()).isEqualTo(303);

        URI completeUri = postConsentUri.resolve(consentPost.headers().firstValue("Location").orElseThrow());
        HttpResponse<String> completeResp = browser.send(HttpRequest.newBuilder(completeUri)
                .header("Accept", "text/html").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(completeResp.statusCode()).isEqualTo(302);
        String cbLocation = completeResp.headers().firstValue("Location").orElseThrow();
        assertThat(cbLocation).startsWith(redirectUri + "?");
        Map<String, String> cbParams = parseQuery(URI.create(cbLocation).getRawQuery());
        assertThat(cbParams.get("state")).isEqualTo(state);
        assertThat(cbParams.get("code")).isNotBlank();
        return cbParams.get("code");
    }

    private McpSyncClient openOAuthMcpClient(String accessToken) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + mcpPort)
                .endpoint("/mcp")
                .jsonMapper(new JacksonMcpJsonMapper(mapper))
                .addHttpRequestCustomizer((request, _, _, _, _) ->
                        request.header("Authorization", "Bearer " + accessToken))
                .build();
        McpSyncClient mcp = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(30))
                .initializationTimeout(Duration.ofSeconds(30))
                .build();
        mcp.initialize();
        return mcp;
    }

    private JsonNode callOk(McpSyncClient mcp, String tool, Map<String, Object> arguments) {
        CallToolResult res = callRaw(mcp, tool, arguments);
        assertThat(res.isError()).as("%s failed: %s", tool, res.content()).isFalse();
        JsonNode envelope = mapper.valueToTree(res.structuredContent());
        assertThat(envelope.path("ok").asBoolean()).isTrue();
        return envelope.path("data");
    }

    private CallToolResult callRaw(McpSyncClient mcp, String tool, Map<String, Object> arguments) {
        return mcp.callTool(CallToolRequest.builder(tool)
                .arguments(new JacksonMcpJsonMapper(mapper), mapper.writeValueAsString(arguments))
                .build());
    }

    private JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        return mapper.readTree(resp.body());
    }

    private JsonNode postTokenForm(HttpClient http, String url, Map<String, String> fields, @Nullable String authHeader)
            throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(formBody(fields)));
        if (authHeader != null) {
            req.header("Authorization", authHeader);
        }
        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as(resp.body()).isEqualTo(200);
        return mapper.readTree(resp.body());
    }

    private List<String> mappedUnitArgs(boolean admin, Path builtJar) throws IOException {
        List<String> unit = instance.serverArguments(admin);
        List<String> mapped = new ArrayList<>();
        for (int i = 0; i < unit.size(); i++) {
            mapped.add(i > 0 && "-jar".equals(unit.get(i - 1)) ? builtJar.toString() : unit.get(i));
        }
        return mapped;
    }

    private JavaProcess.Result cli(boolean asApplication, @Nullable String stdin, String... arguments) throws IOException {
        List<String> all = new ArrayList<>(List.of(arguments));
        all.add("--ledger.secrets.home=" + InstalledInstance.slash(etc));
        all.add("--ledger.jdbc.pool-size=2");
        all.addAll(instance.attachmentArguments());
        return JavaProcess.run(runs, asApplication ? appEnvironment() : Map.of(), stdin, PROCESS_SECONDS, cliJar,
                all.toArray(String[]::new));
    }

    private Map<String, String> appEnvironment() {
        Map<String, String> env = new LinkedHashMap<>();
        database.appPassword().ifPresent(pw -> env.put(PASSWORD_VARIABLE, pw));
        return env;
    }

    private static void awaitHealthy(Process process, int port, Path log) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/healthz"))
                .timeout(Duration.ofSeconds(5)).build();
        boolean healthy;
        try (HttpClient http = HttpClient.newHttpClient()) {
            healthy = Waits.until(Duration.ofSeconds(PROCESS_SECONDS), () -> {
                assertThat(process.isAlive()).as("process died:\n%s", JavaProcess.tail(JavaProcess.text(log)))
                        .isTrue();
                try {
                    HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                    return resp.statusCode() == 200 && resp.body().contains("UP");
                } catch (IOException ignored) {
                    return false; // still starting
                }
            });
        }
        if (healthy) {
            return;
        }
        throw new AssertionError("Server on port " + port + " did not become healthy:\n"
                + JavaProcess.tail(JavaProcess.text(log)));
    }

    private static void assertZero(JavaProcess.Result res) {
        assertThat(res.exit()).as(res::streams).isZero();
    }

    private static String extractPrintedToken(String out) {
        int colon = out.lastIndexOf(':');
        assertThat(colon).isPositive();
        return out.substring(colon + 1).strip();
    }

    /** The client secret ({@code ocs_...}) in the output of a command. */
    private static String extractSecret(String out) {
        int idx = out.indexOf("ocs_");
        assertThat(idx).isNotNegative();
        return out.substring(idx).lines().findFirst().orElseThrow().strip();
    }

    private static String extractCsrf(String html) {
        Matcher m = CSRF_INPUT.matcher(html);
        assertThat(m.find()).as("CSRF field missing in HTML").isTrue();
        return m.group(1);
    }

    private static String extractConsentId(String html) {
        Matcher m = CONSENT_ID.matcher(html);
        assertThat(m.find()).as("consentId field missing in HTML").isTrue();
        return m.group(1);
    }

    private static String formBody(Map<String, String> fields) {
        List<String[]> pairs = new ArrayList<>(fields.size());
        fields.forEach((k, v) -> pairs.add(new String[]{k, v}));
        return formPairsBody(pairs);
    }

    private static String formPairsBody(List<String[]> pairs) {
        StringBuilder sb = new StringBuilder();
        for (String[] pair : pairs) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(pair[0], StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(pair[1], StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static Map<String, String> parseQuery(@Nullable String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return out;
        }
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                out.put(java.net.URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8),
                        java.net.URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static String pkceS256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
