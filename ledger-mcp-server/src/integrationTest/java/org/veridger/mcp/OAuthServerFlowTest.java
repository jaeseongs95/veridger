// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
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
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthResponseType;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.mcp.catalog.WorkRuleMcpFeatures;
import org.veridger.mcp.error.ApiResult;
import org.veridger.mcp.oauth.OAuthDiscoveryController.AuthorizationServerMetadata;
import org.veridger.mcp.oauth.OAuthDiscoveryController.JwksDocument;
import org.veridger.mcp.oauth.OAuthDiscoveryController.ProtectedResourceMetadata;
import org.veridger.mcp.oauth.OAuthErrorBody;
import org.veridger.mcp.oauth.OAuthRegistrationController.RegistrationResponseBody;
import org.veridger.mcp.oauth.OAuthTokenController.TokenResponseBody;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WorkRuleOutputs;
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

    @Autowired
    private KeyRing keys;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private HttpResponse<String> postForm(String path, Map<String, String> form, @Nullable String authHeader)
            throws Exception {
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
        assertThat(asm.responseTypesSupported()).containsExactlyElementsOf(OAuthResponseType.wireValues());
        assertThat(asm.grantTypesSupported()).containsExactlyElementsOf(OAuthGrantType.wireValues());
        assertThat(asm.tokenEndpointAuthMethodsSupported())
                .containsExactlyElementsOf(OAuthClientAuthMethod.wireValues());
        assertThat(asm.revocationEndpointAuthMethodsSupported())
                .containsExactlyElementsOf(OAuthClientAuthMethod.wireValues());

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
                "Author 1 OAuth grant"), OWNER);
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
                "Reviewer 2 OAuth grant"), OWNER);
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
                new TypeReference<>() {
                });
        assertThat(whoResult.ok()).isTrue();
        assertThat(Objects.requireNonNull(whoResult.data()).author()).isEqualTo(oauthAuthor1);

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
                new TypeReference<>() {
                });
        assertThat(begun.ok()).isTrue();
        AttachmentOutputs.Begun begunData = Objects.requireNonNull(begun.data());
        String uploadId = begunData.files().getFirst().uploadId();

        Reply chunkReply = rawHttp.callTool(oauthSession1, "artifact_chunk", Map.of(
                "uploadId", uploadId,
                "sequence", 0,
                "data", Base64.getEncoder().encodeToString(attachmentBytes),
                "chunkSha256", attachmentSha), bearer1);
        assertThat(rawHttp.toolResult(chunkReply).isError()).isNotEqualTo(Boolean.TRUE);

        Reply finishReply = rawHttp.callTool(oauthSession1, "artifact_finish",
                Map.of("attachmentId", begunData.attachmentId()), bearer1);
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
                new TypeReference<>() {
                });
        assertThat(saved.ok()).as(() -> String.valueOf(saved.error())).isTrue();
        WriteOutputs.Saved savedData = Objects.requireNonNull(saved.data());
        assertThat(savedData.author()).isEqualTo(oauthAuthor1);

        Reply delivReply = rawHttp.callTool(oauthSession1, "ledger_record_deliverable", Map.of(
                "operationKey", Calls.freshKey(),
                "target_entity", "issue",
                "target_id", savedData.id(),
                "kind", "document",
                "deliverable_ref", "commit-oauth-1",
                "summary", "Fixed via OAuth session",
                "attachment_id", begunData.attachmentId(),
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
                new TypeReference<>() {
                });
        AttachmentOutputs.Begun revBegunData = Objects.requireNonNull(revBegun.data());
        rawHttp.callTool(oauthSession2, "artifact_chunk", Map.of(
                "uploadId", revBegunData.files().getFirst().uploadId(),
                "sequence", 0,
                "data", Base64.getEncoder().encodeToString(revBytes),
                "chunkSha256", revSha), bearer2);
        rawHttp.callTool(oauthSession2, "artifact_finish",
                Map.of("attachmentId", revBegunData.attachmentId()), bearer2);

        Reply reviewReply = rawHttp.callTool(oauthSession2, "ledger_review", Map.of(
                "operationKey", Calls.freshKey(),
                "entity", "issue",
                "id", savedData.id(),
                "expected_version", 2,
                "to", "VERIFIED",
                "evidence_uri", "https://ci.example.test/1",
                "attachment_id", revBegunData.attachmentId(),
                "reason", "Independently verified by second OAuth session"), bearer2);
        ApiResult<WriteOutputs.Transitioned> verified = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(reviewReply).structuredContent()),
                new TypeReference<>() {
                });
        assertThat(verified.ok()).as(() -> String.valueOf(verified.error())).isTrue();
        assertThat(Objects.requireNonNull(verified.data()).to()).isEqualTo("VERIFIED");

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
                "refresh_token", Objects.requireNonNull(tokens1.refreshToken())), "Basic dW5rbm93bjpzZWNyZXQ=");
        assertThat(badBasic.statusCode()).isEqualTo(401);
        assertThat(badBasic.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                v -> assertThat(v).contains("Basic"));

        // 9. RFC 7009 revocation immediately cuts off even read tools (401 on ledger_projects)!
        HttpResponse<String> revokeResp = postForm("/oauth/revoke", Map.of(
                "client_id", clientId,
                "token", Objects.requireNonNull(tokens1.refreshToken()),
                "token_type_hint", "refresh_token"), null);
        assertThat(revokeResp.statusCode()).isEqualTo(200);

        Reply readAfterRevoke = rawHttp.callTool(oauthSession1, "ledger_projects", Map.of(), bearer1);
        assertThat(readAfterRevoke.status()).isEqualTo(401);
    }

    @Test
    @DisplayName("POST /oauth/token and /oauth/revoke reject URL query parameters, accept chunked form bodies within max-request-size, and return 413 when oversized")
    void queryParametersAreRefusedAndChunkedFormBodiesWork() throws Exception {
        String redirectUri = "http://127.0.0.1:54322/oauth/callback";
        HttpRequest dcrReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/oauth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"client_name\":\"Chunked Client\","
                        + "\"redirect_uris\":[\"" + redirectUri + "\"],"
                        + "\"token_endpoint_auth_method\":\"none\"}"))
                .build();
        HttpResponse<String> dcrResp = httpClient.send(dcrReq, HttpResponse.BodyHandlers.ofString());
        assertThat(dcrResp.statusCode()).isEqualTo(201);
        String clientId = json.readValue(dcrResp.body(), RegistrationResponseBody.class).clientId();

        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-chunked-regression";
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(
                new AuthorizeQuery(clientId, redirectUri, "code", "st-chunk", pkceChallenge(verifier), "S256",
                        EXPECTED_RESOURCE, "mcp:tools offline_access", EXPECTED_RESOURCE),
                "oauth:chunked-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null), OWNER);
        String code = extractCode(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri());

        // 1. Credentials/parameters in URL query string are strictly refused with 400 invalid_request (even with empty body)
        String tokenQuery = "grant_type=authorization_code&client_id=" + clientId + "&code=" + code
                + "&redirect_uri=" + URLEncoder.encode(redirectUri, StandardCharsets.UTF_8)
                + "&code_verifier=" + verifier + "&resource=" + URLEncoder.encode(EXPECTED_RESOURCE, StandardCharsets.UTF_8);
        HttpRequest queryTokenReq = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/oauth/token?" + tokenQuery))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> queryTokenResp = httpClient.send(queryTokenReq, HttpResponse.BodyHandlers.ofString());
        assertThat(queryTokenResp.statusCode()).isEqualTo(400);
        assertThat(json.readValue(queryTokenResp.body(), OAuthErrorBody.class).error()).isEqualTo("invalid_request");

        // 2. Real Transfer-Encoding: chunked POST /oauth/token within 4KB limit succeeds with 200 OK
        String chunkedTokenReply = sendChunkedForm("/oauth/token", tokenQuery);
        assertThat(chunkedTokenReply).startsWith("HTTP/1.1 200 ");
        String tokenJson = chunkedTokenReply.substring(chunkedTokenReply.indexOf("\r\n\r\n") + 4);
        TokenResponseBody issued = json.readValue(extractJsonObject(tokenJson), TokenResponseBody.class);
        assertThat(issued.accessToken()).isNotBlank();
        assertThat(issued.refreshToken()).isNotBlank();

        // 3. URL query string on POST /oauth/revoke is refused with 400 invalid_request
        String revokeQuery = "client_id=" + clientId + "&token=" + issued.refreshToken()
                + "&token_type_hint=refresh_token";
        HttpRequest queryRevokeReq = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/oauth/revoke?" + revokeQuery))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> queryRevokeResp = httpClient.send(queryRevokeReq, HttpResponse.BodyHandlers.ofString());
        assertThat(queryRevokeResp.statusCode()).isEqualTo(400);
        assertThat(json.readValue(queryRevokeResp.body(), OAuthErrorBody.class).error()).isEqualTo("invalid_request");

        // 4. Real Transfer-Encoding: chunked POST /oauth/revoke within limit succeeds with 200 OK
        String chunkedRevokeReply = sendChunkedForm("/oauth/revoke", revokeQuery);
        assertThat(chunkedRevokeReply).startsWith("HTTP/1.1 200 ");

        // 5. Oversized Transfer-Encoding: chunked POST /oauth/token (> 4KB) is refused with 413 PAYLOAD_TOO_LARGE
        String oversizedReply = sendChunkedForm("/oauth/token", "grant_type=refresh_token&refresh_token=" + "x".repeat(5000));
        assertThat(oversizedReply).startsWith("HTTP/1.1 413 ").contains("PAYLOAD_TOO_LARGE");
    }

    @Test
    @DisplayName("OAuth 2.1 MCP session unconditionally refuses a valid host-signed _hostAttestation and never executes as another author")
    void oauthSessionRejectsValidHostSignedAttestation(Scenario scenario, McpSession hookSession, RawHttp rawHttp)
            throws Exception {
        keys.enroll();
        String redirectUri = "http://127.0.0.1:54323/oauth/callback";
        HttpRequest dcrReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/oauth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"client_name\":\"ReadOnly OAuth Client\","
                        + "\"redirect_uris\":[\"" + redirectUri + "\"],"
                        + "\"token_endpoint_auth_method\":\"none\"}"))
                .build();
        String clientId = json.readValue(
                httpClient.send(dcrReq, HttpResponse.BodyHandlers.ofString()).body(),
                RegistrationResponseBody.class).clientId();

        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-identity-confusion";
        // OAuth session has NO write grants on the project
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(
                new AuthorizeQuery(clientId, redirectUri, "code", "st-id", pkceChallenge(verifier), "S256",
                        EXPECTED_RESOURCE, "mcp:tools", EXPECTED_RESOURCE),
                "oauth:readonly-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null), OWNER);
        String code = extractCode(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri());
        HttpResponse<String> tokResp = postForm("/oauth/token", Map.of(
                "grant_type", "authorization_code",
                "client_id", clientId,
                "code", code,
                "redirect_uri", redirectUri,
                "code_verifier", verifier,
                "resource", EXPECTED_RESOURCE), null);
        assertThat(tokResp.statusCode()).isEqualTo(200);
        TokenResponseBody tokens = json.readValue(tokResp.body(), TokenResponseBody.class);
        Header bearer = Header.bearer(tokens.accessToken());
        String oauthSession = rawHttp.openSession(bearer);

        // Forge a call carrying a genuinely valid host-signed _hostAttestation for Scenario.AUTHOR (who HAS full grants)
        String opKey = Calls.freshKey();
        Map<String, Object> writeArgs = new LinkedHashMap<>();
        writeArgs.put("project_id", scenario.projectId());
        writeArgs.put("title", "must not be written as victim author");
        writeArgs.put("category", "bug");
        writeArgs.put("severity", "P2");
        writeArgs.put("symptom", "none");
        writeArgs.put("root_cause", "none");
        writeArgs.put("reason", Scenario.REASON);
        writeArgs.put("operationKey", opKey);
        String validWriteToken = keys.token(Scenario.AUTHOR, "ledger_issue_save", opKey, ArgumentsDigest.of(writeArgs));
        writeArgs.put("_hostAttestation", validWriteToken);

        Reply writeReply = rawHttp.callTool(oauthSession, "ledger_issue_save", writeArgs, bearer);
        ApiResult<?> writeResult = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(writeReply).structuredContent()), ApiResult.class);
        assertThat(writeResult.ok()).isFalse();
        assertThat(Objects.requireNonNull(writeResult.error()).code()).isEqualTo("ATTESTATION_BINDING_MISMATCH");
        assertThat(Ledger.history(hookSession, scenario.projectId())).isEmpty();

        Map<String, Object> whoamiArgs = new LinkedHashMap<>();
        String validWhoamiToken = keys.token(Scenario.AUTHOR, "ledger_whoami", "", ArgumentsDigest.of(whoamiArgs));
        whoamiArgs.put("_hostAttestation", validWhoamiToken);
        Reply whoamiReply = rawHttp.callTool(oauthSession, "ledger_whoami", whoamiArgs, bearer);
        ApiResult<?> whoamiResult = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(whoamiReply).structuredContent()), ApiResult.class);
        assertThat(whoamiResult.ok()).isFalse();
        assertThat(Objects.requireNonNull(whoamiResult.error()).code()).isEqualTo("ATTESTATION_BINDING_MISMATCH");

        // Also refused on read tools when an OAuth caller attaches _hostAttestation
        Map<String, Object> readArgs = new LinkedHashMap<>();
        readArgs.put("project", scenario.projectId());
        readArgs.put("_hostAttestation", keys.token(Scenario.AUTHOR, "ledger_issues", "", ArgumentsDigest.of(readArgs)));
        Reply readSpoofReply = rawHttp.callTool(oauthSession, "ledger_issues", readArgs, bearer);
        ApiResult<?> readSpoofResult = json.readValue(
                json.writeValueAsString(rawHttp.toolResult(readSpoofReply).structuredContent()), ApiResult.class);
        assertThat(readSpoofResult.ok()).isFalse();
        assertThat(Objects.requireNonNull(readSpoofResult.error()).code()).isEqualTo("ATTESTATION_BINDING_MISMATCH");
    }

    @Test
    @DisplayName("OAuth 2.1 caller with project Scope.READ accesses tools, MCP work-rules resource, and prompt for granted project only and is refused on uploads and ungranted projects")
    void oauthReadScopeCoversToolsResourcesAndPromptsWithProjectIsolation(Scenario projA) throws Exception {
        Scenario projB = projA.anotherProject();
        projA.bean(WorkRuleDraftService.class).saveDraftAsOwner(projA.code(), new DraftInput(null,
                WorkRuleDraftAction.ADD, "MUST", List.of("GENERAL"), "ALL", "SECURITY", null, null, null, 10,
                "OAuth read-scoped rule", "Only callers with read on projA see this rule."), OWNER);
        projA.bean(WorkRulePublishService.class).publishAsOwner(projA.code(), "Publish for OAuth read check", null,
                OWNER);

        String redirectUri = "http://127.0.0.1:54324/oauth/callback";
        HttpRequest dcrReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/oauth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"client_name\":\"OAuth Read Client\","
                        + "\"redirect_uris\":[\"" + redirectUri + "\"],"
                        + "\"token_endpoint_auth_method\":\"none\"}"))
                .build();
        String clientId = json.readValue(
                httpClient.send(dcrReq, HttpResponse.BodyHandlers.ofString()).body(),
                RegistrationResponseBody.class).clientId();

        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-oauth-read-scope";
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(
                new AuthorizeQuery(clientId, redirectUri, "code", "st-read", pkceChallenge(verifier), "S256",
                        EXPECTED_RESOURCE, "mcp:tools", EXPECTED_RESOURCE),
                "oauth:reader-" + UUID.randomUUID().toString().substring(0, 8),
                List.of(new ProjectGrantSelection(projA.projectId(), List.of("read"))), "Read-only OAuth"), OWNER);
        String code = extractCode(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri());
        HttpResponse<String> tokResp = postForm("/oauth/token", Map.of(
                "grant_type", "authorization_code",
                "client_id", clientId,
                "code", code,
                "redirect_uri", redirectUri,
                "code_verifier", verifier,
                "resource", EXPECTED_RESOURCE), null);
        assertThat(tokResp.statusCode()).isEqualTo(200);
        TokenResponseBody tokens = json.readValue(tokResp.body(), TokenResponseBody.class);

        try (McpSession oauthMcp = McpSession.open(port, tokens.accessToken(), json)) {
            ReadOutputs.Items<ReadOutputs.ProjectRow> listed = oauthMcp.readItems(
                    oauthMcp.call("ledger_projects", Map.of()), ReadOutputs.ProjectRow.class);
            assertThat(listed.items()).extracting(ReadOutputs.ProjectRow::id).containsExactly(projA.projectId());

            WorkRuleOutputs.Rules md = oauthMcp.ok("ledger_rules",
                    Map.of("project", projA.projectId(), "format", "markdown", "lang", "en"),
                    WorkRuleOutputs.Rules.class);
            assertThat(md.markdown()).contains("OAuth read-scoped rule");

            // MCP Resource & Prompt succeed for granted Project A and match ledger_rules(format=markdown) byte-for-byte
            ReadResourceResult res = oauthMcp.client().readResource(
                    ReadResourceRequest.builder("veridger://projects/" + projA.projectId() + "/rules").build());
            assertThat(((TextResourceContents) res.contents().getFirst()).text()).isEqualTo(md.markdown());

            GetPromptResult promptRes = oauthMcp.client().getPrompt(
                    GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME)
                            .arguments(Map.of("project", projA.projectId())).build());
            assertThat(((TextContent) promptRes.messages().getFirst().content()).text()).isEqualTo(md.markdown());

            // Ungranted Project B and nonexistent project fail closed on tools, resource, and prompt
            assertThat(oauthMcp.failed("ledger_issues", Args.of().with("project", projB.projectId())).code())
                    .isEqualTo("SESSION_NOT_GRANTED");
            assertThat(oauthMcp.failed("ledger_issues", Args.of().with("project", "NO_SUCH_OAUTH_PROJ")).code())
                    .isEqualTo("SESSION_NOT_GRANTED");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> oauthMcp.client().readResource(
                    ReadResourceRequest.builder("veridger://projects/" + projB.projectId() + "/rules").build()))
                    .isInstanceOf(McpError.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> oauthMcp.client().getPrompt(
                    GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME)
                            .arguments(Map.of("project", projB.projectId())).build()))
                    .isInstanceOf(McpError.class);

            // Read-only OAuth session cannot begin attachment uploads
            byte[] bytes = "denied".getBytes(StandardCharsets.UTF_8);
            assertThat(oauthMcp.failed("artifact_begin", Map.of(
                    "operationKey", Calls.freshKey(),
                    "files", List.of(Map.of("fileName", "x.txt", "mediaType", "text/plain",
                            "size", bytes.length, "sha256", sha256Hex(bytes))))).code())
                    .isEqualTo("SESSION_NOT_GRANTED");
        }
    }

    private String sendChunkedForm(String path, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        int mid = Math.max(1, bytes.length / 2);
        String headers = "POST " + path + " HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + port + "\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n"
                + "Accept: application/json\r\n"
                + "Transfer-Encoding: chunked\r\n"
                + "Connection: close\r\n\r\n";
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(headers.getBytes(StandardCharsets.UTF_8));
            out.write((Integer.toHexString(mid) + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(bytes, 0, mid);
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            if (bytes.length > mid) {
                out.write((Integer.toHexString(bytes.length - mid) + "\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(bytes, mid, bytes.length - mid);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(in.readAllBytes())).toString();
        }
    }

    private static String extractJsonObject(String rawBody) {
        int start = rawBody.indexOf('{');
        int end = rawBody.lastIndexOf('}');
        return rawBody.substring(start, end + 1);
    }
}
