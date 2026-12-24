// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.PublicKeys;
import tools.jackson.databind.JsonNode;

/**
 * HK-024 to HK-027 and HK-031: where the host keys live, how they are protected, and what a bad key file does. The key is the
 * key of the PC account for an MCP server: the sessions of the account (host ids, vendors) share it.
 */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class HostKeyTest {

    private static final JsonNode EMPTY = Json.of("{}");
    private static final String OTHER_ID = "other-session";
    private static final String PRIVATE_PREFIX = "private-key=";

    /** The key file of the PC account for the server of the host's tool names. */
    private static Path keyFile(Path keyDirectory, HostScenario host) {
        return keyDirectory.resolve(Attestations.keyFileName(host.server()));
    }

    /** The tool name of the host for another MCP server: the same call, the key of another file. */
    private static String toolNameFor(HostScenario host, String server) {
        String op = "issue_save";
        return switch (host.client()) {
            case CLAUDE, CODEX -> "mcp__" + server + "__ledger_" + op;
            case ANTIGRAVITY -> "mcp:" + server + ":ledger_" + op;
        };
    }

    /** Every file and folder below the root, relative to it. */
    private static List<Path> snapshot(Path root) throws IOException {
        try (Stream<Path> all = Files.walk(root)) {
            return all.filter(path -> !path.equals(root)).map(root::relativize).toList();
        }
    }

    /** The base64 text of the private key in a key file: what must never leave the key folder. */
    private static String privateKeyText(Path file) throws IOException {
        return Files.readAllLines(file).stream().filter(line -> line.startsWith(PRIVATE_PREFIX)).findFirst()
                .orElseThrow(() -> new AssertionError("no private-key line in the key file")).substring(PRIVATE_PREFIX.length());
    }

    private static boolean posix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    // ---- HK-024: creation and reuse ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1362")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-024 the first call for a server creates exactly one key file (server, private and public key lines); nothing else changes outside the key folder")
    void firstCallCreatesOneKeyFile(HostScenario host, HookFixture fixture) throws IOException {
        Path root = fixture.keyDirectory().getParent();
        Path work = Path.of("work");
        assertThat(snapshot(root)).containsExactly(work);
        fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        assertThat(snapshot(root)).containsExactlyInAnyOrder(
                work, Path.of("keys"), Path.of("keys", Attestations.keyFileName(host.server())));
        List<String> lines = Files.readAllLines(keyFile(fixture.keyDirectory(), host));
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0)).isEqualTo("server=" + host.server());
        assertThat(lines.get(1)).startsWith(PRIVATE_PREFIX);
        assertThat(lines.get(2)).startsWith("public-key=");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1363")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-024 the second call (a new command each time) reuses the key: same file bytes, same public key, same key id, both tokens verify")
    void secondCallReusesTheKey(HostScenario host, HookFixture fixture) throws IOException {
        Path file = keyFile(fixture.keyDirectory(), host);
        Run first = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        byte[] bytes = Files.readAllBytes(file);
        String publicKey = PublicKeys.encode(Attestations.publicKey(fixture.keyDirectory(), host.server()));
        Run second = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        assertThat(PublicKeys.encode(Attestations.publicKey(fixture.keyDirectory(), host.server()))).isEqualTo(publicKey);
        assertThat(snapshot(fixture.keyDirectory())).hasSize(1);
        Attestations.Stamp one = fixture.stamp(host, "issue_save", EMPTY, first);
        Attestations.Stamp two = fixture.stamp(host, "issue_save", EMPTY, second);
        assertThat(two.claims().keyId()).isEqualTo(one.claims().keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1364")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-024 two sessions (another host id) of the same server are signed with the same key: one key file, one public key, one key id; only the author in the claims differs")
    void sessionsOfOneServerShareTheKey(HostScenario host, HookFixture fixture) throws IOException {
        Run first = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        Run second = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY, Json.text(OTHER_ID)));
        assertThat(snapshot(fixture.keyDirectory())).containsExactly(Path.of(Attestations.keyFileName(host.server())));
        Attestations.Stamp one = fixture.stamp(host, HookFixture.HOST_ID, "issue_save", EMPTY, first);
        Attestations.Stamp two = fixture.stamp(host, OTHER_ID, "issue_save", EMPTY, second);
        assertThat(two.claims().keyId()).isEqualTo(one.claims().keyId());
        assertThat(one.claims().author()).isEqualTo(host.author(HookFixture.HOST_ID));
        assertThat(two.claims().author()).isEqualTo(host.author(OTHER_ID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1365")
    @Test
    @DisplayName("HK-024 the vendors of one PC account share the key of a server: Claude and Antigravity sessions of the same server name are signed with one key")
    void vendorsShareTheKey(HookFixture fixture) throws IOException {
        ClaudeHost claude = new ClaudeHost();
        AntigravityHost agy = AntigravityHost.INSTANCE;
        Run viaClaude = fixture.runClean(claude, claude.event(toolNameFor(claude, "shared"), EMPTY));
        Run viaAntigravity = fixture.runClean(agy, agy.event(toolNameFor(agy, "shared"), EMPTY));
        Attestations.Stamp one = fixture.stampCarrier("shared", claude.author(HookFixture.HOST_ID), "issue_save", EMPTY,
                claude.stampedPart(viaClaude));
        Attestations.Stamp two = fixture.stampCarrier("shared", agy.author(HookFixture.HOST_ID), "issue_save", EMPTY,
                agy.stampedPart(viaAntigravity));
        assertThat(two.claims().keyId()).isEqualTo(one.claims().keyId());
        assertThat(snapshot(fixture.keyDirectory())).containsExactly(Path.of(Attestations.keyFileName("shared")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1366")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-024 two servers of the same PC account have two key files, different public keys and different key ids")
    void twoServersTwoKeys(HostScenario host, HookFixture fixture) throws IOException {
        Run first = fixture.runClean(host, host.event(toolNameFor(host, "alpha"), EMPTY));
        Run second = fixture.runClean(host, host.event(toolNameFor(host, "beta"), EMPTY));
        assertThat(snapshot(fixture.keyDirectory())).containsExactlyInAnyOrder(
                Path.of(Attestations.keyFileName("alpha")), Path.of(Attestations.keyFileName("beta")));
        Attestations.Stamp one = fixture.stampCarrier("alpha", host.author(HookFixture.HOST_ID), "issue_save", EMPTY,
                host.stampedPart(first));
        Attestations.Stamp two = fixture.stampCarrier("beta", host.author(HookFixture.HOST_ID), "issue_save", EMPTY,
                host.stampedPart(second));
        assertThat(one.claims().keyId()).isNotEqualTo(two.claims().keyId());
        assertThat(PublicKeys.encode(Attestations.publicKey(fixture.keyDirectory(), "alpha")))
                .isNotEqualTo(PublicKeys.encode(Attestations.publicKey(fixture.keyDirectory(), "beta")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1367")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-024 real jar: the first process creates the key, the second process (a new JVM) reuses it; only the key folder changes outside the processes' own working files")
    void processesShareTheKey(HostScenario host, HookJar jar, TestWorkspace workspace) throws IOException {
        jar.prepareResident();
        byte[] stdin = host.event(host.toolName("issue_save"), EMPTY);
        Run first = jar.run(stdin, host.client().argument());
        Path file = keyFile(jar.keyDirectory(), host);
        byte[] bytes = Files.readAllBytes(file);
        jar.stamp(host, EMPTY, first);
        Run second = jar.run(stdin, host.client().argument());
        jar.stamp(host, EMPTY, second);
        assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        // the resident program keeps its state and its program copy in the home folder of the process, nowhere else
        List<Path> outside = snapshot(workspace.root()).stream()
                .filter(path -> !path.startsWith("work") && !path.startsWith("home")).toList();
        assertThat(outside).containsExactlyInAnyOrder(Path.of("keys"), Path.of("keys", Attestations.keyFileName(host.server())));
        assertThat(snapshot(workspace.root()).stream().filter(path -> path.startsWith("home")))
                .allSatisfy(path -> assertThat(path.toString().replace('\\', '/'))
                        .matches("home(/\\.veridger(/(resident(/[0-9a-f]{16}(/[a-z.]+)?)?|resident-runtime(/[^/]+(/[^/]+)?)?))?)?"));
        for (Path cwd : jar.workingDirectories()) {
            assertThat(snapshot(cwd)).as("working directory of a process").isEmpty();
        }
    }

    // ---- HK-025 / HK-026: protection on a POSIX file system ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1368")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-025 POSIX only: a folder and a key file the hook creates are rwx------ and rw-------")
    void createdWithOwnerOnlyModes(HostScenario host, HookFixture fixture) throws IOException {
        Assumptions.assumeTrue(posix(), "NOT_RUN: the default file system has no POSIX attribute view");
        fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        Path file = keyFile(fixture.keyDirectory(), host);
        assertThat(Files.getPosixFilePermissions(fixture.keyDirectory())).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }

    /** (host, what is widened, the wider mode): the hook uses it as it is and changes nothing. */
    static Stream<Arguments> widenedModes() {
        return Hosts.ALL.stream().flatMap(host -> Stream.of(
                Arguments.argumentSet(host + " file rw-r-----", host, false, "rw-r-----"),
                Arguments.argumentSet(host + " file rw-rw-rw-", host, false, "rw-rw-rw-"),
                Arguments.argumentSet(host + " folder rwxr-xr-x", host, true, "rwxr-xr-x"),
                Arguments.argumentSet(host + " folder rwx--x---", host, true, "rwx--x---")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1369")
    @ParameterizedTest
    @MethodSource("widenedModes")
    @DisplayName("HK-026 (changed by SFR-020) POSIX only: a key file or folder that group or others can reach is used as it is: the call signs with the same key, the mode is not repaired and the file is not touched")
    void usesAKeyThatOthersCanReach(HostScenario host, boolean folder, String mode, HookFixture fixture) throws IOException {
        Assumptions.assumeTrue(posix(), "NOT_RUN: the default file system has no POSIX attribute view");
        fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        Path file = keyFile(fixture.keyDirectory(), host);
        Path widened = folder ? fixture.keyDirectory() : file;
        Set<PosixFilePermission> wide = PosixFilePermissions.fromString(mode);
        Files.setPosixFilePermissions(widened, wide);
        byte[] before = Files.readAllBytes(file);
        String privateKey = privateKeyText(file);

        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));

        assertThat(run.document()).isNotEqualTo(host.denied(Refusal.HOST_KEY_UNAVAILABLE));
        assertThat(run.out()).contains("ala5").doesNotContain(privateKey);
        fixture.stamp(host, "issue_save", EMPTY, run);
        assertThat(Files.getPosixFilePermissions(widened)).as("the mode is not repaired").isEqualTo(wide);
        assertThat(Files.readAllBytes(file)).as("the key file is not touched").isEqualTo(before);
        Run command = fixture.run(new String[] {HookCli.HOST_KEY_COMMAND, host.server()}, new byte[0]);
        assertThat(command.exit()).isZero();
        assertThat(command.out()).contains("public-key: ");
        assertThat(command.err()).doesNotContain(privateKey);
    }

    // ---- HK-027: unusable key files ----

    /** How the key file of a server is damaged; the rewrite gets its own lines and the lines of the key file of another server. */
    private interface Rewrite {
        String apply(List<String> own, List<String> foreign);
    }

    @RequiredArgsConstructor
    enum Corruption {
        GARBAGE((_, _) -> "this is not a key file\n"),
        EMPTY_FILE((_, _) -> ""),
        NOT_BASE64((own, _) -> String.join("\n", own.getFirst(), "private-key=@@@@", own.get(2)) + "\n"),
        TRUNCATED((own, _) -> String.join("\n", own.getFirst(), own.get(1)) + "\n"),
        TOO_MANY_LINES((own, _) -> String.join("\n", own.getFirst(), own.get(1), own.get(2), "extra=1") + "\n"),
        SERVER_LINE_OF_ANOTHER_SERVER((own, _) -> String.join("\n", "server=another-server", own.get(1), own.get(2)) + "\n"),
        PRIVATE_KEY_OF_ANOTHER_PAIR((own, foreign) -> String.join("\n", own.getFirst(), foreign.get(1), own.get(2)) + "\n");

        private final Rewrite rewrite;

        String apply(List<String> own, List<String> foreign) {
            return rewrite.apply(own, foreign);
        }
    }

    static Stream<Arguments> corruptions() {
        return Hosts.cross(List.of(Corruption.values()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1370")
    @ParameterizedTest
    @MethodSource("corruptions")
    @DisplayName("HK-027 a corrupt key file (garbage, empty, not base64, truncated, server line of another server, private key of another pair) is refused (HOST_KEY_UNAVAILABLE): the file is unchanged and no key material is shown")
    void refusesACorruptKeyFile(HostScenario host, Corruption corruption, HookFixture fixture) throws IOException {
        fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        fixture.runClean(host, host.event(toolNameFor(host, "foreign"), EMPTY));
        Path file = keyFile(fixture.keyDirectory(), host);
        Path foreignFile = fixture.keyDirectory().resolve(Attestations.keyFileName("foreign"));
        List<String> own = Files.readAllLines(file);
        List<String> foreign = Files.readAllLines(foreignFile);
        String ownPrivateKey = privateKeyText(file);
        String foreignPrivateKey = privateKeyText(foreignFile);
        Files.writeString(file, corruption.apply(own, foreign));
        byte[] before = Files.readAllBytes(file);

        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));

        assertThat(run.document()).isEqualTo(host.denied(Refusal.HOST_KEY_UNAVAILABLE));
        assertThat(run.out()).doesNotContain("ala5").doesNotContain(ownPrivateKey).doesNotContain(foreignPrivateKey);
        assertThat(Files.readAllBytes(file)).as("the key file is neither repaired nor replaced").isEqualTo(before);
        Run command = fixture.run(new String[] {HookCli.HOST_KEY_COMMAND, host.server()}, new byte[0]);
        assertThat(command.exit()).isEqualTo(2);
        assertThat(command.stdout()).isEmpty();
        assertThat(command.err()).doesNotContain(ownPrivateKey).doesNotContain(foreignPrivateKey);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1371")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-027 a key folder that is a plain file is refused (HOST_KEY_UNAVAILABLE) and left as it is")
    void refusesAKeyFolderThatIsAFile(HostScenario host, HookFixture fixture) throws IOException {
        Files.writeString(fixture.keyDirectory(), "not a folder");
        Run run = fixture.runClean(host, host.event(host.toolName("issue_save"), EMPTY));
        assertThat(run.document()).isEqualTo(host.denied(Refusal.HOST_KEY_UNAVAILABLE));
        assertThat(Files.readString(fixture.keyDirectory())).isEqualTo("not a folder");
    }

    // ---- HK-031: no private key in any output ----

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1372")
    @ParameterizedTest
    @MethodSource("org.veridger.hook.Hosts#all")
    @DisplayName("HK-031 stdout and stderr of a stamping run and of the host-key command (in process and as a real process) never contain the private key text")
    void privateKeyNeverLeavesTheKeyFolder(HostScenario host, HookFixture fixture, HookJar jar) throws IOException {
        jar.prepareResident();
        byte[] stdin = host.event(host.toolName("issue_save"), EMPTY);
        Run inProcess = fixture.runClean(host, stdin);
        String privateKey = privateKeyText(keyFile(fixture.keyDirectory(), host));
        Run process = jar.run(stdin, host.client().argument());
        Run command = fixture.run(new String[] {HookCli.HOST_KEY_COMMAND, host.server()}, new byte[0]);
        Run commandProcess = jar.run(new byte[0], HookCli.HOST_KEY_COMMAND, host.server());
        for (Run run : List.of(inProcess, process, command, commandProcess)) {
            assertThat(run.out()).doesNotContain(privateKey);
            assertThat(run.err()).doesNotContain(privateKey);
        }
        assertThat(process.exit()).isZero();
        assertThat(commandProcess.exit()).isZero();
    }
}
