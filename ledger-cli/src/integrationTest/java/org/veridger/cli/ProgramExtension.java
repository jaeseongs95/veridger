// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;

/**
 * JUnit extension that hands a test the whole program: a {@link Program}, which starts the application of the side that has the
 * command, or an {@link OpenProgram}, which has one application of each side open for the test JVM.
 */
final class ProgramExtension implements ParameterResolver {

    /** Runs each line as {@code main} does, in an application of its own. */
    static final class Program {

        Outcome run(Path secretsDirectory, CliOutput output, String... args) {
            return run(secretsDirectory, "", output, args);
        }

        /** @param standardInput what a pipe would give the program */
        Outcome run(Path secretsDirectory, String standardInput, CliOutput output, String... args) {
            return Side.of(args).map(side -> switch (side) {
                case CLIENT -> new CliExtension.Cli().withStandardInput(standardInput).run(secretsDirectory, output, args);
                case SERVER -> new org.veridger.servertool.support.CliExtension.Cli().withStandardInput(standardInput)
                        .run(secretsDirectory, null, output, args);
            }).orElseGet(() -> new Outcome(StandaloneCommand.refuse(LedgerCliApplication.program(), args, new StreamCliOutput()), null, null));
        }
    }

    /** The open applications of both sides, without a database and without settings of a test. */
    record OpenProgram(OpenCli client, OpenCli server) implements AutoCloseable {

        /** The application that runs this line. */
        OpenCli of(String... args) {
            return Side.of(args).filter(side -> side == Side.CLIENT).isPresent() ? client : server;
        }

        @Override
        public void close() {
            client.close();
            server.close();
        }
    }

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(ProgramExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
        return List.of(Program.class, OpenProgram.class).contains(parameter.getParameter().getType());
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
        if (parameter.getParameter().getType() == Program.class) {
            return new Program();
        }
        return extension.getRoot().getStore(NAMESPACE).computeIfAbsent(OpenProgram.class,
                _ -> new OpenProgram(new CliExtension.Cli().open(ProgramStart.folderNeverMade()),
                        new org.veridger.servertool.support.CliExtension.Cli().open(ProgramStart.folderNeverMade())), OpenProgram.class);
    }
}
