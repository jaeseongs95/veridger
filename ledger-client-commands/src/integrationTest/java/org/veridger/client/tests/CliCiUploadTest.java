// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.commandline.testing.TransferTestServer.Request;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies {@code ledger-cli tests-upload --ci} end-to-end against a local loopback fake CI server: project upload
 * token via {@code VERIDGER_CI_TOKEN}, vendor-neutral OIDC JWT exchange via {@code --oidc} ({@code VERIDGER_OIDC_TOKEN}
 * or {@code --oidc-token-file}), manifest sync ({@code --sync}), multi-file JUnit XML merging, refusal of CLI token
 * flags, refusal of non-loopback plain HTTP, and vendor neutrality of CLI source code.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class CliCiUploadTest {

    private static final String CI_TOKEN = "vdu_exampletokenvalue0123456789abcdef";
    private static final String OIDC_JWT = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ3b3JrZmxvdyJ9.sig";
    private static final String EXCHANGED_TOKEN = "vdc_shortlivedtoken0123456789abcdef";
    private static final String UPLOAD_TICKET = "ci-staged-ticket.signature";
    private static final String HEADER =
            "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"runner\",\"suite\":\"backend\"}\n";

    /** The program of a CI job: the token of the project is in its environment. */
    private static final OpenCli IN_CI = new Cli().withEnvironment(Map.of("VERIDGER_CI_TOKEN", CI_TOKEN))
            .open(ProgramStart.folderNeverMade());

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void endInCi() {
        IN_CI.close();
    }

    /** A JUnit XML report of one passed test with one test case number. */
    private static String report(String className, String caseId) {
        return "<testsuite name=\"" + className + "\"><testcase classname=\"" + className + "\" name=\"runs\"><properties>"
                + "<property name=\"veridger.case_id\" value=\"" + caseId + "\"/></properties></testcase></testsuite>";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9309")
    @Test
    @DisplayName("tests-upload --ci uses VERIDGER_CI_TOKEN to stage, stream chunks, and publish results over HTTP without leaking the token")
    void ciUploadWithProjectTokenMergesXmlAndPublishesResults() throws Exception {
        Path xmlOne = Files.writeString(tmp.resolve("TEST-one.xml"),
                report("acme.OneTest", "ACME-TC-UNIT-0001"));
        Path xmlTwo = Files.writeString(tmp.resolve("TEST-two.xml"),
                report("acme.TwoTest", "ACME-TC-UNIT-0002"));

        FakeCiServer state = new FakeCiServer(CI_TOKEN, null, null);
        try (TransferTestServer server = TransferTestServer.start(state::handle)) {
            RecordingOutput out = new RecordingOutput();
            Outcome outcome = IN_CI.run(out,
                    "tests-upload", "--ci", xmlOne.toString(), xmlTwo.toString(),
                    "--project=demo", "--milestone=1.0", "--run-key=ci-run-1", "--environment=linux",
                    "--operation-key=ci-job-1", "--url=" + server.url());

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
            JsonNode ingestBody = Objects.requireNonNull(state.lastIngestBody.get());
            assertThat(ingestBody.path("kind").asString()).isEqualTo("results");
            assertThat(ingestBody.path("format").asString()).isEqualTo("TEST_NDJSON");
            assertThat(ingestBody.path("milestone").asString()).isEqualTo("1.0");
            assertThat(state.receivedBytes.size()).isEqualTo(state.declaredSize);
            assertThat(Sha256.ofBytes(state.receivedBytes.toByteArray()).hex()).isEqualTo(state.declaredSha256);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9310")
    @Test
    @DisplayName("tests-upload --ci --oidc --oidc-token-file --sync exchanges an OIDC JWT and syncs a test manifest")
    void ciUploadWithOidcFileExchangesAndSyncsManifest(OpenCli program) throws Exception {
        Path tokenFile = Files.writeString(tmp.resolve("oidc.jwt"), OIDC_JWT + "\n");
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"),
                HEADER + "{\"format_version\":3,\"kind\":\"test\",\"name\":\"acme.OneTest.adds()\",\"case_kind\":\"UNIT\",\"case_ids\":[]}\n");

        FakeCiServer state = new FakeCiServer(EXCHANGED_TOKEN, OIDC_JWT, EXCHANGED_TOKEN);
        try (TransferTestServer server = TransferTestServer.start(state::handle)) {
            RecordingOutput out = new RecordingOutput();
            Outcome outcome = program.run(out,
                    "tests-upload", "--ci", manifest.toString(),
                    "--project=demo", "--milestone-id=ms-1", "--oidc", "--oidc-token-file=" + tokenFile,
                    "--sync", "--operation-key=ci-job-2", "--url=" + server.url());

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
            JsonNode ingestBody = Objects.requireNonNull(state.lastIngestBody.get());
            assertThat(ingestBody.path("kind").asString()).isEqualTo("manifest");
            assertThat(ingestBody.path("format").asString()).isEqualTo("MANIFEST_NDJSON");
            assertThat(ingestBody.path("milestone_id").asString()).isEqualTo("ms-1");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9311")
    @Test
    @DisplayName("tests-upload --ci refuses missing tokens, command-line token arguments, and non-loopback plain HTTP without sending any request")
    void ciUploadRefusesMissingTokensArgvSecretsAndRemoteHttp(Cli cli, OpenCli program) throws Exception {
        Path xml = Files.writeString(tmp.resolve("TEST-one.xml"),
                report("acme.OneTest", "ACME-TC-UNIT-0001"));

        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(500, new byte[0]))) {
            Outcome missingCi = program.run(new RecordingOutput(),
                    "tests-upload", "--ci", xml.toString(), "--project=demo", "--operation-key=ci-job-3",
                    "--url=" + server.url());
            assertThat(missingCi.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(missingCi.code()).contains(ClientErrorCode.CI_TOKEN_MISSING);

            Outcome missingOidc = program.run(new RecordingOutput(),
                    "tests-upload", "--ci", xml.toString(), "--project=demo", "--oidc", "--operation-key=ci-job-4",
                    "--url=" + server.url());
            assertThat(missingOidc.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(missingOidc.code()).contains(ClientErrorCode.CI_TOKEN_MISSING);

            for (String flag : List.of("--token=vdu_secret", "--ci-token=vdu_secret", "--oidc-token=jwt_secret",
                    "--veridger.ci.token=vdu_secret", "--veridger.oidc.token=jwt_secret")) {
                String[] line = {"tests-upload", "--ci", xml.toString(), "--project=demo", flag, "--url=" + server.url()};
                // a name with a dot is a setting, which only a start of the program reads
                Outcome argvSecret = flag.substring(0, flag.indexOf('=')).contains(".")
                        ? cli.run(tmp.resolve("secrets"), new RecordingOutput(), line) : program.run(new RecordingOutput(), line);
                assertThat(argvSecret.exitCode()).as(flag).isEqualTo(ExitStatus.USAGE.code());
                assertThat(argvSecret.code()).as(flag).contains(ErrorCode.SECRET_ON_COMMAND_LINE);
            }

            Outcome plainHttp = program.run(new RecordingOutput(),
                    "tests-upload", "--ci", xml.toString(), "--project=demo", "--url=http://ci.remote.example/api");
            assertThat(plainHttp.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(plainHttp.code()).contains(ErrorCode.INVALID_OPTION_VALUE);

            assertThat(server.requests()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9728")
    @Test
    @DisplayName("tests-upload --ci run again after a failure sends the same operation keys, derived from --operation-key, so the server replays instead of staging the file twice")
    void aRetryOfTheRunSendsTheSameOperationKeys() throws Exception {
        Path xml = Files.writeString(tmp.resolve("TEST-one.xml"),
                report("acme.OneTest", "ACME-TC-UNIT-0001"));
        FakeCiServer state = new FakeCiServer(CI_TOKEN, null, null);
        state.failedPublishes = 1;
        try (TransferTestServer server = TransferTestServer.start(state::handle)) {
            String[] command = {"tests-upload", "--ci", xml.toString(), "--project=demo", "--milestone=1.0",
                    "--operation-key=ci-job-42", "--url=" + server.url()};
            Outcome dropped = IN_CI.run(new RecordingOutput(), command);
            assertThat(dropped.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(dropped.code()).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);

            Outcome retried = IN_CI.run(new RecordingOutput(), command);
            assertThat(retried.exitCode()).isZero();
        }
        assertThat(state.stageKeys).hasSize(2).doesNotContainNull().allMatch(state.stageKeys.getFirst()::equals);
        assertThat(state.publishKeys).hasSize(2).doesNotContainNull().allMatch(state.publishKeys.getFirst()::equals);
        assertThat(state.stageKeys.getFirst()).isNotEqualTo(state.publishKeys.getFirst());
        assertThat(state.receivedBytes.size()).as("the file is sent once").isEqualTo(state.declaredSize);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9312")
    @Test
    @DisplayName("CLI CI upload sources contain zero CI vendor names or vendor-specific branching")
    void cliCiSourcesAreVendorNeutral() throws Exception {
        List<String> forbiddenVendors = List.of("github", "gitlab", "jenkins", "circleci", "bitbucket", "azure",
                "travis", "buildkite");
        for (Path source : List.of(
                Path.of("src", "main", "java", "org", "veridger", "client", "attachment", "CiUploadClient.java"),
                Path.of("src", "main", "java", "org", "veridger", "client", "tests", "TestsUploadCommand.java"))) {
            String lower = Files.readString(source, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            for (String vendor : forbiddenVendors) {
                assertThat(lower).as("%s must not mention vendor %s", source, vendor).doesNotContain(vendor);
            }
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private final class FakeCiServer {

        private final String expectedBearer;
        private final @Nullable String expectedOidcJwt;
        private final @Nullable String issuedShortToken;
        private final String ingestId = UUID.randomUUID().toString();
        private final ByteArrayOutputStream receivedBytes = new ByteArrayOutputStream();
        private final AtomicReference<@Nullable JsonNode> lastIngestBody = new AtomicReference<>();
        private final List<String> stageKeys = new ArrayList<>();
        private final List<String> publishKeys = new ArrayList<>();
        /** How many publish calls answer 503 (a server that is restarting) before one is accepted. */
        private int failedPublishes;
        private long declaredSize;
        private @Nullable String declaredSha256;
        private int sequence;

        private synchronized Reply handle(Request req) {
            Map<String, java.util.function.Function<Request, Reply>> routes = Map.of(
                    "/api/ci/oidc/exchange", this::handleExchange,
                    "/api/ci/tests/ingest", this::handleIngest,
                    "/tests/ingest-chunk", this::handleChunk,
                    "/api/ci/tests/results", this::handleResults,
                    "/api/ci/tests/sync", this::handleSync);
            java.util.function.Function<Request, Reply> route = routes.get(req.path());
            return route == null ? Reply.of(404, new byte[0]) : route.apply(req);
        }

        private Reply handleExchange(Request req) {
            if (expectedOidcJwt == null || !Objects.equals("Bearer " + expectedOidcJwt, req.headers().get("authorization"))) {
                return Reply.json(401, "{\"code\":\"CI_OIDC_REJECTED\"}");
            }
            return Reply.json(200, "{\"access_token\":\"" + issuedShortToken + "\",\"token_type\":\"Bearer\",\"expires_in\":900}");
        }

        private Reply handleIngest(Request req) {
            if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
            }
            JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
            lastIngestBody.set(body);
            stageKeys.add(body.path("operation_key").asString(null));
            declaredSize = body.path("size").asLong();
            declaredSha256 = body.path("sha256").asString();
            return Reply.json(200, "{\"ingest_id\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":"
                    + declaredSize + ",\"sha256\":\"" + declaredSha256 + "\",\"upload_ticket\":\"" + UPLOAD_TICKET + "\"}");
        }

        private Reply handleChunk(Request req) {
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

        private Reply handleResults(Request req) {
            if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
            }
            JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
            publishKeys.add(body.path("operation_key").asString(null));
            if (failedPublishes > 0) {
                failedPublishes--;
                return Reply.json(503, "{\"code\":\"INTERNAL_ERROR\"}");
            }
            return Reply.json(200, "{\"project_id\":\"" + body.path("project_id").asString()
                    + "\",\"run_key\":\"" + body.path("run_key").asString()
                    + "\",\"state\":\"PUBLISHED\",\"pass\":2,\"fail\":0}");
        }

        private Reply handleSync(Request req) {
            if (!Objects.equals("Bearer " + expectedBearer, req.headers().get("authorization"))) {
                return Reply.json(401, "{\"code\":\"CI_CREDENTIAL_INVALID\"}");
            }
            JsonNode body = mapper.readTree(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(req.body())).toString());
            return Reply.json(200, "{\"project_id\":\"" + body.path("project_id").asString()
                    + "\",\"state\":\"PUBLISHED\",\"members\":1}");
        }

        private String progressJson() {
            return "{\"ingestId\":\"" + ingestId + "\",\"state\":\"STAGED\",\"size\":" + declaredSize
                    + ",\"sha256\":\"" + declaredSha256 + "\",\"received\":" + receivedBytes.size()
                    + ",\"sequence\":" + sequence + "}";
        }
    }
}
