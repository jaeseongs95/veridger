// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.McpTestServer;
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

    @ParameterizedTest(name = "namespace={0}")
    @ValueSource(strings = {"", "ledger_"})
    void savesTheVerifiedOriginalThroughDirectOrPortalPrefixedTools(String prefix, Cli cli) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        AtomicInteger requests = new AtomicInteger();
        try (McpTestServer server = server(prefix, FailureMode.OK, requests)) {
            RecordingOutput saved = new RecordingOutput();
            assertThat(run(cli, saved, plan, target, server).exitCode()).isZero();
            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
            assertThat(mapper.readTree(saved.info()).path("path").asString()).isEqualTo(target.toString());
            assertThat(saved.info()).doesNotContain("private bytes", TICKET, BEARER);
            assertThat(run(cli, new RecordingOutput(), plan, target, server).code())
                    .contains(ErrorCode.ATTACHMENTS_FILE_INVALID);
            assertThat(requests.get()).isEqualTo(1);
            assertThat(Files.readAllBytes(target)).isEqualTo(ORIGINAL);
        }
    }

    @ParameterizedTest
    @EnumSource(value = FailureMode.class, names = "OK", mode = EnumSource.Mode.EXCLUDE)
    void aFailedDownloadDoesNotLeaveAFileOrPrintThePayload(FailureMode mode, Cli cli) throws Exception {
        Path plan = plan();
        Path target = directory.resolve("agent copy.txt");
        try (McpTestServer server = server("", mode, new AtomicInteger())) {
            RecordingOutput failed = new RecordingOutput();
            assertThat(run(cli, failed, plan, target, server).exitCode()).isNotZero();
            assertThat(failed.info()).doesNotContain("private bytes", TICKET, BEARER);
            assertThat(target).doesNotExist();
            try (var files = Files.list(directory)) {
                assertThat(files.toList()).noneMatch(path -> path.getFileName().toString().endsWith(".part"));
            }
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
                mapper.writeValueAsString(Map.of("size", ORIGINAL.length, "sha256", sha,
                        "downloadTicket", "a".repeat(2049)))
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

    private CliExtension.Outcome run(Cli cli, RecordingOutput output, Path plan, Path target, McpTestServer server) {
        return cli.withArguments("--ledger.mcp.token=" + BEARER).run(directory.resolve("secrets"), null, output,
                "attachments-download", "--plan=" + plan, "--out=" + target, "--url=" + server.url());
    }

    private McpTestServer server(String prefix, FailureMode mode, AtomicInteger requests) throws Exception {
        Path base = Files.createDirectories(directory.resolve("tomcat-" + prefix.length() + "-" + mode));
        return McpTestServer.start(base, BEARER, specification -> {
            if (mode == FailureMode.MISSING) {
                specification.toolCall(Tool.builder("other_tool", Map.of("type", "object")).build(),
                        (exchange, request) -> CallToolResult.builder().addTextContent("unused").build());
                return;
            }
            Tool tool = Tool.builder(prefix + "artifact_download_chunk", Map.of("type", "object")).build();
            specification.toolCall(tool, (exchange, request) -> {
                requests.incrementAndGet();
                assertThat(request.arguments().get("downloadTicket")).isEqualTo(TICKET);
                assertThat(request.arguments().get("offsetBytes")).isEqualTo(0);
                if (mode == FailureMode.DENIED) {
                    return CallToolResult.builder().isError(true).addTextContent("DOWNLOAD_DENIED").build();
                }
                byte[] bytes = switch (mode) {
                    case OK -> ORIGINAL;
                    case CORRUPT -> new byte[ORIGINAL.length];
                    case SHORT -> new byte[] {1};
                    case LONG -> new byte[ORIGINAL.length + 1];
                    case DENIED, MISSING -> throw new IllegalStateException("handled before payload");
                };
                Map<String, Object> envelope = Map.of("ok", true,
                        "data", Map.of("offsetBytes", 0L, "totalBytes", (long) ORIGINAL.length,
                                "size", bytes.length, "data", Base64.getEncoder().encodeToString(bytes)));
                return CallToolResult.builder().structuredContent(envelope)
                        .addTextContent(mapper.writeValueAsString(envelope)).build();
            });
        });
    }

    private enum FailureMode {
        OK,
        CORRUPT,
        SHORT,
        LONG,
        DENIED,
        MISSING
    }
}
