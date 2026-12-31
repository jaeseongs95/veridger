// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.shell.core.command.CommandOption;
import org.springframework.shell.core.command.CommandRegistry;
import org.springframework.shell.core.command.DefaultCommandParser;
import org.springframework.shell.core.command.ParsedInput;

/**
 * Spring Shell's parser, for the words of a command line as the program got them. The words are joined by the one character that
 * no word of a command line holds, and each value is quoted for the parser, so it comes back exactly as it was given, with its
 * blanks, quotes and backslashes.
 *
 * <p>The grammar is the one of the command lines of the product, which is Spring Boot's: an option is a word that begins with
 * {@code --} and holds its value after {@code =}, never in the next word; {@code --} ends the options; every other word, a single
 * dash included, is an operand, and the first operand names the command, also when options stand before it. Spring Shell reads
 * each of these forms otherwise, so the words are put into its own form for it.
 *
 * <p>Building a parser keeps the loggers of Spring Shell quiet ({@link ShellLogFilter}): they write the line, values included.
 */
public class LedgerCommandParser extends DefaultCommandParser {

    private static final String BETWEEN_WORDS = "\0";
    private static final String OPTION = "--";
    /** The value of an option that the line gives without one, which is not the same as an empty value. */
    private static final String NO_VALUE = "\0";

    public LedgerCommandParser(CommandRegistry commands) {
        super(commands);
        ShellLogFilter.install();
    }

    /**
     * The one input of the parser and of a runner of Spring Shell that holds these words.
     *
     * @throws UsageException INVALID_ENCODING for a word that holds the character between the words: the operating system gives
     *                        no such word, but a caller of the resident program can send one, and it would be read as two
     */
    public static String line(String... words) {
        if (Arrays.stream(words).anyMatch(word -> word.contains(BETWEEN_WORDS))) {
            throw new UsageException(ErrorCode.INVALID_ENCODING);
        }
        return String.join(BETWEEN_WORDS, words);
    }

    /**
     * What these words say, for a look at them before a command runs.
     *
     * @throws UsageException UNKNOWN_OPTION for an option without a name, INVALID_ENCODING as {@link #line}
     */
    public static ParsedInput read(String... words) {
        return new LedgerCommandParser(new CommandRegistry()).parse(line(words));
    }

    /** The word that names the command, if there is one. */
    public static Optional<String> commandWord(String... words) {
        int end = Arrays.asList(words).indexOf(OPTION);
        return Arrays.stream(words, 0, end < 0 ? words.length : end).filter(word -> !word.startsWith(OPTION)).findFirst()
                .or(() -> Arrays.stream(words).skip(end < 0 ? words.length : end + 1L).findFirst());
    }

    /** Whether a word is an option without a name, as {@code --=value}: Spring Boot refuses it with the word in its message. */
    public static boolean hasUnnamedOption(String... words) {
        return Arrays.stream(words).takeWhile(word -> !OPTION.equals(word))
                .anyMatch(word -> word.startsWith(OPTION + "="));
    }

    /** The names of the options that the line gives, each once, in their order. */
    public static SortedSet<String> optionNames(ParsedInput input) {
        SortedSet<String> names = new TreeSet<>();
        input.options().forEach(option -> names.add(Objects.requireNonNull(option.longName())));
        return names;
    }

    @Override
    public ParsedInput parse(String input) {
        ParsedInput parsed = super.parse(input);
        ParsedInput.Builder result = ParsedInput.builder().commandName(parsed.commandName());
        parsed.options().forEach(option -> result.addOption(NO_VALUE.equals(option.value())
                ? CommandOption.with().longName(option.longName()).build() : option));
        parsed.arguments().forEach(result::addArgument);
        return result.build();
    }

    /** The command first, then the options and operands, in the form in which Spring Shell reads each as what it is. */
    @Override
    protected List<String> tokenize(String input) {
        String[] words = input.split(BETWEEN_WORDS, -1);
        if (hasUnnamedOption(words)) {
            throw new UsageException(ErrorCode.UNKNOWN_OPTION);
        }
        List<String> tokens = new ArrayList<>();
        String command = null;
        boolean optionsEnded = false;
        for (String word : words) {
            if (!optionsEnded && OPTION.equals(word)) {
                optionsEnded = true;
            } else if (!optionsEnded && word.startsWith(OPTION)) {
                int equals = word.indexOf('=');
                tokens.add(equals < 0 ? word + "=" + NO_VALUE : word.substring(0, equals + 1) + quote(word.substring(equals + 1)));
            } else if (command == null) {
                command = word;
            } else {
                tokens.add(quote(word));
            }
        }
        // the name of a command is the one word that the parser takes as it is
        tokens.addFirst(Objects.requireNonNullElse(command, ""));
        return tokens;
    }

    private static String quote(String word) {
        return '"' + word.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
