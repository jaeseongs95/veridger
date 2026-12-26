// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.PublicKeys;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;

/**
 * CLI-015 (DRV-012 for the CLI): without a registered JDBC driver every command that needs the ledger database fails fast with
 * DRIVER_NOT_CONFIGURED (exit 1), the message names {@code driver-register}, and no database bean is created, so there is
 * no connection attempt and no vendor stack trace. {@code driver-register} and {@code secret-set} work without a driver
 * (CLI-014, CLI-028); {@code mcp-check} talks to the server over HTTP and needs no database either (its tests are in ledger-client-commands).
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class })
class NoDriverTest {

    @TempDir
    Path tmp;

    /** A command line that each command of the database takes, by the command; a new command has to be added here. */
    private Map<ServerCommand, List<String>> linesThatNeedTheDatabase() throws IOException, NoSuchAlgorithmException {
        PublicKey key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        Path rules = Files.writeString(tmp.resolve("rules.md"), "# Rules\n");
        Map<ServerCommand, List<String>> lines = new EnumMap<>(ServerCommand.class);
        lines.put(ServerCommand.MIGRATE, List.of());
        // SET-018: the first setup uses the database like migrate (the seed is read first and needs no driver)
        lines.put(ServerCommand.SETUP, List.of());
        lines.put(ServerCommand.CRITERION_VERSION_LINKS, List.of("list"));
        lines.put(ServerCommand.PASSKEY_CODE, List.of());
        lines.put(ServerCommand.PROJECT_ADD, List.of("e2e", "E2E", "End-to-end test project"));
        lines.put(ServerCommand.PROJECT_ATTR_SET, List.of("e2e", "kind=research"));
        lines.put(ServerCommand.CODE_SET, List.of("ISSUE_CATEGORY", "BUG", "ko-name"));
        lines.put(ServerCommand.CODES, List.of());
        lines.put(ServerCommand.GRANT, List.of("claude:e2e-author", "e2e", "issue_create"));
        lines.put(ServerCommand.REVOKE, List.of("claude:e2e-author"));
        lines.put(ServerCommand.GRANTS, List.of());
        lines.put(ServerCommand.HOST_KEY_REGISTER, List.of("work-pc", PublicKeys.encode(key), PublicKeys.fingerprint(key)));
        lines.put(ServerCommand.HOST_KEY_REVOKE, List.of("work-pc"));
        lines.put(ServerCommand.HOST_KEY_LIST, List.of());
        lines.put(ServerCommand.OAUTH_CLIENT_ADD, List.of("Client", "https://cb.example/oauth"));
        lines.put(ServerCommand.OAUTH_CLIENT_LIST, List.of());
        lines.put(ServerCommand.OAUTH_GRANT_LIST, List.of("--client=oc_123"));
        lines.put(ServerCommand.OAUTH_CLIENT_REVOKE, List.of("oc_123"));
        lines.put(ServerCommand.OAUTH_GRANT_REVOKE, List.of("fam-123"));
        lines.put(ServerCommand.OAUTH_KEY_RETIRE, List.of("0123456789abcdef0123456789abcdef"));
        lines.put(ServerCommand.OAUTH_SETTING, List.of());
        lines.put(ServerCommand.OAUTH_KEY_ROTATE, List.of());
        lines.put(ServerCommand.ATTACHMENTS_CHECK, List.of("--purge-orphans"));
        lines.put(ServerCommand.ATTACHMENTS_REKEY, List.of("--from=key-a"));
        lines.put(ServerCommand.ATTACHMENTS_KEY_CREATE, List.of());
        lines.put(ServerCommand.TESTS_MIGRATE, List.of("export", "--project=e2e", "--out=" + tmp.resolve("cases.json")));
        lines.put(ServerCommand.RULES_PUBLISH, List.of("--set=S", "--reason=r"));
        lines.put(ServerCommand.RULES_EXPORT, List.of("--project=e2e", "--out=" + tmp.resolve("export.md")));
        lines.put(ServerCommand.RULES_IMPORT, List.of("--set=S", "--from=" + rules));
        lines.put(ServerCommand.RULE_SET, List.of("list"));
        return lines;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9024")
    @Test
    @DisplayName("CLI-015 / DRV-012 / SET-018 without a registered driver every command of the database is DRIVER_NOT_CONFIGURED (exit 1) and names driver-register")
    void failsFast(OpenCli program) throws Exception {
        Map<ServerCommand, List<String>> lines = linesThatNeedTheDatabase();
        // driver-register uses the database when there is one, and is the command that works without a driver
        assertThat(lines.keySet()).as("every command of the database").containsExactlyInAnyOrderElementsOf(
                Arrays.stream(ServerCommand.values()).filter(ServerCommand::usesDatabase)
                        .filter(command -> command != ServerCommand.DRIVER_REGISTER).toList());
        lines.forEach((command, operands) -> {
            Outcome result = program.run(new RecordingOutput(),
                    Stream.concat(Stream.of(command.cliName()), operands.stream()).toArray(String[]::new));

            assertThat(result.exitCode()).as(command.cliName()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).as(command.cliName()).contains(ServerErrorCode.DRIVER_NOT_CONFIGURED);
            assertThat(program.report(result)).as(command.cliName()).contains("driver-register");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10147")
    @Test
    @DisplayName("CLI-015 a start without a registered driver creates no database bean, and its report names driver-register")
    void startsWithoutADatabaseBean(Cli cli, CapturedOutput captured) {
        Outcome result = cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), "migrate");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(captured.getAll()).contains("driver-register").doesNotContain("Hikari");
        // the components of the database configuration are imported (their names are class names), so ask by type
        var context = Objects.requireNonNull(result.context());
        assertThat(context.getBeanFactory().getBeanNamesForType(CliLedger.class)).isEmpty();
        assertThat(context.containsBean("dataSource")).isFalse();
    }
}
