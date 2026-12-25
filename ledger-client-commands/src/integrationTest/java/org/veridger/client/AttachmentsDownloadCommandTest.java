// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-download} transfers the original over HTTP with the signed ticket of the plan and nothing else: no MCP
 * connection, no bearer token, no browser sign-in. The size and the SHA-256 of the plan are checked before the file appears.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class AttachmentsDownloadCommandTest {

    private static final String TICKET = "example-ticket.fixture-signature";
    private static final byte[] ORIGINAL = "private bytes for the agent's file".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path directory;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8922")
    @DisplayName("ATA-046: saves the verified original with the ticket alone")
    @ParameterizedTest(name = "url path={0}")
    @ValueSource(strings = {"", "/", "/mcp"})
    void savesTheVerifiedOriginalWithTheTicketAlone(String suffix, Cli cli, OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, ORIGINAL))) {
            RecordingOutput saved = new RecordingOutput();
            assertThat(run(cli, saved, plan, target, server.url() + suffix).exitCode()).isZero();

            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
            assertThat(mapper.readTree(saved.info()).path("path").asString()).isEqualTo(target.toString());
            assertThat(saved.info()).doesNotContain("private bytes", TICKET);
            assertThat(server.requests()).hasSize(1).allSatisfy(request -> {
                assertThat(request.method()).isEqualTo("GET");
                assertThat(request.path()).isEqualTo("/attachments/download");
                assertThat(request.headers()).containsEntry("x-veridger-download", TICKET)
                        .doesNotContainKey("authorization").doesNotContainKey("cookie");
            });
            assertThat(run(program, new RecordingOutput(), plan, target, server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(server.requests()).hasSize(1);
            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
        }
    }

    private enum Failure {
        CORRUPT, SHORT, LONG
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8923")
    @DisplayName("ATA-046: a download with the wrong bytes leaves no file and prints nothing of the payload")
    @ParameterizedTest
    @EnumSource(Failure.class)
    void aDownloadWithTheWrongBytesLeavesNoFileAndPrintsNothingOfThePayload(Failure failure, OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        byte[] bytes = switch (failure) {
            case CORRUPT -> new byte[ORIGINAL.length];
            case SHORT -> new byte[] {1};
            case LONG -> new byte[ORIGINAL.length + 1];
        };
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(200, bytes))) {
            RecordingOutput failed = new RecordingOutput();
            assertThat(run(program, failed, plan, target, server.url()).code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(failed.info()).doesNotContain("private bytes", TICKET);
            assertNothingLeftBehind(target);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8924")
    @DisplayName("ATA-046: a refused download names the status and never follows a redirect")
    @Test
    void aRefusedDownloadNamesTheStatusAndNeverFollowsARedirect(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        try (TransferTestServer forbidden = TransferTestServer.start(_ -> Reply.of(403, new byte[0]))) {
            assertThat(run(program, new RecordingOutput(), plan, target, forbidden.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        }
        try (TransferTestServer gateway = TransferTestServer.start(request -> "/login".equals(request.path())
                ? Reply.of(200, ORIGINAL) : Reply.redirect("/login"))) {
            var outcome = run(program, new RecordingOutput(), plan, target, gateway.url());
            assertThat(outcome.code()).contains(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
            assertThat(outcome.refusal().orElseThrow().arguments()).contains("302");
            assertThat(gateway.requests()).hasSize(1);
        }
        assertNothingLeftBehind(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8925")
    @DisplayName("CMP-11: every download names the version of ledger-cli; a server of another major version that refuses it is CLIENT_VERSION_UNSUPPORTED with the address, the version of ledger-cli and the major version of the server")
    @Test
    void aServerOfAnotherMajorVersionIsToldAsSuch(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        String current = org.veridger.attestation.ProductVersion.current().text();
        byte[] problem = "{\"type\":\"about:blank\",\"status\":400,\"code\":\"CLIENT_VERSION_UNSUPPORTED\",\"serverMajor\":16}"
                .getBytes(StandardCharsets.UTF_8);
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(400, problem))) {
            RecordingOutput output = new RecordingOutput();
            var outcome = run(program, output, plan, target, server.url());
            assertThat(outcome.code()).contains(ClientErrorCode.CLIENT_VERSION_UNSUPPORTED);
            assertThat(outcome.refusal().orElseThrow().arguments()).hasSize(3).endsWith(current, "16")
                    .first().asString().startsWith(server.url());
            assertThat(server.requests()).singleElement().satisfies(request -> assertThat(request.headers())
                    .containsEntry("x-veridger-client-version", current));
        }
        byte[] noMajor = "{\"code\":\"CLIENT_VERSION_UNSUPPORTED\"}".getBytes(StandardCharsets.UTF_8);
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(400, noMajor))) {
            var outcome = run(program, new RecordingOutput(), plan, target, server.url());
            assertThat(outcome.refusal().orElseThrow().arguments()).hasSize(3).endsWith(current, "-");
        }
        assertNothingLeftBehind(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8926")
    @DisplayName("ATA-046: a server failure or an unreachable server is a failed transfer")
    @Test
    void aServerFailureOrAnUnreachableServerIsAFailedTransfer(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        String closed;
        try (TransferTestServer broken = TransferTestServer.start(_ -> Reply.of(500, new byte[0]))) {
            assertThat(run(program, new RecordingOutput(), plan, target, broken.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
        }
        try (TransferTestServer gone = TransferTestServer.start(_ -> Reply.of(200, ORIGINAL))) {
            closed = gone.url();
        }
        assertThat(run(program, new RecordingOutput(), plan, target, closed).code())
                .contains(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
        assertNothingLeftBehind(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8927")
    @Test
    void aConnectionThatEndsBeforeTheDeclaredLengthIsAFailedTransferThatLeavesNoFile(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.truncated(ORIGINAL))) {
            assertThat(run(program, new RecordingOutput(), plan, target, server.url()).code())
                    .contains(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
        }
        assertNothingLeftBehind(target);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8928")
    @DisplayName("ATA-046: an oauth option and an unusable url are refused")
    @Test
    void anOauthOptionAndAnUnusableUrlAreRefused(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        assertThat(program.run(new RecordingOutput(), "attachments-download",
                "--plan=" + plan, "--out=" + target, "--oauth").code()).contains(ErrorCode.UNKNOWN_OPTION);
        for (String url : new String[] {"ftp://example.test", "http://user:secret@example.test", "http://example.test?a=b",
                "http://example.test#fragment", "example.test", "not a url", "https:///missing-host", "http:/missing-host"}) {
            assertThat(run(program, new RecordingOutput(), plan, target, url).code())
                    .contains(ErrorCode.INVALID_OPTION_VALUE);
        }
        assertThat(target).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9685")
    @Test
    @DisplayName("a plan or an output folder reached through a link or a junction is refused before any transfer, and nothing "
            + "is written behind the link")
    void aPlanOrAnOutputBehindALinkIsRefused(OpenCli program) throws Exception {
        Path outside = Files.createDirectories(directory.resolve("outside"));
        Path link = directory.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);
        Path plan = plan();
        Files.copy(plan, outside.resolve("download.json"));

        Outcome linkedOut = withoutServer(program, plan, link.resolve("original.txt"));
        assertThat(linkedOut.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        assertThat(linkedOut.refusal().orElseThrow().arguments()).anyMatch(argument -> argument.contains("through a link"));
        Outcome linkedPlan = withoutServer(program, link.resolve("download.json"), directory.resolve("original.txt"));
        assertThat(linkedPlan.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        try (var files = Files.list(outside)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList()).containsExactly("download.json");
        }
        assertThat(directory.resolve("original.txt")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8929")
    @Test
    void withoutAnUrlTheLocalServerIsTried(OpenCli program) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        var outcome = program.run(new RecordingOutput(), "attachments-download",
                "--plan=" + plan, "--out=" + target);
        assertThat(outcome.code()).isNotEmpty();
        assertThat(outcome.refusal().orElseThrow().arguments())
                .anyMatch(argument -> argument.startsWith("http://127.0.0.1:"));
        assertThat(target).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8930")
    @Test
    void rejectsMalformedPlansAndUnexpectedOperands(OpenCli program) throws Exception {
        Path target = directory.resolve("original.txt");
        Path plan = directory.resolve("download.json");
        assertThat(program.run(new RecordingOutput(),
                "attachments-download", "unexpected", "--plan=" + plan, "--out=" + target).code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(withoutServer(program, plan, target).code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        String sha = Sha256.ofBytes(ORIGINAL).hex();
        int size = ORIGINAL.length;
        // each plan with fields breaks one rule and holds to the others
        String[] invalid = {
                "null", "{", "{}",
                mapper.writeValueAsString(Map.of("sha256", sha, "downloadTicket", TICKET)),
                mapper.writeValueAsString(Map.of("size", -1, "sha256", sha, "downloadTicket", TICKET)),
                mapper.writeValueAsString(Map.of("size", size, "downloadTicket", TICKET)),
                mapper.writeValueAsString(Map.of("size", size, "sha256", "invalid", "downloadTicket", TICKET)),
                mapper.writeValueAsString(Map.of("size", size, "sha256", sha)),
                mapper.writeValueAsString(Map.of("size", size, "sha256", sha, "downloadTicket", "a")),
                mapper.writeValueAsString(Map.of("size", size, "sha256", sha, "downloadTicket", "a".repeat(2049) + ".b"))
        };
        for (String body : invalid) {
            Files.writeString(plan, "﻿" + body);
            assertThat(withoutServer(program, plan, target).code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        }
        assertThat(target).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9686")
    @Test
    void rejectsPlanWithInvalidUtf8Bytes(OpenCli program) throws Exception {
        Path target = directory.resolve("original.txt");
        Path plan = directory.resolve("invalid-utf8.json");
        Files.write(plan, new byte[] { '{', (byte) 0xFF, (byte) 0xFE, '}' });

        Outcome outcome = withoutServer(program, plan, target);

        assertThat(outcome.code()).contains(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
        assertThat(outcome.refusal().orElseThrow().getCause()).isInstanceOf(CharacterCodingException.class);
        assertThat(outcome.refusal().orElseThrow().arguments()).contains("file is not valid UTF-8");
        assertNothingLeftBehind(target);
    }

    private void assertNothingLeftBehind(Path target) throws Exception {
        assertThat(target).doesNotExist();
        try (var files = Files.list(directory)) {
            assertThat(files.toList()).noneMatch(path -> path.getFileName().toString().endsWith(".part"));
        }
    }

    private static Outcome withoutServer(OpenCli program, Path plan, Path target) {
        return program.run(new RecordingOutput(),
                "attachments-download", "--plan=" + plan, "--out=" + target);
    }

    private Path plan() throws Exception {
        Path plan = directory.resolve("download.json");
        return Files.writeString(plan, mapper.writeValueAsString(Map.of("fileName", "../unexpected.txt",
                "downloadTicket", TICKET, "size", ORIGINAL.length, "sha256", Sha256.ofBytes(ORIGINAL).hex())));
    }

    private Outcome run(Cli cli, RecordingOutput output, Path plan, Path target, String url) {
        return cli.run(directory.resolve("secrets"), output, "attachments-download", "--plan=" + plan,
                "--out=" + target, "--url=" + url);
    }

    /** A further line, or one that is refused: it needs no start of the application of its own. */
    private static Outcome run(OpenCli program, RecordingOutput output, Path plan, Path target, String url) {
        return program.run(output, "attachments-download", "--plan=" + plan, "--out=" + target, "--url=" + url);
    }
}
