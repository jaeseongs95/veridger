// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith({ CliExtension.class, EnglishMessages.class })
class AttachmentsDownloadCommandTest {

    private static final String BEARER = "download-test-bearer-0000";
    private static final String TICKET = "example-ticket.fixture-signature";
    private static final byte[] ORIGINAL = "private bytes for the agent's file".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path directory;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void savesOnlyTheVerifiedOriginalAndPreservesAnExistingFile(Cli cli) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server(200, ORIGINAL, requests);
        try {
            RecordingOutput saved = new RecordingOutput();
            assertThat(run(cli, saved, plan, target, server).exitCode()).isZero();
            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
            assertThat(mapper.readTree(saved.info()).path("path").asString()).isEqualTo(target.toString());
            assertThat(saved.info()).doesNotContain("private bytes", TICKET, BEARER);
            assertThat(run(cli, new RecordingOutput(), plan, target, server).code())
                    .contains(ErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(requests.get()).isEqualTo(1);
            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(FailureMode.class)
    void aFailedDownloadDoesNotLeaveAFileOrPrintThePayload(FailureMode mode, Cli cli) throws Exception {
        byte[] response = switch (mode) {
            case CORRUPT -> new byte[ORIGINAL.length];
            case SHORT -> new byte[1];
            case LONG -> new byte[ORIGINAL.length + 1];
            case DENIED, MISSING -> ORIGINAL;
        };
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        int status = switch (mode) {
            case DENIED -> 403;
            case MISSING -> 404;
            default -> 200;
        };
        HttpServer server = server(status, response, new AtomicInteger());
        try {
            RecordingOutput failed = new RecordingOutput();
            assertThat(run(cli, failed, plan, target, server).exitCode()).isNotZero();
            assertThat(failed.info()).doesNotContain("private bytes", TICKET, BEARER);
            assertThat(target).doesNotExist();
            try (var files = Files.list(directory)) {
                assertThat(files.toList()).noneMatch(path -> path.getFileName().toString().endsWith(".part"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMalformedPlansAndUnexpectedOperands(Cli cli) throws Exception {
        Path target = directory.resolve("original.txt");
        Path plan = directory.resolve("download.json");
        assertThat(cli.run(directory.resolve("secrets"), null, new RecordingOutput(),
                "attachments-download", "unexpected", "--plan=" + plan, "--out=" + target).code())
                .contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(withoutServer(cli, plan, target).code()).contains(ErrorCode.ATTACHMENTS_FILE_INVALID);
        String sha = Sha256.ofBytes(ORIGINAL).hex();
        String[] invalid = {
                "null", "{", "{}", "{\"size\":-1}",
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length)),
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length, "sha256", "invalid")),
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length, "sha256", sha)),
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length, "sha256", sha, "downloadTicket", "a")),
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length, "sha256", sha, "downloadTicket", "a".repeat(2049)))
        };
        for (String body : invalid) {
            Files.writeString(plan, "\uFEFF" + body);
            assertThat(withoutServer(cli, plan, target).code()).contains(ErrorCode.ATTACHMENTS_FILE_INVALID);
        }
        assertThat(target).doesNotExist();
    }

    private CliExtension.Outcome withoutServer(Cli cli, Path plan, Path target) {
        return cli.run(directory.resolve("secrets"), null, new RecordingOutput(),
                "attachments-download", "--plan=" + plan, "--out=" + target);
    }

    private Path plan() throws Exception {
        Path plan = directory.resolve("download.json");
        return Files.writeString(plan, mapper.writeValueAsString(Map.of("fileName", "../unexpected.txt",
                "downloadTicket", TICKET, "size", ORIGINAL.length, "sha256", Sha256.ofBytes(ORIGINAL).hex())));
    }

    private CliExtension.Outcome run(Cli cli, RecordingOutput output, Path plan, Path target, HttpServer server) {
        return cli.withArguments("--ledger.mcp.token=" + BEARER).run(directory.resolve("secrets"), null, output,
                "attachments-download", "--plan=" + plan, "--out=" + target,
                "--url=http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
    }

    private static HttpServer server(int status, byte[] body, AtomicInteger requests) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/attachments/download", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                boolean allowed = Objects.equals("Bearer " + BEARER, exchange.getRequestHeaders().getFirst("Authorization"))
                        && TICKET.equals(exchange.getRequestHeaders().getFirst("X-Veridger-Download"));
                if (!allowed) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return server;
    }

    private enum FailureMode {
        CORRUPT, SHORT, LONG, DENIED, MISSING
    }
}
