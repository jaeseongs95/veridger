// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.support;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.client.ClientProgram;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;

/**
 * JUnit extension that hands a test a {@link Cli} to open the commands of the client side for a caller of its own
 * ({@link ClientProgram}), or the {@link OpenCli}, one program for the test JVM whose caller has no settings: opening one costs far
 * more than most commands.
 */
public final class CliExtension implements ParameterResolver {

    private static final Pattern OF_THE_PRODUCT = Pattern.compile("(LEDGER|VERIDGER|SPRING|LOGGING|ACTIONS|GITHUB)_.*|DEBUG|TRACE",
            Pattern.CASE_INSENSITIVE);

    /** The variables of a caller are those of the test JVM and the ones that the test adds. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Cli {

        private final Path folder;
        private final Map<String, String> variables;
        private final String input;
        private final Consumer<GenericApplicationContext> setup;

        public Cli() {
            this(Path.of("").toAbsolutePath(), Map.of(), "", _ -> {
            });
        }

        /** A Cli whose caller has this standard input. */
        public Cli withStandardInput(String text) {
            return new Cli(folder, variables, text, setup);
        }

        /** A Cli whose caller has these environment variables too. */
        public Cli withEnvironment(Map<String, String> added) {
            return new Cli(folder, added, input, setup);
        }

        /** A Cli whose caller was started in this folder. */
        public Cli in(Path other) {
            return new Cli(other, variables, input, setup);
        }

        /** A Cli whose application also gets the beans that this registers (a seam of the product that a test plays). */
        public Cli withBeans(Consumer<GenericApplicationContext> registration) {
            return new Cli(folder, variables, input, setup.andThen(registration));
        }

        /** Runs one command line in a program of its own. */
        public Outcome run(Path secretsDirectory, CliOutput output, String... args) {
            try (OpenCli program = open(secretsDirectory)) {
                return program.run(output, args);
            }
        }

        public ClientProgram open(Path secretsDirectory) {
            Map<String, String> all = new HashMap<>(System.getenv());
            // the variables the program reads come from the test alone, not from the machine that runs it
            all.keySet().removeIf(name -> OF_THE_PRODUCT.matcher(name).matches());
            all.putAll(variables);
            return new ClientProgram(new ClientProgram.Caller(folder, all,
                    Map.of("ledger.secrets.directory", secretsDirectory.toString()), input), setup);
        }
    }

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(CliExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
        return List.of(Cli.class, OpenCli.class).contains(parameter.getParameter().getType());
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
        if (parameter.getParameter().getType() == Cli.class) {
            return new Cli();
        }
        return extension.getRoot().getStore(NAMESPACE)
                .computeIfAbsent(OpenCli.class, _ -> new Cli().open(ProgramStart.folderNeverMade()), OpenCli.class);
    }
}
