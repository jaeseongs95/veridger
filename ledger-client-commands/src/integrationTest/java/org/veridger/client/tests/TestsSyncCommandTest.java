// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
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
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.commandline.testing.TransferTestServer.Request;
import org.veridger.domain.value.Sha256;
import org.veridger.testformat.IngestFormatException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code tests-sync plan} and {@code tests-sync send} on the real wiring of the command line tool: a manifest is read on this
 * machine as the server will read it, and sent with the ticket of the saved answer of {@code ledger_test_sync} alone.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class TestsSyncCommandTest {

    private static final String TICKET = "ticket-of-the-staged-manifest.signature";
    private static final String HEADER =
            "{\"format_version\":3,\"kind\":\"header\",\"tool\":\"acme-discovery\",\"suite\":\"backend\"}\n";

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

    private static String testCase(String name, String... caseIds) {
        String numbers = caseIds.length == 0 ? "" : "\"" + String.join("\",\"", caseIds) + "\"";
        return "{\"format_version\":3,\"kind\":\"test\",\"name\":\"" + name + "\",\"case_kind\":\"UNIT\",\"case_ids\":["
                + numbers + "],\"framework\":\"junit5\"}\n";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9930")
    @Test
    @DisplayName("tests-sync and tests-upload read a file only through the shared path checks: a folder link above it, a device "
            + "name and a drive-relative path are refused as usage errors before the file is opened")
    void theFileIsReadThroughTheSharedPathChecks(OpenCli program) throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.writeString(outside.resolve("cases.ndjson"), HEADER + testCase("acme::one"));
        Path link = tmp.resolve("link");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, outside);
        String throughLink = link.resolve("cases.ndjson").toString();
        Outcome sync = run(program, new RecordingOutput(), "tests-sync", "plan", throughLink);
        assertThat(sync.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(sync.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        Path staging = Files.writeString(tmp.resolve("staging.json"), "{}");
        Outcome upload = run(program, new RecordingOutput(), "tests-upload", "send", throughLink, "--staging=" + staging);
        assertThat(upload.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        for (String refused : List.of(tmp.resolve("NUL .ndjson").toString(), "C:cases.ndjson")) {
            assertThat(run(program, new RecordingOutput(), "tests-sync", "plan", refused).exitCode()).as(refused)
                    .isEqualTo(ExitStatus.USAGE.code());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9322")
    @Test
    @DisplayName("TCM-CLI-07 tests-sync plan reads a manifest as the server will and prints its size, SHA-256, suite, tests and numbers; a file of results, a manifest with no test, one of an earlier version, a file that is not NDJSON and a plan given --staging are refused before anything is sent")
    void planChecksTheManifestFirst(Cli cli, OpenCli program) throws Exception {
        byte[] bytes = (HEADER + testCase("acme::one", "ACME-TC-UNIT-0001", "ACME-TC-UNIT-0002")
                + testCase("acme::two", "ACME-TC-UNIT-0003") + testCase("acme::three"))
                .getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("cases.ndjson"), bytes);
        RecordingOutput planned = new RecordingOutput();
        assertThat(run(cli, planned, "tests-sync", "plan", file.toString()).exitCode()).isZero();
        var plan = mapper.readTree(planned.info());
        assertThat(plan.path("size").asLong()).isEqualTo(bytes.length);
        assertThat(plan.path("sha256").asString()).isEqualTo(Sha256.ofBytes(bytes).hex());
        assertThat(plan.path("suite").asString()).isEqualTo("backend");
        assertThat(plan.path("tests").asInt()).isEqualTo(3);
        assertThat(plan.path("cases").asInt()).isEqualTo(3);
        assertThat(plan.path("unnumbered").asInt()).isEqualTo(1);

        Path results = Files.writeString(tmp.resolve("results.ndjson"), HEADER + testCase("acme::one")
                + "{\"format_version\":3,\"kind\":\"result\",\"case_id\":\"ACME-TC-UNIT-0001\",\"outcome\":\"PASS\"}\n");
        Outcome refused = run(program, new RecordingOutput(), "tests-sync", "plan", results.toString());
        assertThat(refused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(refused.refusal().orElseThrow().getCause()).isInstanceOf(IngestFormatException.class);
        assertThat(refused.refusal().orElseThrow().arguments()).containsExactly(results.toString(),
                "a line of a manifest is a result, not a test", "3");
        Outcome missing = run(program, new RecordingOutput(), "tests-sync", "plan", tmp.resolve("missing.ndjson").toString());
        assertThat(missing.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(missing.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);
        assertThat(missing.refusal().orElseThrow().arguments()).hasSize(3).endsWith("the file cannot be read", "0")
                .first(STRING).endsWith("missing.ndjson");
        Path empty = Files.writeString(tmp.resolve("empty.ndjson"), HEADER);
        Outcome emptyRefused = run(program, new RecordingOutput(), "tests-sync", "plan", empty.toString());
        assertThat(emptyRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(emptyRefused.refusal().orElseThrow().arguments()).hasSize(3)
                .endsWith("there is no test", "0");
        Path v2Manifest = Files.writeString(tmp.resolve("v2.ndjson"), """
                {"format_version":2,"kind":"header","tool":"old"}
                {"format_version":2,"kind":"case","case_kind":"UNIT","test_ref":"acme::one","title":"one","purpose":"one"}
                """);
        Outcome v2Refused = run(program, new RecordingOutput(), "tests-sync", "plan", v2Manifest.toString());
        assertThat(v2Refused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(v2Refused.refusal().orElseThrow().arguments()).containsExactly(v2Manifest.toString(),
                "a line has a format_version other than 3; a file of version 2 comes from a test adapter or a ledger-cli before 18.0.0, "
                        + "so update both to 18.0.0 and write the file again", "1");
        assertThat(v2Refused.refusal().orElseThrow().getCause()).isInstanceOfSatisfying(IngestFormatException.class,
                ex -> assertThat(ex.problem()).isEqualTo(org.veridger.testformat.IngestProblem.UNKNOWN_FORMAT_VERSION));
        Path xml = Files.writeString(tmp.resolve("TEST-acme.xml"), "<testsuite name=\"acme\"/>");
        Outcome xmlRefused = run(program, new RecordingOutput(), "tests-sync", "plan", xml.toString());
        assertThat(xmlRefused.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
        assertThat(xmlRefused.refusal().orElseThrow().getCause()).isInstanceOfSatisfying(IngestFormatException.class,
                ex -> assertThat(ex.problem()).isEqualTo(org.veridger.testformat.IngestProblem.WRONG_FORMAT));
        assertThat(xmlRefused.refusal().orElseThrow().arguments()).containsExactly(xml.toString(),
                "the file is not written in the format that was declared for it", "1");
        assertThat(run(program, new RecordingOutput(), "tests-sync", "plan").exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(program, new RecordingOutput(), "tests-sync", "plan", file.toString(), "--staging=x").exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
        assertThat(run(program, new RecordingOutput(), "tests-sync", "list", file.toString()).exitCode())
                .isEqualTo(ExitStatus.USAGE.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9931")
    @Test
    @DisplayName("tests-sync plan and TestFileSet.readPlain size regular files from the opened channel and reject directory or link leaves")
    void readPlainUsesChannelSizeAndRejectsNonRegularLeaves(OpenCli program) throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("leaf-dir"));
        Path outside = Files.createDirectories(tmp.resolve("outside-leaf"));
        Files.writeString(outside.resolve("cases.ndjson"), HEADER + testCase("acme::one"), StandardCharsets.UTF_8);
        Path link = tmp.resolve("leaf-link");
        org.veridger.testing.DirectoryLinks.createDirectoryLink(link, outside);

        assertThatThrownBy(() -> TestFileSet.readPlain(dir, _ -> { }))
                .isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> TestFileSet.readPlain(link, _ -> { }))
                .isInstanceOf(IOException.class);

        for (Path leaf : List.of(dir, link)) {
            Outcome plan = run(program, new RecordingOutput(), "tests-sync", "plan", leaf.toString());
            assertThat(plan.code()).contains(ClientErrorCode.TESTS_FILE_INVALID);
            assertThat(plan.refusal().orElseThrow().arguments())
                    .containsExactly(leaf.toString(), "the file cannot be read", "0");
            assertThat(plan.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);
        }

        byte[] payload = (HEADER + testCase("acme::channel")).getBytes(StandardCharsets.UTF_8);
        Path regular = Files.write(tmp.resolve("channel.ndjson"), payload);
        long[] readBytes = {0};
        TestFileSet.readPlain(regular, opened -> readBytes[0] = opened.content().readAllBytes().length);
        assertThat(readBytes[0]).isEqualTo(payload.length);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9323")
    @Test
    @DisplayName("TCM-CLI-08 tests-sync send sends the manifest with the ticket of the saved answer of ledger_test_sync alone and prints the ingest id to sync from; a manifest that is not the declared one is refused before a byte is sent; no output holds the ticket")
    void sendUsesTheTicketAlone(Cli cli, OpenCli program) throws Exception {
        byte[] bytes = (HEADER + testCase("acme::one") + testCase("acme::two")).getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(tmp.resolve("cases.ndjson"), bytes);
        String id = UUID.randomUUID().toString();
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        int[] sequence = {0};
        try (TransferTestServer server = TransferTestServer.start(request -> {
            synchronized (received) {
                if (!"/tests/ingest-chunk".equals(request.path()) || request.headers().containsKey("authorization")
                        || !Objects.equals(TICKET, request.headers().get("x-veridger-upload"))) {
                    return Reply.of(403, new byte[0]);
                }
                if ("POST".equals(request.method())) {
                    received.writeBytes(request.file());
                    sequence[0]++;
                }
                return Reply.json(200, "{\"ingestId\":\"" + id + "\",\"state\":\"STAGED\",\"size\":" + bytes.length
                        + ",\"sha256\":\"" + Sha256.ofBytes(bytes).hex() + "\",\"received\":" + received.size()
                        + ",\"sequence\":" + sequence[0] + "}");
            }
        })) {
            Map<String, Object> upload = new LinkedHashMap<>();
            upload.put("ingest_id", id);
            upload.put("size", bytes.length);
            upload.put("sha256", Sha256.ofBytes(bytes).hex());
            upload.put("format", "MANIFEST_NDJSON");
            upload.put("state", "STAGED");
            upload.put("ticket", TICKET);
            Path staging = Files.writeString(tmp.resolve("staging.json"), mapper.writeValueAsString(
                    Map.of("ok", true, "data", Map.of("unchanged", false, "upload", upload))));
            String url = "--url=" + server.url();

            Path other = Files.writeString(tmp.resolve("other.ndjson"), HEADER + testCase("acme::one") + testCase("acme::six"),
                    StandardCharsets.UTF_8);
            assertThat(run(program, new RecordingOutput(), "tests-sync", "send", other.toString(), "--staging=" + staging, url)
                    .code()).contains(ClientErrorCode.TESTS_UPLOAD_MISMATCH);
            assertThat(server.requests()).isEmpty();

            RecordingOutput sent = new RecordingOutput();
            assertThat(run(cli, sent, "tests-sync", "send", file.toString(), "--staging=" + staging, url).exitCode())
                    .isZero();
            assertThat(received.toByteArray()).isEqualTo(bytes);
            var progress = mapper.readTree(sent.info());
            assertThat(progress.path("ingestId").asString()).isEqualTo(id);
            assertThat(progress.path("received").asLong()).isEqualTo(bytes.length);
            assertThat(sent.info()).doesNotContain(TICKET);
            List<Request> posts = server.requests().stream().filter(r -> "POST".equals(r.method())).toList();
            assertThat(posts).isNotEmpty();
            assertThat(server.requests()).allSatisfy(r -> assertThat(r.headers()).containsEntry("x-veridger-upload", TICKET)
                    .doesNotContainKey("authorization").doesNotContainKey("cookie"));
        }
    }
}
