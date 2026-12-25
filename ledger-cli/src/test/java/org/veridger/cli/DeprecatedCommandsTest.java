// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.Deprecation;
import org.veridger.domain.rule.Deprecation.Kind;
import org.veridger.domain.rule.Deprecations;
import org.veridger.servertool.ServerCommand;

/** CMP-22: the deprecations of this release name commands and options that exist. */
@VeridgerKind("UNIT")
class DeprecatedCommandsTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6225")
    @Test
    @DisplayName("CMP-22 every command and option that this release deprecates is a command and an option of ledger-cli")
    void theDeprecationsOfThisReleaseNameRealCommands() {
        List<String> commands = Arrays.stream(CliCommand.values()).map(CliCommand::cliName).toList();
        for (Deprecation entry : Deprecations.PRODUCT.of(Kind.CLI_COMMAND)) {
            assertThat(commands).contains(entry.name());
        }
        for (Deprecation entry : Deprecations.PRODUCT.of(Kind.CLI_OPTION)) {
            String[] parts = entry.name().split(" --", 2);
            assertThat(commands).contains(parts[0]);
            assertThat(Bundles.ENGLISH.load().getProperty(CliCommand.values()[commands.indexOf(parts[0])].usageKey())).as("the usage of %s", parts[0])
                    .containsPattern("--" + Pattern.quote(parts[1]) + "(?![a-z0-9-])");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7929")
    @Test
    @DisplayName("every command of the server leaves ledger-cli and names ledger-server-tool.jar as its replacement; tests-migrate, which no program keeps, is deprecated as a whole instead")
    void everyCommandOfTheServerLeavesThisProgram() {
        assertThat(Deprecations.PRODUCT.of(Kind.MOVED_CLI_COMMAND)).allSatisfy(entry ->
                assertThat(entry.replacement()).isEqualTo("java -jar ledger-server-tool.jar"));
        assertThat(Stream.of(Kind.MOVED_CLI_COMMAND, Kind.CLI_COMMAND).flatMap(kind -> Deprecations.PRODUCT.of(kind).stream())
                .map(Deprecation::name)).containsExactlyInAnyOrderElementsOf(
                        Arrays.stream(ServerCommand.values()).map(ServerCommand::cliName).toList());
    }
}
