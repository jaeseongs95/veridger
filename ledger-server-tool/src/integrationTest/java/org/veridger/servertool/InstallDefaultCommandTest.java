// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.servertool.secret.SecretVault;
import org.veridger.servertool.seed.InstallDefaultCommand;
import org.veridger.servertool.support.CliExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * SET-007, SET-009 and SET-018 (the part of the defaults of an installation): {@code install-default <name>} prints one default of the
 * seed bundle and nothing else, needs no database and no driver; the classes that used to hold the defaults as constants ask for
 * them now.
 */
@VeridgerKind("INT")
@ExtendWith(CliExtension.class)
class InstallDefaultCommandTest {

    static Stream<Arguments> defaults() {
        return Stream.of(Arguments.of("instance-name", "veridger"), Arguments.of("mcp-port", "8765"),
                Arguments.of("admin-port", "8865"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8993")
    @ParameterizedTest
    @MethodSource("defaults")
    @DisplayName("SET-007 / SET-018 install-default <name> prints the value of the bundle on one line and nothing else, without a driver")
    void printsTheDefault(String name, String value, OpenCli program) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = program.run(output, "install-default", name);

        assertThat(result.exitCode()).isZero();
        assertThat(output.info()).isEqualTo(value);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d18-1")
    @Test
    @DisplayName("a command makes only what it needs: no secret store, driver registrar or JSON mapper is made for install-default")
    void makesOnlyWhatItNeeds() {
        List<Class<?>> unused = List.of(SecretVault.class, DriverRegistrar.class, DriverRegistrationFile.class, JsonMapper.class);
        Map<Class<?>, Boolean> made = new HashMap<>();
        // the context closes before the run returns, so its beans are looked at when it says that it closes
        ApplicationListener<ContextClosedEvent> closing = closed -> {
            ConfigurableListableBeanFactory beans =
                    ((ConfigurableApplicationContext) closed.getApplicationContext()).getBeanFactory();
            Stream.concat(Stream.of(InstallDefaultCommand.class), unused.stream()).forEach(type -> {
                String[] names = beans.getBeanNamesForType(type, false, false);
                assertThat(names).as(type.getSimpleName()).hasSize(1);
                made.put(type, beans.containsSingleton(names[0]));
            });
        };

        Outcome result = ProgramStart.run(new SpringApplication(ServerToolApplication.class), new RecordingOutput(),
                context -> context.addApplicationListener(closing),
                List.of("--ledger.secrets.directory=" + ProgramStart.folderNeverMade()), "install-default", "mcp-port");

        assertThat(result.exitCode()).isZero();
        assertThat(made).containsEntry(InstallDefaultCommand.class, true);
        unused.forEach(type -> assertThat(made).containsEntry(type, false));
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of(new String[] { "install-default", "no-such-default" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "install-default" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "install-default", "mcp-port", "admin-port" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "install-default", "mcp-port", "--mcp-port=1" }, ErrorCode.UNKNOWN_OPTION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8994")
    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("SET-007 an unknown name, no name, a second name and an option are usage errors (exit 2) and print nothing")
    void refusesAWrongCommandLine(String[] line, ErrorKey code, OpenCli program) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = program.run(output, line);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(code);
        assertThat(output.info()).isEmpty();
    }
}
