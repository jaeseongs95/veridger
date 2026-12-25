// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.commandline.testing.TransferTestServer.Request;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-download} and {@code attachments-upload send} take the address of the server from
 * {@code transferUrl} of the data object that {@code artifact_read} and {@code artifact_begin} gave, when there is no
 * {@code --url}. {@code --url} wins, and an address that {@code --url} would refuse is refused before a byte or a ticket is sent.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class AttachmentsTransferUrlTest {

    private static final String DOWNLOAD_TICKET = "example-download-ticket.fixture-signature";
    private static final String UPLOAD_TICKET = "example-upload-ticket.fixture-signature";
    private static final byte[] BODY = "the bytes of the evidence".getBytes(StandardCharsets.UTF_8);
    private static final String UNREACHABLE = "https://never-asked.example.test";

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        return program.run(output, args);
    }

    // ------------------------------------------------------------------ the download plan of artifact_read

    private Path plan(@Nullable String transferUrl) throws Exception {
        Map<String, Object> plan = new java.util.LinkedHashMap<>(Map.of("attachmentId", UUID.randomUUID().toString(), "seq", 0,
                "fileName", "evidence.txt", "downloadTicket", DOWNLOAD_TICKET, "size", BODY.length, "sha256",
                Sha256.ofBytes(BODY).hex()));
        if (transferUrl != null) {
            plan.put("transferUrl", transferUrl);
        }
        return Files.writeString(tmp.resolve("download.json"), mapper.writeValueAsString(plan));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8931")
    @Test
    @DisplayName("attachments-download without --url goes to the transferUrl of the plan, and with --url goes to that and never asks the transferUrl")
    void downloadUsesTheAddressOfThePlan(OpenCli program) throws Exception {
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, BODY))) {
            // the plan names the server of the test (plain http, which a loopback address may use)
            Path target = tmp.resolve("by-plan.txt");
            assertThat(run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(server.url()), "--out=" + target)
                    .exitCode()).isZero();
            assertThat(Files.readAllBytes(target)).isEqualTo(BODY);
            assertThat(server.requests()).hasSize(1).allSatisfy(request -> assertThat(request.headers())
                    .containsEntry("x-veridger-download", DOWNLOAD_TICKET));

            // --url wins: the plan names a host that is never asked (it would fail to connect)
            Path chosen = tmp.resolve("by-option.txt");
            assertThat(run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(UNREACHABLE), "--out=" + chosen,
                    "--url=" + server.url()).exitCode()).isZero();
            assertThat(Files.readAllBytes(chosen)).isEqualTo(BODY);
            assertThat(server.requests()).hasSize(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8932")
    @Test
    @DisplayName("a transferUrl of the plan that --url would refuse (plain http of another host, user information, a query) is ATTACHMENTS_TRANSFER_URL_INVALID; nothing is sent and no file appears; --url still wins")
    void downloadRefusesAForeignPlainAddress(OpenCli program) throws Exception {
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, BODY))) {
            for (String address : List.of("http://example.test", "http://10.0.0.5:8765", "https://user:secret@example.test",
                    "https://example.test?a=b", "ftp://example.test")) {
                Path target = tmp.resolve("refused.txt");
                Outcome refused = run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(address),
                        "--out=" + target);
                assertThat(refused.code()).as(address).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_URL_INVALID);
                assertThat(refused.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                assertThat(target).doesNotExist();
            }
            assertThat(server.requests()).as("no ticket left the machine").isEmpty();

            Path chosen = tmp.resolve("chosen.txt");
            assertThat(run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan("http://example.test"),
                    "--out=" + chosen, "--url=" + server.url()).exitCode()).isZero();
            assertThat(server.requests()).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8933")
    @Test
    @DisplayName("a plan without transferUrl (or with an empty one) is as before: the local server is the default and --url is taken")
    void downloadWithoutAnAddressIsAsBefore(OpenCli program) throws Exception {
        Path target = tmp.resolve("local.txt");
        Outcome local = run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(null), "--out=" + target);
        assertThat(local.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.startsWith("http://127.0.0.1:"));
        Outcome blank = run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(""), "--out=" + target);
        assertThat(blank.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.startsWith("http://127.0.0.1:"));
        assertThat(target).doesNotExist();
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, BODY))) {
            assertThat(run(program, new RecordingOutput(), "attachments-download", "--plan=" + plan(null), "--out=" + target,
                    "--url=" + server.url()).exitCode()).isZero();
        }
    }

    // ------------------------------------------------------------------ the staging data of artifact_begin

    /** The upload path of the server for one staged file: the status of the upload and the acceptance of its one chunk. */
    private static final class OneFileServer {

        final String attachmentId = UUID.randomUUID().toString();
        final String uploadId = UUID.randomUUID().toString();
        volatile int received;

        Reply handle(Request request) {
            if (!"/attachments/upload-chunk".equals(request.path())
                    || !UPLOAD_TICKET.equals(request.headers().get("x-veridger-upload"))) {
                return Reply.of(403, new byte[0]);
            }
            if ("GET".equals(request.method())) {
                return Reply.json(200, "{\"attachmentId\":\"" + attachmentId + "\",\"seq\":0,\"fileName\":\"evidence.txt\","
                        + "\"state\":\"STAGING\",\"size\":" + BODY.length + ",\"sha256\":\"" + Sha256.ofBytes(BODY).hex()
                        + "\",\"received\":" + received + ",\"sequence\":" + (received == 0 ? 0 : 1) + "}");
            }
            received = request.file().length;
            return Reply.json(200, "{\"sequence\":0,\"received\":" + received + "}");
        }
    }

    private Path stagingFor(OneFileServer fake, @Nullable String transferUrl) throws Exception {
        Map<String, Object> staging = new java.util.LinkedHashMap<>();
        staging.put("attachmentId", fake.attachmentId);
        staging.put("files", List.of(Map.of("seq", 0, "uploadId", fake.uploadId, "uploadTicket", UPLOAD_TICKET)));
        staging.put("maxChunkBytes", 262_144);
        if (transferUrl != null) {
            staging.put("transferUrl", transferUrl);
        }
        return Files.writeString(tmp.resolve("staging.json"), mapper.writeValueAsString(staging));
    }

    private Path paths() throws Exception {
        Files.write(tmp.resolve("evidence.txt"), BODY);
        return Files.writeString(tmp.resolve("paths.txt"), "evidence.txt\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8934")
    @Test
    @DisplayName("attachments-upload send without --url goes to the transferUrl of the staging data, and with --url goes to that and never asks the transferUrl")
    void uploadUsesTheAddressOfTheStagingData(OpenCli program) throws Exception {
        Path list = paths();
        OneFileServer fake = new OneFileServer();
        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            RecordingOutput sent = new RecordingOutput();
            assertThat(run(program, sent, "attachments-upload", "send", "--file-list=" + list,
                    "--staging=" + stagingFor(fake, server.url())).exitCode()).isZero();
            assertThat(fake.received).isEqualTo(BODY.length);
            assertThat(sent.info()).contains(fake.attachmentId).doesNotContain(UPLOAD_TICKET);
            assertThat(server.requests()).isNotEmpty().allSatisfy(request -> assertThat(request.headers())
                    .containsEntry("x-veridger-upload", UPLOAD_TICKET).doesNotContainKey("authorization"));
            int asked = server.requests().size();

            OneFileServer other = new OneFileServer();
            try (TransferTestServer chosen = TransferTestServer.start(other::handle)) {
                assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                        "--staging=" + stagingFor(other, UNREACHABLE), "--url=" + chosen.url()).exitCode()).isZero();
                assertThat(other.received).isEqualTo(BODY.length);
            }
            assertThat(server.requests()).as("the address of the staging data was not asked").hasSize(asked);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8935")
    @Test
    @DisplayName("a transferUrl of the staging data that --url would refuse is ATTACHMENTS_TRANSFER_URL_INVALID and no request is made; --url still wins; without any address the local server is the default")
    void uploadRefusesAForeignPlainAddress(OpenCli program) throws Exception {
        Path list = paths();
        OneFileServer fake = new OneFileServer();
        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            for (String address : List.of("http://example.test", "http://192.168.1.2:8765", "https://user:secret@example.test",
                    "https://example.test#fragment", "ftp://example.test")) {
                Outcome refused = run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                        "--staging=" + stagingFor(fake, address));
                assertThat(refused.code()).as(address).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_URL_INVALID);
                assertThat(refused.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            }
            assertThat(server.requests()).as("no ticket left the machine").isEmpty();
            assertThat(fake.received).isZero();

            assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                    "--staging=" + stagingFor(fake, "http://example.test"), "--url=" + server.url()).exitCode()).isZero();
            assertThat(fake.received).isEqualTo(BODY.length);
        }
        Outcome local = run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                "--staging=" + stagingFor(fake, null));
        assertThat(local.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.startsWith("http://127.0.0.1:"));
    }
}
