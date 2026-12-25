// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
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
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.commandline.testing.TransferTestServer.Request;
import org.veridger.domain.value.Sha256;
import org.veridger.testformat.IngestFormatException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-upload plan}, {@code tests-upload send} and {@code tests-status} on the real wiring of the command line tool. A fake
 * of {@code /tests/ingest-chunk} plays one staged file and records what the client sends: the signed ticket of the staged file is
 * the only credential, it is read from the saved answer and never from the command line, and no output holds it.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsUploadCommandTest {

    private static final String TICKET = "ticket-of-the-staged-file.signature";
    private static final String HEADER =
            "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-runner\",\"suite\":\"backend\"}\n";
    private static final String ONE = "ACME-TC-UNIT-0001";
    private static final String TWO = "ACME-TC-UNIT-0002";
    private static final String MANIFEST = HEADER
            + "{\"format_version\":3,\"kind\":\"test\",\"name\":\"acme::one\",\"case_kind\":\"UNIT\",\"case_ids\":[\"" + ONE + "\"]}\n";

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), output, args);
    }

    /** A further line, or one that is refused: it needs no start of the application of its own. */
    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        return program.run(output, args);
    }

    private static String result(String caseId, String outcome) {
        return "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"" + caseId + "\",\"outcome\":\"" + outcome + "\"}\n";
    }

    /** A JUnit XML report of one test with one number. */
    private static String report(String caseId, String inner) {
        return "<testsuite name=\"acme\"><testcase classname=\"acme.CartTest\" name=\"" + caseId
                + "\"><properties><property name=\"veridger.case_id\" value=\"" + caseId + "\"/></properties>" + inner
                + "</testcase></testsuite>";
    }

    /** The staged file of the fake server: what it declared, the bytes it holds and the next chunk it expects. */
    @RequiredArgsConstructor
    private static final class Staged {

        final String id = UUID.randomUUID().toString();
        final byte[] declared;
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        int sequence;

        String progress() {
            return "{\"ingestId\":\"" + id + "\",\"state\":\"STAGED\",\"size\":" + declared.length
                    + ",\"sha256\":\"" + Sha256.ofBytes(declared).hex() + "\",\"received\":" + received.size()
                    + ",\"sequence\":" + sequence + "}";
        }

        synchronized Reply handle(Request request) {
            if (!"/tests/ingest-chunk".equals(request.path()) || request.headers().containsKey("authorization")
                    || !Objects.equals(TICKET, request.headers().get("x-veridger-upload"))) {
                return Reply.of(403, new byte[0]);
            }
            if ("GET".equals(request.method())) {
                return Objects.equals(request.query(), "ingestId=" + id) ? Reply.json(200, progress())
                        : Reply.of(403, new byte[0]);
            }
            byte[] chunk = request.file();
            if (!Objects.equals(request.field("ingestId"), id)
                    || Long.parseLong(request.requiredField("sequence")) != sequence
                    || !Objects.equals(Sha256.ofBytes(chunk).hex(), request.field("chunkSha256"))) {
                return Reply.json(409, "{\"code\":\"ARTIFACT_CHUNK_CONFLICT\"}");
            }
            received.writeBytes(chunk);
            sequence++;
            return Reply.json(200, progress());
        }
    }

    /** The answer of {@code ledger_test_results} with {@code upload}, saved whole as an agent would save it. */
    private Path staging(Staged staged, @Nullable String ticket) throws Exception {
        Map<String, Object> upload = new java.util.LinkedHashMap<>();
        upload.put("ingest_id", staged.id);
        upload.put("size", staged.declared.length);
        upload.put("sha256", Sha256.ofBytes(staged.declared).hex());
        upload.put("format", "TEST_NDJSON");
        upload.put("state", "STAGED");
        if (ticket != null) {
            upload.put("ticket", ticket);
        }
        return Files.writeString(tmp.resolve("staging-" + UUID.randomUUID() + ".json"),
                mapper.writeValueAsString(Map.of("ok", true, "data", Map.of("state", "OPEN", "upload", upload))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9324")
    @Test
    @DisplayName("TCM-CLI-05 plan reads a file as the server will and prints its size, SHA-256, format and results; JUnit XML files are merged into one file of results at --out; a manifest of tests, a file with no results and several files with no --out are refused before anything is sent")
    void planChecksTheFileFirst(Cli cli, OpenCli program) throws Exception {
        byte[] bytes = (HEADER + result(ONE, "PASS") + result(TWO, "FAIL")).getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("results.ndjson"), bytes);
        RecordingOutput planned = new RecordingOutput();
        assertThat(run(cli, planned, "tests-upload", "plan", file.toString()).exitCode()).isZero();
        var plan = mapper.readTree(planned.info());
        assertThat(plan.path("size").asLong()).isEqualTo(bytes.length);
        assertThat(plan.path("sha256").asString()).isEqualTo(Sha256.ofBytes(bytes).hex());
        assertThat(plan.path("format").asString()).isEqualTo("TEST_NDJSON");
        assertThat(plan.path("results").asInt()).isEqualTo(2);

        Path one = Files.writeString(tmp.resolve("TEST-acme.CartTest.xml"), report(ONE, ""));
        Path two = Files.writeString(tmp.resolve("TEST-acme.PayTest.xml"), report(TWO, "<failure message=\"no\"/>"));
        assertThat(run(program, new RecordingOutput(), "tests-upload", "plan", one.toString(), two.toString()).code())
                .contains(ErrorCode.TESTS_OUT_INVALID);
        Path out = tmp.resolve("merged.ndjson");
        RecordingOutput merged = new RecordingOutput();
        assertThat(run(program, merged, "tests-upload", "plan", one.toString(), two.toString(), "--out=" + out).exitCode())
                .isZero();
        var mergedPlan = mapper.readTree(merged.info());
        assertThat(mergedPlan.path("format").asString()).isEqualTo("TEST_NDJSON");
        assertThat(mergedPlan.path("results").asInt()).isEqualTo(2);
        assertThat(mergedPlan.path("sha256").asString()).isEqualTo(Sha256.ofBytes(Files.readAllBytes(out)).hex());

        Path same = Files.writeString(tmp.resolve("TEST-acme.CartTest-2.xml"), report(ONE, "<failure message=\"no\"/>"));
        Path outOfSame = tmp.resolve("merged-same.ndjson");
        assertThat(run(program, new RecordingOutput(), "tests-upload", "plan", same.toString(), one.toString(), "--out=" + outOfSame)
                .exitCode()).isZero();
        assertThat(Files.readString(outOfSame)).as("a pass in one file hides no failure in another").contains("\"FAIL\"");

        Path cases = Files.writeString(tmp.resolve("cases.ndjson"), MANIFEST);
        Outcome casesRefused = run(program, new RecordingOutput(), "tests-upload", "plan", cases.toString());
        assertThat(casesRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(casesRefused.refusal().orElseThrow().getCause()).isInstanceOfSatisfying(IngestFormatException.class,
                ex -> assertThat(ex.problem()).isEqualTo(org.veridger.testformat.IngestProblem.NOT_RESULTS));
        assertThat(casesRefused.refusal().orElseThrow().arguments()).containsExactly(cases.toString(),
                "a line of a file of results is a test of a manifest, not a result", "2");
        Outcome missingManifest = run(program, new RecordingOutput(), "tests-upload", "--ci", "--sync", "--project=P1",
                "--operation-key=sync-run-1", tmp.resolve("missing-manifest.ndjson").toString());
        assertThat(missingManifest.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(missingManifest.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);
        assertThat(missingManifest.refusal().orElseThrow().arguments()).hasSize(3).endsWith("the file cannot be read", "0")
                .first(STRING).endsWith("missing-manifest.ndjson");
        Path resultsAsManifest = Files.writeString(tmp.resolve("results-as-manifest.ndjson"),
                HEADER + result(ONE, "PASS"));
        Outcome wrongManifest = run(program, new RecordingOutput(), "tests-upload", "--ci", "--sync", "--project=P1",
                "--operation-key=sync-run-2", resultsAsManifest.toString());
        assertThat(wrongManifest.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(wrongManifest.refusal().orElseThrow().getCause()).isInstanceOfSatisfying(IngestFormatException.class,
                ex -> assertThat(ex.problem()).isEqualTo(org.veridger.testformat.IngestProblem.NOT_MANIFEST));
        assertThat(wrongManifest.refusal().orElseThrow().arguments()).containsExactly(resultsAsManifest.toString(),
                "a line of a manifest is a result, not a test", "2");

        assertThatThrownBy(() -> TestStagingFile.read("bad\u0000path", mapper))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ClientErrorCode.TESTS_STAGING_INVALID);
                    assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                });
        Path empty = Files.writeString(tmp.resolve("empty.ndjson"), HEADER);
        Outcome emptyRefused = run(program, new RecordingOutput(), "tests-upload", "plan", empty.toString());
        assertThat(emptyRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(emptyRefused.refusal().orElseThrow().arguments()).hasSize(3).endsWith("0").element(1, STRING)
                .startsWith("there is no result of a test case");
        assertThat(run(program, new RecordingOutput(), "tests-upload", "plan").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(program, new RecordingOutput(), "tests-upload", "plan", file.toString(), "--staging=x").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(program, new RecordingOutput(), "tests-upload", "upload", file.toString()).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9932")
    @Test
    @DisplayName("tests-upload --ci --sync refuses directory and link/junction leaves via channel open before uploading")
    void rejectsNonRegularLeafOnCiSyncManifest(OpenCli program) throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("manifest-dir"));
        Path outside = Files.createDirectories(tmp.resolve("outside-manifest"));
        Files.writeString(outside.resolve("cases.ndjson"), MANIFEST, StandardCharsets.UTF_8);
        Path link = tmp.resolve("manifest-link");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, outside);

        Outcome dirRefused = run(program, new RecordingOutput(), "tests-upload", "--ci", "--sync", "--project=P1",
                "--operation-key=sync-dir-1", dir.toString());
        assertThat(dirRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(dirRefused.refusal().orElseThrow().arguments())
                .containsExactly(dir.toString(), "the file cannot be read", "0");
        assertThat(dirRefused.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);

        Outcome linkRefused = run(program, new RecordingOutput(), "tests-upload", "--ci", "--sync", "--project=P1",
                "--operation-key=sync-link-1", link.toString());
        assertThat(linkRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(linkRefused.refusal().orElseThrow().arguments())
                .containsExactly(link.toString(), "the file cannot be read", "0");
        assertThat(linkRefused.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9325")
    @Test
    @DisplayName("TCM-CLI-06 send resumes from the chunk the server holds and sends with the ticket of the saved answer alone; a file that is not the declared one, or a saved answer with no ticket, is refused before a byte is sent; tests-status reads where the transfer stands; no output holds the ticket")
    void sendResumesWithTheTicketAlone(Cli cli, OpenCli program) throws Exception {
        byte[] bytes = (HEADER + result(ONE, "PASS") + result(TWO, "FAIL")).getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("results.ndjson"), bytes);
        Staged staged = new Staged(bytes);
        staged.received.write(bytes, 0, 25);
        staged.sequence = 1;
        Path staging = staging(staged, TICKET);
        try (TransferTestServer server = TransferTestServer.start(staged::handle)) {
            String url = "--url=" + server.url();

            Files.write(file, Arrays.copyOf(bytes, bytes.length - 1));
            assertThat(run(program, new RecordingOutput(), "tests-upload", "send", file.toString(), "--staging=" + staging, url)
                    .code()).contains(ClientErrorCode.TESTS_UPLOAD_MISMATCH);
            assertThat(server.requests()).isEmpty();
            Files.write(file, bytes);
            assertThat(run(program, new RecordingOutput(), "tests-upload", "send", file.toString(),
                    "--staging=" + staging(staged, null), url).code()).contains(ClientErrorCode.TESTS_STAGING_INVALID);
            assertThat(server.requests()).isEmpty();

            RecordingOutput sent = new RecordingOutput();
            assertThat(run(cli, sent, "tests-upload", "send", file.toString(), "--staging=" + staging, url).exitCode())
                    .isZero();
            assertThat(staged.received.toByteArray()).isEqualTo(bytes);
            var progress = mapper.readTree(sent.info());
            assertThat(progress.path("received").asLong()).isEqualTo(bytes.length);
            assertThat(progress.path("sequence").asInt()).isEqualTo(2);
            assertThat(sent.info()).doesNotContain(TICKET);
            List<Request> posts = server.requests().stream().filter(r -> "POST".equals(r.method())).toList();
            assertThat(posts).hasSize(1);
            assertThat(posts.getFirst().field("sequence")).isEqualTo("1");
            assertThat(posts.getFirst().file()).isEqualTo(Arrays.copyOfRange(bytes, 25, bytes.length));
            assertThat(server.requests()).allSatisfy(r -> assertThat(r.headers()).containsEntry("x-veridger-upload", TICKET)
                    .doesNotContainKey("authorization").doesNotContainKey("cookie"));

            RecordingOutput status = new RecordingOutput();
            assertThat(run(cli, status, "tests-status", "--staging=" + staging, url).exitCode()).isZero();
            assertThat(mapper.readTree(status.info()).path("received").asLong()).isEqualTo(bytes.length);
            assertThat(status.info()).doesNotContain(TICKET);
            assertThat(run(program, new RecordingOutput(), "tests-status", url).exitCode()).isEqualTo(ExitStatus.USAGE.code());
        }
    }
}
