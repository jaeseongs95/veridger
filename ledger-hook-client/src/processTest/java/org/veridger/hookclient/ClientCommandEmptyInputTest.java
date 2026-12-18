// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.ProcessAccount;

/**
 * A call of a host whose input is empty or blank: the answer of the hook is silence, and the light client gives it without the
 * resident program (it starts none and asks none).
 */
class ClientCommandEmptyInputTest {

    /** Inputs that are blank: nothing, or nothing but spaces, tabs and line ends. */
    private static final List<String> BLANK = List.of("", " ", "\t", "\r\n", " \t\r\n \n");

    /** Inputs that are not blank, among them characters that other rules count as white space. */
    private static final List<byte[]> NOT_BLANK = List.of("{}".getBytes(StandardCharsets.UTF_8),
            " x".getBytes(StandardCharsets.UTF_8), new byte[] {'\f'}, new byte[] {0x0B}, new byte[] {0},
            new byte[] {(byte) 0xC2, (byte) 0xA0}, new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
            " \n\u3000".getBytes(StandardCharsets.UTF_8));

    private static Path currentJavaExecutable() {
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    private static HookCall call(List<String> arguments, String stdin) {
        return new HookCall(arguments, stdin.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("HEI-05 a call of a host (claude, codex, antigravity) with an empty or blank input is answered by silence; any other input, a word of another spelling, host-key, start, stop, more words or none is not")
    void onlyABlankCallOfAHostIsAnsweredBySilence() {
        assertThat(HookCall.HOST_WORDS).containsExactly("claude", "codex", "antigravity");
        for (String host : HookCall.HOST_WORDS) {
            for (String blank : BLANK) {
                assertThat(call(List.of(host), blank).answeredBySilence()).as(host + " " + blank.length() + " blanks").isTrue();
            }
            for (byte[] input : NOT_BLANK) {
                assertThat(new HookCall(List.of(host), input).answeredBySilence()).as(host + " " + Arrays.toString(input)).isFalse();
            }
            assertThat(call(List.of(host, "extra"), "").answeredBySilence()).as(host + " and another word").isFalse();
        }
        for (List<String> words : List.of(List.<String>of(), List.of("Claude"), List.of("CODEX"), List.of("gemini"),
                List.of("host-key", "ledger"), List.of("start"), List.of("stop"), List.of(""))) {
            assertThat(call(words, "").answeredBySilence()).as(words.toString()).isFalse();
        }
    }

    @Test
    @DisplayName("HEI-06 the light client answers an empty or blank call of each host with exit 0 and not one byte on stdout or stderr, and starts no resident program for it (no state, no log, no copy of the program); the same client with an input that is not blank does start the program")
    void aBlankCallStartsNoProgram(@TempDir Path dir) throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path tmp = Files.createDirectories(dir.resolve("tmp"));
        Path keyDir = dir.resolve("keys");
        Path clientJar = ResidentLauncherLifecycleTest.createStubJar(dir, StartRecordingStub.class);
        ClientEnvironment environment = new ClientEnvironment(home.toString(), ProcessAccount.name().orElse(""),
                keyDir.toString(), currentJavaExecutable(), tmp, clientJar);
        StateFolder state = StateFolder.locate(environment.userHome(), environment.keyFolderText());
        ClientCommand command = new ClientCommand(HookClient.of(environment));
        try {
            for (String host : HookCall.HOST_WORDS) {
                for (String blank : BLANK) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ByteArrayOutputStream err = new ByteArrayOutputStream();
                    int exit = command.run(new String[] {host}, new ByteArrayInputStream(blank.getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
                    assertThat(exit).as(host).isZero();
                    assertThat(out.toByteArray()).as(host + " stdout").isEmpty();
                    assertThat(err.toString(StandardCharsets.UTF_8)).as(host + " stderr").isEmpty();
                }
            }
            assertThat(state.directory()).as("no state folder, no log, no address").doesNotExist();
            assertThat(home.resolve(".veridger")).as("no copy of the program").doesNotExist();

            // the control: the same client with an input that is not blank starts the program (the stub records it and ends)
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int exit = command.run(new String[] {"codex"}, new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertThat(exit).isEqualTo(2);
            assertThat(err.toString(StandardCharsets.UTF_8)).contains("the resident hook program ended while starting");
            assertThat(state.directory().resolve(StartRecordingStub.MARKER)).as("the program was started").isRegularFile();
        } finally {
            ResidentLauncherLifecycleTest.awaitRuntimeCleanup(home);
        }
    }

    /** A resident program that records that it was started, in its state folder, and ends at once. */
    public static final class StartRecordingStub {

        static final String MARKER = "stub-started";

        public static void main(String[] args) throws IOException {
            Files.writeString(Path.of(args[1]).resolve(MARKER), "started", StandardCharsets.UTF_8);
        }
    }
}
