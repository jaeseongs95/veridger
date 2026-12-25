// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.KeyBlock;
import org.veridger.attestation.PublicKeys;
import org.veridger.hook.keys.KeyFolder;
import tools.jackson.databind.JsonNode;

/** HK-028 (where the key folder is), HK-029 (the host-key command) and HK-020 (the words of the command line). */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class HostKeyCommandTest {

    /** The key of a server knows no host (ArchitectureTest): one host stands for the three. */
    private static final HostScenario HOST = new ClaudeHost();

    private static final String SERVER = "ledger";
    /** An absolute folder of this machine: the key folder is a {@link Path} now, and only an absolute one is usable. */
    private static final Path BASE = Path.of("").toAbsolutePath();

    // ---- HK-028: the key folder ----

    /** The value of {@code LEDGER_HOOK_KEY_DIR}, the value of {@code user.home} and the folder that is resolved. */
    static Stream<Arguments> folderCases() {
        String keyDir = BASE.resolve("key-dir").toString();
        String homeDir = BASE.resolve("home-dir").toString();
        KeyFolder inHome = new KeyFolder.Usable(BASE.resolve("home-dir").resolve(".veridger").resolve("host-keys"));
        KeyFolder none = new KeyFolder.Unconfigured();
        return Stream.of(
                Arguments.argumentSet("variable set", keyDir, homeDir, new KeyFolder.Usable(BASE.resolve("key-dir"))),
                Arguments.argumentSet("variable set, no home", keyDir, null, new KeyFolder.Usable(BASE.resolve("key-dir"))),
                Arguments.argumentSet("variable not set", null, homeDir, inHome),
                Arguments.argumentSet("variable empty", "", homeDir, inHome),
                Arguments.argumentSet("variable blank", "  \t", homeDir, inHome),
                Arguments.argumentSet("neither", null, null, none),
                Arguments.argumentSet("blank both", " ", " ", none));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1349")
    @ParameterizedTest
    @MethodSource("folderCases")
    @DisplayName("HK-028 / HK-048 the key folder is LEDGER_HOOK_KEY_DIR if set and not blank, otherwise <user.home>/.veridger/host-keys; neither: no folder is named")
    void resolvesTheKeyFolder(String variable, String home, KeyFolder expected) {
        assertThat(KeyFolder.resolve(variable, home)).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1350")
    @ParameterizedTest
    @ValueSource(strings = {"keys", "./keys", "../keys", "~/keys", "keys/.."})
    @DisplayName("HK-028 / HK-048 a relative value of the variable is a Path that is not usable (Rejected), never resolved against the working directory")
    void aRelativeFolderIsRejected(String relative) {
        assertThat(KeyFolder.resolve(relative, "ignored")).isInstanceOf(KeyFolder.Rejected.class);
        assertThat(KeyFolder.of(Path.of(relative))).isInstanceOf(KeyFolder.Rejected.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1351")
    @Test
    @DisplayName("HK-028 / HK-048 a value that is no path at all is Rejected with the reason as cause, not an exception of the resolution")
    void aTextThatIsNoPathIsRejected() {
        KeyFolder folder = KeyFolder.resolve("bad\u0000path", "ignored");
        assertThat(folder).isInstanceOf(KeyFolder.Rejected.class);
        assertThat(((KeyFolder.Rejected) folder).cause()).isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1352")
    @Test
    @DisplayName("HK-028 a blank folder text names no folder, and a null folder is refused")
    void aBlankTextNamesNoFolder() {
        assertThat(KeyFolder.of(null, List.of())).isInstanceOf(KeyFolder.Unconfigured.class);
        assertThat(KeyFolder.of(" ", List.of())).isInstanceOf(KeyFolder.Unconfigured.class);
        assertThat(KeyFolder.of(BASE.toString(), List.of("a", "b"))).isEqualTo(new KeyFolder.Usable(BASE.resolve("a").resolve("b")));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new KeyFolder.Usable(Path.of("relative")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- HK-029: the host-key command ----

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory on every JVM", e);
        }
    }

    /** The three lines of a successful answer (server, public key, fingerprint); fails if stdout has any other shape. */
    private static List<String> threeLines(Run run) {
        assertThat(run.out()).endsWith("\n");
        String[] parts = run.out().split("\n", -1);
        assertThat(parts).as("three lines and the end of the last one").hasSize(4);
        assertThat(parts[3]).isEmpty();
        return List.of(parts[0], parts[1], parts[2]);
    }

    private static String privateKeyText(Path file) throws IOException {
        return Files.readAllLines(file).stream().filter(line -> line.startsWith("private-key=")).findFirst()
                .orElseThrow(() -> new AssertionError("no private-key line in the key file")).substring("private-key=".length());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1354")
    @Test
    @DisplayName("HK-029 / HK-039 host-key <server> prints server, public-key and fingerprint (SHA-256 of the key's DER) as three lines, exit 0, empty stderr, which the registration side reads back as one block with the same server, public key and fingerprint; creates the key once, a second run prints the same")
    void printsThePublicKey(HookFixture fixture) throws IOException {
        String[] args = {"host-key", SERVER};
        Run first = fixture.run(args, new byte[0]);
        assertThat(first.err()).as("stderr").isEmpty();
        assertThat(first.exit()).isZero();
        List<String> lines = threeLines(first);
        assertThat(lines.get(0)).isEqualTo("server: " + SERVER);
        assertThat(lines.get(1)).startsWith("public-key: ");
        assertThat(lines.get(2)).startsWith("fingerprint: ");
        String publicKey = lines.get(1).substring("public-key: ".length());
        PublicKey decoded = PublicKeys.decode(publicKey);
        assertThat(lines.get(2).substring("fingerprint: ".length()))
                .isEqualTo(sha256Hex(Base64.getDecoder().decode(publicKey))).isEqualTo(PublicKeys.fingerprint(decoded));

        // HK-039 (audit2 S1): the three printed lines are one block that the registration side reads back
        assertThat(KeyBlock.isBlock(first.out())).isTrue();
        KeyBlock block = KeyBlock.parse(first.out());
        assertThat(block.server()).isEqualTo(SERVER);
        assertThat(block.publicKey()).isEqualTo(publicKey);
        assertThat(block.fingerprint()).isEqualTo(lines.get(2).substring("fingerprint: ".length()));

        Path file = fixture.keyDirectory().resolve(Attestations.keyFileName(SERVER));
        assertThat(Files.readAllLines(file)).contains("public-key=" + publicKey);
        byte[] bytes = Files.readAllBytes(file);
        String privateKey = privateKeyText(file);
        assertThat(first.out()).doesNotContain(privateKey);

        Run second = fixture.run(args, new byte[0]);
        assertThat(second.exit()).isZero();
        assertThat(second.stdout()).isEqualTo(first.stdout());
        assertThat(second.err()).isEmpty();
        assertThat(Files.readAllBytes(file)).as("the key file is reused as it is").isEqualTo(bytes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1355")
    @Test
    @DisplayName("HK-029 the key that host-key prints is the key that signs: a token of a stamping run for any session verifies with the printed public key, and its keyId is the printed fingerprint")
    void printedKeyVerifiesTheStamps(HookFixture fixture) {
        Run command = fixture.run(new String[] {HookCli.HOST_KEY_COMMAND, HOST.server()}, new byte[0]);
        assertThat(command.exit()).isZero();
        KeyBlock block = KeyBlock.parse(command.out());
        PublicKey printed = PublicKeys.decode(block.publicKey());
        JsonNode input = Json.of("{}");
        Run run = fixture.runClean(HOST, HOST.event(HOST.toolName("issue_save"), input));
        Attestations.Stamp stamp = fixture.stamp(HOST, "issue_save", input, run);
        AttestationToken.parse(stamp.token()).verify(printed);
        assertThat(stamp.claims().keyId()).isEqualTo(block.fingerprint());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1356")
    @Test
    @DisplayName("HK-029 the key created by a stamping run is the key that host-key prints afterwards: the command creates nothing new for a server that already has its key")
    void stampsFirstThenTheCommandPrintsTheSameKey(HookFixture fixture) {
        JsonNode input = Json.of("{}");
        Run run = fixture.runClean(HOST, HOST.event(HOST.toolName("issue_save"), input));
        Attestations.Stamp stamp = fixture.stamp(HOST, "issue_save", input, run);
        Run command = fixture.run(new String[] {HookCli.HOST_KEY_COMMAND, HOST.server()}, new byte[0]);
        assertThat(command.exit()).isZero();
        assertThat(KeyBlock.parse(command.out()).fingerprint()).isEqualTo(stamp.claims().keyId());
    }

    static Stream<String> validServers() {
        return Stream.of("ledger", "my.server_1-x", "A", "x".repeat(100));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1357")
    @ParameterizedTest
    @MethodSource("validServers")
    @DisplayName("HK-029 a valid server (1 to 100 characters of A-Z a-z 0-9 . _ -) is accepted and printed back")
    void acceptsAValidServer(String server, HookFixture fixture) {
        Run run = fixture.run(new String[] {"host-key", server}, new byte[0]);
        assertThat(run.err()).isEmpty();
        assertThat(run.exit()).isZero();
        assertThat(threeLines(run).getFirst()).isEqualTo("server: " + server);
    }

    static Stream<Arguments> invalidServers() {
        return Stream.of("", "a b", "a/b", "x".repeat(101), "ledger\n", "한글", "a:b", " ledger")
                .map(server -> Arguments.argumentSet("[" + server.length() + "] " + server.strip(), server));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1358")
    @ParameterizedTest
    @MethodSource("invalidServers")
    @DisplayName("HK-029 an invalid server (empty, space, slash, newline, 101 characters ...) exits 2: nothing on stdout, one line on stderr, no key created")
    void refusesAnInvalidServer(String server, HookFixture fixture) {
        Run run = fixture.run(new String[] {"host-key", server}, new byte[0]);
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).matches("[^\\n]+\\n").contains("server");
        assertThat(fixture.keyDirectory()).as("no key folder, so no key was created").doesNotExist();
    }

    static Stream<Arguments> invalidArguments() {
        return Stream.of(
                Arguments.argumentSet("Claude", List.of("Claude")),
                Arguments.argumentSet("gemini", List.of("gemini")),
                Arguments.argumentSet("empty", List.of("")),
                Arguments.argumentSet("none", List.of()),
                Arguments.argumentSet("two", List.of("claude", "codex")),
                Arguments.argumentSet("CODEX", List.of("CODEX")),
                Arguments.argumentSet("leading space", List.of(" claude")),
                Arguments.argumentSet("leading space before codex", List.of(" codex")),
                Arguments.argumentSet("host-key without operands", List.of("host-key")),
                Arguments.argumentSet("host-key with two operands", List.of("host-key", "ledger", "claude:a")),
                Arguments.argumentSet("host-key with three operands", List.of("host-key", "ledger", "claude:a", "claude:b")),
                Arguments.argumentSet("the retired session-key command", List.of("session-key", "ledger", "claude:abc")),
                Arguments.argumentSet("client with an operand", List.of("claude", "claude:abc")),
                Arguments.argumentSet("start with an operand", List.of("start", "claude")),
                Arguments.argumentSet("Start", List.of("Start")),
                Arguments.argumentSet("Host-Key", List.of("Host-Key", "ledger")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1377")
    @ParameterizedTest
    @MethodSource("invalidArguments")
    @DisplayName("HK-020 HK-029 the argument must be exactly claude, codex or antigravity (or host-key with one server): anything else exits 2 with the usage on stderr and nothing on stdout, and no key is created")
    void argumentIsAnEnum(List<String> arguments, HookFixture fixture) {
        Run run = fixture.run(arguments.toArray(String[]::new), HOST.event(HOST.toolName("issue_save"), Json.of("{}")));
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err())
                .isEqualTo("usage: java -jar ledger-client-hook.jar <claude|codex|antigravity> | host-key <server>"
                        + " | connect <server-url> [--port=<port>]\n");
        assertThat(fixture.keyDirectory()).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1361")
    @Test
    @DisplayName("HK-029 a key folder that is a plain file: nothing on stdout, one line on stderr without key material, exit 2")
    void failsWhenTheKeyFolderIsAFile(HookFixture fixture) throws IOException {
        Files.writeString(fixture.keyDirectory(), "not a folder");
        Run run = fixture.run(new String[] {"host-key", SERVER}, new byte[0]);
        assertThat(run.exit()).isEqualTo(2);
        assertThat(run.stdout()).isEmpty();
        assertThat(run.err()).matches("[^\\n]+\\n").contains("host key").contains("[FOLDER_UNAVAILABLE]");
    }
}
