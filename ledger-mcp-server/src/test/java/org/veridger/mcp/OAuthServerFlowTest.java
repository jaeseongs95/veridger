// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.mcp.error.ApiResult;
import org.veridger.mcp.oauth.OAuthDiscoveryController.AuthorizationServerMetadata;
import org.veridger.mcp.oauth.OAuthDiscoveryController.JwksDocument;
import org.veridger.mcp.oauth.OAuthDiscoveryController.ProtectedResourceMetadata;
import org.veridger.mcp.oauth.OAuthErrorBody;
import org.veridger.mcp.oauth.OAuthRegistrationController.RegistrationResponseBody;
import org.veridger.mcp.oauth.OAuthTokenController.TokenResponseBody;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@McpServerTest
@TestPropertySource(properties = {
    "ledger.test.context=mcp-oauth-flow",
    "ledger.mcp.max-request-size=4KB",
    "ledger.mcp.oauth.enabled=true",
    "ledger.mcp.oauth.dcr-enabled=true",
    "ledger.mcp.oauth.public-url=http://127.0.0.1:8765/mcp",
    "ledger.mcp.oauth.authorization-url=http://127.0.0.1:8766/oauth/authorize"
})
class OAuthServerFlowTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String EXPECTED_RESOURCE = "http://127.0.0.1:8765/mcp";

    @TempDir
    static Path oauthKeyDir;

    @DynamicPropertySource
    static void registerOAuthKeyDirectory(DynamicPropertyRegistry registry) {
        registry.add("ledger.mcp.oauth.key-directory", () -> oauthKeyDir.resolve("keys").toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private OAuthConsentService consent;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private HttpResponse<String> postForm(String path, Map<String, String> form, String authHeader) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authHeader != null) {
            req.header("Authorization", authHeader);
        }
        return httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String pkceChallenge(String verifier) throws Exception {
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha);
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String extractCode(String locationUri) {
        URI uri = URI.create(locationUri);
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
            if ("code".equals(key)) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("No code parameter in " + locationUri);
    }

    @Test
    @DisplayName("OAUTH-MCP-01: RFC 9728/8414/JWKS discovery, DCR, RequestSizeFilter on /oauth/*, PKCE exchange, CallerScope tools without _hostAttestation, session isolation, and immediate revocation")
    void fullOAuthMcpTransportCoexistenceSessionIsolationAndRevocation(Scenario scenario, McpSession hookSession,
            RawHttp rawHttp) throws Exception {
        // 1. Unauthenticated /mcp advertises RFC 9728 resource_metadata
        Reply unauthenticated = rawHttp.callToolWithoutSession("ledger_projects", new Calls.Nothing());
        assertThat(unauthenticated.status()).isEqualTo(401);
        assertThat(unauthenticated.header("WWW-Authenticate")).hasValueSatisfying(hdr -> assertThat(hdr)
                .contains("Bearer")
                .contains("resource_metadata=\"http://127.0.0.1:8765/.well-known/oauth-protected-resource\""));

        // 2. Protected resource & authorization server metadata + JWKS
        Reply prmRoot = rawHttp.get("/.well-known/oauth-protected-resource");
        Reply prmSub = rawHttp.get("/.well-known/oauth-protected-resource/mcp");
        assertThat(prmRoot.status()).isEqualTo(200);
        assertThat(prmSub.status()).isEqualTo(200);
        ProtectedResourceMetadata prm = json.readValue(prmSub.body(), ProtectedResourceMetadata.class);
        assertThat(prm.resource()).isEqualTo(EXPECTED_RESOURCE);
        assertThat(prm.authorizationServers()).containsExactly("http://127.0.0.1:8765");

        Reply asmReply = rawHttp.get("/.well-known/oauth-authorization-server");
        assertThat(asmReply.status()).isEqualTo(200);
        AuthorizationServerMetadata asm = json.readValue(asmReply.body(), AuthorizationServerMetadata.class);
        assertThat(asm.issuer()).isEqualTo("http://127.0.0.1:8765");
        assertThat(asm.authorizationEndpoint()).isEqualTo("http://127.0.0.1:8766/oauth/authorize");
        assertThat(asm.tokenEndpoint()).isEqualTo("http://127.0.0.1:8765/oauth/token");
        assertThat(asm.registrationEndpoint()).isEqualTo("http://127.0.0.1:8765/oauth/register");
        assertThat(asm.codeChallengeMethodsSupported()).containsExactly("S256");

        Reply jwksReply = rawHttp.get("/.well-known/jwks.json");
        assertThat(jwksReply.status()).isEqualTo(200);
        JwksDocument jwks = json.readValue(jwksReply.body(), JwksDocument.class);
        assertThat(jwks.keys()).isNotEmpty();

        // 3. RequestSizeFilter covers /oauth/register (body > 4KB -> 413 PAYLOAD_TOO_LARGE)
        String oversizedDcr = "{\"client_name\":\"" + "x".repeat(5000) + "\"}";
        Reply tooLarge = rawHttp.postText("/oauth/register", oversizedDcr);
        assertThat(tooLarge.status()).isEqualTo(413);
        assertThat(tooLarge.body()).contains("PAYLOAD_TOO_LARGE");

        // 4. Dynamic Client Registration (public PKCE client)
        String redirectUri = "http://127.0.0.1:51234/oauth/callback";
        String dcrJson = json.writeValueAsString(Map.of(
                "client_name", "Remote MCP Test Client",
                "redirect_uris", List.of(redirectUri),
                "grant_types", List.of("authorization_code", "refresh_token"),
                "response_types", List.of("code"),
                "token_endpoint_auth_method", "none"));
        Reply dcrReply = rawHttp.postText("/oauth/register", dcrJson);
        assertThat(dcrReply.status()).isEqualTo(201);
        RegistrationResponseBody registered = json.readValue(dcrReply.body(), RegistrationResponseBody.class);
        String clientId = registered.clientId();
        assertThat(clientId).startsWith("oc_");

        // 5. Consent + handoff + token exchange for OAuth author 1 & OAuth author 2
        String verifier1 = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-author1";
        String oauthAuthor1 = "oauth:remote-" + UUID.randomUUID().toString().substring(0, 8);
        ApprovalHandoff handoff1 = consent.approve(new ApproveCommand(
                new AuthorizeQuery(clientId, redirectUri, "code", "st1", pkceChallenge(verifier1), "S256",
                        EXPECTED_RESOURCE, "mcp:tools offline_access", EXPECTED_RESOURCE),
                oauthAuthor1,
                List.of(new ProjectGrantSelection(scenario.projectId(),
                        List.of("issue", "spec", "task", "deliverable"))),
                "Author 1 OAuth grant",
                Duration.ofMinutes(2)), OWNER);
        String code1 = extractCode(consent.completeHandoff(handoff1.rawHandoff(), OWNER).locationUri());

        Map<String, String> tokenForm1 = new LinkedHashMap<>();
        tokenForm1.put("grant_type", "authorization_code");
        tokenForm1.put("client_id", clientId);
        tokenForm1.put("code", code1);
        tokenForm1.put("redirect_uri", redirectUri);
        tokenForm1.put("code_verifier", verifier1);
        tokenForm1.put("resource", EXPECTED_RESOURCE);
        HttpResponse<String> tokenResp1 = postForm("/oauth/token", tokenForm1, null);
        assertThat(tokenResp1.statusCode()).isEqualTo(200);
        TokenResponseBody tokens1 = json.readValue(tokenResp1.body(), TokenResponseBody.class);

        String verifier2 = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-reviewer2";
        String oauthReviewer2 = "oauth:reviewer-" + UUID.randomUUID().toString().substring(0, 8);
        ApprovalHandoff handoff2 = consent.approve(new ApproveCommand(
                new AuthorizeQuery(clientId, redirectUri, "code", "st2", pkceChallenge(verifier2), "S256",
                        EXPECTED_RESOURCE, "mcp:tools offline_access", EXPECTED_RESOURCE),
                oauthReviewer2,
                List.of(new ProjectGrantSelection(scenario.projectId(), List.of("verify"))),
                "Reviewer 2 OAuth grant",
                Duration.ofMinutes(2)), OWNER);
        String code2 = extractCode(consent.completeHandoff(handoff2.rawHandoff(), OWNER).locationUri());
        HttpResponse<String> tokenResp2 = postForm("/oauth/token", Map.of(
                "grant_type", "authorization_code",
                "client_id", clientId,
                "code", code2,
                "redirect_uri", redirectUri,
                "code_verifier", verifier2,
                "resource", EXPECTED_RESOURCE), null);
        assertThat(tokenResp2.statusCode()).isEqualTo(200);
        TokenResponseBody tokens2 = json.readValue(tokenResp2.body(), TokenResponseBody.class);

        // 6. Open MCP sessions for OAuth author 1 and OAuth reviewer 2, and verify cross-principal isolation
        Header bearer1 = Header.bearer(tokens1.accessToken());
        Header bearer2 = Header.bearer(tokens2.accessToken());
        Header staticBearer = Header.bearer(McpTestSettings.TOKEN);

        String oauthSession1 = rawHttp.openSession(bearer1);
        String oauthSession2 = rawHttp.openSession(bearer2);

        // Cross-session access from OAuth 2 or static agent token to oauthSession1 is immediately rejected 404!
        assertThat(rawHttp.callTool(oauthSession1, "ledger_projects", Map.of(), bearer2).status()).isEqualTo(404);
        assertThat(rawHttp.callTool(oauthSession1, "ledger_projects", Map.of(), staticBearer).status()).isEqualTo(404);
        assertThat(rawHttp.delete("/mcp", bearer2, Header.session(oauthSession1)).status()).isEqualTo(404);

        // 7. OAuth author 1 executes ledger_whoami, ledger_issue_save, and chunked attachment upload WITHOUT _hostAttestation!
        Reply whoReply = rawHttp.callTool(oauthSession1, "ledger_whoami", Map.of(), bearer1);
        assertThat(whoReply.status()).isEqualTo(200);
        ApiResult<WriteOutputs.Whoami> whoResult = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(whoReply).structuredContent()),
                new TypeReference<ApiResult<WriteOutputs.Whoami>>() {
                });
        assertThat(whoResult.ok()).isTrue();
        assertThat(whoResult.data().author()).isEqualTo(oauthAuthor1);

        byte[] attachmentBytes = "remote-oauth-evidence-payload".getBytes(StandardCharsets.UTF_8);
        String attachmentSha = sha256Hex(attachmentBytes);
        Reply beginReply = rawHttp.callTool(oauthSession1, "artifact_begin", Map.of(
                "operationKey", Calls.freshKey(),
                "files", List.of(Map.of(
                        "fileName", "evidence.txt",
                        "mediaType", "text/plain",
                        "size", attachmentBytes.length,
                        "sha256", attachmentSha))), bearer1);
        ApiResult<AttachmentOutputs.Begun> begun = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(beginReply).structuredContent()),
                new TypeReference<ApiResult<AttachmentOutputs.Begun>>() {
                });
        assertThat(begun.ok()).isTrue();
        String uploadId = begun.data().files().getFirst().uploadId();

        Reply chunkReply = rawHttp.callTool(oauthSession1, "artifact_chunk", Map.of(
                "uploadId", uploadId,
                "sequence", 0,
                "data", Base64.getEncoder().encodeToString(attachmentBytes),
                "chunkSha256", attachmentSha), bearer1);
        assertThat(rawHttp.toolResult(chunkReply).isError()).isNotEqualTo(Boolean.TRUE);

        Reply finishReply = rawHttp.callTool(oauthSession1, "artifact_finish",
                Map.of("attachmentId", begun.data().attachmentId()), bearer1);
        assertThat(rawHttp.toolResult(finishReply).isError()).isNotEqualTo(Boolean.TRUE);

        Reply saveReply = rawHttp.callTool(oauthSession1, "ledger_issue_save", Map.of(
                "operationKey", Calls.freshKey(),
                "project_id", scenario.projectId(),
                "title", "OAuth remote issue",
                "category", "ARC",
                "severity", "P2",
                "symptom", "Symptom recorded over OAuth 2.1",
                "root_cause", "Cause recorded over OAuth 2.1",
                "reason", "Created via OAuth 2.1 without _hostAttestation"), bearer1);
        ApiResult<WriteOutputs.Saved> saved = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(saveReply).structuredContent()),
                new TypeReference<ApiResult<WriteOutputs.Saved>>() {
                });
        assertThat(saved.ok()).as(() -> String.valueOf(saved.error())).isTrue();
        assertThat(saved.data().author()).isEqualTo(oauthAuthor1);

        Reply delivReply = rawHttp.callTool(oauthSession1, "ledger_record_deliverable", Map.of(
                "operationKey", Calls.freshKey(),
                "target_entity", "issue",
                "target_id", saved.data().id(),
                "kind", "document",
                "deliverable_ref", "commit-oauth-1",
                "summary", "Fixed via OAuth session",
                "attachment_id", begun.data().attachmentId(),
                "reason", "Deliverable with chunk-uploaded evidence"), bearer1);
        assertThat(rawHttp.toolResult(delivReply).isError()).isNotEqualTo(Boolean.TRUE);

        // OAuth reviewer 2 independently verifies the issue (and static hookSession continues working side-by-side!)
        byte[] revBytes = "reviewer-evidence".getBytes(StandardCharsets.UTF_8);
        String revSha = sha256Hex(revBytes);
        ApiResult<AttachmentOutputs.Begun> revBegun = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(rawHttp.callTool(oauthSession2, "artifact_begin", Map.of(
                        "operationKey", Calls.freshKey(),
                        "files", List.of(Map.of("fileName", "rev.txt", "mediaType", "text/plain",
                                "size", revBytes.length, "sha256", revSha))), bearer2)).structuredContent()),
                new TypeReference<ApiResult<AttachmentOutputs.Begun>>() {
                });
        rawHttp.callTool(oauthSession2, "artifact_chunk", Map.of(
                "uploadId", revBegun.data().files().getFirst().uploadId(),
                "sequence", 0,
                "data", Base64.getEncoder().encodeToString(revBytes),
                "chunkSha256", revSha), bearer2);
        rawHttp.callTool(oauthSession2, "artifact_finish",
                Map.of("attachmentId", revBegun.data().attachmentId()), bearer2);

        Reply reviewReply = rawHttp.callTool(oauthSession2, "ledger_review", Map.of(
                "operationKey", Calls.freshKey(),
                "entity", "issue",
                "id", saved.data().id(),
                "expected_version", 2,
                "to", "VERIFIED",
                "evidence_uri", "https://ci.example.test/1",
                "attachment_id", revBegun.data().attachmentId(),
                "reason", "Independently verified by second OAuth session"), bearer2);
        ApiResult<WriteOutputs.Transitioned> verified = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(reviewReply).structuredContent()),
                new TypeReference<ApiResult<WriteOutputs.Transitioned>>() {
                });
        assertThat(verified.ok()).as(() -> String.valueOf(verified.error())).isTrue();
        assertThat(verified.data().to()).isEqualTo("VERIFIED");

        // Coexistence check: existing local hookSession works simultaneously!
        assertThat(hookSession.ok("ledger_projects", new Calls.Nothing(), Object.class)).isNotNull();

        // 8. Protocol error mapping (duplicate parameter -> 400 invalid_request; invalid Basic -> 401 + WWW-Authenticate Basic)
        HttpRequest dupFormReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/oauth/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=refresh_token&grant_type=authorization_code"))
                .build();
        HttpResponse<String> dupFormResp = httpClient.send(dupFormReq, HttpResponse.BodyHandlers.ofString());
        assertThat(dupFormResp.statusCode()).isEqualTo(400);
        assertThat(json.readValue(dupFormResp.body(), OAuthErrorBody.class).error()).isEqualTo("invalid_request");

        HttpResponse<String> badBasic = postForm("/oauth/token", Map.of("grant_type", "refresh_token",
                "refresh_token", tokens1.refreshToken()), "Basic dW5rbm93bjpzZWNyZXQ=");
        assertThat(badBasic.statusCode()).isEqualTo(401);
        assertThat(badBasic.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                v -> assertThat(v).contains("Basic"));

        // 9. RFC 7009 revocation immediately cuts off even read tools (401 on ledger_projects)!
        HttpResponse<String> revokeResp = postForm("/oauth/revoke", Map.of(
                "client_id", clientId,
                "token", tokens1.refreshToken(),
                "token_type_hint", "refresh_token"), null);
        assertThat(revokeResp.statusCode()).isEqualTo(200);

        Reply readAfterRevoke = rawHttp.callTool(oauthSession1, "ledger_projects", Map.of(), bearer1);
        assertThat(readAfterRevoke.status()).isEqualTo(401);
    }
}
