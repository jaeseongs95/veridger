// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.InstalledCli.Run;

/** The commands of the server with the built jars: what the installers and the updaters of a host read of them. */
@VeridgerKind("CLI")
class ServerCommandContractTest {

    private static final Path SERVER_TOOL = Path.of(System.getProperty("ledger.test.server-tool-jar"));
    private static final String URL = "jdbc:postgresql://db.example/ledger";

    @TempDir
    private Path directory;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWH02")
    @Test
    @DisplayName("host-update plan answers with its one word on the standard output and nothing else, on a host whose application.yaml Spring Boot cannot read too; a failed plan is exit 1 with one line on the standard error that repeats no line of the file")
    void thePlanIsOneLine() throws Exception {
        InstalledCli host = InstalledCli.in(directory);
        Path lib = directory.resolve("host (x86) files").resolve("lib");
        Path etc = Files.createDirectories(lib.resolveSibling("etc"));
        Path same = lib.resolveSibling("same");
        Path more = lib.resolveSibling("more");
        jar(lib.resolve("ledger-server-tool.jar"), 1);
        for (String name : List.of("ledger-server-tool.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar")) {
            jar(same.resolve(name), 1);
            jar(more.resolve(name), 2);
        }
        Path settings = etc.resolve("application.yaml");
        String readable = "ledger.jdbc.url: '" + URL + "'\nledger.jdbc.username: 'ledger_app'\n";
        String unreadable = "ledger:\n  broken: [unclosed a-line-of-the-file\n";
        Files.writeString(settings, readable);
        Path driver = Files.writeString(etc.resolve("driver.jar"), "driver");
        Run provisioned = run(host, etc, "owner-password\n", "host-update", "provision", "--lib=" + lib, "--etc=" + etc,
                "--driver-jar=" + driver, "--pg-dump=" + ProcessHandle.current().info().command().orElseThrow(),
                "--owner-account=ledger_owner", "--jdbc-url=" + URL, "--app-account=ledger_app", "--stdin");
        assertThat(provisioned.exit()).as(provisioned.toString()).isZero();
        // the installer writes this mark when the updates of the schema are ready
        Files.createFile(lib.resolve(".schema-updates"));

        Run migrate = run(host, etc, "", "host-update", "plan", "--lib=" + lib, "--candidate=" + more, "--etc=" + etc);
        Files.writeString(settings, unreadable);
        Run jars = run(host, etc, "", "host-update", "plan", "--lib=" + lib, "--candidate=" + same, "--etc=" + etc);
        Run failed = run(host, etc, "", "host-update", "plan", "--lib=" + lib, "--candidate=" + more, "--etc=" + etc);

        assertThat(migrate).isEqualTo(new Run(0, List.of("MIGRATE"), List.of()));
        assertThat(jars).isEqualTo(new Run(0, List.of("JARS_ONLY"), List.of()));
        assertThat(failed.exit()).isEqualTo(1);
        assertThat(failed.out()).isEmpty();
        assertThat(failed.err()).singleElement().asString().startsWith("host-update: ").contains("application.yaml")
                .doesNotContain("a-line-of-the-file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWH03")
    @Test
    @DisplayName("help before a command lists every command on the standard output with exit code 0, and ledger-server-tool.jar lists its own commands in the same order")
    void helpBeforeACommandListsEveryCommand() throws Exception {
        InstalledCli host = InstalledCli.in(directory);
        var messages = Bundles.KOREAN.load();
        List<String> ofTheServer = Stream.of("secret-set", "token-generate", "driver-register", "migrate", "setup", "passkey-code",
                "project-add", "project-attr-set", "code-set", "codes", "grant", "revoke", "grants", "host-key-register",
                "host-key-revoke", "host-key-list", "oauth-client-add", "oauth-client-list", "oauth-grant-list", "oauth-client-revoke",
                "oauth-grant-revoke", "oauth-key-retire", "oauth-setting", "oauth-key-rotate", "attachments-check",
                "attachments-rekey", "attachments-key-create", "tests-migrate", "rules-publish", "rules-export", "rules-import", "rule-set",
                "render-deploy", "prepare-host", "install-default", "install", "host-update")
                .map(command -> messages.getProperty("usage." + command)).toList();

        Run cli = host.run(Map.of(), "help", "migrate");
        Run tool = host.run(SERVER_TOOL, Map.of(), "help", "migrate");

        assertThat(cli.exit()).isZero();
        assertThat(cli.err()).isEmpty();
        assertThat(cli.out()).startsWith(messages.getProperty("usage.header")).containsSubsequence(ofTheServer)
                .contains(messages.getProperty("usage.tests-convert"), messages.getProperty("usage.mcp-check"));
        assertThat(tool.exit()).isZero();
        assertThat(tool.err()).isEmpty();
        assertThat(tool.out().getFirst()).contains("java -jar ledger-server-tool.jar ");
        assertThat(tool.out().subList(1, tool.out().size())).containsExactlyElementsOf(ofTheServer);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWH04")
    @Test
    @DisplayName("a secret given as an argument is in no output and no log, also with every log at TRACE: a command of the server is refused with exit code 2 before and after its application starts")
    void aSecretArgumentIsInNoLog() throws Exception {
        InstalledCli host = InstalledCli.in(directory);
        for (String secret : List.of("--ledger.mcp.token=a-secret-value",
                "--url=jdbc:postgresql://db.example/ledger?password=a-secret-value")) {
            for (String command : List.of("migrate", "install")) {
                Run refused = host.run(SERVER_TOOL, Map.of(), command, "--debug", "--trace", "--logging.level.root=TRACE", secret);

                assertThat(refused.exit()).isEqualTo(2);
                assertThat(String.join("\n", refused.out())).doesNotContain("a-secret-value");
                assertThat(String.join("\n", refused.err())).doesNotContain("a-secret-value");
                // migrate starts its application, so the log that was asked for is really written
                if ("migrate".equals(command)) {
                    assertThat(refused.err()).anyMatch(line -> line.contains(" TRACE "));
                }
            }
        }
    }

    /** Runs a command of the server tool on a host whose settings folder is {@code etc}, with this standard input. */
    private static Run run(InstalledCli host, Path etc, String input, String... arguments) throws IOException, InterruptedException {
        ProcessBuilder builder = host.builder(Map.of(), arguments);
        builder.command(builder.command().stream()
                .map(word -> word.startsWith("-Dledger.secrets.home=") ? "-Dledger.secrets.home=" + etc : word)
                .map(word -> word.equals(InstalledCli.CLI.toString()) ? SERVER_TOOL.toString() : word)
                .collect(Collectors.toList()));
        Path out = Files.createTempFile(host.home(), "out", ".txt");
        Path err = Files.createTempFile(host.home(), "err", ".txt");
        Process process = builder.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try (OutputStream standardInput = process.getOutputStream()) {
            standardInput.write(input.getBytes(StandardCharsets.UTF_8));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the command ends").isTrue();
        return new Run(process.exitValue(), Files.readAllLines(out), Files.readAllLines(err));
    }

    /** An application jar as far as a plan reads one: the schema files of its database library. */
    private static void jar(Path path, int files) throws IOException {
        var library = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(library)) {
            for (int version = 1; version <= files; version++) {
                zip.putNextEntry(new ZipEntry("db/V" + version + "__file.sql"));
                zip.write('x');
            }
            zip.putNextEntry(new ZipEntry("db-templates/dml-grants.sql"));
            zip.write('x');
        }
        Files.createDirectories(path.getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("BOOT-INF/lib/ledger-database-1.jar"));
            zip.write(library.toByteArray());
        }
    }
}
