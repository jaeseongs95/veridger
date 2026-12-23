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
import java.nio.channels.Channels;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.PlainFile;
import org.veridger.cli.UsageException;
import org.veridger.domain.value.OperationKey;
import tools.jackson.databind.json.JsonMapper;

/**
 * Uploads CI test results or test manifests over HTTP using either a project upload token ({@code VERIDGER_CI_TOKEN})
 * or a vendor-neutral OIDC JWT ({@code VERIDGER_OIDC_TOKEN} or {@code --oidc-token-file}) exchanged via
 * {@code POST /api/ci/oidc/exchange}. Enforces HTTPS (plain HTTP only on loopback), disables redirects, never accepts
 * tokens on the command line, and contains zero CI vendor branching. Every write carries an operation key derived from
 * the caller's {@code --operation-key}, so a run sent again replays instead of writing twice.
 *
 * <p>The answers are read by {@link TransferHttp}, as on the other transfer paths (one limit of an answer, one reading of a
 * refusal). What differs is only what the server differs in: the calls of the CI API are JSON with a bearer token instead of a
 * multipart chunk with a ticket, and each is sent once, because the CI API stages, publishes and syncs without appending a
 * chunk, the one step whose busy refusal is sent again ({@link TransferHttp#sendChunk}). The chunks of a staged file go through
 * {@link TestUploadClient}.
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

    private static final int MAX_OIDC_TOKEN_BYTES = 65_536;

    /**
     * Parameters for one CI test upload or manifest sync execution. {@code operationKey} is the caller's key of the logical
     * run ({@link #operationKey(String)}): the same key sent again (a retry after a failure) is answered by the server with
     * what it answered the first time.
     */
    public record Request(Path file, String format, String projectId, @Nullable String milestone,
            @Nullable String milestoneId, @Nullable String runKey, @Nullable String environment, boolean sync,
            boolean oidc, @Nullable Path oidcTokenFile, @Nullable String urlOption, String operationKey) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ExchangeAnswer(@JsonProperty("access_token") @Nullable String accessToken) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IngestAnswer(
            @JsonProperty("ingest_id") @Nullable String ingestId,
            @JsonProperty("state") String state,
            @JsonProperty("size") long size,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("upload_ticket") @Nullable String uploadTicket,
            @JsonProperty("transfer_url") String transferUrl) {
    }

    private record Staged(String ingestId, String state, long size, String sha256,
            @Nullable String uploadTicket, String transferUrl) {
    }

    private final TransferEndpoint endpoint;
    private final TestUploadClient chunkUploader;
    private final TransferHttp transfer;
    private final JsonMapper json;
    private final Environment environment;

    /** @param json writes the JSON bodies of the requests; the answers are read by {@code transfer} */
    CiUploadClient(TransferEndpoint endpoint, TestUploadClient chunkUploader, TransferHttp transfer, JsonMapper json,
            Environment environment) {
        this.endpoint = endpoint;
        this.chunkUploader = chunkUploader;
        this.transfer = transfer;
        this.json = json;
        this.environment = environment;
    }

    /**
     * The value of {@code --operation-key}: the key the caller chose for one logical run (for example the id of the CI job),
     * 1 to 128 characters without a control character, as every operation key. The tool never makes one up, so running the same
     * command again with the same key after a failure replays the steps the server has done instead of staging the file a second
     * time.
     *
     * @throws UsageException INVALID_OPTION_VALUE for a key of more than 128 characters or with a control character
     */
    public static String operationKey(String text) {
        return OperationKey.find(text).map(OperationKey::value)
                .orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE));
    }

    /**
     * Validates the transport URL policy ({@code https://}, or plain {@code http://} for loopback hosts only, without
     * userinfo, query, or fragment) so invalid addresses are refused before reading local files or credentials.
     */
    public URI validateUrl(@Nullable String urlOption) {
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
        // one key per step of the run, both derived from the caller's key, so a retry sends the same two keys again
        OperationKey run = new OperationKey(operationKey(request.operationKey()));
        String stageKey = run.derive(0).value();
        String publishKey = run.derive(1).value();

        try (HttpClient client = TransferHttp.client()) {
            String bearer = resolveBearer(client, base, request);
            Staged staged = stageFile(client, base, bearer, request, local, stageKey);
            if ("STAGED".equals(staged.state()) && staged.uploadTicket() != null && !staged.uploadTicket().isBlank()) {
                TestUploadClient.Staging staging = new TestUploadClient.Staging(
                        staged.ingestId(), staged.size(), staged.sha256(), staged.uploadTicket(), staged.transferUrl());
                chunkUploader.send(request.file(), staging, request.urlOption());
            }
            return finalizeIngest(client, base, bearer, request, staged.ingestId(), publishKey);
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
                .timeout(TransferHttp.CALL_TIMEOUT)
                .header("Authorization", "Bearer " + oidcJwt)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        ExchangeAnswer answer = transfer.answer(base, transfer.send(client, httpReq, base), ExchangeAnswer.class);
        if (answer.accessToken() == null || answer.accessToken().isBlank()) {
            throw TransferHttp.failed(base, "MissingAccessToken");
        }
        return answer.accessToken().strip();
    }

    private Staged stageFile(HttpClient client, URI base, String bearer, Request request,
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
                .timeout(TransferHttp.CALL_TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        IngestAnswer staged = transfer.answer(base, transfer.send(client, httpReq, base), IngestAnswer.class);
        String ingestId = staged.ingestId();
        if (ingestId == null || ingestId.isBlank()) {
            throw TransferHttp.failed(base, "MissingIngestId");
        }
        return new Staged(ingestId, staged.state(), staged.size(), staged.sha256(),
                staged.uploadTicket(), staged.transferUrl());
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
        body.put("operation_key", operationKey);
        String path = request.sync() ? TESTS_SYNC_PATH : TESTS_RESULTS_PATH;
        HttpRequest httpReq = TransferHttp.request(TransferHttp.at(base, path))
                .timeout(TransferHttp.CALL_TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        return transfer.text(base, transfer.send(client, httpReq, base));
    }

    private @Nullable String readTokenFile(Path file) {
        PlainFile checked;
        try {
            checked = PlainFile.inspect(file);
        } catch (IOException refused) {
            throw new UsageException(ErrorCode.UNEXPECTED_FILE_TYPE, refused, file.toString());
        }
        try (InputStream in = Channels.newInputStream(checked.open(file))) {
            byte[] raw = in.readNBytes(MAX_OIDC_TOKEN_BYTES + 1);
            if (raw.length > MAX_OIDC_TOKEN_BYTES) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            // a new decoder reports a byte that is no UTF-8 instead of replacing it
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().strip();
            return text.isEmpty() ? null : text;
        } catch (CharacterCodingException notUtf8) {
            throw new FailureException(ErrorCode.INVALID_ENCODING, notUtf8);
        } catch (IOException unreadable) {
            throw new FailureException(ErrorCode.IO_FAILED, unreadable, file.toString(),
                    unreadable.getClass().getSimpleName());
        }
    }

    private static void putIfPresent(Map<String, Object> map, String key, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value.strip());
        }
    }

    private static @Nullable String firstNonBlank(@Nullable String primary, @Nullable String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.strip();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.strip();
        }
        return null;
    }
}
