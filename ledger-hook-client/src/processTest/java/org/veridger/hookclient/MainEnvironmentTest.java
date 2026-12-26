// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.CommandOutput;
import org.veridger.files.ProcessAccount;
import org.veridger.testing.ChildJvm;

/** Process-environment and CLI entry-point error contract tests for {@link Main}. */
@VeridgerKind("CLI")
class MainEnvironmentTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1421")
    @Test
    @DisplayName("Main environment populates home, process account, java executable, temp folder, and client code location")
    void environmentPopulatesExpectedFields() throws URISyntaxException {
        ClientEnvironment env = Main.environment();

        assertThat(env.userHome()).isNotBlank();
        assertThat(Path.of(env.userHome())).isAbsolute();
        assertThat(env.userName()).isEqualTo(ProcessAccount.name().orElse(""));
        assertThat(env.java()).isAbsolute().isRegularFile();
        assertThat(env.temporary()).isAbsolute();
        assertThat(env.clientJar()).isAbsolute();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1422")
    @Test
    @DisplayName("Main process exits with code 2 and writes availability error to stderr when resident jar is absent beside client location")
    void mainSubprocessExitsTwoWhenResidentJarMissing() throws IOException, InterruptedException, URISyntaxException {
        ClientEnvironment env = Main.environment();
        Process child = new ProcessBuilder(
                env.java().toString(),
                "-XX:+UseSerialGC",
                "-Xmx64m",
                "-cp", System.getProperty("java.class.path"),
                Main.class.getName(),
                "stop")
                .start();
        try {
            child.getOutputStream().close();
            byte[] stdout = child.getInputStream().readAllBytes();
            byte[] stderr = child.getErrorStream().readAllBytes();
            assertThat(child.waitFor(20, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isEqualTo(2);
            assertThat(stdout).isEmpty();
            String errText = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(stderr)).toString();
            assertThat(errText).startsWith("ledger: the hook program is not available: ").endsWith("\n");
        } finally {
            child.destroyForcibly();
        }
    }

    /** Writes as {@link Main} does where there is no terminal. */
    static final class Writer {

        static void main() {
            CommandOutput.on(System.err, null).print("한글");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1682")
    @Test
    @DisplayName("a message of the client is UTF-8 where it runs without a terminal, also under a Java that was given another default encoding")
    void theMessagesAreUtf8WhateverTheDefaultIs(@TempDir Path dir) throws IOException, InterruptedException {
        Process child = ChildJvm.of(dir, Writer.class, List.of("-Dfile.encoding=MS949")).start();
        try {
            child.getOutputStream().close();
            assertThat(child.getErrorStream().readAllBytes()).isEqualTo("한글".getBytes(StandardCharsets.UTF_8));
            assertThat(child.waitFor(60, TimeUnit.SECONDS)).isTrue();
        } finally {
            child.destroyForcibly();
        }
    }
}
