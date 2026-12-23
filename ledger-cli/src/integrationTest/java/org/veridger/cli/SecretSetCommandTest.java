// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.Console;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.RecordingOutput;
import org.veridger.cli.support.RequiresNonPosixFileSystem;
import org.veridger.cli.support.RequiresOwnerOnlyStorage;
import org.veridger.cli.support.RequiresPosixPermissions;
import org.veridger.cli.support.ScriptedSecretInput;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class })
class SecretSetCommandTest {

    private static final String VALUE = "Zq9-unique-secret-value-é한";
    /** A secret of the product (SPL-002): its folder is {@code mcp} ({@code SecretFolder}). */
    private static final String NAME = "ledger.mcp.token";
    private static final String[] COMMAND_NAMES = Arrays.stream(CliCommand.values()).map(CliCommand::cliName).toArray(String[]::new);

    /** One command line and what the standard path must make of it. */
    record Refusal(String label, String[] line, ErrorCode code) {

        @Override
        public String toString() {
            return label;
        }
    }

    static Stream<Refusal> usageErrors() {
        return Stream.of(
                new Refusal("no argument", new String[0], ErrorCode.MISSING_COMMAND),
                new Refusal("secret-get", new String[] { "secret-get", NAME }, ErrorCode.UNKNOWN_COMMAND),
                new Refusal("secret-show", new String[] { "secret-show", NAME }, ErrorCode.UNKNOWN_COMMAND),
                new Refusal("secret-list", new String[] { "secret-list", NAME }, ErrorCode.UNKNOWN_COMMAND),
                new Refusal("category-add", new String[] { "category-add", NAME }, ErrorCode.UNKNOWN_COMMAND),
                new Refusal("SECRET-SET", new String[] { "SECRET-SET", NAME }, ErrorCode.UNKNOWN_COMMAND),
                new Refusal("secret-set without a name", new String[] { "secret-set" }, ErrorCode.MISSING_ARGUMENT),
                new Refusal("secret-set with a surplus argument", new String[] { "secret-set", NAME, "extra" },
                        ErrorCode.TOO_MANY_ARGUMENTS),
                new Refusal("secret-set with an unknown option (CLI-029)", new String[] { "secret-set", NAME, "--force" },
                        ErrorCode.UNKNOWN_OPTION));
    }

    @TempDir
    Path tmp;

    private Path directory() {
        return tmp.resolve("secrets");
    }

    /** The folder of {@link #NAME}: a secret is stored in the folder its name belongs in. */
    private Path folder() {
        return directory().resolve("mcp");
    }

