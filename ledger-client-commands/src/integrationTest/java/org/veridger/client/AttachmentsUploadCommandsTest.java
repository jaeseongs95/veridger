// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.attachment.PreparedFile;
import org.veridger.client.attachment.RecordedWaits;
import org.veridger.client.attachment.UploadClient;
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
import org.veridger.domain.rule.TransferLimits;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-upload send} and {@code attachments-send} stream the chunks of a staged file over HTTP with the signed
 * upload ticket of {@code artifact_begin} and nothing else: no MCP connection, no bearer token, no browser sign-in. A fake of
 * the transfer path of the server plays the staged uploads and records what the client sends.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class AttachmentsUploadCommandsTest {

    private static final String TICKET_A = "ticket-of-the-first.signature-a";
    private static final String TICKET_B = "ticket-of-the-second.signature-b";
    /** The start of a chunk answer that breaks off: the connection closes before the declared length is sent. */
    private static final byte[] BROKEN_ANSWER = "{\"sequence\":".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tmp;

    private final JsonMapper mapper = JsonMapper.builder().build();

    /** One staged upload of the fake server. */
    @RequiredArgsConstructor
    private static final class Upload {

        final String id = UUID.randomUUID().toString();
        final String ticket;
        final String fileName;
        final byte[] declared;
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final AtomicInteger sequence = new AtomicInteger();
        volatile String state = "STAGING";

        void preload(int bytes) {
            received.write(declared, 0, bytes);
            sequence.set(1);
        }
    }

    /** The upload path of the server: the status of a staged upload and the acceptance of its next chunk. */
    private static final class FakeServer {

        final String attachmentId = UUID.randomUUID().toString();
        final Map<String, Upload> uploads = new ConcurrentHashMap<>();
        final List<Upload> order = new ArrayList<>();
        volatile Function<Request, @Nullable Reply> override = _ -> null;

        Upload stage(String ticket, String fileName, byte[] declared) {
            Upload upload = new Upload(ticket, fileName, declared);
            uploads.put(upload.id, upload);
            order.add(upload);
            return upload;
        }

        Reply handle(Request request) {
            Reply forced = override.apply(request);
            if (forced != null) {
                return forced;
            }
            if (!"/attachments/upload-chunk".equals(request.path())
                    || request.headers().containsKey("authorization")) {
                return Reply.of(404, new byte[0]);
            }
            boolean status = "GET".equals(request.method());
            String id = status ? request.query().substring("uploadId=".length()) : request.field("uploadId");
            Upload upload = uploads.get(id);
            if (upload == null || !Objects.equals(upload.ticket, request.headers().get("x-veridger-upload"))) {
                return Reply.of(403, new byte[0]);
            }
            if (status) {
                return Reply.json(200, "{\"attachmentId\":\"" + attachmentId + "\",\"seq\":" + order.indexOf(upload)
                        + ",\"fileName\":\"" + upload.fileName + "\",\"state\":\"" + upload.state + "\",\"size\":"
                        + upload.declared.length + ",\"sha256\":\"" + Sha256.ofBytes(upload.declared).hex()
                        + "\",\"received\":" + upload.received.size() + ",\"sequence\":" + upload.sequence.get() + "}");
            }
            long sequence = Long.parseLong(request.requiredField("sequence"));
            byte[] chunk = request.file();
            if (sequence != upload.sequence.get()
                    || !Objects.equals(Sha256.ofBytes(chunk).hex(), request.field("chunkSha256"))) {
                return Reply.json(409, "{\"code\":\"ARTIFACT_CHUNK_CONFLICT\"}");
            }
            upload.received.writeBytes(chunk);
            upload.sequence.incrementAndGet();
            return Reply.json(200, "{\"sequence\":" + sequence + ",\"received\":" + upload.received.size() + "}");
        }
    }

    private static Outcome run(OpenCli program, RecordingOutput output, String... args) {
        return program.run(output, args);
    }

    private Path write(String name, byte[] content) throws Exception {
        return Files.write(tmp.resolve(name), content);
    }

    private Path staging(FakeServer server) throws Exception {
        return Files.writeString(tmp.resolve("staging.json"), mapper.writeValueAsString(Map.of("attachmentId",
                server.attachmentId, "files", server.order.stream().map(upload -> Map.of("seq",
                        server.order.indexOf(upload), "uploadId", upload.id, "uploadTicket", upload.ticket)).toList())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8936")
    @Test
    @DisplayName("ATA-046: a bundle is planned locally and sent with the upload tickets alone, each file resumed at its server offset")
    void plansAndSendsABundleWithTheTicketsAlone(OpenCli program) throws Exception {
        byte[] first = "the original report".getBytes(StandardCharsets.UTF_8);
        byte[] second = new byte[] {1, 2, 3, 4, 5};
        Path one = write("original report.txt", first);
        Path two = write("trace.bin", second);
        Path list = Files.writeString(tmp.resolve("paths.txt"), one.getFileName() + "\n" + two.getFileName() + "\n");
        String operation = UUID.randomUUID().toString();
        RecordingOutput plan = new RecordingOutput();
        assertThat(run(program, plan, "attachments-upload", "plan", "--file-list=" + list, "--operation-key=" + operation)
                .exitCode()).isZero();
        var declaration = mapper.readTree(plan.info());
        assertThat(declaration.path("operationKey").asString()).isEqualTo(operation);
        assertThat(declaration.path("files").get(0).path("sha256").asString()).isEqualTo(Sha256.ofBytes(first).hex());
        assertThat(plan.info()).doesNotContain(tmp.toString());

        FakeServer fake = new FakeServer();
        Upload firstUpload = fake.stage(TICKET_A, one.getFileName().toString(), first);
        Upload secondUpload = fake.stage(TICKET_B, two.getFileName().toString(), second);
        firstUpload.preload(4);
        Path staging = staging(fake);
        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            String[] send = {"attachments-upload", "send", "--file-list=" + list, "--staging=" + staging,
                    "--url=" + server.url()};
            Files.writeString(one, "a different file");
            assertThat(run(program, new RecordingOutput(), send).code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(server.requests()).noneMatch(request -> "POST".equals(request.method()));
            Files.write(one, first);

            RecordingOutput sent = new RecordingOutput();
            assertThat(run(program, sent, send).exitCode()).isZero();
            assertThat(sent.info()).contains(fake.attachmentId, Sha256.ofBytes(first).hex())
                    .doesNotContain(firstUpload.id, TICKET_A, TICKET_B);
            assertThat(firstUpload.received.toByteArray()).isEqualTo(first);
            assertThat(secondUpload.received.toByteArray()).isEqualTo(second);
            List<Request> posts = server.requests().stream().filter(request -> "POST".equals(request.method())).toList();
            assertThat(posts).hasSize(2);
            assertThat(posts.getFirst().field("sequence")).isEqualTo("1");
            assertThat(posts.getFirst().file()).isEqualTo(Arrays.copyOfRange(first, 4, first.length));
            assertThat(posts.getFirst().headers()).containsEntry("x-veridger-upload", TICKET_A)
                    .containsEntry("x-veridger-client-version", org.veridger.attestation.ProductVersion.current().text());
            assertThat(posts.get(1).headers()).containsEntry("x-veridger-upload", TICKET_B);
            assertThat(server.requests()).allSatisfy(request -> assertThat(request.headers())
                    .doesNotContainKey("authorization").doesNotContainKey("cookie"));

            assertThat(run(program, new RecordingOutput(), send).exitCode()).isZero();
            assertThat(server.requests().stream().filter(request -> "POST".equals(request.method()))).hasSize(2);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8937")
    @Test
    void rejectsInconsistentBundleInputsBeforeConnecting(OpenCli program) throws Exception {
        Path file = Files.writeString(tmp.resolve("content.txt"), "evidence");
        Path list = Files.writeString(tmp.resolve("files.txt"), "﻿\n" + file.getFileName() + "\n");
        String listOption = "--file-list=" + list;
        String keyOption = "--operation-key=test";
        Path staging = tmp.resolve("staging.json");
        String stagingOption = "--staging=" + staging;
        String attachment = UUID.randomUUID().toString();
        String upload = UUID.randomUUID().toString();
        String[][] invalidCommands = {
                {"attachments-upload"},
                {"attachments-upload", "plan", "extra"},
                {"attachments-upload", "upload"},
                {"attachments-upload", "plan", listOption, keyOption, stagingOption},
                {"attachments-upload", "plan", listOption, "--operation-key=" + "k".repeat(129)},
                {"attachments-upload", "send", listOption, stagingOption, keyOption}
        };
        for (String[] command : invalidCommands) {
            assertThat(run(program, new RecordingOutput(), command).exitCode()).isEqualTo(ExitStatus.USAGE.code());
        }
        assertThat(run(program, new RecordingOutput(), "attachments-upload", "plan", listOption, keyOption).exitCode())
                .isZero();
        Outcome missingList = run(program, new RecordingOutput(), "attachments-upload", "plan",
                "--file-list=" + tmp.resolve("missing"), keyOption);
        assertThat(missingList.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        assertThat(missingList.refusal().orElseThrow().getCause()).isInstanceOf(IOException.class);
        assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", listOption, stagingOption, "--oauth")
                .code()).contains(ErrorCode.UNKNOWN_OPTION);

        Files.writeString(list, "\n  \n");
        assertThat(run(program, new RecordingOutput(), "attachments-upload", "plan", listOption, keyOption).code())
                .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        Files.writeString(list, file.getFileName() + "\n" + file.getFileName());
        String ticket = "a.b";
        String other = UUID.randomUUID().toString();
        // each staging document breaks one rule and holds to the others
        String[] invalidDocuments = {
                "not JSON",
                "null",
                mapper.writeValueAsString(Map.of("attachmentId", attachment)),
                mapper.writeValueAsString(Map.of("attachmentId", attachment, "files", List.of())),
                mapper.writeValueAsString(Map.of("attachmentId", attachment, "files", Arrays.asList(null, null))),
                staging(attachment, Map.of("uploadId", upload, "uploadTicket", ticket),
                        Map.of("seq", 1, "uploadId", other, "uploadTicket", ticket)),
                staging(attachment, Map.of("seq", 1, "uploadId", upload, "uploadTicket", ticket),
                        Map.of("seq", 1, "uploadId", other, "uploadTicket", ticket)),
                staging(attachment, Map.of("seq", 0, "uploadId", "bad-id", "uploadTicket", ticket),
                        Map.of("seq", 1, "uploadId", upload, "uploadTicket", ticket)),
                staging(attachment, Map.of("seq", 0, "uploadId", upload, "uploadTicket", ticket),
                        Map.of("seq", 1, "uploadId", upload, "uploadTicket", ticket)),
                staging(attachment, Map.of("seq", 0, "uploadId", upload),
                        Map.of("seq", 1, "uploadId", other, "uploadTicket", ticket)),
                staging(attachment, Map.of("seq", 0, "uploadId", upload, "uploadTicket", "no separator"),
                        Map.of("seq", 1, "uploadId", other, "uploadTicket", ticket))
        };
        for (String document : invalidDocuments) {
            Files.writeString(staging, "﻿" + document);
            assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", listOption, stagingOption).code())
                    .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9687")
    @Test
    @DisplayName("a file to send is measured only as the plain file it names: one behind a link or a junction, or a folder, is "
            + "refused and its bytes are never read")
    void aFileBehindALinkIsNeverMeasured() throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);
        Path plain = Files.writeString(tmp.resolve("plain.txt"), "evidence");

        assertThat(PreparedFile.measure(plain).sha256()).isEqualTo(Sha256.ofBytes("evidence".getBytes(StandardCharsets.UTF_8)).hex());
        for (Path refused : List.of(link.resolve("secret.txt"), link.resolve("..").resolve("plain.txt"), outside)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> PreparedFile.measure(refused)).as("%s", refused)
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9688")
    @Test
    @DisplayName("a line of the file list that steps back over a link, lies behind one or carries a control character is refused "
            + "with that line, and nothing is planned")
    void refusesLinkPathsInTheFileList(OpenCli program) throws Exception {
        Path outside = Files.createDirectories(tmp.resolve("outside").resolve("deep"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.writeString(tmp.resolve("plain.txt"), "evidence");
        DirectoryLinks.createDirectoryLink(tmp.resolve("link"), outside);
        Path list = tmp.resolve("files.txt");
        for (String line : List.of("link/../plain.txt", "link/secret.txt", "pl\u202eain.txt")) {
            Files.writeString(list, "plain.txt\n" + line + "\n");
            RecordingOutput output = new RecordingOutput();
            Outcome refused = run(program, output, "attachments-upload", "plan", "--file-list=" + list, "--operation-key=links");
            assertThat(refused.code()).as(line).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(refused.refusal().orElseThrow().getCause()).as(line).isNotNull();
            assertThat(output.info()).as(line).isEmpty();
        }
        Files.writeString(list, "plain.txt\n");
        assertThat(run(program, new RecordingOutput(), "attachments-upload", "plan", "--file-list=" + list,
                "--operation-key=links").exitCode()).isZero();
        assertThat(run(program, new RecordingOutput(), "attachments-upload", "plan", "--file-list=" + list,
                "--operation-key=a\u0007b").code()).contains(ErrorCode.INVALID_OPTION_VALUE);
    }

    private String staging(String attachment, Map<String, ?> first, Map<String, ?> second) {
        return mapper.writeValueAsString(Map.of("attachmentId", attachment, "files", List.of(first, second)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8938")
    @Test
    @DisplayName("ATA-046: attachments-send sends a multi-chunk file with the ticket, resuming from the server position")
    void sendsAMultiChunkFileAndResumes(OpenCli program) throws Exception {
        byte[] body = new byte[TransferLimits.CHUNK_BYTES + 12345];
        new Random(42).nextBytes(body);
        Path file = write("bundle-artifact.bin", body);
        RecordingOutput prepared = new RecordingOutput();
        assertThat(run(program, prepared, "attachments-prepare", file.toString()).exitCode()).isZero();
        assertThat(mapper.readTree(prepared.info()).path("sha256").asString()).isEqualTo(Sha256.ofBytes(body).hex());
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, file.getFileName().toString(), body);
        upload.preload(TransferLimits.CHUNK_BYTES);

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            RecordingOutput sent = new RecordingOutput();
            assertThat(run(program, sent, "attachments-send", file.toString(), "--upload-id=" + upload.id,
                    "--upload-ticket-file=" + ticketFile(TICKET_A), "--url=" + server.url()).exitCode()).isZero();

            UploadClient.Sent result = mapper.readValue(sent.info(), UploadClient.Sent.class);
            assertThat(result.uploadId()).isEqualTo(upload.id);
            assertThat(result.attachmentId()).isEqualTo(fake.attachmentId);
            assertThat(result.seq()).isZero();
            assertThat(result.received()).isEqualTo(body.length);
            assertThat(upload.received.toByteArray()).isEqualTo(body);
            assertThat(server.requests().stream().filter(request -> "POST".equals(request.method()))).hasSize(1);
            assertThat(sent.info()).doesNotContain(TICKET_A);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8939")
    @Test
    void aCompletedUploadIsDoneAndAMismatchedFileIsRefusedBeforeAnyChunk(OpenCli program) throws Exception {
        byte[] hello = "hello".getBytes(StandardCharsets.UTF_8);
        Path small = write("small.txt", hello);
        FakeServer fake = new FakeServer();
        Upload completed = fake.stage(TICKET_A, "small.txt", hello);
        completed.preload(hello.length);
        completed.state = "COMPLETED";
        Upload other = fake.stage(TICKET_B, "small.txt", "hellO".getBytes(StandardCharsets.UTF_8));

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            RecordingOutput done = new RecordingOutput();
            assertThat(send(program, done, small, completed.id, TICKET_A, server.url()).exitCode()).isZero();
            assertThat(mapper.readValue(done.info(), UploadClient.Sent.class).received()).isEqualTo(hello.length);

            Outcome mismatch = send(program, new RecordingOutput(), small, other.id, TICKET_B, server.url());
            assertThat(mismatch.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(mismatch.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(mismatch.refusal().orElseThrow().arguments()).anyMatch(reason -> reason.contains("does not match declared"));
            assertThat(server.requests()).noneMatch(request -> "POST".equals(request.method()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8940")
    @Test
    @DisplayName("a file of 0 bytes is sent as no chunk at all: the server refuses an empty chunk and seals the file at finish")
    void anEmptyFileIsSentAsNoChunk(OpenCli program) throws Exception {
        Path empty = write("empty.bin", new byte[0]);
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "empty.bin", new byte[0]);

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            RecordingOutput sent = new RecordingOutput();
            assertThat(send(program, sent, empty, upload.id, TICKET_A, server.url()).exitCode()).isZero();
            assertThat(mapper.readValue(sent.info(), UploadClient.Sent.class).received()).isZero();
            assertThat(server.requests()).noneMatch(request -> "POST".equals(request.method()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8941")
    @DisplayName("ATA-046: a refusal of the server is named and never retried")
    @Test
    void aRefusalOfTheServerIsNamedAndNeverRetried(OpenCli program) throws Exception {
        byte[] proof = "proof".getBytes(StandardCharsets.UTF_8);
        Path file = write("original.txt", proof);
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "original.txt", proof);

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            // a ticket the server does not know: 403 at the status call
            RecordingOutput wrong = new RecordingOutput();
            Outcome forbidden = send(program, wrong, file, upload.id, TICKET_B, server.url());
            assertThat(forbidden.code()).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
            assertThat(forbidden.refusal().orElseThrow().arguments()).contains("403");
            assertThat(wrong.info()).doesNotContain(TICKET_B, upload.id);

            // a refusal with a code at the chunk: the call is not repeated and the code is shown
            fake.override = request -> "POST".equals(request.method())
                    ? Reply.json(409, "{\"code\":\"CHUNK_HASH_MISMATCH\"}") : null;
            Outcome conflict = send(program, new RecordingOutput(), file, upload.id, TICKET_A, server.url());
            assertThat(conflict.code()).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
            assertThat(conflict.refusal().orElseThrow().arguments()).contains("409", "CHUNK_HASH_MISMATCH");
            assertThat(server.requests().stream().filter(request -> "POST".equals(request.method()))).hasSize(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8942")
    @DisplayName("ATA-046: an interrupted chunk probes the server and either stops with resume coordinates or finds the file complete")
    @Test
    void anInterruptedChunkProbesTheServerAndEitherStopsWithResumeCoordinatesOrFindsTheFileComplete(OpenCli program)
            throws Exception {
        byte[] content = "payload-bytes".getBytes(StandardCharsets.UTF_8);
        Path data = write("data.bin", content);
        FakeServer fake = new FakeServer();
        Upload stopped = fake.stage(TICKET_A, "data.bin", content);
        Upload finished = fake.stage(TICKET_B, "data.bin", content);
        // an interrupted chunk is an answer that breaks off; a 5xx is sent again before the upload stops
        fake.override = request -> "POST".equals(request.method()) ? Reply.truncated(BROKEN_ANSWER) : null;

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            Outcome interrupted = send(program, new RecordingOutput(), data, stopped.id, TICKET_A, server.url());
            assertThat(interrupted.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(interrupted.code()).contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);
            assertThat(interrupted.refusal().orElseThrow().arguments()).contains("ATTACHMENTS_TRANSFER_FAILED", "0", "0");

            // the server took the chunk but the answer was lost: the probe finds every byte there
            fake.override = request -> {
                if ("POST".equals(request.method())) {
                    finished.received.writeBytes(content);
                    finished.sequence.set(1);
                    finished.state = "COMPLETED";
                    return Reply.truncated(BROKEN_ANSWER);
                }
                return null;
            };
            RecordingOutput recovered = new RecordingOutput();
            assertThat(send(program, recovered, data, finished.id, TICKET_B, server.url()).exitCode()).isZero();
            assertThat(mapper.readValue(recovered.info(), UploadClient.Sent.class).received())
                    .isEqualTo(content.length);

            // a wrong acknowledgement and a broken probe are a stop too
            Upload wrongAck = fake.stage("ack.ticket", "data.bin", content);
            fake.override = request -> "POST".equals(request.method())
                    ? Reply.json(200, "{\"sequence\":9,\"received\":1}") : null;
            assertThat(send(program, new RecordingOutput(), data, wrongAck.id, "ack.ticket", server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);
            AtomicInteger statusCalls = new AtomicInteger();
            fake.override = request -> "POST".equals(request.method()) ? Reply.truncated(BROKEN_ANSWER)
                    : statusCalls.incrementAndGet() > 1 ? Reply.json(500, "{}") : null;
            Upload brokenProbe = fake.stage("probe.ticket", "data.bin", content);
            assertThat(send(program, new RecordingOutput(), data, brokenProbe.id, "probe.ticket", server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8944")
    @Test
    @DisplayName("the ticket is never an argument: --upload-ticket is refused, the ticket comes from a file or from the standard input")
    void theSingleFileSendTakesTheTicketFromAFileOrTheStandardInputOnly(Cli cli, OpenCli program) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path data = write("data.bin", content);
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "data.bin", content);
        String id = UUID.randomUUID().toString();

        // the argument form is gone: refused as an unknown option, before anything is read or sent
        assertThat(run(program, new RecordingOutput(), "attachments-send", data.toString(), "--upload-id=" + id,
                "--upload-ticket=" + TICKET_A).code()).contains(ErrorCode.UNKNOWN_OPTION);

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            RecordingOutput viaStdin = new RecordingOutput();
            assertThat(cli.withStandardInput(TICKET_A + "\r\nnot the ticket\n").run(tmp.resolve("secrets"), viaStdin, "attachments-send", data.toString(), "--upload-id=" + upload.id,
                    "--upload-ticket-file=-", "--url=" + server.url()).exitCode()).isZero();
            assertThat(upload.received.toByteArray()).isEqualTo(content);
            assertThat(viaStdin.info()).doesNotContain(TICKET_A);
            assertThat(server.requests()).allSatisfy(request -> assertThat(request.headers())
                    .containsEntry("x-veridger-upload", TICKET_A));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8945")
    @Test
    void aTicketFileThatIsMissingEmptyOrNotATicketIsRefusedWithoutShowingIt(OpenCli program) throws Exception {
        Path data = write("data.bin", new byte[] {1});
        String id = UUID.randomUUID().toString();
        String[] base = {"attachments-send", data.toString(), "--upload-id=" + id};

        assertThat(run(program, new RecordingOutput(), "attachments-send", data.toString(), "--upload-id=" + id)
                .code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(run(program, new RecordingOutput(), "attachments-send", "--upload-id=" + id,
                "--upload-ticket-file=" + ticketFile(TICKET_A)).code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(run(program, new RecordingOutput(), "attachments-send", data.toString(), "other", "--upload-id=" + id,
                "--upload-ticket-file=" + ticketFile(TICKET_A)).code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(run(program, new RecordingOutput(), base[0], base[1], base[2],
                "--upload-ticket-file=" + tmp.resolve("missing.txt")).code())
                .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        assertThat(run(program, new RecordingOutput(), base[0], base[1], base[2],
                "--upload-ticket-file=" + tmp).code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        for (String content : new String[] {"", "\n", "not a ticket\n", "a".repeat(2049) + ".b\n",
                "a".repeat(5000)}) {
            Path file = Files.writeString(tmp.resolve("ticket.txt"), content);
            Outcome refused = run(program, new RecordingOutput(), base[0], base[1], base[2],
                    "--upload-ticket-file=" + file);
            assertThat(refused.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
            assertThat(refused.refusal().orElseThrow().arguments()).as("the refusal shows nothing of the file").isEmpty();
        }
        assertThat(run(program, new RecordingOutput(), base[0], base[1], base[2], "--upload-ticket-file=" + ticketFile(TICKET_A),
                "--oauth").code()).contains(ErrorCode.UNKNOWN_OPTION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8946")
    @Test
    @DisplayName("a chunk that the server answers with 409 ARTIFACT_BUSY is sent again, and a server that stays busy stops the transfer with the advice to run the same command")
    void aBusyChunkIsRetriedAndAnEndlessBusyServerStopsTheTransfer(Cli cli) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path data = write("data.bin", content);
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "data.bin", content);
        Upload stuck = fake.stage("stuck.ticket", "data.bin", content);
        AtomicInteger posts = new AtomicInteger();
        fake.override = request -> "POST".equals(request.method()) && posts.incrementAndGet() <= 2
                ? Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}") : null;
        // the waits of the program are written down and not waited
        List<Duration> waits = new ArrayList<>();
        List<Duration> everyWait = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

        try (OpenCli program = cli.withBeans(RecordedWaits.into(waits)).open(tmp.resolve("secrets"))) {
            try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
                // busy twice, then accepted: two waits (1 and 2 seconds), the file arrives
                RecordingOutput sent = new RecordingOutput();
                assertThat(send(program, sent, data, upload.id, TICKET_A, server.url()).exitCode()).isZero();
                assertThat(posts.get()).isEqualTo(3);
                assertThat(upload.received.toByteArray()).isEqualTo(content);
                assertThat(waits).isEqualTo(everyWait.subList(0, 2));
            }
            waits.clear();
            fake.override = request -> "POST".equals(request.method()) ? Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}")
                    : null;
            try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
                // still busy after the retries (1, 2 and 4 seconds): four tries, and the stop says that the same command resumes it
                Outcome stopped = send(program, new RecordingOutput(), data, stuck.id, "stuck.ticket", server.url());
                assertThat(stopped.code()).contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);
                assertThat(stopped.refusal().orElseThrow().arguments()).contains("ATTACHMENTS_TRANSFER_BUSY");
                assertThat(server.requests().stream().filter(request -> "POST".equals(request.method()))).hasSize(4);
                assertThat(waits).isEqualTo(everyWait);
            }
            // a bundle has no resume report: the failure itself carries the advice
            Path list = Files.writeString(tmp.resolve("busy.txt"), data.getFileName().toString());
            FakeServer bundle = new FakeServer();
            bundle.stage(TICKET_B, "data.bin", content);
            bundle.override = request -> "POST".equals(request.method())
                    ? Reply.json(409, "{\"code\":\"ARTIFACT_BUSY\"}") : null;
            try (TransferTestServer server = TransferTestServer.start(bundle::handle)) {
                assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                        "--staging=" + staging(bundle), "--url=" + server.url()).code())
                        .contains(ClientErrorCode.ATTACHMENTS_TRANSFER_BUSY);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8948")
    @Test
    @DisplayName("a file that gets shorter or changes while it is being sent is refused, never sent as something else")
    void aFileThatChangesWhileItIsSentIsRefused(OpenCli program) throws Exception {
        byte[] long1 = new byte[TransferLimits.CHUNK_BYTES + 100];
        new Random(7).nextBytes(long1);
        Path shrinking = write("shrinking.bin", long1);
        byte[] short1 = "same length, one chunk".getBytes(StandardCharsets.UTF_8);
        Path rewritten = write("rewritten.bin", short1);
        FakeServer fake = new FakeServer();
        Upload first = fake.stage(TICKET_A, "shrinking.bin", long1);
        Upload second = fake.stage(TICKET_B, "rewritten.bin", short1);
        fake.override = request -> {
            if ("POST".equals(request.method()) && Objects.equals(first.id, request.field("uploadId"))
                    && first.sequence.get() == 0) {
                truncate(shrinking);
            }
            if ("POST".equals(request.method()) && Objects.equals(second.id, request.field("uploadId"))) {
                rewrite(rewritten, "SAME LENGTH, ONE CHUNK".getBytes(StandardCharsets.UTF_8));
            }
            return null;
        };

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            Outcome shorter = send(program, new RecordingOutput(), shrinking, first.id, TICKET_A, server.url());
            assertThat(shorter.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(shorter.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.contains("shorter"));
            Outcome changed = send(program, new RecordingOutput(), rewritten, second.id, TICKET_B, server.url());
            assertThat(changed.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(changed.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.contains("changed"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10177")
    @Test
    @DisplayName("a file of a bundle that changes while it is being sent is refused as well")
    void aFileOfABundleThatChangesWhileItIsSentIsRefused(OpenCli program) throws Exception {
        byte[] content = "same length, one chunk".getBytes(StandardCharsets.UTF_8);
        Path rewritten = write("rewritten.bin", content);
        Path list = Files.writeString(tmp.resolve("one.txt"), "rewritten.bin");
        FakeServer fake = new FakeServer();
        fake.stage(TICKET_A, "rewritten.bin", content);
        fake.override = request -> {
            if ("POST".equals(request.method())) {
                rewrite(rewritten, "SAME LENGTH, ONE CHUNK".getBytes(StandardCharsets.UTF_8));
            }
            return null;
        };

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                    "--staging=" + staging(fake), "--url=" + server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        }
    }

    private static void truncate(Path file) {
        try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.truncate(TransferLimits.CHUNK_BYTES);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static void rewrite(Path file, byte[] content) {
        try {
            Files.write(file, content);
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(
                    Files.getLastModifiedTime(file).toMillis() + 5_000));
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static String statusJson(Map<String, Object> fields) {
        StringBuilder json = new StringBuilder("{");
        fields.forEach((name, value) -> json.append(json.length() > 1 ? "," : "").append('"').append(name).append("\":")
                .append(value instanceof String ? "\"" + value + "\"" : value));
        return json.append('}').toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8949")
    @Test
    @DisplayName("a status that leaves fields out is read with the defaults, and a probe that finds every byte staged is a success")
    void sparseStatusesAreReadWithTheDefaults(OpenCli program) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path data = write("data.bin", content);
        String sha = Sha256.ofBytes(content).hex();
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "data.bin", content);
        AtomicInteger statusCalls = new AtomicInteger();
        Map<String, Object> sparse = Map.of("attachmentId", "A", "state", "STAGING", "size", content.length,
                "sha256", sha);

        try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
            // no seq, received or sequence: the defaults are 0, and the chunk is sent from the start
            fake.override = request -> "GET".equals(request.method()) ? Reply.json(200, statusJson(sparse))
                    : Reply.json(200, "{\"sequence\":0,\"received\":" + content.length + "}");
            RecordingOutput sent = new RecordingOutput();
            assertThat(send(program, sent, data, upload.id, TICKET_A, server.url()).exitCode()).isZero();
            assertThat(mapper.readValue(sent.info(), UploadClient.Sent.class).seq()).isZero();

            // COMPLETED without a count, and a status without a size
            fake.override = _ -> Reply.json(200, statusJson(Map.of("state", "COMPLETED", "size", content.length, "sha256", sha)));
            RecordingOutput completed = new RecordingOutput();
            assertThat(send(program, completed, data, upload.id, TICKET_A, server.url()).exitCode()).isZero();
            assertThat(mapper.readValue(completed.info(), UploadClient.Sent.class).received()).isZero();
            fake.override = _ -> Reply.json(200, statusJson(Map.of("state", "STAGING")));
            assertThat(send(program, new RecordingOutput(), data, upload.id, TICKET_A, server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);

            // an interrupted chunk, then a probe that leaves everything out: stopped at the start
            fake.override = request -> "POST".equals(request.method()) ? Reply.truncated(BROKEN_ANSWER)
                    : statusCalls.incrementAndGet() == 1 ? Reply.json(200, statusJson(sparse))
                            : Reply.json(200, statusJson(Map.of("state", "STAGING")));
            assertThat(send(program, new RecordingOutput(), data, upload.id, TICKET_A, server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);

            // a probe that finds every byte staged
            statusCalls.set(0);
            fake.override = request -> "POST".equals(request.method()) ? Reply.truncated(BROKEN_ANSWER)
                    : statusCalls.incrementAndGet() == 1 ? Reply.json(200, statusJson(sparse))
                            : Reply.json(200, statusJson(Map.of("seq", 0, "state", "STAGING", "received",
                                    content.length, "sequence", 1)));
            assertThat(send(program, new RecordingOutput(), data, upload.id, TICKET_A, server.url()).exitCode()).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10327")
    @Test
    @DisplayName("a probe after an interrupted chunk that finds every byte staged is no success when the server names another file")
    void everyByteOfAnotherFileIsNoSuccess(OpenCli program) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path data = write("data.bin", content);
        FakeServer fake = new FakeServer();
        Upload upload = fake.stage(TICKET_A, "data.bin", content);
        Map<String, Object> begun = Map.of("attachmentId", "A", "state", "STAGING", "size", content.length, "sha256",
                Sha256.ofBytes(content).hex());
        Map<String, Object> staged = with(with(begun, "received", content.length), "sequence", 1);
        for (Map<String, Object> another : List.of(with(staged, "sha256", "b".repeat(64)), with(staged, "size", content.length + 1))) {
            AtomicInteger statusCalls = new AtomicInteger();
            fake.override = request -> "POST".equals(request.method()) ? Reply.truncated(BROKEN_ANSWER)
                    : Reply.json(200, statusJson(statusCalls.incrementAndGet() == 1 ? begun : another));
            try (TransferTestServer server = TransferTestServer.start(fake::handle)) {
                assertThat(send(program, new RecordingOutput(), data, upload.id, TICKET_A, server.url()).code()).as("%s", another)
                        .contains(ClientErrorCode.ATTACHMENTS_UPLOAD_STOPPED);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10288")
    @Test
    @DisplayName("a single file whose staged upload is of another file, or reports an impossible position, is refused before any chunk, also when the server calls the upload complete")
    void aSingleFileThatContradictsTheServerIsRefusedBeforeAnyChunk(OpenCli program) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path file = write("data.bin", content);
        Map<String, Object> good = Map.of("attachmentId", "A", "seq", 0, "fileName", "data.bin", "state", "STAGING", "size",
                content.length, "sha256", Sha256.ofBytes(content).hex(), "received", 0, "sequence", 0);
        List<Map<String, Object>> bad = List.of(with(good, "size", content.length + 1), without(good, "size"),
                with(good, "sha256", "b".repeat(64)), without(good, "sha256"), with(good, "received", content.length + 1),
                with(good, "received", -1), with(good, "sequence", -1));

        AtomicReference<Map<String, Object>> answer = new AtomicReference<>(good);
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, statusJson(answer.get())))) {
            for (Map<String, Object> status : bad) {
                for (String state : List.of("STAGING", "COMPLETED")) {
                    answer.set(with(status, "state", state));
                    RecordingOutput output = new RecordingOutput();
                    assertThat(send(program, output, file, UUID.randomUUID().toString(), TICKET_A, server.url()).code())
                            .as("%s", answer).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(output.info()).as("%s", answer).isEmpty();
                    assertThat(server.requests()).as("%s", answer).isNotEmpty()
                            .noneMatch(request -> "POST".equals(request.method()));
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8950")
    @Test
    @DisplayName("a bundle whose staged upload contradicts the file, or reports an impossible position, is refused before any chunk")
    void aBundleThatContradictsTheServerIsRefusedBeforeAnyChunk(OpenCli program) throws Exception {
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        Path file = write("data.bin", content);
        Path list = Files.writeString(tmp.resolve("one.txt"), file.getFileName().toString());
        FakeServer fake = new FakeServer();
        fake.stage(TICKET_A, "data.bin", content);
        Path staging = staging(fake);
        Map<String, Object> good = new java.util.LinkedHashMap<>(Map.of("attachmentId", fake.attachmentId, "seq", 0,
                "fileName", "data.bin", "state", "STAGING", "size", content.length, "sha256",
                Sha256.ofBytes(content).hex(), "received", 0, "sequence", 0));
        List<Map<String, Object>> bad = List.of(with(good, "attachmentId", "another"), with(good, "seq", 3),
                with(good, "fileName", "other.bin"), with(good, "size", content.length + 1),
                with(good, "sha256", "b".repeat(64)), with(good, "received", content.length + 1),
                with(good, "received", -1), with(good, "sequence", -1), without(good, "received"),
                without(good, "sequence"));

        AtomicReference<Map<String, Object>> answer = new AtomicReference<>(good);
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.json(200, statusJson(answer.get())))) {
            for (Map<String, Object> status : bad) {
                answer.set(status);
                assertThat(run(program, new RecordingOutput(), "attachments-upload", "send", "--file-list=" + list,
                        "--staging=" + staging, "--url=" + server.url()).code())
                        .as("%s", status).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                assertThat(server.requests()).as("%s", status).isNotEmpty().noneMatch(request -> "POST".equals(request.method()));
            }
        }
    }

    private static Map<String, Object> with(Map<String, Object> base, String name, Object value) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(base);
        copy.put(name, value);
        return copy;
    }

    private static Map<String, Object> without(Map<String, Object> base, String name) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(base);
        copy.remove(name);
        return copy;
    }

    private Path ticketFile(String ticket) throws Exception {
        return Files.writeString(Files.createTempFile(tmp, "ticket-", ".txt"), ticket + "\r\nsecond line\n");
    }

    private Outcome send(OpenCli program, RecordingOutput output, Path file, String uploadId, String ticket, String url)
            throws Exception {
        return run(program, output, "attachments-send", file.toString(), "--upload-id=" + uploadId,
                "--upload-ticket-file=" + ticketFile(ticket), "--url=" + url);
    }
}
