// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.domain.error.ErrorPhrase;

/**
 * M1X-009 (review C1): the failure analyzer asks for the translator after a failed start, possibly while a bean is still being
 * made (the password of the owner account is asked for while the data source is made). The translator must not need any command bean
 * for a refusal that is no usage error, or that start would fail a second time and the user would see a stack trace.
 */
@VeridgerKind("UNIT")
@ExtendWith(EnglishMessages.class)
class CliErrorTranslatorTest {

    private static CliMessages messages() {
        return CliMessages.of(List.of("commandline-messages"));
    }

    /** The commands are looked up only when a usage text is made: asking before is a failure of the test. */
    private static final class UntouchedCommands implements ObjectProvider<LedgerCommand> {

        int asked;

        @Override
        public LedgerCommand getObject(@Nullable Object... args) {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }

        @Override
        public LedgerCommand getObject() {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }

        @Override
        public LedgerCommand getIfAvailable() {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }

        @Override
        public LedgerCommand getIfUnique() {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }

        @Override
        public java.util.stream.Stream<LedgerCommand> stream() {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }

        @Override
        public java.util.stream.Stream<LedgerCommand> orderedStream() {
            asked++;
            throw new IllegalStateException("the commands were asked for");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6226")
    @Test
    @DisplayName("M1X-009 (C1) the translator is made, and a refusal that is no usage error is translated, without asking for any command bean")
    void aFailureIsTranslatedWithoutTheCommandBeans() {
        UntouchedCommands commands = new UntouchedCommands();
        CliErrorTranslator translator = new CommandLineConfiguration().cliErrorTranslator(messages(), commands);

        CliErrorTranslator.Report report = translator.translate(new FailureException(ErrorCode.IO_FAILED, "a.txt"));

        assertThat(report.status()).isEqualTo(ExitStatus.FAILURE);
        assertThat(report.description()).isNotBlank();
        assertThat(report.action()).isNull();
        assertThat(commands.asked).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6227")
    @Test
    @DisplayName("M1X-009 the usage text of a refused command line is made from the commands that run, the header of their program first")
    void aUsageErrorListsTheCommandsThatRun() {
        LedgerCommand only = new LedgerCommand() {
            @Override
            public CommandName name() {
                return new CommandName() {
                    @Override
                    public String cliName() {
                        return "tests-migrate";
                    }

                    @Override
                    public String usageKey() {
                        return "usage.tests-migrate";
                    }
                };
            }

            @Override
            public void run(CommandContext context, CommandCall call) {
            }
        };
        ObjectProvider<LedgerCommand> provider = new ObjectProvider<>() {
            @Override
            public LedgerCommand getObject(@Nullable Object... args) {
                return only;
            }

            @Override
            public LedgerCommand getObject() {
                return only;
            }

            @Override
            public LedgerCommand getIfAvailable() {
                return only;
            }

            @Override
            public LedgerCommand getIfUnique() {
                return only;
            }

            @Override
            public java.util.stream.Stream<LedgerCommand> stream() {
                return java.util.stream.Stream.of(only);
            }

            @Override
            public java.util.stream.Stream<LedgerCommand> orderedStream() {
                return java.util.stream.Stream.of(only);
            }
        };

        CliErrorTranslator.Report report = new CommandLineConfiguration().cliErrorTranslator(messages(), provider)
                .translate(new UsageException(ErrorCode.MISSING_COMMAND));

        assertThat(report.status()).isEqualTo(ExitStatus.USAGE);
        assertThat(Objects.requireNonNull(report.action()).lines().toList()).hasSize(2);
        assertThat(report.action()).startsWith("Usage: java -jar ledger-cli.jar").contains("tests-migrate");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8374")
    @Test
    @DisplayName("a refusal of a command shows the words that the product put into it in the language of the reader, and keeps "
            + "a path as it is")
    void theWordsOfAnArgumentAreInTheLanguageOfTheReader() {
        CliErrorTranslator translator = new CommandLineConfiguration()
                .cliErrorTranslator(messages().in(Locale.KOREAN), new UntouchedCommands());

        CliErrorTranslator.Report report = translator.translate(new FailureException(ErrorCode.TESTS_MIGRATE_FILE_INVALID,
                "plan.json", ErrorPhrase.NOT_A_JSON_OBJECT.text()));

        assertThat(report.description()).contains("plan.json", "JSON 객체가 아님").doesNotContain("it is not");
    }
}
