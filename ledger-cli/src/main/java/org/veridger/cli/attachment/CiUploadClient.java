// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Uploads CI test results or test manifests over HTTP using either a project upload token ({@code VERIDGER_CI_TOKEN})
 * or a vendor-neutral OIDC JWT ({@code VERIDGER_OIDC_TOKEN} or {@code --oidc-token-file}) exchanged via
 * {@code POST /api/ci/oidc/exchange}. Enforces HTTPS (plain HTTP only on loopback), disables redirects, never accepts
 * tokens on the command line, and contains zero CI vendor branching.
 */
@Component
public class CiUploadClient {

    public static final String CI_TOKEN_ENV = "VERIDGER_CI_TOKEN";
    public static final String CI_TOKEN_PROP = "veridger.ci.token";
    public static final String OIDC_TOKEN_ENV = "VERIDGER_OIDC_TOKEN";
    public static final String OIDC_TOKEN_PROP = "veridger.oidc.token";

    private static final String OIDC_EXCHANGE_PATH = "/api/ci/oidc/exchange";
    private static final String TESTS_INGEST_PATH = "/api/ci/tests/ingest";
    private static final String TESTS_RESULTS_PATH = "/api/ci/tests/results";
    private static final String TESTS_SYNC_PATH = "/api/ci/tests/sync";

    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(120);
    private static final int MAX_ANSWER_BYTES = 131_072;
    private static final int MAX_OIDC_TOKEN_BYTES = 65_536;

    /** Parameters for one CI test upload or manifest sync execution. */
    public record Request(Path file, String format, String projectId, String milestone, String milestoneId,
            String runKey, String environment, boolean sync, boolean oidc, Path oidcTokenFile, String urlOption) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ExchangeAnswer(@JsonProperty("access_token") String accessToken) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IngestAnswer(
            @JsonProperty("ingest_id") String ingestId,
            @JsonProperty("state") String state,
            @JsonProperty("size") long size,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("upload_ticket") String uploadTicket,
            @JsonProperty("transfer_url") String transferUrl) {
    }

    private final TransferEndpoint endpoint;
    private final TestUploadClient chunkUploader;
    private final JsonMapper json;
    private final Environment environment;

    CiUploadClient(TransferEndpoint endpoint, TestUploadClient chunkUploader, JsonMapper json, Environment environment) {
        this.endpoint = endpoint;
        this.chunkUploader = chunkUploader;
        this.json = json;
        this.environment = environment;
    }

    /**
     * Validates the transport URL policy ({@code https://}, or plain {@code http://} for loopback hosts only, without
     * userinfo, query, or fragment) so invalid addresses are refused before reading local files or credentials.
     */
    public URI validateUrl(String urlOption) {
        return endpoint.resolve(urlOption);
    }

    /**
     * Stages {@code request.file()}, streams chunks if the server requires them, and publishes results (or syncs the
     * test manifest when {@code request.sync()} is {@code true}). Returns the server's final JSON response body.
     */
    public String upload(Request request) {
        // Validate URL transport policy (https or loopback http only, no userinfo/query/fragment) BEFORE reading any secret
        URI base = validateUrl(request.urlOption());
        PreparedFile.Measure local = PreparedFile.measure(request.file());
        String operationKey = UUID.randomUUID().toString();

        try (HttpClient client = TransferHttp.client()) {
            String bearer = resolveBearer(client, base, request);
            IngestAnswer staged = stageFile(client, base, bearer, request, local, operationKey);
            if ("STAGED".equals(staged.state()) && staged.uploadTicket() != null && !staged.uploadTicket().isBlank()) {
                TestUploadClient.Staging staging = new TestUploadClient.Staging(
                        staged.ingestId(), staged.size(), staged.sha256(), staged.uploadTicket(), staged.transferUrl());
                chunkUploader.send(request.file(), staging, request.urlOption());
            }
            return finalizeIngest(client, base, bearer, request, staged.ingestId(), operationKey);
        }
    }

