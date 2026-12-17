// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.TransferTestServer;
import org.veridger.cli.support.TransferTestServer.Reply;
import org.veridger.cli.support.TransferTestServer.Request;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies {@code ledger-cli tests-upload --ci} end-to-end against a local loopback fake CI server: project upload
 * token via {@code VERIDGER_CI_TOKEN}, vendor-neutral OIDC JWT exchange via {@code --oidc} ({@code VERIDGER_OIDC_TOKEN}
 * or {@code --oidc-token-file}), manifest sync ({@code --sync}), multi-file JUnit XML merging, refusal of CLI token
 * flags, refusal of non-loopback plain HTTP, and vendor neutrality of CLI source code.
 */
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class CliCiUploadTest {

    private static final String CI_TOKEN = "vdu_exampletokenvalue0123456789abcdef";
    private static final String OIDC_JWT = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ3b3JrZmxvdyJ9.sig";
    private static final String EXCHANGED_TOKEN = "vdc_shortlivedtoken0123456789abcdef";
    private static final String UPLOAD_TICKET = "ci-staged-ticket.signature";
    private static final String HEADER = "{\"format_version\":2,\"kind\":\"header\",\"tool\":\"runner\"}\n";

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @DisplayName("tests-upload --ci uses VERIDGER_CI_TOKEN to stage, stream chunks, and publish results over HTTP without leaking the token")
    void ciUploadWithProjectTokenMergesXmlAndPublishesResults(Cli cli) throws Exception {
        Path xmlOne = Files.writeString(tmp.resolve("TEST-one.xml"),
                "<testsuite name=\"acme.OneTest\"><testcase classname=\"acme.OneTest\" name=\"adds\"/></testsuite>");
        Path xmlTwo = Files.writeString(tmp.resolve("TEST-two.xml"),
                "<testsuite name=\"acme.TwoTest\"><testcase classname=\"acme.TwoTest\" name=\"pays\"/></testsuite>");

        FakeCiServer state = new FakeCiServer(CI_TOKEN, null, null);
        try (TransferTestServer server = TransferTestServer.start(state::handle)) {
            RecordingOutput out = new RecordingOutput();
            Outcome outcome = cli.withEnvironment(Map.of("VERIDGER_CI_TOKEN", CI_TOKEN))
                    .run(tmp.resolve("secrets"), null, out,
                            "tests-upload", "--ci", xmlOne.toString(), xmlTwo.toString(),
                            "--project=demo", "--milestone=1.0", "--run-key=ci-run-1", "--environment=linux",
                            "--url=" + server.url());

            assertThat(outcome.exitCode()).isZero();
            assertThat(out.info()).doesNotContain(CI_TOKEN).doesNotContain(UPLOAD_TICKET);
            JsonNode result = mapper.readTree(out.info());
            assertThat(result.path("run_key").asString()).isEqualTo("ci-run-1");
            assertThat(result.path("state").asString()).isEqualTo("PUBLISHED");

            assertThat(server.requests()).extracting(Request::path).containsExactly(
                    "/api/ci/tests/ingest",
                    "/tests/ingest-chunk",
                    "/tests/ingest-chunk",
                    "/api/ci/tests/results");
            assertThat(state.lastIngestBody.get().path("kind").asString()).isEqualTo("results");
            assertThat(state.lastIngestBody.get().path("format").asString()).isEqualTo("TEST_NDJSON");
            assertThat(state.lastIngestBody.get().path("milestone").asString()).isEqualTo("1.0");
            assertThat(state.receivedBytes.size()).isEqualTo(state.declaredSize);
            assertThat(Sha256.ofBytes(state.receivedBytes.toByteArray()).hex()).isEqualTo(state.declaredSha256);
        }
    }

    @Test
    @DisplayName("tests-upload --ci --oidc --oidc-token-file --sync exchanges an OIDC JWT and syncs a test manifest")
    void ciUploadWithOidcFileExchangesAndSyncsManifest(Cli cli) throws Exception {
        Path tokenFile = Files.writeString(tmp.resolve("oidc.jwt"), OIDC_JWT + "\n");
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"),
                HEADER + "{\"format_version\":2,\"kind\":\"case\",\"case_kind\":\"UNIT\",\"test_ref\":\"acme.OneTest.adds\",\"title\":\"adds\",\"purpose\":\"adds\"}\n");

        FakeCiServer state = new FakeCiServer(EXCHANGED_TOKEN, OIDC_JWT, EXCHANGED_TOKEN);
        try (TransferTestServer server = TransferTestServer.start(state::handle)) {
            RecordingOutput out = new RecordingOutput();
            Outcome outcome = cli.run(tmp.resolve("secrets"), null, out,
                    "tests-upload", "--ci", manifest.toString(),
                    "--project=demo", "--milestone-id=ms-1", "--oidc", "--oidc-token-file=" + tokenFile,
                    "--sync", "--url=" + server.url());

            assertThat(outcome.exitCode()).isZero();
            assertThat(out.info()).doesNotContain(OIDC_JWT).doesNotContain(EXCHANGED_TOKEN).doesNotContain(UPLOAD_TICKET);
            JsonNode synced = mapper.readTree(out.info());
            assertThat(synced.path("state").asString()).isEqualTo("PUBLISHED");

            assertThat(server.requests()).extracting(Request::path).containsExactly(
                    "/api/ci/oidc/exchange",
                    "/api/ci/tests/ingest",
                    "/tests/ingest-chunk",
                    "/tests/ingest-chunk",
                    "/api/ci/tests/sync");
            assertThat(state.lastIngestBody.get().path("kind").asString()).isEqualTo("manifest");
            assertThat(state.lastIngestBody.get().path("format").asString()).isEqualTo("MANIFEST_NDJSON");
            assertThat(state.lastIngestBody.get().path("milestone_id").asString()).isEqualTo("ms-1");
        }
    }

    @Test
    @DisplayName("tests-upload --ci refuses missing tokens, command-line token arguments, and non-loopback plain HTTP without sending any request")
    void ciUploadRefusesMissingTokensArgvSecretsAndRemoteHttp(Cli cli) throws Exception {
        Path xml = Files.writeString(tmp.resolve("TEST-one.xml"),
                "<testsuite name=\"acme.OneTest\"><testcase classname=\"acme.OneTest\" name=\"adds\"/></testsuite>");

        try (TransferTestServer server = TransferTestServer.start(req -> Reply.of(500, new byte[0]))) {
            Outcome missingCi = cli.run(tmp.resolve("s1"), null, new RecordingOutput(),
                    "tests-upload", "--ci", xml.toString(), "--project=demo", "--url=" + server.url());
            assertThat(missingCi.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(missingCi.code()).contains(ErrorCode.CI_TOKEN_MISSING);

            Outcome missingOidc = cli.run(tmp.resolve("s2"), null, new RecordingOutput(),
                    "tests-upload", "--ci", xml.toString(), "--project=demo", "--oidc", "--url=" + server.url());
            assertThat(missingOidc.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(missingOidc.code()).contains(ErrorCode.CI_TOKEN_MISSING);

            for (String flag : List.of("--token=vdu_secret", "--ci-token=vdu_secret", "--oidc-token=jwt_secret",
                    "--veridger.ci.token=vdu_secret", "--veridger.oidc.token=jwt_secret")) {
                Outcome argvSecret = cli.run(tmp.resolve("s3"), null, new RecordingOutput(),
                        "tests-upload", "--ci", xml.toString(), "--project=demo", flag, "--url=" + server.url());
                assertThat(argvSecret.exitCode()).as(flag).isEqualTo(ExitStatus.USAGE.code());
                assertThat(argvSecret.code()).as(flag).contains(ErrorCode.SECRET_ON_COMMAND_LINE);
            }

            Outcome plainHttp = cli.withEnvironment(Map.of("VERIDGER_CI_TOKEN", CI_TOKEN))
                    .run(tmp.resolve("s4"), null, new RecordingOutput(),
                            "tests-upload", "--ci", xml.toString(), "--project=demo",
                            "--url=http://ci.remote.example/api");
            assertThat(plainHttp.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(plainHttp.code()).contains(ErrorCode.INVALID_OPTION_VALUE);

            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    @DisplayName("CLI CI upload sources contain zero CI vendor names or vendor-specific branching")
    void cliCiSourcesAreVendorNeutral() throws Exception {
        List<String> forbiddenVendors = List.of("github", "gitlab", "jenkins", "circleci", "bitbucket", "azure",
                "travis", "buildkite");
        for (Path source : List.of(
                Path.of("src", "main", "java", "org", "veridger", "cli", "attachment", "CiUploadClient.java"),
                Path.of("src", "main", "java", "org", "veridger", "cli", "tests", "TestsUploadCommand.java"))) {
            String lower = Files.readString(source, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            for (String vendor : forbiddenVendors) {
                assertThat(lower).as("%s must not mention vendor %s", source, vendor).doesNotContain(vendor);
            }
        }
    }

    private final class FakeCiServer {

        private final String expectedBearer;
        private final String expectedOidcJwt;
        private final String issuedShortToken;
        private final String ingestId = UUID.randomUUID().toString();
        private final ByteArrayOutputStream receivedBytes = new ByteArrayOutputStream();
        private final AtomicReference<JsonNode> lastIngestBody = new AtomicReference<>();
        private long declaredSize;
        private String declaredSha256;
        private int sequence;

        private FakeCiServer(String expectedBearer, String expectedOidcJwt, String issuedShortToken) {
            this.expectedBearer = expectedBearer;
            this.expectedOidcJwt = expectedOidcJwt;
            this.issuedShortToken = issuedShortToken;
        }

        private synchronized Reply handle(Request req) {
            if ("/api/ci/oidc/exchange".equals(req.path())) {
                if (expectedOidcJwt == null || !Objects.equals("Bearer " + expectedOidcJwt, req.headers().get("authorization"))) {
                    return Reply.json(401, "{\"code\":\"CI_OIDC_REJECTED\"}");
                }
                return Reply.json(200, "{\"access_token\":\"" + issuedShortToken + "\",\"token_type\":\"Bearer\",\"expires_in\":900}");
            }
            if ("/api/ci/tests/ingest".equals(req.path())) {
                if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                    return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
                }
                JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
                lastIngestBody.set(body);
                declaredSize = body.path("size").asLong();
                declaredSha256 = body.path("sha256").asString();
                return Reply.json(200, "{\"ingest_id\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":"
                        + declaredSize + ",\"sha256\":\"" + declaredSha256 + "\",\"upload_ticket\":\"" + UPLOAD_TICKET + "\"}");
            }
            if ("/tests/ingest-chunk".equals(req.path())) {
                if (!Objects.equals(UPLOAD_TICKET, req.headers().get("x-veridger-upload"))
                        || req.headers().containsKey("authorization")) {
                    return Reply.of(403, new byte[0]);
                }
                if ("GET".equals(req.method())) {
                    return Reply.json(200, progressJson());
                }
                byte[] chunk = req.file();
                receivedBytes.writeBytes(chunk);
                sequence++;
                return Reply.json(200, progressJson());
            }
            if ("/api/ci/tests/results".equals(req.path())) {
                if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                    return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
                }
                JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
                return Reply.json(200, "{\"project_id\":\"" + body.path("project_id").asString()
                        + "\",\"run_key\":\"" + body.path("run_key").asString()
                        + "\",\"state\":\"PUBLISHED\",\"pass\":2,\"fail\":0}");
            }
            if ("/api/ci/tests/sync".equals(req.path())) {
                if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                    return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
                }
                JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
                return Reply.json(200, "{\"project_id\":\"" + body.path("project_id").asString()
                        + "\",\"state\":\"PUBLISHED\",\"members\":1}");
            }
            return Reply.of(404, new byte[0]);
        }

        private String progressJson() {
            return "{\"ingestId\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":" + declaredSize
                    + ",\"sha256\":\"" + declaredSha256 + "\",\"received\":" + receivedBytes.size()
                    + ",\"sequence\":" + sequence + "}";
        }
    }
}
