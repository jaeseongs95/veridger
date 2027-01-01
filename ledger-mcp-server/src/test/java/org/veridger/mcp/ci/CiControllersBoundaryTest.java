// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.failedWith;
import static org.veridger.testing.Refusals.refusal;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.AttachmentTransferProperties;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiOidcExchangeService;
import org.veridger.application.ci.CiOidcExchangeService.ExchangeResult;
import org.veridger.application.ci.CiPruneService;
import org.veridger.application.ci.CiPruneService.PruneCounts;
import org.veridger.application.write.TestIngestService;
import org.veridger.application.write.TestManifestService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestResultsResult.Upload;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteStatus;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.ci.CiOidcExchangeController.ExchangeRequest;
import org.veridger.mcp.ci.CiOidcExchangeController.ExchangeResponse;
import org.veridger.mcp.ci.CiTestsController.IngestRequest;
import org.veridger.mcp.ci.CiTestsController.IngestResponse;
import org.veridger.mcp.ci.CiTestsController.PartItem;
import org.veridger.mcp.ci.CiTestsController.ResultItem;
import org.veridger.mcp.ci.CiTestsController.ResultsRequest;
import org.veridger.mcp.ci.CiTestsController.ResultsResponse;
import org.veridger.mcp.ci.CiTestsController.SyncRequest;
import org.veridger.mcp.ci.CiTestsController.SyncResponse;
import org.veridger.mcp.ci.CiTestsController.TestItem;
import org.veridger.mcp.security.McpHttpExceptionAdvice;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.upload.TestIngestTickets;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security and HTTP error-mapping boundary tests for {@link CiTestsController}, {@link CiOidcExchangeController},
 * and {@link CiPruneSchedule}.
 */