    private static boolean allZero(char[] chars) {
        for (char c : chars) {
            if (c != 0) {
                return false;
            }
        }
        return true;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9063")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("SEC-001 secret-set stores the hidden input, prints only the name and path, and clears the char array")
    void sec001_secretSetStoresAndPrintsNameAndPathOnly(Cli cli) throws IOException {
        char[] typed = VALUE.toCharArray();
        ScriptedSecretInput input = new ScriptedSecretInput(typed);
        RecordingOutput output = new RecordingOutput();

        Outcome result = cli.run(directory(), input, output, "secret-set", NAME);

        Path file = folder().resolve(NAME);
        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        assertThat(Files.readString(file)).isEqualTo(VALUE);
        assertThat(input.reads()).isEqualTo(1);
        assertThat(input.lastPrompt()).contains(NAME);
        assertThat(output.info()).contains(NAME).contains(file.toString()).doesNotContain(VALUE);
        assertThat(allZero(typed)).as("the char array is wiped after use").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9064")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("SEC-003 the value never reaches the console output or the log, on success")
    void sec003_valueIsNotEchoedOnSuccess(Cli cli, CapturedOutput captured) {
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());

        Outcome result = cli.run(directory(), input, null, "secret-set", NAME);

        assertThat(result.exitCode()).isZero();
        assertThat(captured.getAll()).contains(NAME).doesNotContain(VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9065")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("SEC-003 the value never reaches the console output or the log, on failure")
    void sec003_valueIsNotEchoedOnFailure(Cli cli, CapturedOutput captured) {
        char[] unencodable = (VALUE + '\ud800').toCharArray();
        ScriptedSecretInput input = new ScriptedSecretInput(unencodable);

        Outcome result = cli.run(directory(), input, null, "secret-set", NAME);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.INVALID_ENCODING);
        assertThat(captured.getAll()).doesNotContain(VALUE).doesNotContain("Zq9");
        assertThat(allZero(unencodable)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9066")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("SEC-003 without a terminal the real Console input refuses (exit 1) and creates nothing")
    void sec003_refusesWithoutTerminal(Cli cli) {
        Console console = System.console();
        assumeFalse(console != null && console.isTerminal(), "test JVM is attached to a terminal");

        Outcome result = cli.run(directory(), null, new RecordingOutput(), "secret-set", NAME);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.NO_CONSOLE);
        assertThat(Files.exists(directory())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9067")
    @ParameterizedTest(name = "[{index}] empty input")
    @ValueSource(ints = { 0, 1 })
    @RequiresOwnerOnlyStorage
    @DisplayName("SEC-003 an empty or missing input is refused (exit 1) and stores nothing")
    void sec003_refusesEmptyInput(int variant, Cli cli) {
        ScriptedSecretInput input = new ScriptedSecretInput(variant == 0 ? new char[0] : null);

        Outcome result = cli.run(directory(), input, new RecordingOutput(), "secret-set", NAME);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.EMPTY_SECRET);
        assertThat(input.reads()).isEqualTo(1);
        assertThat(Files.exists(folder().resolve(NAME))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9068")
    @Test
    @RequiresPosixPermissions
    @DisplayName("SPL-011 a file where the secret directory belongs is refused (exit 1, UNEXPECTED_FILE_TYPE) before any prompt")
    void spl011_aFileInsteadOfTheSecretDirectoryIsRefusedBeforePrompt(Cli cli) throws IOException {
        Files.createDirectories(tmp);
        Files.writeString(directory(), "not a directory");
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());

        Outcome result = cli.run(directory(), input, new RecordingOutput(), "secret-set", NAME);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.UNEXPECTED_FILE_TYPE);
        assertThat(input.reads()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9069")
    @Test
    @DisplayName("SPL-002 a name that is no secret of the product is refused (exit 1, UNKNOWN_SECRET_NAME) before any prompt, nothing is made and the name is not echoed")
    void spl002_unknownNameIsRefusedBeforePrompt(Cli cli, CapturedOutput captured) {
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());

        Outcome result = cli.run(directory(), input, new RecordingOutput(), "secret-set", "cloudflare-api-token");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.UNKNOWN_SECRET_NAME);
        assertThat(input.reads()).isZero();
        assertThat(captured.getAll()).doesNotContain("cloudflare-api-token");
        assertThat(Files.exists(directory())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9070")
    @Test
    @DisplayName("SEC-005 an invalid name is refused (exit 1) before any prompt and is not echoed")
    void sec005_invalidNameIsRefusedBeforePrompt(Cli cli, CapturedOutput captured) {
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());

        Outcome result = cli.run(directory(), input, new RecordingOutput(), "secret-set", "../x");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.INVALID_SECRET_NAME);
        assertThat(input.reads()).isZero();
        assertThat(captured.getAll()).doesNotContain("../x");
        assertThat(Files.exists(directory())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9071")
    @Test
    @RequiresNonPosixFileSystem
    @DisplayName("SEC-016 on a file system with ACLs and without POSIX permissions secret-set stores the secret under an owner-only ACL (changed by install: it was refused before)")
    void sec016_aclFileSystemStoresTheSecret(Cli cli, CapturedOutput captured) throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("acl"), "the default file system has no ACLs");

        assertTheSecretIsAskedForOnceAndStored(cli, captured);
    }

    /** {@code secret-set} succeeds: it asks for the secret once, stores it in the folder of its use and shows it nowhere. */
    private void assertTheSecretIsAskedForOnceAndStored(Cli cli, CapturedOutput captured) throws IOException {
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());

        Outcome result = cli.run(directory(), input, new RecordingOutput(), "secret-set", NAME);

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        assertThat(input.reads()).isEqualTo(1);
        assertThat(Files.readString(folder().resolve(NAME))).isEqualTo(VALUE);
        assertThat(captured.getAll()).doesNotContain(VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9072")
    @Test
    @RequiresPosixPermissions
    @DisplayName("SEC-006 (changed by SFR-010) secret-set uses a loose existing directory as it is (exit 0): the secret is asked for once and stored, the directory keeps its mode")
    void sec006_looseDirectoryIsUsed(Cli cli, CapturedOutput captured) throws IOException {
        Files.createDirectory(directory());
        Files.setPosixFilePermissions(directory(), PosixFilePermissions.fromString("rwxr-xr-x"));

        assertTheSecretIsAskedForOnceAndStored(cli, captured);

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(directory()))).isEqualTo("rwxr-xr-x");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9073")
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("usageErrors")
    @DisplayName("SEC-004 / CLI-001 / CLI-029 read-back, unknown commands, wrong argument counts and an unknown option of secret-set (--force) are usage errors (exit 2) with the usage text, before any prompt")
    void usageErrorsExitWithTwoAndPrintTheUsage(Refusal refusal, Cli cli, CapturedOutput captured) {
        ScriptedSecretInput input = new ScriptedSecretInput(VALUE.toCharArray());
        RecordingOutput output = new RecordingOutput();

        Outcome result = cli.run(directory(), input, output, refusal.line());

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(refusal.code());
        assertThat(input.reads()).isZero();
        assertThat(output.info()).isEmpty();
        if (refusal.code() == ErrorCode.MISSING_COMMAND || refusal.code() == ErrorCode.UNKNOWN_COMMAND) {
            assertThat(captured.getAll()).contains(COMMAND_NAMES);
        } else {
            // FUP-USG-01: the command is known, so its usage line is shown and the other commands are not
            assertThat(captured.getAll()).contains("secret-set <").doesNotContain("token-generate <");
        }
        assertThat(Files.exists(directory())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9074")
    @Test
    @DisplayName("SEC-004 the command enum has no command that reads a secret back")
    void sec004_noCommandReadsASecretBack() {
        assertThat(Arrays.stream(CliCommand.values()).map(CliCommand::cliName))
                .doesNotContain("secret-get", "secret-show", "secret-list");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9075")
    @Test
    @DisplayName("CLI-002 the application is web-less: no web application type, the shipped jar packs no servlet, Tomcat or reactive classes, context closed on exit")
    void cli002_applicationIsWebLess(Cli cli) throws IOException {
        Outcome result = cli.run(directory(), new ScriptedSecretInput(null), new RecordingOutput(), "secret-get");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        var context = Objects.requireNonNull(result.context());
        assertThat(context.getEnvironment().getProperty("spring.main.web-application-type")).isEqualTo("none");
        assertThat(context.getClass().getName()).doesNotContain("Web");
        assertThat(context.isActive()).isFalse();
        // The jar, not the class path of this test JVM: the integration tests add Tomcat for the test MCP server of mcp-check.
        assertThat(classesOfTheShippedJar())
                .contains("BOOT-INF/classes/org/veridger/cli/LedgerCliApplication.class",
                        "org/springframework/boot/SpringApplication.class")
                .doesNotContain("jakarta/servlet/Servlet.class", "org/apache/catalina/startup/Tomcat.class",
                        "org/springframework/web/reactive/DispatcherHandler.class");
    }

    /** The entries of the shipped command line jar and of every library it packs below BOOT-INF/lib. */
    private static Set<String> classesOfTheShippedJar() throws IOException {
        Path jar = Path.of(Objects.requireNonNull(System.getProperty("ledger.test.cli-jar"),
                "ledger.test.cli-jar is set by the integration test task of ledger-cli"));
        Set<String> names = new HashSet<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (JarEntry entry : Collections.list(file.entries())) {
                names.add(entry.getName());
                if (entry.getName().startsWith("BOOT-INF/lib/") && entry.getName().endsWith(".jar")) {
                    try (JarInputStream library = new JarInputStream(file.getInputStream(entry))) {
                        for (JarEntry packed = library.getNextJarEntry(); packed != null; packed = library.getNextJarEntry()) {
                            names.add(packed.getName());
                        }
                    }
                }
            }
        }
        return names;
    }
}
