// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.client.ClientProgram;
import org.veridger.client.support.CliExtension;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.StandaloneCommand;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.hookclient.CommandClient;

/**
 * JUnit extension that hands a test the whole program: a {@link Program}, which runs a line where the program has it run, or an
 * {@link OpenProgram}, which has the commands of each side open for the test JVM.
 */
final class ProgramExtension implements ParameterResolver {

    /** Runs each line as {@code ledger-cli.jar} has it run, in an application of its own, with the report of a failure on the console. */
    static final class Program {

        Outcome run(Path secretsDirectory, CliOutput output, String... args) {
            return run(secretsDirectory, "", output, args);
        }

        /** @param standardInput what a pipe would give the program */
        Outcome run(Path secretsDirectory, String standardInput, CliOutput output, String... args) {
            if (CommandClient.takes(args)) {
                try (ClientProgram client = new CliExtension.Cli().withStandardInput(standardInput).open(secretsDirectory)) {
                    Outcome outcome = client.run(output, args);
                    if (outcome.failure() != null) {
                        new StreamCliOutput().warn(client.report(outcome));
                    }
                    return outcome;
                }
            }
            if (new DefaultApplicationArguments(args).getNonOptionArgs().stream().findFirst().flatMap(CliCommand::parse).isEmpty()) {
                return new Outcome(StandaloneCommand.refuse(LedgerCliApplication.program(), args, new StreamCliOutput()), null, null);
            }
            return new org.veridger.servertool.support.CliExtension.Cli().withStandardInput(standardInput)
                    .run(secretsDirectory, null, output, args);
        }
    }

    /** The open commands of both sides, without a database and without settings of a test. */
    record OpenProgram(OpenCli client, OpenCli server) implements AutoCloseable {

        /** The program that runs this line. */
        OpenCli of(String... args) {
            return CommandClient.takes(args) ? client : server;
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
