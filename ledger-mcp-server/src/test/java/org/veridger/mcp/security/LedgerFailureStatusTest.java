// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.write.TestIngestFlow;
import org.veridger.application.write.TestIngestService;
import org.veridger.application.write.TestManifestService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.attestation.ProductVersion;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.ci.CiOidcExchangeController;
import org.veridger.mcp.ci.CiTestsController;
import org.veridger.mcp.upload.AttachmentChunkController;
import org.veridger.mcp.upload.AttachmentDownloadController;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.mcp.upload.AttachmentUploadTickets;
import org.veridger.mcp.upload.TestIngestChunkController;
import org.veridger.mcp.upload.TestIngestTickets;
import org.veridger.mcp.upload.TransferHeaders;
import tools.jackson.databind.json.JsonMapper;

/**
 * One business failure has one HTTP status on every HTTP endpoint of the server: the CI API, the chunks of an attachment, the
 * chunks of a file of test results and the download of an original answer the same failure with the same status, the code
 * token as the only content of the body and no caching. The controllers run behind the advice of the server, as Spring MVC
 * dispatches to them.
 */
@VeridgerKind("UNIT")
@SpringJUnitConfig({AttachmentUploadTickets.class, AttachmentDownloadTickets.class, TestIngestTickets.class,
        AttachmentChunkController.class, AttachmentDownloadController.class, TestIngestChunkController.class,
        CiTestsController.class, CiOidcExchangeController.class, LedgerFailureStatusTest.Surroundings.class})
