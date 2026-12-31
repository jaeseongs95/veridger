// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandArgument;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.CommandOption;

/**
 * Reads the operands and the options of a command from its {@link CommandContext}. The options have the form that Spring Boot's
 * own parser understands, {@code --name=value}
 * (<a href="https://docs.spring.io/spring-boot/reference/features/external-config.html">Spring Boot external config</a>).
 * A value is never written as a second word, because Boot reads that as a non-option argument. The runner has already refused
 * every option a command does not declare.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CliOptions {

    /** The words after the command name. */
    public static List<String> operands(CommandContext context) {
        return context.parsedInput().arguments().stream().map(CommandArgument::value).toList();
    }

    /** The names of the options that the line gives. */
    public static Set<String> names(CommandContext context) {
        return context.parsedInput().options().stream().map(CommandOption::longName).collect(Collectors.toUnmodifiableSet());
    }

    /** Whether the line gives the option {@code --name}, with a value or without. */
    public static boolean given(CommandContext context, String name) {
        return named(context, name).findAny().isPresent();
    }

    /** Every value of {@code --name=<value>}: null when the option is absent, empty when it is given without a value. */
    public static @Nullable List<String> values(CommandContext context, String name) {
        return given(context, name)
                ? named(context, name).flatMap(option -> Stream.ofNullable(option.value())).toList()
                : null;
    }

    private static Stream<CommandOption> named(CommandContext context, String name) {
        return context.parsedInput().options().stream().filter(option -> Objects.equals(option.longName(), name));
    }

    /**
     * The operand of a command that takes exactly one.
     *
     * @throws UsageException MISSING_ARGUMENT for none, TOO_MANY_ARGUMENTS for more than one
     */
    public static String onlyOperand(List<String> operands) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        return operands.getFirst();
    }

    /**
     * The value of {@code --name=<value>}, empty when the option is absent.
     *
     * @throws UsageException MISSING_OPTION_VALUE for {@code --name} or {@code --name=} (no value), TOO_MANY_ARGUMENTS
     *         for the option given twice
     */
    public static Optional<String> value(CommandContext context, String name) {
        return Optional.ofNullable(valueOrNull(context, name));
    }

    /**
     * As {@link #value}, but an absent option is null (the method says "not given" with a null, it does not turn an
     * {@link Optional} back into one). This is the one place where an option that was not given becomes null, for the commands of
     * the application services whose records say "not given" with a null component ({@code CodeCommand},
     * {@code GrantCommand}); everything of this tool that is not such a record keeps the {@link Optional}. {@link #value} is
     * this method in an {@link Optional}.
     *
     * @throws UsageException MISSING_OPTION_VALUE for {@code --name} or {@code --name=} (no value), TOO_MANY_ARGUMENTS
     *         for the option given twice
     */
    public static @Nullable String valueOrNull(CommandContext context, String name) {
        List<String> values = values(context, name);
        if (values == null) {
            return null;
        }
        if (values.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        if (values.isEmpty() || values.getFirst().isBlank()) {
            throw new UsageException(ErrorCode.MISSING_OPTION_VALUE);
        }
        return values.getFirst();
    }

    /**
     * As {@link #valueOrNull}, for a whole number (white space around it is allowed).
     *
     * @throws UsageException INVALID_OPTION_VALUE when the value is not a number (the {@link NumberFormatException} is the
     *         cause; the message names no value)
     */
    public static @Nullable Integer integerOrNull(CommandContext context, String name) {
        String text = valueOrNull(context, name);
        if (text == null) {
            return null;
        }
        try {
            return Integer.valueOf(text.strip());
        } catch (NumberFormatException notANumber) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, notANumber);
        }
    }

    /** As {@link #value}, but the option is required: its absence is MISSING_ARGUMENT. */
    public static String required(CommandContext context, String name) {
        return value(context, name).orElseThrow(() -> new UsageException(ErrorCode.MISSING_ARGUMENT));
    }

    /**
     * Whether the flag {@code --name} is given; a flag has no value.
     *
     * @throws UsageException INVALID_OPTION_VALUE for {@code --name=<value>}
     */
    public static boolean flag(CommandContext context, String name) {
        List<String> values = values(context, name);
        if (values == null) {
            return false;
        }
        if (!values.isEmpty()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return true;
    }
}
