// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.testing.ChildProcesses;

/** The file of a ticket on a file system with named pipes, which only a program of the host can make. */
@VeridgerKind("CLI")
class TicketSourcePipeTest {

    /** Only keeps a read that waits for a writer from hanging the build. */
    private static final Duration HANG = Duration.ofSeconds(60);

    @TempDir
    Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1677")
    @RequiresPosixPermissions
    @Test
    @DisplayName("a named pipe is refused as no regular file at once, and is not waited for; a link to a file with a ticket is read")
    void aPipeIsRefusedInsteadOfWaitedFor() throws Exception {
        Path pipe = folder.resolve("ticket.pipe");
        try (ChildProcesses children = new ChildProcesses()) {
            Process made = children.start(new ProcessBuilder("mkfifo", pipe.toString()).inheritIO());
            assertThat(made.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(made.exitValue()).isZero();
        }
        Path link = Files.createSymbolicLink(folder.resolve("ticket.link"), Files.writeString(folder.resolve("ticket.txt"), "a.b\n"));

        assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> TicketSource.read(Calls.silent(), pipe.toString()))
                .isInstanceOfSatisfying(UsageException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(refused.arguments()).contains("not a regular file");
                }));
        assertThat(TicketSource.read(Calls.silent(), link.toString())).isEqualTo("a.b");
    }
}
