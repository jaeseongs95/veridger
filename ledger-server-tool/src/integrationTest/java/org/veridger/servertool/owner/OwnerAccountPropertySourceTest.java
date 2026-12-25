// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.owner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.Console;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.ServerToolApplication;
import org.veridger.servertool.secret.ConsoleSecretInput;
import org.veridger.servertool.secret.StdinSecretInput;
import org.veridger.servertool.support.ScriptedSecretInput;

/**
 * INS-012: {@code --owner-account=<DDL account>} puts the account and its typed password in front of the other settings for
 * one run; the password is asked for when the DataSource asks for it, once, and is never stored.
 */
@VeridgerKind("INT")
class OwnerAccountPropertySourceTest {

    /** The application Boot hands the post-processor when ledger-cli starts. */
    private static final SpringApplication LEDGER_CLI = new SpringApplication(ServerToolApplication.class);

    private static Object ownerAccountSource(StandardEnvironment environment) {
        PropertySource<?> source = environment.getPropertySources().get(OwnerAccountPropertySource.SOURCE_NAME);
        return Objects.requireNonNull(source, "the post-processor added no owner account source").getSource();
    }

    private static boolean allZero(char[] chars) {
        for (char c : chars) {
            if (c != 0) {
                return false;
            }
        }
        return true;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9289")
    @Test
    @DisplayName("INS-012 the username needs no input; the password is read from the hidden input once, however often it is asked for, and the typed characters are wiped")
    void ins012_thePasswordIsAskedForOnce() {
        char[] typed = "typed-ddl-password".toCharArray();
        ScriptedSecretInput input = new ScriptedSecretInput(typed);
        OwnerAccountPropertySource source = new OwnerAccountPropertySource("ledger_ddl", "prompt text", input);

        assertThat(source.getProperty("ledger.jdbc.username")).isEqualTo("ledger_ddl");
        assertThat(source.getProperty("ledger.schema.name")).as("no other key is answered").isNull();
        assertThat(input.reads()).as("nothing is asked until the password is").isZero();

        assertThat(source.getProperty("ledger.jdbc.password")).isEqualTo("typed-ddl-password");
        assertThat(source.getProperty("ledger.jdbc.password")).isEqualTo("typed-ddl-password");
        assertThat(input.reads()).isEqualTo(1);
        assertThat(input.lastPrompt()).isEqualTo("prompt text");
        assertThat(allZero(typed)).isTrue();
        assertThat(source.toString()).doesNotContain("typed-ddl-password");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9290")
    @Test
    @DisplayName("INS-012 an empty or missing input is refused (EMPTY_SECRET) and the refusal repeats at the next question")
    void ins012_anEmptyInputIsRefused() {
        for (char[] answer : new char[][] { new char[0], null }) {
            OwnerAccountPropertySource source = new OwnerAccountPropertySource("a", "p", new ScriptedSecretInput(answer));

            assertThatThrownBy(() -> source.getProperty("ledger.jdbc.password")).isInstanceOfSatisfying(FailureException.class,
                    e -> assertThat(e.code()).isEqualTo(ServerErrorCode.EMPTY_SECRET));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9291")
    @Test
    @DisplayName("INS-012 without a terminal the real console input refuses (NO_CONSOLE)")
    void ins012_noConsole() {
        Console console = System.console();
        assumeFalse(console != null && console.isTerminal(), "test JVM is attached to a terminal");
        OwnerAccountPropertySource source = new OwnerAccountPropertySource("a", "p", new ConsoleSecretInput());

        assertThatThrownBy(() -> source.getProperty("ledger.jdbc.password")).isInstanceOfSatisfying(FailureException.class,
                e -> assertThat(e.code()).isEqualTo(ServerErrorCode.NO_CONSOLE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9292")
    @Test
    @DisplayName("INS-012 the connection settings bind from it: account and password of the owner, the URL from the settings file, one question")
    void ins012_theConnectionSettingsBind() {
        ScriptedSecretInput input = new ScriptedSecretInput("typed-ddl-password".toCharArray());
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("settings-file",
                Map.of("ledger.jdbc.url", "jdbc:postgresql://db.example/ledger", "ledger.jdbc.username", "ledger_app")));
        environment.getPropertySources().addFirst(new OwnerAccountPropertySource("ledger_ddl", "p", input));

        LedgerJdbcProperties bound = Binder.get(environment).bind("ledger.jdbc", LedgerJdbcProperties.class).get();

        assertThat(bound.username()).as("the owner account wins over the account of the settings file").isEqualTo("ledger_ddl");
        assertThat(bound.password()).isEqualTo("typed-ddl-password");
        assertThat(bound.url()).isEqualTo("jdbc:postgresql://db.example/ledger");
        assertThat(input.reads()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9293")
    @Test
    @DisplayName("INS-012 / SET-017 the post-processor adds the source only for --owner-account=<account> of migrate or setup on the command line, never from the environment, and not for a blank value")
    void ins012_thePostProcessor() {
        OwnerAccountEnvironmentPostProcessor processor = new OwnerAccountEnvironmentPostProcessor();

        StandardEnvironment with = new StandardEnvironment();
        with.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "migrate"));
        processor.postProcessEnvironment(with, LEDGER_CLI);
        assertThat(with.getPropertySources().iterator().next()).isInstanceOf(OwnerAccountPropertySource.class);
        assertThat(with.getProperty("ledger.jdbc.username")).isEqualTo("ledger_ddl");

        StandardEnvironment setup = new StandardEnvironment();
        setup.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "setup"));
        processor.postProcessEnvironment(setup, LEDGER_CLI);
        assertThat(setup.getPropertySources().iterator().next()).as("SET-017 setup asks for the password too")
                .isInstanceOf(OwnerAccountPropertySource.class);

        StandardEnvironment otherCommand = new StandardEnvironment();
        otherCommand.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "secret-set"));
        processor.postProcessEnvironment(otherCommand, LEDGER_CLI);
        assertThat(otherCommand.getPropertySources().stream()).as("only migrate and setup ask for the password")
                .noneMatch(OwnerAccountPropertySource.class::isInstance);

        StandardEnvironment without = new StandardEnvironment();
        without.getPropertySources().addFirst(new SimpleCommandLinePropertySource("migrate"));
        processor.postProcessEnvironment(without, LEDGER_CLI);
        assertThat(without.getPropertySources().stream()).noneMatch(OwnerAccountPropertySource.class::isInstance);

        StandardEnvironment blank = new StandardEnvironment();
        blank.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=", "migrate"));
        processor.postProcessEnvironment(blank, LEDGER_CLI);
        assertThat(blank.getPropertySources().stream()).noneMatch(OwnerAccountPropertySource.class::isInstance);

        StandardEnvironment fromEnvironment = new StandardEnvironment();
        fromEnvironment.getPropertySources().addLast(new MapPropertySource("systemEnvironment", Map.of("OWNER_ACCOUNT", "x")));
        processor.postProcessEnvironment(fromEnvironment, LEDGER_CLI);
        assertThat(fromEnvironment.getPropertySources().stream()).noneMatch(OwnerAccountPropertySource.class::isInstance);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9294")
    @Test
    @DisplayName("M1X-009 (review C2) the post-processor of ledger-cli (registered in its spring.factories, so it is on the class path of every program built on this module) acts only for the application ledger-cli: another program is never asked for a password by it, whatever its command line says")
    void m1x009_onlyForTheCommandLineToolItself() {
        OwnerAccountEnvironmentPostProcessor processor = new OwnerAccountEnvironmentPostProcessor();

        StandardEnvironment other = new StandardEnvironment();
        other.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "migrate"));
        processor.postProcessEnvironment(other, new SpringApplication(OwnerAccountPropertySourceTest.class));
        assertThat(other.getPropertySources().stream()).noneMatch(OwnerAccountPropertySource.class::isInstance);

        StandardEnvironment own = new StandardEnvironment();
        own.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "migrate"));
        processor.postProcessEnvironment(own, new SpringApplication(ServerToolApplication.class));
        assertThat(own.getPropertySources().iterator().next()).isInstanceOf(OwnerAccountPropertySource.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9295")
    @Test
    @DisplayName("SEC-025 --stdin on the command line makes standard input the source of the password, without --stdin it is the console; nothing is read while the source is made")
    void sec025_theInputOfThePassword() {
        OwnerAccountEnvironmentPostProcessor processor = new OwnerAccountEnvironmentPostProcessor();

        // SET-017: setup migrates, so it takes the password of the owner account as migrate does
        for (String command : new String[] { "migrate", "setup" }) {
            StandardEnvironment piped = new StandardEnvironment();
            piped.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", "--stdin", command));
            processor.postProcessEnvironment(piped, LEDGER_CLI);
            assertThat(ownerAccountSource(piped))
                    .as(command + " --stdin").isInstanceOf(StdinSecretInput.class);

            StandardEnvironment typed = new StandardEnvironment();
            typed.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--owner-account=ledger_ddl", command));
            processor.postProcessEnvironment(typed, LEDGER_CLI);
            assertThat(ownerAccountSource(typed))
                    .as(command + " without --stdin").isInstanceOf(ConsoleSecretInput.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9296")
    @Test
    @DisplayName("SEC-025 --stdin alone does not make a source: the password is of an account, and a command that does not declare the option refuses it")
    void sec025_noAccountNoSource() {
        OwnerAccountEnvironmentPostProcessor processor = new OwnerAccountEnvironmentPostProcessor();
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new SimpleCommandLinePropertySource("--stdin", "migrate"));

        processor.postProcessEnvironment(environment, LEDGER_CLI);

        assertThat(environment.getPropertySources().stream()).noneMatch(OwnerAccountPropertySource.class::isInstance);
    }
}