    private String resolveBearer(HttpClient client, URI base, Request request) {
        if (!request.oidc()) {
            String token = firstNonBlank(environment.getProperty(CI_TOKEN_ENV), environment.getProperty(CI_TOKEN_PROP));
            if (token == null) {
                throw new FailureException(ErrorCode.CI_TOKEN_MISSING, CI_TOKEN_ENV);
            }
            return token;
        }
        String oidcJwt = request.oidcTokenFile() != null
                ? readTokenFile(request.oidcTokenFile())
                : firstNonBlank(environment.getProperty(OIDC_TOKEN_ENV), environment.getProperty(OIDC_TOKEN_PROP));
        if (oidcJwt == null) {
            throw new FailureException(ErrorCode.CI_TOKEN_MISSING, OIDC_TOKEN_ENV);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", request.projectId());
        String payload = json.writeValueAsString(body);
        HttpRequest httpReq = TransferHttp.request(TransferHttp.at(base, OIDC_EXCHANGE_PATH))
                .timeout(CALL_TIMEOUT)
                .header("Authorization", "Bearer " + oidcJwt)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        ExchangeAnswer answer = readJson(base, TransferHttp.send(client, httpReq, base).body(), ExchangeAnswer.class);
        if (answer.accessToken() == null || answer.accessToken().isBlank()) {
            throw TransferHttp.failed(base, "MissingAccessToken");
        }
        return answer.accessToken().strip();
    }

    private IngestAnswer stageFile(HttpClient client, URI base, String bearer, Request request,
            PreparedFile.Measure local, String operationKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", request.projectId());
        putIfPresent(body, "milestone_id", request.milestoneId());
        putIfPresent(body, "milestone", request.milestone());
        body.put("kind", request.sync() ? "manifest" : "results");
        putIfPresent(body, "run_key", request.runKey());
        putIfPresent(body, "environment", request.environment());
        body.put("format", request.format());
        body.put("size", local.size());
        body.put("sha256", local.sha256());
        body.put("operation_key", operationKey);
        HttpRequest httpReq = TransferHttp.request(TransferHttp.at(base, TESTS_INGEST_PATH))
                .timeout(CALL_TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        IngestAnswer staged = readJson(base, TransferHttp.send(client, httpReq, base).body(), IngestAnswer.class);
        if (staged.ingestId() == null || staged.ingestId().isBlank()) {
            throw TransferHttp.failed(base, "MissingIngestId");
        }
        return staged;
    }

    private String finalizeIngest(HttpClient client, URI base, String bearer, Request request, String ingestId,
            String operationKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", request.projectId());
        putIfPresent(body, "milestone_id", request.milestoneId());
        putIfPresent(body, "milestone", request.milestone());
        if (!request.sync()) {
            putIfPresent(body, "run_key", request.runKey());
            putIfPresent(body, "environment", request.environment());
        }
        body.put("ingest_id", ingestId);
        body.put("operation_key", operationKey + "-final");
        String path = request.sync() ? TESTS_SYNC_PATH : TESTS_RESULTS_PATH;
        HttpRequest httpReq = TransferHttp.request(TransferHttp.at(base, path))
                .timeout(CALL_TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        return readUtf8(base, TransferHttp.send(client, httpReq, base).body());
    }

    private String readTokenFile(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new UsageException(ErrorCode.UNEXPECTED_FILE_TYPE, normalized.toString());
        }
        try (InputStream in = Files.newInputStream(normalized, LinkOption.NOFOLLOW_LINKS)) {
            byte[] raw = in.readNBytes(MAX_OIDC_TOKEN_BYTES + 1);
            if (raw.length > MAX_OIDC_TOKEN_BYTES) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            String text = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(raw)).toString().strip();
            return text.isEmpty() ? null : text;
        } catch (IOException unreadable) {
            throw new FailureException(ErrorCode.IO_FAILED, unreadable, normalized.toString(),
                    unreadable.getClass().getSimpleName());
        }
    }

    private <T> T readJson(URI base, InputStream body, Class<T> type) {
        try (body) {
            byte[] bytes = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (bytes.length > MAX_ANSWER_BYTES) {
                throw TransferHttp.failed(base, "AnswerTooLarge");
            }
            T parsed = json.readValue(bytes, type);
            if (parsed == null) {
                throw TransferHttp.failed(base, "EmptyAnswer");
            }
            return parsed;
        } catch (IOException | JacksonException malformed) {
            throw TransferHttp.failed(base, malformed.getClass().getSimpleName());
        }
    }

    private static String readUtf8(URI base, InputStream body) {
        try (body) {
            byte[] bytes = body.readNBytes(MAX_ANSWER_BYTES + 1);
            if (bytes.length > MAX_ANSWER_BYTES) {
                throw TransferHttp.failed(base, "AnswerTooLarge");
            }
            return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString().strip();
        } catch (IOException unreadable) {
            throw TransferHttp.failed(base, unreadable.getClass().getSimpleName(), unreadable);
        }
    }

    private static void putIfPresent(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value.strip());
        }
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.strip();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.strip();
        }
        return null;
    }
}
