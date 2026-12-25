// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.client.ClientCommand;
import org.veridger.commandline.migration.MigrationStep;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.hookclient.CommandClient;
import org.veridger.servertool.ServerCommand;
import org.veridger.testing.database.TestDriverRegistration;

/** Which side runs a step of {@code tests-migrate}: the steps on the sources are of the client, the ones on the test cases of the server. */
@VeridgerKind("INT")
@ExtendWith({ ProgramExtension.class, EnglishMessages.class })
class MigrationStepsTest {

    @TempDir
    Path directory;

    private Path root;

    @BeforeEach
    void folder() throws Exception {
        root = directory.toRealPath();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9711")
    @Test
    @DisplayName("the step of tests-migrate decides: export and renumber run on the server side, which has the database; plan, apply, a word that is no step and no step at all do not")
    void theStepOfTestsMigrateDecides() {
        for (String command : List.of("tests-migrate export", "tests-migrate renumber a b.json", "--ledger.secrets.instance=x tests-migrate export")) {
            assertThat(CommandClient.takes(command.split(" "))).as(command).isFalse();
        }
        for (String command : List.of("tests-migrate plan export", "tests-migrate apply plan.json", "tests-migrate import", "tests-migrate")) {
            assertThat(CommandClient.takes(command.split(" "))).as(command).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10190")
    @Test
    @DisplayName("the resident program runs every command of the client side and none of the server side; of tests-migrate it runs the steps that need no database")
    void theResidentProgramRunsTheCommandsOfTheClientSide() {
        assertThat(ClientCommand.values()).allSatisfy(command -> assertThat(CommandClient.takes(command.cliName())).isTrue());
        assertThat(ServerCommand.values()).allSatisfy(command -> assertThat(CommandClient.takes(command.cliName()))
                .isEqualTo(command == ServerCommand.TESTS_MIGRATE));
        assertThat(MigrationStep.values()).allSatisfy(step -> assertThat(CommandClient.takes("tests-migrate",
                step.name().toLowerCase(Locale.ROOT)))
                .isNotEqualTo(step.usesDatabase()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9691")
    @Test
    @DisplayName("INS-039 the steps of tests-migrate on the sources run with a database that is down; the steps on the test cases need it")
    void ins039_migrationOfTheSourcesRunsWithoutTheDatabase(Program program) throws Exception {
        Path repo = Files.createDirectories(root.resolve("repo"));
        Path source = Files.writeString(repo.resolve("CartTest.java"), """
                import org.junit.jupiter.api.Test;

                class CartTest {
                    @Test void adds() { }
                }
                """);
        Path cases = Files.writeString(root.resolve("cases.json"), """
                {"format":"veridger-migrate-cases","format_version":1,"project_id":"shop",
                 "cases":[{"case_id":"SHOP-TC-UNIT-0001","test_ref":"CartTest.adds()"}]}""");
        Path plan = root.resolve("plan.json");

        assertThat(migrate(program, "plan", repo.toString(), "--root=" + repo, "--cases=" + cases, "--kind=**=UNIT", "--out=" + plan)
                .exitCode()).isZero();
        assertThat(migrate(program, "apply", plan.toString(), "--root=" + repo).exitCode()).isZero();
        assertThat(source).content().contains("@VeridgerCase(\"SHOP-TC-UNIT-0001\")");

        Path out = root.resolve("out.json");
        assertThat(migrate(program, "export", "--project=shop", "--out=" + out).failure()).isNotNull();
        assertThat(migrate(program, "renumber", root.resolve("request.json").toString(), "--out=" + out).failure()).isNotNull();
        assertThat(out).doesNotExist();
    }

    /** Runs a step with a registered driver and a PostgreSQL that nobody listens at (port 1). */
    private Outcome migrate(Program program, String... args) {
        Stream<String> settings = TestDriverRegistration.settings().entrySet().stream()
                .map(setting -> "--" + setting.getKey() + "=" + setting.getValue());
        return program.run(root.resolve("secrets"), new RecordingOutput(), Stream.of(Stream.of("tests-migrate"), Stream.of(args),
                Stream.of("--ledger.jdbc.url=jdbc:postgresql://127.0.0.1:1/none"), settings).flatMap(line -> line).toArray(String[]::new));
    }
}
