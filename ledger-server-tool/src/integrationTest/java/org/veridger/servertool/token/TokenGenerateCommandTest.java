// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresOwnerOnlyStorage;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;

/** INS-014: {@code token-generate <name> [--print]} stores a random token once, keeps it on a re-run and shows it only when asked, once. */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class TokenGenerateCommandTest {

    @TempDir
    Path tmp;

    private Path directory() {
        return tmp.resolve("secrets");
    }

    /** The folder of {@code ledger.mcp.token} (SPL-002: {@code SecretFolder}). */
    private Path mcp() {
        return directory().resolve("mcp");
    }

    /** The folder of {@code ledger.admin.*}: the admin web alone reads it. */
    private Path admin() {
        return directory().resolve("admin");
    }

    /** The program of a test that runs more than one line; what it makes is in the folder of the test. */
    private OpenCli open(Cli cli) {
        return cli.open(directory());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9326")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("INS-014 a new token is stored as a secret file and is not printed; a second run keeps the stored value and says so")
    void ins014_storesOnceAndKeeps(Cli cli, CapturedOutput captured) throws IOException {
        try (OpenCli program = open(cli)) {
            RecordingOutput first = new RecordingOutput();
            Outcome created = program.run(first, "token-generate", "ledger.mcp.token");

            assertThat(created.exitCode()).isZero();
            Path file = mcp().resolve("ledger.mcp.token");
            String token = Files.readString(file);
            assertThat(token).matches("[A-Za-z0-9_-]{43}");
            assertThat(first.info()).contains("ledger.mcp.token").contains(file.toString()).doesNotContain(token);
            assertThat(captured.getAll()).doesNotContain(token);

            RecordingOutput second = new RecordingOutput();
            Outcome kept = program.run(second, "token-generate", "ledger.mcp.token");

            assertThat(kept.exitCode()).isZero();
            assertThat(Files.readString(file)).as("an existing token is never replaced").isEqualTo(token);
            assertThat(second.info()).contains("already exists").doesNotContain(token);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9327")
    @Test
    @RequiresPosixPermissions
    @DisplayName("INS-014 the file is owner-only: the directory 0700 and the file 0600, like secret-set")
    void ins014_ownerOnlyModes(Cli cli) throws IOException {
        cli.run(directory(), null, new RecordingOutput(), "token-generate", "ledger.mcp.token");

        assertThat(Files.getPosixFilePermissions(directory())).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(mcp())).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(mcp().resolve("ledger.mcp.token")))
                .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9328")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("INS-014 --print shows a token that this run created, once and only then; a kept token is never shown; two tokens differ")
    void ins014_printShowsAnewTokenOnce(Cli cli) throws IOException {
        try (OpenCli program = open(cli)) {
            RecordingOutput created = new RecordingOutput();
            program.run(created, "token-generate", "ledger.admin.token", "--print");
            String admin = Files.readString(admin().resolve("ledger.admin.token"));
            assertThat(created.info()).contains(admin);

            RecordingOutput kept = new RecordingOutput();
            program.run(kept, "token-generate", "ledger.admin.token", "--print");
            assertThat(kept.info()).doesNotContain(admin);

            RecordingOutput agent = new RecordingOutput();
            program.run(agent, "token-generate", "ledger.mcp.token", "--print");
            String mcp = Files.readString(mcp().resolve("ledger.mcp.token"));
            assertThat(agent.info()).contains(mcp);
            assertThat(mcp).as("the agent token differs from the admin token").isNotEqualTo(admin);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9329")
    @Test
    @RequiresOwnerOnlyStorage
    @DisplayName("INS-047 --copy-to: the same token is stored under a second name once (the admin web has to know the token of the agents); a copy that exists is never replaced, a missing copy of a kept token is made; the value is never printed")
    void ins047_copyTo(Cli cli, CapturedOutput captured) throws IOException {
        try (OpenCli program = open(cli)) {
            RecordingOutput first = new RecordingOutput();
            Outcome created = program.run(first, "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token");

            assertThat(created.exitCode()).isZero();
            String token = Files.readString(mcp().resolve("ledger.mcp.token"));
            assertThat(Files.readString(admin().resolve("ledger.admin.agent-token"))).as("the copy is in the folder of the admin web")
                    .isEqualTo(token);
            assertThat(Files.exists(mcp().resolve("ledger.admin.agent-token"))).as("and not in the folder of the MCP server").isFalse();
            assertThat(first.info()).contains("ledger.admin.agent-token").doesNotContain(token);

            Files.delete(admin().resolve("ledger.admin.agent-token"));
            RecordingOutput second = new RecordingOutput();
            Outcome repaired = program.run(second, "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token");

            assertThat(repaired.exitCode()).isZero();
            assertThat(second.info()).contains("already exists");
            assertThat(Files.readString(mcp().resolve("ledger.mcp.token"))).as("the token is kept").isEqualTo(token);
            assertThat(Files.readString(admin().resolve("ledger.admin.agent-token"))).as("the copy is made again").isEqualTo(token);

            Files.writeString(admin().resolve("ledger.admin.agent-token"), "a-different-token-0123456789");
            program.run(new RecordingOutput(), "token-generate", "ledger.mcp.token", "--copy-to=ledger.admin.agent-token");
            assertThat(Files.readString(admin().resolve("ledger.admin.agent-token"))).as("a copy that exists is not replaced")
                    .isEqualTo("a-different-token-0123456789");
            assertThat(captured.getAll()).doesNotContain(token);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9330")
    @Test
    @DisplayName("INS-047 --copy-to needs a name that is not the token itself, and a value: a usage error that stores nothing")
    void ins047_copyToRefusals(Cli cli) {
        try (OpenCli program = open(cli)) {
            Outcome same = program.run(new RecordingOutput(), "token-generate", "ledger.mcp.token", "--copy-to=ledger.mcp.token");
            Outcome blank = program.run(new RecordingOutput(), "token-generate", "ledger.mcp.token", "--copy-to");
            Outcome bad = program.run(new RecordingOutput(), "token-generate", "ledger.mcp.token", "--copy-to=../x");
            Outcome unknown = program.run(new RecordingOutput(), "token-generate", "ledger.mcp.token", "--copy-to=cloudflare-api-token");
            Outcome unknownName = program.run(new RecordingOutput(), "token-generate", "cloudflare-api-token");

            assertThat(unknown.code()).as("the name of the copy is looked at before anything is stored")
                    .contains(ServerErrorCode.UNKNOWN_SECRET_NAME);
            assertThat(unknownName.code()).contains(ServerErrorCode.UNKNOWN_SECRET_NAME);
            assertThat(same.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
            assertThat(same.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(blank.code()).contains(ErrorCode.MISSING_OPTION_VALUE);
            assertThat(bad.code()).contains(ServerErrorCode.INVALID_SECRET_NAME);
            assertThat(Files.exists(directory())).isFalse();
        }
    }

    private static Map<String, ErrorKey> refusals() {
        return Map.of(
                "token-generate", ErrorCode.MISSING_ARGUMENT,
                "token-generate a b", ErrorCode.TOO_MANY_ARGUMENTS,
                "token-generate a --print=yes", ErrorCode.INVALID_OPTION_VALUE,
                "token-generate ../x", ServerErrorCode.INVALID_SECRET_NAME,
                "token-generate UPPER", ServerErrorCode.INVALID_SECRET_NAME);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9331")
    @Test
    @DisplayName("INS-014 a wrong command line is refused and stores nothing")
    void ins014_refusals(Cli cli) {
        try (OpenCli program = open(cli)) {
            refusals().forEach((line, code) -> {
                Outcome result = program.run(new RecordingOutput(), line.split(" "));

                assertThat(result.exitCode()).as(line)
                        .isEqualTo((code instanceof ErrorCode ? ExitStatus.USAGE : ExitStatus.FAILURE).code());
                assertThat(result.code()).as(line).contains(code);
            });
        }
        assertThat(Files.exists(directory())).isFalse();
    }
}
