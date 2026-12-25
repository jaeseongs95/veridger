// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.support;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.client.ClientApplication;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;

/**
 * JUnit extension that hands a test a {@link Cli} to start the application of the client side ({@link ProgramStart}), or the
 * {@link OpenCli}, one program for the test JVM that has no settings of a test and stays open: a start costs far more than most
 * commands.
 */
public final class CliExtension implements ParameterResolver {

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Cli {

        private final List<String> settings;
        private final Consumer<GenericApplicationContext> setup;

        public Cli() {
            this(List.of(), _ -> {
            });
        }

        /** A Cli whose standard input holds these bytes (what a pipe would give {@code --stdin}). */
        public Cli withStandardInput(String text) {
            return withBeans(context -> ProgramStart
                    .standardInput(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).accept(context));
        }

        /** A Cli whose Spring Environment contains these simulated environment variables without passing them on argv. */
        public Cli withEnvironment(Map<String, String> variables) {
            return withBeans(ProgramStart.environment(variables));
        }

        /** A Cli whose application also gets the beans that this registers (a seam of the product that a test plays). */
        public Cli withBeans(Consumer<GenericApplicationContext> registration) {
            return new Cli(settings, setup.andThen(registration));
        }

        public Outcome run(Path secretsDirectory, CliOutput output, String... args) {
            return ProgramStart.run(ClientApplication.application(), output, setup, settings(secretsDirectory), args);
        }

        /** Starts the application with a first line that has nothing to do with the test, the size of an empty file, and keeps it open. */
        public OpenCli open(Path secretsDirectory) {
            try {
                Path file = Files.createTempFile("open-cli-", ".txt");
                try {
                    return OpenCli.start(ClientApplication.application(), _ -> {
                    }, setup, settings(secretsDirectory), "attachments-prepare", file.toString());
                } finally {
                    Files.delete(file);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private List<String> settings(Path secretsDirectory) {
            return Stream.concat(Stream.of("--ledger.secrets.directory=" + secretsDirectory), settings.stream()).toList();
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