@TestPropertySource(properties = "ledger.attachments.directory=unused")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class LedgerFailureStatusTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VERSION = ProductVersion.current().text();
    private static final String AUTHOR = "claude:example";
    private static final String ATTACHMENT = "fe516cc0-f343-456e-98bf-dfef6fc499c4";
    private static final String UPLOAD = "11111111-2222-3333-4444-555555555555";
    private static final String INGEST = "22222222-3333-4444-5555-666666666666";
    private static final String SHA = "a".repeat(64);
    private static final String BEARER = "vdc_ok";
    private static final CiCaller CALLER = new CiCaller(AuthorId.of("ci-oidc:tp_1"), "cx_1", "DEMO", null, true,
            "repo:acme/app", "refs/heads/main", "abc", true);

    /** A failure of each category (and the codes of a CI credential), with the one status every endpoint answers. */
    private record Expected(LedgerException failure, int status) {
    }

    private static final List<Expected> EXPECTED = List.of(
            new Expected(ValidationException.invalid("x", ValidationReason.REQUIRED), 400),
            new Expected(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of(AUTHOR, "any", "any")), 403),
            new Expected(new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()), 401),
            new Expected(new LookupException(LookupCode.NOT_FOUND, List.of("attachment", ATTACHMENT)), 404),
            new Expected(new ConflictException(ConflictCode.VERSION_CONFLICT, List.of("x")), 409),
            new Expected(new TransitionException(TransitionCode.TRANSITION_INVALID, List.of("a", "b")), 409),
            new Expected(new AdminException(AdminCode.UNAUTHORIZED, List.of()), 403),
            new Expected(new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()), 503));

    private final McpHttpExceptionAdvice advice = new McpHttpExceptionAdvice(
            new MessageSourceAccessor(new StaticMessageSource(), Locale.ENGLISH), UUID::randomUUID);

    /** What the classes under test are given that is no part of the server. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Surroundings {

        @Bean
        Clock clock() {
            return CLOCK;
        }

        @Bean
        JsonMapper jsonMapper() {
            return JSON;
        }

        @Bean(LedgerIdConfiguration.RANDOM)
        SecureRandom random() {
            return new SecureRandom();
        }
    }

    @MockitoBean
    private CiAuthService ciAuth;
    @MockitoBean
    private TestSyncService sync;
    @MockitoBean
    private CiOidcExchangeService exchange;
    @MockitoBean
    private TestIngestService ingest;
    @MockitoBean
    private TestManifestService manifest;
    @MockitoBean
    private AttachmentFlow attachments;
    @MockitoBean
    private TestIngestFlow testIngest;

    private final CiTestsController ciTests;
    private final CiOidcExchangeController ciExchange;
    private final AttachmentChunkController attachmentChunks;
    private final AttachmentDownloadController downloads;
    private final TestIngestChunkController testChunks;
    private final AttachmentUploadTickets uploadTickets;
    private final AttachmentDownloadTickets downloadTickets;
    private final TestIngestTickets ingestTickets;

    LedgerFailureStatusTest(CiTestsController ciTests, CiOidcExchangeController ciExchange,
            AttachmentChunkController attachmentChunks, AttachmentDownloadController downloads,
            TestIngestChunkController testChunks, AttachmentUploadTickets uploadTickets,
            AttachmentDownloadTickets downloadTickets, TestIngestTickets ingestTickets) {
        this.ciTests = ciTests;
        this.ciExchange = ciExchange;
        this.attachmentChunks = attachmentChunks;
        this.downloads = downloads;
        this.testChunks = testChunks;
        this.uploadTickets = uploadTickets;
        this.downloadTickets = downloadTickets;
        this.ingestTickets = ingestTickets;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6906")
    @Test
    @DisplayName("The CI API (tests results and OIDC exchange) answers each failure with the status of the one mapping")
    void theCiApiAnswersTheOneStatus() throws Exception {
        when(ciAuth.authenticateBearer(BEARER)).thenReturn(Optional.of(CALLER));
        MockMvc mvc = mvc(ciTests, ciExchange);

        for (Expected expected : EXPECTED) {
            doThrow(expected.failure()).when(sync).resultsAsCi(eq(CALLER), any());
            assertAnswer(mvc, post("/api/ci/tests/results").header(HttpHeaders.AUTHORIZATION, "Bearer " + BEARER)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"project_id\":\"DEMO\",\"milestone_id\":\"ms_1\",\"operation_key\":\"op-1\","
                            + "\"results\":[{\"case_id\":\"c1\",\"outcome\":\"PASS\"}]}"), expected);

            doThrow(expected.failure()).when(exchange).exchange("DEMO", "jwt", null);
            assertAnswer(mvc, post("/api/ci/oidc/exchange").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"project_id\":\"DEMO\",\"token\":\"jwt\"}"), expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6907")
    @Test
    @DisplayName("The chunks of an attachment answer each failure with the status of the one mapping")
    void theAttachmentChunksAnswerTheOneStatus() throws Exception {
        String ticket = uploadTickets.issue(AUTHOR, ATTACHMENT, UPLOAD, 4L, SHA, NOW.plusSeconds(60)).value();
        MockMvc mvc = mvc(attachmentChunks);

        for (Expected expected : EXPECTED) {
            doThrow(expected.failure()).when(attachments).ticketUploadStatus(any(), any(), anyString());
            assertAnswer(mvc, get("/attachments/upload-chunk").param("uploadId", UPLOAD)
                    .header(TransferHeaders.UPLOAD, ticket).header(TransferHeaders.CLIENT_VERSION, VERSION), expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6908")
    @Test
    @DisplayName("The chunks of a file of test results answer each failure with the status of the one mapping")
    void theTestIngestChunksAnswerTheOneStatus() throws Exception {
        String ticket = ingestTickets.issue(AUTHOR, INGEST, 10L, SHA, NOW.plusSeconds(60)).value();
        MockMvc mvc = mvc(testChunks);

        for (Expected expected : EXPECTED) {
            doThrow(expected.failure()).when(testIngest).progress(any(), anyString(), any());
            assertAnswer(mvc, get("/tests/ingest-chunk").param("ingestId", INGEST)
                    .header(TransferHeaders.UPLOAD, ticket).header(TransferHeaders.CLIENT_VERSION, VERSION), expected);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6909")
    @Test
    @DisplayName("The download of an original answers each failure with the status of the one mapping, before any byte")
    void theDownloadAnswersTheOneStatus() throws Exception {
        String ticket = downloadTickets.issue(AUTHOR, ATTACHMENT, 0).value();
        MockMvc mvc = mvc(downloads);

        for (Expected expected : EXPECTED) {
            doThrow(expected.failure()).when(attachments).authorizeDownload(any(), anyString(), anyInt());
            MockHttpServletResponse response = assertAnswer(mvc, get("/attachments/download")
                    .header(TransferHeaders.DOWNLOAD, ticket).header(TransferHeaders.CLIENT_VERSION, VERSION), expected);
            assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6910")
    @Test
    @DisplayName("The CI API refuses a request without its operation key (missing, blank or longer than 128 characters) with "
            + "400 VALIDATION_FAILED and writes nothing; the key it is given reaches the write unchanged")
    void theCiApiRequiresTheOperationKey() throws Exception {
        when(ciAuth.authenticateBearer(BEARER)).thenReturn(Optional.of(CALLER));
        MockMvc mvc = mvc(ciTests);
        Expected refused = new Expected(ValidationException.invalid("operation_key", ValidationReason.REQUIRED), 400);

        for (String key : new @Nullable String[] {null, "", "   ", "k".repeat(129)}) {
            String field = key == null ? "" : "\"operation_key\":\"" + key + "\",";
            assertAnswer(mvc, ci("/api/ci/tests/ingest", "{" + field + "\"project_id\":\"DEMO\",\"milestone_id\":\"ms_1\","
                    + "\"kind\":\"results\",\"format\":\"TEST_NDJSON\",\"size\":10,\"sha256\":\"" + SHA + "\"}"), refused);
            assertAnswer(mvc, ci("/api/ci/tests/results", "{" + field + "\"project_id\":\"DEMO\",\"milestone_id\":\"ms_1\","
                    + "\"results\":[{\"case_id\":\"c1\",\"outcome\":\"PASS\"}]}"), refused);
            assertAnswer(mvc, ci("/api/ci/tests/sync", "{" + field + "\"project_id\":\"DEMO\",\"milestone_id\":\"ms_1\","
                    + "\"suite\":\"s\",\"tests\":[{\"name\":\"k1\",\"case_kind\":\"UNIT\"}]}"), refused);
            assertAnswer(mvc, ci("/api/ci/tests/results", "{" + field + "\"project_id\":\"DEMO\",\"milestone_id\":\"ms_1\","
                    + "\"ingest_id\":\"" + INGEST + "\"}"), refused);
        }
        verifyNoInteractions(sync, ingest, manifest);

        ArgumentCaptor<TestResultsCommand> sent = ArgumentCaptor.forClass(TestResultsCommand.class);
        doThrow(new ConflictException(ConflictCode.OPERATION_CONFLICT, List.of())).when(sync)
                .resultsAsCi(eq(CALLER), sent.capture());
        String key = "k".repeat(128);
        for (int call = 0; call < 2; call++) {
            mvc.perform(ci("/api/ci/tests/results", "{\"operation_key\":\"" + key + "\",\"project_id\":\"DEMO\","
                    + "\"milestone_id\":\"ms_1\",\"results\":[{\"case_id\":\"c1\",\"outcome\":\"PASS\"}]}"));
        }
        assertThat(sent.getAllValues()).extracting(TestResultsCommand::operationKey)
                .containsExactly(key, key);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6911")
    @Test
    @DisplayName("The one mapping: 401 for a rejected or revoked CI credential, 429 for a rate-limited OIDC exchange, else by category")
    void theMappingIsTheTable() {
        for (Expected expected : EXPECTED) {
            assertThat(McpHttpExceptionAdvice.status(expected.failure()).value()).as(expected.failure().code().token())
                    .isEqualTo(expected.status());
        }
        assertThat(McpHttpExceptionAdvice.status(new TrustException(TrustCode.CI_OIDC_REJECTED, List.of())).value())
                .isEqualTo(401);
        assertThat(McpHttpExceptionAdvice.status(new TrustException(TrustCode.CI_OIDC_RATE_LIMITED, List.of())).value())
                .isEqualTo(429);
    }

    private static RequestBuilder ci(String path, String body) {
        return post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + BEARER).contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private MockMvc mvc(Object... controllers) {
        return MockMvcBuilders.standaloneSetup(controllers).setControllerAdvice(advice).build();
    }

    private static MockHttpServletResponse assertAnswer(MockMvc mvc, RequestBuilder request, Expected expected)
            throws Exception {
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String code = expected.failure().code().token();
        assertThat(response.getStatus()).as(code).isEqualTo(expected.status());
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).as(code).isEqualTo("no-store");
        assertThat(JSON.readTree(response.getContentAsString()).properties()).as(code)
                .singleElement().satisfies(field -> {
                    assertThat(field.getKey()).isEqualTo("code");
                    assertThat(field.getValue().asString()).isEqualTo(code);
                });
        return response;
    }
}
