// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.Client;
import org.veridger.hook.install.HookInstallEnvironment.CommandStyle;
import org.veridger.hook.install.HookInstallEnvironment.SmokeResult;
import org.veridger.testing.HostShells;

/** Each stored form of the hook command, run by the shell of its host with a jar in a folder whose name is hard to quote. */
@VeridgerKind("CLI")
class HostHookCommandProcessTest {

    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final int EXIT_CODE = 7;

    private static final ThreadFactory READERS = Thread.ofPlatform().daemon().factory();

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1469")
    @Test
    @DisplayName("PowerShell starts the jar of the path with the name of the host and passes its exit code on")
    void powerShell() throws Exception {
        Path powerShell = HostShells.findPowerShellExe().orElse(null);
        Assumptions.assumeTrue(powerShell != null, "needs Windows PowerShell");
        Path jar = jarIn("it's ‘a’ $HOME & (b) %PATH%");
        HostHookCommand command = HostHookCommand.forHost(CommandStyle.WINDOWS_SHELLS, java(), jar.toString(), Client.CODEX);

        assertStarted(List.of(powerShell.toString(), "-NoProfile", "-NonInteractive", "-Command", command.command()), Client.CODEX);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1470")
    @Test
    @DisplayName("cmd.exe starts the jar of the path with the name of the host and passes its exit code on")
    void cmd() throws Exception {
        Path cmd = HostShells.findCmdExe().orElse(null);
        Assumptions.assumeTrue(cmd != null, "needs cmd.exe");
        Path jar = jarIn("it's $HOME & (b) ^c");
        HostHookCommand command = HostHookCommand.forHost(
                CommandStyle.WINDOWS_SHELLS, java(), jar.toString(), Client.ANTIGRAVITY);
        Path batch = Files.writeString(temp.resolve("host.cmd"), "@" + command.command() + "\r\n", StandardCharsets.US_ASCII);

        assertStarted(List.of(cmd.toString(), "/d", "/c", batch.toString()), Client.ANTIGRAVITY);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1471")
    @Test
    @DisplayName("sh starts the jar of the path with the name of the host and passes its exit code on")
    void posixShell() throws Exception {
        Path shell = HostShells.findPosixShell().orElse(null);
        Assumptions.assumeTrue(shell != null, "needs /bin/sh");
        Path jar = jarIn("it's $HOME & (b) `c` \"d\"");
        HostHookCommand command = HostHookCommand.forHost(CommandStyle.POSIX_SHELL, java(), jar.toString(), Client.CODEX);

        assertStarted(List.of(shell.toString(), "-c", command.command()), Client.CODEX);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1472")
    @Test
    @DisplayName("the call without a shell starts the same jar")
    void withoutShell() throws Exception {
        assertStarted(HostHookCommand.call(java(), jarIn("it's $HOME & (b)").toString(), Client.CLAUDE), Client.CLAUDE);
    }

    private static void assertStarted(List<String> command, Client client) throws Exception {
        SmokeResult result = SystemHookAutostart.runSmokeCommand(command, "event", LIMIT, READERS);
        assertThat(result.stdout().strip()).as(result.stderr()).isEqualTo("started " + client.argument() + " event");
        assertThat(result.exitCode()).isEqualTo(EXIT_CODE);
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private Path jarIn(String folder) throws IOException {
        Path jar = Files.createDirectories(temp.resolve(folder)).resolve("ledger-client-hook.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, Hook.class.getName());
        String entry = Hook.class.getName().replace('.', '/') + ".class";
        try (InputStream content = Objects.requireNonNull(Hook.class.getClassLoader().getResourceAsStream(entry));
                OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file, manifest)) {
            out.putNextEntry(new JarEntry(entry));
            content.transferTo(out);
            out.closeEntry();
        }
        return jar;
    }

    /** Stands for the hook: prints its arguments and its input. */
    static final class Hook {
        static void main(String[] args) throws IOException {
            String input = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(System.in.readAllBytes())).toString();
            System.out.println("started " + String.join(",", args) + " " + input.strip());
            System.exit(7);
        }
    }
}