@VeridgerKind("UNIT")
class CiControllersBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final CiCaller CALLER = new CiCaller(AuthorId.of("ci-oidc:tp_1"), "cx_1", "DEMO", null, true,
            "repo:acme/app", "refs/heads/main", "abc", true);
    private static final String LOGIN = "ci-oidc";

    private final List<AnnotationConfigApplicationContext> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(AnnotationConfigApplicationContext::close);
    }

    /**
     * The CI API as a container puts it together: a part that is not given is missing, as in a server with that part off.
     *
     * @param tickets whether the server issues upload tickets
     */
    private CiTestsController ciTests(CiAuthService ciAuth, TestSyncService syncService,
            @Nullable TestIngestService ingestService, @Nullable TestManifestService manifestService, boolean tickets,
            @Nullable AttachmentTransferProperties transfer) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        opened.add(context);
        // a registration reads the condition of its class at once: the attachments are on before the first one
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", Map.of("ledger.attachments.directory", "unused")));
        context.registerBean(CiAuthService.class, () -> ciAuth);
        context.registerBean(TestSyncService.class, () -> syncService);
        context.registerBean(Clock.class, () -> FIXED_CLOCK);
        if (ingestService != null) {
            context.registerBean(TestIngestService.class, () -> ingestService);
        }
        if (manifestService != null) {
            context.registerBean(TestManifestService.class, () -> manifestService);
        }
        if (tickets) {
            context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
            context.registerBean(LedgerIdConfiguration.RANDOM, SecureRandom.class, () -> new SecureRandom());
            context.register(TestIngestTickets.class);
        }
        if (transfer != null) {
            context.registerBean(AttachmentTransferProperties.class, () -> transfer);
        }
        context.register(CiTestsController.class);
        context.refresh();
        return context.getBean(CiTestsController.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6660")
    @Test
    @DisplayName("CiOidcExchangeController extracts Bearer/body JWTs, sets no-store headers, and lets a refusal through to the advice of "
            + "the server")
    void oidcExchangeControllerBoundaries() {
        CiOidcExchangeService exchangeService = mock(CiOidcExchangeService.class);
        CiOidcExchangeController controller = new CiOidcExchangeController(exchangeService);

        // extractBearer edge cases
        assertThat(CiOidcExchangeController.extractBearer(null)).isNull();
        assertThat(CiOidcExchangeController.extractBearer("Basic abc")).isNull();
        assertThat(CiOidcExchangeController.extractBearer("Bearer")).isNull();
        assertThat(CiOidcExchangeController.extractBearer("Bearer ")).isNull();
        assertThat(CiOidcExchangeController.extractBearer("bearer    ")).isNull();
        assertThat(CiOidcExchangeController.extractBearer("bearer   jwt-val  ")).isEqualTo("jwt-val");

        // Header Bearer takes precedence; body token used when Authorization absent; null request handled safely
        ExchangeResult result = new ExchangeResult("vdc_tok", NOW.plusSeconds(900), 900, "DEMO", "tp_1",
                List.of("test_upload", "test_sync"));
        when(exchangeService.exchange("DEMO", "hdr-jwt", 600)).thenReturn(result);
        ResponseEntity<ExchangeResponse> fromHeader = controller.exchange("Bearer hdr-jwt",
                new ExchangeRequest("DEMO", "body-jwt", 600));
        assertThat(fromHeader.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fromHeader.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(fromHeader.getHeaders().getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
        ExchangeResponse fromHeaderBody = Objects.requireNonNull(fromHeader.getBody());
        assertThat(fromHeaderBody.accessToken()).isEqualTo("vdc_tok");
        assertThat(fromHeaderBody.tokenType()).isEqualTo("Bearer");

        when(exchangeService.exchange("DEMO", "body-jwt", null)).thenReturn(result);
        assertThat(controller.exchange(null, new ExchangeRequest("DEMO", "body-jwt", null)).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        when(exchangeService.exchange(null, null, null))
                .thenThrow(new TrustException(TrustCode.CI_OIDC_REJECTED, List.of()));
        assertThatThrownBy(() -> controller.exchange(null, null)).satisfies(failedWith(TrustCode.CI_OIDC_REJECTED));

        // The refusal itself is answered by the one advice of the server (LedgerFailureStatusTest)
        when(exchangeService.exchange("DEMO", "rate-jwt", null))
                .thenThrow(new TrustException(TrustCode.CI_OIDC_RATE_LIMITED, List.of()));
        assertThatThrownBy(() -> controller.exchange("Bearer rate-jwt", new ExchangeRequest("DEMO", null, null)))
                .isInstanceOfSatisfying(TrustException.class,
                        e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6661")
    @Test
    @DisplayName("CiTestsController handles ingest (manifest & results), inline/file results, inline/file sync, null payloads, disabled "
            + "ingest, and ticket boundaries")
    void ciTestsControllerBoundaries() {
        CiAuthService ciAuth = mock(CiAuthService.class);
        TestSyncService syncService = mock(TestSyncService.class);
        TestIngestService ingestService = mock(TestIngestService.class);
        TestManifestService manifestService = mock(TestManifestService.class);
        AttachmentTransferProperties transferProps = new AttachmentTransferProperties("https://mcp.example", false);

        when(ciAuth.authenticateBearer("vdc_ok")).thenReturn(Optional.of(CALLER));
        when(ciAuth.authenticateBearer(null)).thenReturn(Optional.empty());

        CiTestsController full = ciTests(ciAuth, syncService, ingestService, manifestService, true, transferProps);
        CiTestsController noIngest = ciTests(ciAuth, syncService, null, null, false, null);

        // Unauthenticated rejected
        assertThatThrownBy(() -> full.ingest(null, null))
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code()).isEqualTo(TrustCode.CI_CREDENTIAL_INVALID);

        // Null request bodies rejected with ValidationException
        assertThatThrownBy(() -> full.ingest("Bearer vdc_ok", null)).satisfies(refusal("ingest", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> full.results("Bearer vdc_ok", null)).satisfies(refusal("results", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> full.sync("Bearer vdc_ok", null)).satisfies(refusal("sync", ValidationReason.REQUIRED));

        // Ingest manifest (blank project/reason default cleanly) with STAGED open ticket + transferUrl
        Upload openUpload = new Upload("ing_1", 1024L, "a".repeat(64), "TEST_NDJSON", 0L, TestIngestState.STAGED.name(),
                NOW.plusSeconds(300));
        TestSyncResult manifestStaged = stagedSync(List.of("ms_1"), openUpload);
        when(syncService.syncAsCi(eq(CALLER), any())).thenReturn(manifestStaged);

        ResponseEntity<IngestResponse> manifestResp = full.ingest("Bearer vdc_ok",
                new IngestRequest("   ", "ms_1", null, null, null, "manifest", null, null, "TEST_NDJSON", 1024L,
                        "a".repeat(64), "op-0", "  "));
        assertThat(manifestResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        IngestResponse manifestBody = Objects.requireNonNull(manifestResp.getBody());
        assertThat(manifestBody.uploadTicket()).isNotBlank();
        assertThat(manifestBody.transferUrl()).isEqualTo("https://mcp.example");
        assertThat(manifestBody.chunkBytes()).isEqualTo(AttachmentProperties.CHUNK_BYTES);

        // Ingest results with transferProps=null (open ticket, null transferUrl), plus closed/expired/no-issuer variants
        CiTestsController openNoTransfer = ciTests(ciAuth, syncService, ingestService, manifestService, true, null);
        TestResultsResult resStaged = new TestResultsResult(WriteStatus.COMMITTED, "DEMO", "ms_1", "run_1", "rk",
                false, 1, 0, 0, 0, 0, 1, 1, 0, 1L, CALLER.authorId().value(), LOGIN, "STAGED", openUpload);
        when(syncService.resultsAsCi(eq(CALLER), any())).thenReturn(resStaged);
        assertThat(Objects.requireNonNull(openNoTransfer.ingest("Bearer vdc_ok",
                new IngestRequest("DEMO", "ms_1", null, null, null, "results", "rk", "linux", "TEST_NDJSON", 1024L,
                        "a".repeat(64), "op-1", "custom reason")).getBody()).transferUrl()).isNull();

        // Already parsed / expired / null-stagedUntil / missing ticket issuer -> ticket fields null
        for (Upload closedUpload : List.of(
                new Upload("ing_2", 10L, "a".repeat(64), "TEST_NDJSON", 10L, TestIngestState.PARSED.name(), NOW.plusSeconds(60)),
                new Upload("ing_3", 10L, "a".repeat(64), "TEST_NDJSON", 0L, TestIngestState.STAGED.name(), null),
                new Upload("ing_4", 10L, "a".repeat(64), "TEST_NDJSON", 0L, TestIngestState.STAGED.name(), NOW.minusSeconds(1)))) {
            when(syncService.resultsAsCi(eq(CALLER), any())).thenReturn(new TestResultsResult(WriteStatus.COMMITTED,
                    "DEMO", "ms_1", "run_1", "rk", false, 1, 0, 0, 0, 0, 1, 1, 0, 1L,
                    CALLER.authorId().value(), LOGIN, "STAGED", closedUpload));
            assertThat(Objects.requireNonNull(full.ingest("Bearer vdc_ok",
                    new IngestRequest(null, "ms_1", null, null, null, null, "rk", null, "TEST_NDJSON", 10L,
                            "a".repeat(64), "op-closed", null)).getBody()).uploadTicket()).isNull();
        }
        assertThat(Objects.requireNonNull(noIngest.ingest("Bearer vdc_ok",
                new IngestRequest("DEMO", "ms_1", null, null, null, null, "rk", null, "TEST_NDJSON", 10L,
                        "a".repeat(64), "op-no-ingest", null)).getBody()).uploadTicket()).isNull();

        // results: inline items without ingestId -> syncService.resultsAsCi; with ingestId when ingestService disabled -> TEST_INGEST_OFF
        ResultsRequest inlineResults = new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", "  ",
                List.of(new ResultItem("c1", "PASS", false, 1, 12L, "ok",
                        List.of(new PartItem("linux", "[1] a", "PASS", true, 7L, "slow")))), "op-2", "r");
        ResponseEntity<ResultsResponse> inlineRes = full.results("Bearer vdc_ok", inlineResults);
        assertThat(inlineRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(Objects.requireNonNull(inlineRes.getBody()).pass()).isEqualTo(1);
        org.mockito.ArgumentCaptor<TestResultsCommand> resultsCaptor = org.mockito.ArgumentCaptor
                .forClass(TestResultsCommand.class);
        verify(syncService, org.mockito.Mockito.atLeastOnce()).resultsAsCi(eq(CALLER), resultsCaptor.capture());
        assertThat(resultsCaptor.getValue().results()).containsExactly(new TestResultsCommand.ResultInput("c1", "PASS",
                false, 1, 12L, "ok", List.of(new TestResultsCommand.PartInput("linux", "[1] a", "PASS", true, 7L, "slow"))));

        ResultsRequest stagedResults = new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", "ing_1", null, "op-3", "r");
        when(ingestService.publishAsCi(eq(CALLER), any())).thenReturn(resStaged);
        assertThat(full.results("Bearer vdc_ok", stagedResults).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThatThrownBy(() -> noIngest.results("Bearer vdc_ok", stagedResults))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_OFF));

        // sync: inline tests without ingestId -> syncService.syncAsCi with full field & milestone capture
        org.mockito.ArgumentCaptor<org.veridger.application.write.TestSyncCommand> syncCaptor = org.mockito.ArgumentCaptor
                .forClass(org.veridger.application.write.TestSyncCommand.class);
        TestSyncResult detailedSyncResult = new TestSyncResult(WriteStatus.COMMITTED, "DEMO", "backend",
                List.of("ms_1", "ms_2"), 1, 2, 3, List.of(new TestSyncResult.UnnumberedTest("k2", "INT")), 4,
                List.of(new TestSyncResult.CaseWithoutTest("DEMO-TC-SEC-0002", "k0")), 5, 6, 10L,
                CALLER.authorId().value(), LOGIN, null, null);
        when(syncService.syncAsCi(eq(CALLER), syncCaptor.capture())).thenReturn(detailedSyncResult);
        SyncRequest inlineSync = new SyncRequest("DEMO", "ms_1", "v1.0", List.of("ms_2"), List.of("v2.0"), "backend",
                List.of(new TestItem("k1", "SEC", List.of("DEMO-TC-SEC-0001"), "junit", "T.java", true)), "  ",
                "refs/heads/main", "op-4", "r");
        ResponseEntity<SyncResponse> inlineSyncResp = full.sync("Bearer vdc_ok", inlineSync);
        assertThat(inlineSyncResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        SyncResponse sb = Objects.requireNonNull(inlineSyncResp.getBody());
        assertThat(sb.projectId()).isEqualTo("DEMO");
        assertThat(sb.suite()).isEqualTo("backend");
        assertThat(sb.milestoneIds()).containsExactly("ms_1", "ms_2");
        assertThat(sb.tests()).isEqualTo(1);
        assertThat(sb.linkedCases()).isEqualTo(2);
        assertThat(sb.unnumbered()).isEqualTo(3);
        assertThat(sb.unnumberedTests()).containsExactly(new WriteOutputs.UnnumberedTest("k2", "INT"));
        assertThat(sb.unlinkedCases()).isEqualTo(4);
        assertThat(sb.casesWithoutTest()).containsExactly(new WriteOutputs.CaseWithoutTest("DEMO-TC-SEC-0002", "k0"));
        assertThat(sb.milestoneLinked()).isEqualTo(5);
        assertThat(sb.milestoneDisabled()).isEqualTo(6);
        org.veridger.application.write.TestSyncCommand captured = syncCaptor.getValue();
        assertThat(captured.milestoneId()).isEqualTo("ms_1");
        assertThat(captured.milestone()).isEqualTo("v1.0");
        assertThat(captured.milestoneIds()).containsExactly("ms_2");
        assertThat(captured.milestones()).containsExactly("v2.0");
        assertThat(captured.sourceRef()).isEqualTo("refs/heads/main");
        assertThat(captured.suite()).isEqualTo("backend");
        assertThat(captured.tests()).containsExactly(new org.veridger.application.write.TestSyncCommand.TestInput("k1", "SEC",
                List.of("DEMO-TC-SEC-0001"), "junit", "T.java", true));

        SyncRequest stagedSync = new SyncRequest("DEMO", "ms_1", null, null, null, null, null, "ing_1", "refs/heads/main",
                "op-5", "r");
        when(manifestService.syncAsCi(eq(CALLER), any())).thenReturn(manifestStaged);
        assertThat(full.sync("Bearer vdc_ok", stagedSync).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThatThrownBy(() -> noIngest.sync("Bearer vdc_ok", stagedSync))
                .satisfies(refusal("ingest_id", ValidationReason.TEST_INGEST_OFF));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6662")
    @Test
    @DisplayName("CiTestsController rejects null elements in results, their parts and tests, and unknown ingest kind with 400 "
            + "VALIDATION_FAILED, and routes valid ingest kinds")
    void ciTestsControllerRejectsNullElementsAndUnknownIngestKind() {
        CiAuthService ciAuth = mock(CiAuthService.class);
        TestSyncService syncService = mock(TestSyncService.class);
        TestIngestService ingestService = mock(TestIngestService.class);
        TestManifestService manifestService = mock(TestManifestService.class);
        when(ciAuth.authenticateBearer("vdc_ok")).thenReturn(Optional.of(CALLER));

        CiTestsController controller = ciTests(ciAuth, syncService, ingestService, manifestService, false, null);

        ResultItem validResult = new ResultItem("c1", "PASS", false, 1, 12L, "ok", null);
        TestItem validTest = new TestItem("k1", "UNIT", List.of(), "junit", "T.java", false);

        // Null elements in results -> ValidationException (results[0] / results[1]), HTTP 400 VALIDATION_FAILED
        assertValidation400("results[0]", ValidationReason.REQUIRED,
                () -> controller.results("Bearer vdc_ok", new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", null,
                        Collections.singletonList(null), "op-1", "r")));
        assertValidation400("results[1]", ValidationReason.REQUIRED,
                () -> controller.results("Bearer vdc_ok", new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", null,
                        Arrays.asList(validResult, null), "op-2", "r")));
        assertValidation400("results[0].parts[0]", ValidationReason.REQUIRED,
                () -> controller.results("Bearer vdc_ok", new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", null,
                        List.of(new ResultItem("c1", "PASS", false, 1, 12L, "ok", Collections.singletonList(null))),
                        "op-2", "r")));

        // Null elements in tests -> ValidationException (tests[0] / tests[1]), HTTP 400 VALIDATION_FAILED
        assertValidation400("tests[0]", ValidationReason.REQUIRED,
                () -> controller.sync("Bearer vdc_ok", new SyncRequest("DEMO", "ms_1", null, null, null, "backend",
                        Collections.singletonList(null), null, null, "op-3", "r")));
        assertValidation400("tests[1]", ValidationReason.REQUIRED,
                () -> controller.sync("Bearer vdc_ok", new SyncRequest("DEMO", "ms_1", null, null, null, "backend",
                        Arrays.asList(validTest, null), null, null, "op-4", "r")));

        // Unknown ingest kinds (including typo) -> ValidationException (kind, UNKNOWN_VALUE), HTTP 400 VALIDATION_FAILED
        for (String badKind : List.of("bogus_kind", "manfiest")) {
            assertValidation400("kind", ValidationReason.UNKNOWN_VALUE,
                    () -> controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", null, null, null,
                            badKind, "rk", "linux", "TEST_NDJSON", 10L, "a".repeat(64), "op-bad", "r")));
        }

        // A control character is refused for what it is, never taken for a value that was left out
        assertValidation400("ingest_id", ValidationReason.CONTAINS_CONTROL_CHAR,
                () -> controller.results("Bearer vdc_ok", new ResultsRequest("DEMO", "ms_1", null, "rk", "linux", "\t",
                        null, "op-tab", "r")));
        assertValidation400("ingest_id", ValidationReason.CONTAINS_CONTROL_CHAR,
                () -> controller.sync("Bearer vdc_ok", new SyncRequest("DEMO", "ms_1", null, null, null, null, null, "\t",
                        null, "op-tab", "r")));
        assertValidation400("project_id", ValidationReason.CONTAINS_CONTROL_CHAR,
                () -> controller.results("Bearer vdc_ok", new ResultsRequest("\t", "ms_1", null, "rk", "linux", null,
                        List.of(validResult), "op-tab", "r")));

        verifyNoInteractions(syncService, ingestService, manifestService);

        // Valid ingest kinds: results / RESULTS / null / blank -> resultsAsCi; manifest / MANIFEST -> syncAsCi
        Upload upload = new Upload("ing_1", 10L, "a".repeat(64), "TEST_NDJSON", 0L, TestIngestState.STAGED.name(),
                NOW.plusSeconds(60));
        when(syncService.resultsAsCi(eq(CALLER), any())).thenReturn(new TestResultsResult(WriteStatus.COMMITTED,
                "DEMO", "ms_1", "run_1", "rk", false, 0, 0, 0, 0, 0, 0, 0, 0, 1L,
                CALLER.authorId().value(), LOGIN, "OPEN", upload));
        when(syncService.syncAsCi(eq(CALLER), any())).thenReturn(stagedSync(List.of("ms_1"), upload));

        for (String resultsKind : Arrays.asList("results", "RESULTS", null, "   ")) {
            assertThat(controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", null, null, null,
                    resultsKind, "rk", "linux", "TEST_NDJSON", 10L, "a".repeat(64), "op-r", "r")).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        for (String manifestKind : List.of("manifest", "MANIFEST")) {
            assertThat(controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", null, null, null,
                    manifestKind, null, null, "MANIFEST_NDJSON", 10L, "a".repeat(64), "op-m", "r")).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        verify(syncService, times(4)).resultsAsCi(eq(CALLER), any());
        verify(syncService, times(2)).syncAsCi(eq(CALLER), any());
    }

    /** The answer to a manifest file that is staged for these milestones. */
    private static TestSyncResult stagedSync(List<String> milestoneIds, Upload upload) {
        return new TestSyncResult(WriteStatus.COMMITTED, "DEMO", null, milestoneIds, 0, 0, 0, List.of(), 0, List.of(), 0, 0,
                null, CALLER.authorId().value(), LOGIN, upload, null);
    }

    private static void assertValidation400(String expectedPath,
            ValidationReason expectedReason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ValidationException.class, ex -> {
            assertThat(ex.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
            assertThat(ex.issues()).hasSize(1);
            assertThat(ex.issues().getFirst().path()).isEqualTo(expectedPath);
            assertThat(ex.issues().getFirst().reason()).isEqualTo(expectedReason);
            assertThat(McpHttpExceptionAdvice.status(ex)).isEqualTo(HttpStatus.BAD_REQUEST);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6888")
    @Test
    @DisplayName("CiTestsController stages a manifest for the union of milestone_id, milestone, milestone_ids and milestones "
            + "and answers every staged milestone; a results file refuses the keys of a manifest")
    void manifestIngestTakesEveryMilestoneKeyAndResultsRefuseThem() {
        CiAuthService ciAuth = mock(CiAuthService.class);
        TestSyncService syncService = mock(TestSyncService.class);
        when(ciAuth.authenticateBearer("vdc_ok")).thenReturn(Optional.of(CALLER));
        CiTestsController controller = ciTests(ciAuth, syncService, mock(TestIngestService.class),
                mock(TestManifestService.class), false, null);
        Upload upload = new Upload("ing_9", 10L, "a".repeat(64), "MANIFEST_NDJSON", 0L, TestIngestState.STAGED.name(),
                NOW.plusSeconds(60));
        org.mockito.ArgumentCaptor<org.veridger.application.write.TestSyncCommand> staged = org.mockito.ArgumentCaptor
                .forClass(org.veridger.application.write.TestSyncCommand.class);
        when(syncService.syncAsCi(eq(CALLER), staged.capture()))
                .thenReturn(stagedSync(List.of("ms_1", "ms_2", "ms_3", "ms_4"), upload));

        IngestResponse answer = Objects.requireNonNull(controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", "v1",
                List.of("ms_3"), List.of("v4"), "manifest", null, null, "MANIFEST_NDJSON", 10L,
                "a".repeat(64), "op-many", "r")).getBody());

        org.veridger.application.write.TestSyncCommand command = staged.getValue();
        assertThat(command.milestoneId()).isEqualTo("ms_1");
        assertThat(command.milestone()).isEqualTo("v1");
        assertThat(command.milestoneIds()).containsExactly("ms_3");
        assertThat(command.milestones()).containsExactly("v4");
        assertThat(Objects.requireNonNull(command.upload()).size()).isEqualTo(10L);
        assertThat(answer.milestoneId()).isEqualTo("ms_1");
        assertThat(answer.milestoneIds()).containsExactly("ms_1", "ms_2", "ms_3", "ms_4");

        assertValidation400("milestone_ids", ValidationReason.EXISTS_ONLY_FOR,
                () -> controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", null, List.of("ms_3"), null,
                        "results", "rk", null, "TEST_NDJSON", 10L, "a".repeat(64), "op-r1", "r")));
        assertValidation400("milestones", ValidationReason.EXISTS_ONLY_FOR,
                () -> controller.ingest("Bearer vdc_ok", new IngestRequest("DEMO", "ms_1", null, List.of(), List.of("v4"),
                        "results", "rk", null, "TEST_NDJSON", 10L, "a".repeat(64), "op-r2", "r")));
        verify(syncService, times(1)).syncAsCi(eq(CALLER), any());
        verify(syncService, times(0)).resultsAsCi(eq(CALLER), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6663")
    @Test
    @DisplayName("CiPruneSchedule deletes one batch of the default size each time it runs, whatever the batch before it found")
    void ciPruneScheduleBoundaries() {
        CiPruneService prune = mock(CiPruneService.class);
        CiPruneSchedule schedule = new CiPruneSchedule(prune);

        when(prune.pruneBatch(CiPruneService.DEFAULT_BATCH_SIZE))
                .thenReturn(new PruneCounts(0, 0), new PruneCounts(2, 0), new PruneCounts(0, 3));
        schedule.pruneExpired();
        schedule.pruneExpired();
        schedule.pruneExpired();
        verify(prune, org.mockito.Mockito.times(3)).pruneBatch(CiPruneService.DEFAULT_BATCH_SIZE);
    }
}
