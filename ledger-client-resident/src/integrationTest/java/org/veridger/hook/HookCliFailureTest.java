// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKeyStore;
import tools.jackson.databind.JsonNode;

/**
 * HK-057: what the command does when a stream of the host fails. Every outcome is an exit code and no exception: a stdin
 * that cannot be read, or an output that cannot be written (the host closed its pipe), is exit 2, and the command that
 * prints the public key of a host key does not leave a half answer as success.
 */
@VeridgerKind("INT")
class HookCliFailureTest {

    private static final Instant NOW = Instant.parse("2026-11-11T09:00:00Z");

    private static HookCli cli(Path keys) {
        JsonCodec codec = HookContext.bean(JsonCodec.class);
        HostDialects dialects = HookContext.bean(HostDialects.class);
        HostKeyStore store = TestStores.open(keys);
        HookCli cli;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JsonCodec.class, () -> codec);
            context.registerBean(HostDialects.class, () -> dialects);
            context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
            context.registerBean(HostKeyStore.class, () -> store);
            context.register(LedgerHook.class, HookCli.class);
            context.refresh();
            cli = context.getBean(HookCli.class);
        }
        return cli;
    }

    private static final class BrokenOutput extends OutputStream {

        @Override
        public void write(int b) throws IOException {
            throw new IOException("the host closed the pipe");
        }
    }

    private static final class BrokenInput extends InputStream {

        @Override
        public int read() throws IOException {
            throw new IOException("the host closed its stdin");
        }
    }

    private static byte[] event() {
        ClaudeHost claude = new ClaudeHost();
        JsonNode input = Json.of("{\"operationKey\":\"k-1\"}");
        return claude.event(claude.toolName("issue_save"), input);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9353")
    @Test
    @DisplayName("HK-057 a stdin that cannot be read is exit 2 with nothing on stdout and on stderr (the failure is logged, not printed), and no key is created")
    void unreadableStdinIsExit2(@TempDir Path temp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = cli(temp.resolve("keys")).run(new String[] {"claude"}, new BrokenInput(), out, err);
        assertThat(exit).isEqualTo(2);
        assertThat(out.size()).isZero();
        assertThat(err.size()).isZero();
        assertThat(temp.resolve("keys")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9354")
    @Test
    @DisplayName("HK-057 an answer that cannot be written to stdout is exit 2, not an exception")
    void unwritableAnswerIsExit2(@TempDir Path temp) {
        int exit = cli(temp.resolve("keys")).run(new String[] {"claude"}, new ByteArrayInputStream(event()),
                new BrokenOutput(), new ByteArrayOutputStream());
        assertThat(exit).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9355")
    @Test
    @DisplayName("HK-057 the three lines of host-key that cannot be written to stdout are exit 2, not an exception")
    void unwritableKeyLinesAreExit2(@TempDir Path temp) {
        int exit = cli(temp.resolve("keys")).run(new String[] {"host-key", "ledger"}, new ByteArrayInputStream(new byte[0]),
                new BrokenOutput(), new ByteArrayOutputStream());
        assertThat(exit).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9356")
    @Test
    @DisplayName("HK-057 a message of a usage error that cannot be written to stderr is exit 2, not an exception")
    void unwritableMessageIsExit2(@TempDir Path temp) {
        int exit = cli(temp.resolve("keys")).run(new String[] {"host-key"}, new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), new BrokenOutput());
        assertThat(exit).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9357")
    @Test
    @DisplayName("HK-057 host-key does not read stdin: a stdin that cannot be read changes nothing for it")
    void hostKeyIgnoresStdin(@TempDir Path temp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = cli(temp.resolve("keys")).run(new String[] {"host-key", "ledger"}, new BrokenInput(), out,
                new ByteArrayOutputStream());
        assertThat(exit).isZero();
        assertThat(out.toString(java.nio.charset.StandardCharsets.UTF_8)).startsWith("server: ledger\npublic-key: ");
    }
}
