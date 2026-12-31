// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import org.springframework.core.task.SimpleAsyncTaskExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.CommandLines;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code attachments-download} gives up a body that stops flowing after its idle time. The server of the test goes silent
 * until the test ends, so the only way the download can end is its own idle time: a download that waited for the server would
 * never return (the bound of 60 s only keeps such a defect from hanging the build).
 */
@VeridgerKind("INT")
class AttachmentsDownloadIdleTest {

    private static final byte[] ORIGINAL = "private bytes for the agent's file".getBytes(StandardCharsets.UTF_8);
    private static final String TICKET = "example-ticket.fixture-signature";

    @TempDir
    Path directory;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9109")
    @Test
    @DisplayName("WCL-20 a body that stops flowing is given up after the idle time: a failed transfer, the part file is removed")
    void aStalledBodyIsGivenUpAndLeavesNoFile() throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        Path plan = Files.writeString(directory.resolve("download.json"), mapper.writeValueAsString(Map.of(
                "fileName", "unexpected.txt", "downloadTicket", TICKET, "size", ORIGINAL.length,
                "sha256", Sha256.ofBytes(ORIGINAL).hex())));
        Path target = directory.resolve("agent copy.txt");
        DownloadClient downloads = new DownloadClient(new TransferEndpoint(new InstallDefaults(new PackagedSeed())),
                new TransferHttp(mapper, HttpConnections.clientOfThisProcess(), TransferHttp.busyWaits()), Duration.ofMillis(200),
                new SimpleAsyncTaskExecutor());
        AttachmentsDownloadCommand command = new AttachmentsDownloadCommand(downloads, mapper);

        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.stalled(ORIGINAL))) {
            DefaultApplicationArguments arguments = new DefaultApplicationArguments("--plan=" + plan, "--out=" + target,
                    "--url=" + server.url());
            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertThatThrownBy(() -> CommandLines.run(command, List.of(), arguments, Calls.silent()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.getCause()).isInstanceOf(SocketTimeoutException.class)
                                .hasCauseInstanceOf(TimeoutException.class);
                    }));
        }
        assertThat(target).doesNotExist();
        try (var files = Files.list(directory)) {
            assertThat(files.toList()).noneMatch(path -> path.getFileName().toString().endsWith(".part"));
        }
    }
}
