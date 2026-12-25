// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security and failure-path boundary tests for {@link CiUploadClient}: property fallback credential resolution,
 * OIDC token file type/size/blank validation, missing access_token/ingest_id answers, oversized/null/malformed/truncated
 * HTTP responses, and skipping chunk upload when the server marks an ingest already received or omits a ticket.
 */
@VeridgerKind("INT")
class CiUploadClientBoundaryTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String OPERATION_KEY = "ci-run-1";

    @TempDir
    Path tmp;

    private static CiUploadClient client(MockEnvironment env, TestUploadClient chunkUploader) {
        TransferEndpoint endpoint = new TransferEndpoint(mock(InstallDefaults.class));
        return new CiUploadClient(endpoint, chunkUploader, new TransferHttp(MAPPER), MAPPER, env);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9110")
    @Test
    @DisplayName("Resolves credentials from fallback properties and skips chunk transfer when state != STAGED or upload_ticket is blank")
    void fallbackPropertiesAndSkippedChunkTransfer() throws Exception {
        Path payload = Files.writeString(tmp.resolve("results.ndjson"),
                "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"junit\",\"suite\":\"junit\"}\n");
        TestUploadClient chunkUploader = mock(TestUploadClient.class);

        AtomicReference<String> ingestReply = new AtomicReference<>(
                "{\"ingest_id\":\"ing-1\",\"state\":\"RECEIVED\",\"size\":10,\"sha256\":\"abc\",\"upload_ticket\":\"t1\"}");
        try (TransferTestServer server = TransferTestServer.start(req -> {
            if ("/api/ci/tests/ingest".equals(req.path())) {
                return Reply.json(200, ingestReply.get());
            }
            if ("/api/ci/tests/results".equals(req.path())) {
                return Reply.json(200, "{\"state\":\"PUBLISHED\"}");
            }
            return Reply.json(404, "{}");
        })) {
            // Fallback property veridger.ci.token when VERIDGER_CI_TOKEN is blank
            MockEnvironment env = new MockEnvironment()
                    .withProperty(CiUploadClient.CI_TOKEN_ENV, "   ")
                    .withProperty(CiUploadClient.CI_TOKEN_PROP, " vdu_fallback0123456789 ");
            CiUploadClient uploader = client(env, chunkUploader);
            String res1 = uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", "   ", null,
                    null, "  ", false, false, null, server.url(), OPERATION_KEY));
            assertThat(res1).isEqualTo("{\"state\":\"PUBLISHED\"}");
            verify(chunkUploader, never()).send(any(), any(), any());

            // STAGED with null upload_ticket skips chunk upload
            ingestReply.set("{\"ingest_id\":\"ing-2\",\"state\":\"STAGED\",\"size\":10,\"sha256\":\"abc\"}");
            uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null, null, null,
                    false, false, null, server.url(), OPERATION_KEY));
            verify(chunkUploader, never()).send(any(), any(), any());

            // STAGED with blank upload_ticket skips chunk upload
            ingestReply.set("{\"ingest_id\":\"ing-3\",\"state\":\"STAGED\",\"size\":10,\"sha256\":\"abc\",\"upload_ticket\":\"  \"}");
            uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null, null, null,
                    false, false, null, server.url(), OPERATION_KEY));
            verify(chunkUploader, never()).send(any(), any(), any());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9111")
    @Test
    @DisplayName("Rejects missing/non-regular/oversized/blank OIDC token files and missing credentials")
    void rejectsInvalidOidcTokenFiles() throws Exception {
        Path payload = Files.writeString(tmp.resolve("results.ndjson"), "{}\n");
        TestUploadClient chunkUploader = mock(TestUploadClient.class);
        CiUploadClient uploader = client(new MockEnvironment().withProperty(CiUploadClient.OIDC_TOKEN_PROP, "  "),
                chunkUploader);

        // Directory instead of regular file -> UNEXPECTED_FILE_TYPE
        Path dir = Files.createDirectory(tmp.resolve("token-dir"));
        assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null,
                null, null, false, true, dir, "http://127.0.0.1:8765", OPERATION_KEY)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.UNEXPECTED_FILE_TYPE);

        // Oversized token file (> 65,536 bytes) -> INVALID_OPTION_VALUE
        Path huge = Files.writeString(tmp.resolve("huge.jwt"), "a".repeat(65_537));
        assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null,
                null, null, false, true, huge, "http://127.0.0.1:8765", OPERATION_KEY)))
                .isInstanceOf(UsageException.class)
                .extracting(e -> ((UsageException) e).code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        // Blank token file -> CI_TOKEN_MISSING
        Path blank = Files.writeString(tmp.resolve("blank.jwt"), "   \n  ");
        assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null,
                null, null, false, true, blank, "http://127.0.0.1:8765", OPERATION_KEY)))
                .isInstanceOf(FailureException.class)
                .extracting(e -> ((FailureException) e).code()).isEqualTo(ClientErrorCode.CI_TOKEN_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9694")
    @Test
    @DisplayName("an OIDC token file with a byte that is no UTF-8 is refused, and no changed token is sent")
    void refusesADamagedTokenFile() throws Exception {
        Path payload = Files.writeString(tmp.resolve("results.ndjson"), "{}\n");
        Path token = Files.write(tmp.resolve("damaged.jwt"), new byte[] {'a', '.', (byte) 0xFF, '.', 'c'});
        CiUploadClient uploader = client(new MockEnvironment(), mock(TestUploadClient.class));

        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, "{\"access_token\":\"vdc_ok\"}"))) {
            assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null,
                    null, null, false, true, token, server.url(), OPERATION_KEY)))
                    .isInstanceOfSatisfying(FailureException.class, refused -> {
                        assertThat(refused.code()).isEqualTo(ErrorCode.INVALID_ENCODING);
                        assertThat(refused.getCause()).isInstanceOf(CharacterCodingException.class);
                    });
            assertThat(server.requests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9695")
    @Test
    @DisplayName("an OIDC token file behind a link, or reached by a step back over one, is refused and never sent")
    void refusesATokenFileBehindALink() throws Exception {
        Path payload = Files.writeString(tmp.resolve("results.ndjson"), "{}\n");
        Path outside = Files.createDirectories(tmp.resolve("outside").resolve("deep"));
        Files.writeString(outside.resolve("token.jwt"), "jwt.behind.link");
        Files.writeString(tmp.resolve("token.jwt"), "jwt.beside.link");
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);
        CiUploadClient uploader = client(new MockEnvironment(), mock(TestUploadClient.class));

        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, "{\"access_token\":\"vdc_ok\"}"))) {
            for (Path token : List.of(link.resolve("token.jwt"), link.resolve("..").resolve("token.jwt"))) {
                assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null,
                        null, null, null, false, true, token, server.url(), OPERATION_KEY))).as("%s", token)
                        .isInstanceOfSatisfying(UsageException.class, refused -> {
                            assertThat(refused.code()).isEqualTo(ErrorCode.UNEXPECTED_FILE_TYPE);
                            assertThat(refused.getCause()).isInstanceOf(IOException.class);
                        });
            }
            assertThat(server.requests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9696")
    @Test
    @DisplayName("an operation key that the server would refuse is refused before anything is sent, and the longest one is kept")
    void refusesAnOperationKeyThatTheServerWouldRefuse() {
        for (String key : List.of("k".repeat(129), "run\u0007one", "run\u202eeno")) {
            assertThatThrownBy(() -> CiUploadClient.operationKey(key))
                    .isInstanceOfSatisfying(UsageException.class,
                            refused -> assertThat(refused.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        }
        assertThat(CiUploadClient.operationKey("k".repeat(128))).isEqualTo("k".repeat(128));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9112")
    @Test
    @DisplayName("Rejects malformed, empty, oversized, truncated, and incomplete server answers")
    void rejectsMalformedOversizedAndIncompleteServerAnswers() throws Exception {
        Path payload = Files.writeString(tmp.resolve("results.ndjson"), "{}\n");
        TestUploadClient chunkUploader = mock(TestUploadClient.class);
        MockEnvironment oidcEnv = new MockEnvironment().withProperty(CiUploadClient.OIDC_TOKEN_PROP, "jwt.part.sig");
        CiUploadClient uploader = client(oidcEnv, chunkUploader);

        AtomicReference<Reply> exchangeReply = new AtomicReference<>(Reply.json(200, "{\"access_token\":\"vdc_ok\"}"));
        AtomicReference<Reply> ingestReply = new AtomicReference<>(Reply.json(200, "{\"ingest_id\":\"ing-1\",\"state\":\"RECEIVED\"}"));
        AtomicReference<Reply> resultsReply = new AtomicReference<>(Reply.json(200, "{\"state\":\"PUBLISHED\"}"));

        Map<String, AtomicReference<Reply>> routes = Map.of(
                "/api/ci/oidc/exchange", exchangeReply,
                "/api/ci/tests/ingest", ingestReply,
                "/api/ci/tests/results", resultsReply);
        try (TransferTestServer server = TransferTestServer.start(req -> {
            AtomicReference<Reply> reply = routes.get(req.path());
            return reply == null ? Reply.json(404, "{}") : reply.get();
        })) {
            CiUploadClient.Request request = new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO", null, null, null,
                    null, false, true, null, server.url(), OPERATION_KEY);
            // Missing / blank access_token, an answer of JSON null and one over the limit: each failure names its reason
            Map<String, String> exchangeReasons = new LinkedHashMap<>();
            exchangeReasons.put("{}", "MissingAccessToken");
            exchangeReasons.put("{\"access_token\":\"   \"}", "MissingAccessToken");
            exchangeReasons.put("null", "EmptyAnswer");
            exchangeReasons.put("\"" + "x".repeat(TransferHttp.MAX_ANSWER_BYTES) + "\"", "AnswerTooLarge");
            for (Map.Entry<String, String> answer : exchangeReasons.entrySet()) {
                exchangeReply.set(Reply.json(200, answer.getKey()));
                assertThatThrownBy(() -> uploader.upload(request)).as(answer.getValue())
                        .isInstanceOfSatisfying(FailureException.class, f -> {
                            assertThat(f.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                            assertThat(f.arguments()).hasSize(2).last().isEqualTo(answer.getValue());
                            assertThat(f.getCause()).isNull();
                        });
            }
            // A body that is no JSON: the reason is the parser's failure, which is the cause
            exchangeReply.set(Reply.json(200, "{bad-json"));
            assertThatThrownBy(() -> uploader.upload(request))
                    .isInstanceOfSatisfying(FailureException.class, f -> {
                        assertThat(f.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(f.getCause()).isInstanceOf(JacksonException.class);
                        assertThat(f.arguments()).hasSize(2).last().isEqualTo(f.getCause().getClass().getSimpleName());
                    });

            // Valid exchange, bad ingest_id (null & blank)
            exchangeReply.set(Reply.json(200, "{\"access_token\":\"vdc_ok\"}"));
            for (String body : new String[] { "{}", "{\"ingest_id\":\"  \"}" }) {
                ingestReply.set(Reply.json(200, body));
                assertThatThrownBy(() -> uploader.upload(request)).as(body)
                        .isInstanceOfSatisfying(FailureException.class, f -> {
                            assertThat(f.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                            assertThat(f.arguments()).hasSize(2).last().isEqualTo("MissingIngestId");
                        });
            }

            // Valid ingest, a finalize response one byte over the one limit of every transfer path (the limit of the chunk
            // paths, no larger one for the CI API) & truncated finalize response (IOException)
            ingestReply.set(Reply.json(200, "{\"ingest_id\":\"ing-1\",\"state\":\"RECEIVED\"}"));
            resultsReply.set(Reply.json(200, "x".repeat(TransferHttp.MAX_ANSWER_BYTES + 1)));
            assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO",
                    null, null, null, null, false, true, null, server.url(), OPERATION_KEY)))
                    .isInstanceOfSatisfying(FailureException.class, f -> {
                        assertThat(f.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(f.arguments()).containsExactly(server.url(), "AnswerTooLarge");
                    });

            resultsReply.set(Reply.truncated("{\"state\":\"PUB".getBytes()));
            assertThatThrownBy(() -> uploader.upload(new CiUploadClient.Request(payload, "TEST_NDJSON", "DEMO",
                    null, null, null, null, false, true, null, server.url(), OPERATION_KEY)))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                        assertThat(failure.arguments()).containsExactly(server.url(),
                                failure.getCause().getClass().getSimpleName());
                    });
        }
    }
}
