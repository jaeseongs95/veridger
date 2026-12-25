// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Has the resident program run a command of {@code ledger-cli}. There is one resident program for the PC, so the command goes to the
 * one that runs, whatever its build: only the hook replaces a program. Where none runs, the one that is packed into
 * {@code ledger-cli.jar} is started, as it is where the hook was never installed.
 *
 * <p>A program of a release before 18.1.0 takes no commands. The command then goes to a program of a state folder of its own
 * ({@link StateFolder#ofCommands}), which the first command ends that the program of the hook takes again.
 */
@RequiredArgsConstructor
public final class CommandClient {

    /** The commands that work on the computer of the agents and the sources; the others work on the installation of the server. */
    private static final Set<String> COMMANDS = Set.of("attachments-prepare", "attachments-send", "attachments-upload",
            "attachments-download", "tests-convert", "tests-scan", "tests-upload", "tests-status", "tests-sync", "tests-migrate",
            "mcp-check");
    private static final String TESTS_MIGRATE = "tests-migrate";
    /** The steps of {@code tests-migrate} that work on the ledger database. */
    private static final Set<String> DATABASE_STEPS = Set.of("export", "renumber");
    private static final String HELP = "--help";

    /**
     * The environment variables that a command of {@code ledger-cli} uses, the one list of them. The rest stays in the process: an
     * environment holds secrets that no command needs.
     */
    static final List<String> VARIABLES = List.of(
            // the tokens of a pipeline, and the settings of mcp-check
            "VERIDGER_CI_TOKEN", "VERIDGER_OIDC_TOKEN", "LEDGER_MCP_TOKEN", "LEDGER_SECRETS_DIRECTORY", "LEDGER_SECRETS_HOME",
            "LEDGER_SECRETS_INSTANCE", "ProgramData",
            // where node and python are, and what they need to start
            "PATH", "PATHEXT", "SystemRoot", "SystemDrive", "windir", "ComSpec", "TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE",
            "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramFiles(x86)", "USER", "LOGNAME", "USERNAME",
            "LANG", "LANGUAGE", "LC_ALL", "LC_CTYPE", "LD_LIBRARY_PATH", "DYLD_LIBRARY_PATH", "XDG_CACHE_HOME", "XDG_CONFIG_HOME",
            "XDG_DATA_HOME", "VIRTUAL_ENV", "CONDA_PREFIX",
            // the version managers, whose node and python look up the version to run
            "PYENV_ROOT", "PYENV_VERSION", "PYENV_DIR", "NVM_DIR", "NVM_HOME", "NVM_SYMLINK", "NVM_BIN", "VOLTA_HOME", "FNM_DIR",
            "FNM_MULTISHELL_PATH", "ASDF_DIR", "ASDF_DATA_DIR", "ASDF_CONFIG_FILE", "ASDF_NODEJS_VERSION", "ASDF_PYTHON_VERSION",
            "MISE_DATA_DIR", "MISE_CONFIG_DIR", "MISE_NODE_VERSION", "MISE_PYTHON_VERSION", "NODENV_ROOT", "NODENV_VERSION",
            "UV_PYTHON");

    /**
     * The system properties that a command uses besides the settings of the product, the one list of them: the certificates and the
     * proxy of the connections that Java makes for the process.
     */
    static final List<String> PROPERTIES = List.of(
            "javax.net.ssl.trustStore", "javax.net.ssl.trustStoreType", "javax.net.ssl.trustStoreProvider",
            "javax.net.ssl.trustStorePassword", "javax.net.ssl.keyStore", "javax.net.ssl.keyStoreType",
            "javax.net.ssl.keyStoreProvider", "javax.net.ssl.keyStorePassword",
            "https.proxyHost", "https.proxyPort", "http.proxyHost", "http.proxyPort", "proxyHost", "proxyPort", "http.nonProxyHosts",
            "java.net.useSystemProxies");

    private static final int EXIT_FAILED = 1;

    private final ClientEnvironment environment;
    private final ResidentProcess processes = new ResidentProcess();
    private final ResidentClient client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS);

    /** Whether the resident program runs this command line of {@code ledger-cli}. A request for help is no command. */
    public static boolean takes(String... arguments) {
        List<String> words = List.of(arguments);
        if (words.isEmpty() || COMMANDS.contains(words.getFirst()) && words.contains(HELP)) {
            return false;
        }
        List<String> operands = new ArrayList<>();
        for (String word : words) {
            if (!word.startsWith("--")) {
                operands.add(word);
            }
        }
        if (operands.isEmpty() || !COMMANDS.contains(operands.getFirst())) {
            return false;
        }
        return !Objects.equals(operands.getFirst(), TESTS_MIGRATE) || operands.size() == 1
                || !DATABASE_STEPS.contains(operands.get(1));
    }

    /** Runs the command, prints what it says and returns the exit code of the process. */
    public int run(CommandRequest request, PrintStream out, PrintStream err) {
        try {
            StateFolder shared = StateFolder.locate(environment.userHome(), environment.keyFolderText());
            int exit;
            try {
                exit = run(shared, true, request, out, err);
            } catch (ResidentClient.TakesNoCommandsException beforeCommands) {
                return run(shared.ofCommands(), false, request, out, err);
            }
            endProgramOf(shared.ofCommands(), err);
            return exit;
        } catch (ResidentException | IOException | IllegalArgumentException failure) {
            report(err, "ledger: the command could not be carried out: " + failure.getMessage());
            return EXIT_FAILED;
        }
    }

    private int run(StateFolder state, boolean alone, CommandRequest request, PrintStream out, PrintStream err)
            throws ResidentException, IOException {
        Optional<ResidentAddress> live = finder(state).live();
        ResidentAddress address = live.isPresent() ? live.orElseThrow() : started(state, alone, null);
        try {
            return client.command(address, request, out, err);
        } catch (ResidentUnreachableException notTaken) {
            return client.command(started(state, alone, address), request, out, err);
        }
    }

    /**
     * The program of the state folder, started from the file in {@code ledger-cli.jar} when none runs.
     *
     * @param refused the program that has just taken no command, which is waited for until it is gone
     */
    private ResidentAddress started(StateFolder state, boolean alone, @Nullable ResidentAddress refused)
            throws ResidentException, IOException {
        try (FileSystem packed = FileSystems.newFileSystem(environment.clientJar())) {
            ResidentLauncher launcher = new ResidentLauncher(state, environment,
                    ResidentJar.of(packed.getPath(ResidentJar.FILE_NAME)), finder(state), client, processes,
                    new AddressFile(state.addressFile()));
            if (refused != null) {
                launcher.awaitEndOf(refused, Deadline.none());
            }
            return alone ? launcher.ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS)
                    : launcher.ensureRunningBesideAnother(HookClient.START_COMMAND_DEADLINE_MILLIS);
        }
    }

    private ResidentFinder finder(StateFolder state) {
        return ResidentFinder.ofAnyBuild(new AddressFile(state.addressFile()), processes);
    }

    /** Ends the program of the state folder if there is one. The command is done, so a program that stays is told and nothing more. */
    private void endProgramOf(StateFolder state, PrintStream err) {
        try {
            Optional<ResidentAddress> left = finder(state).live();
            if (left.isPresent()) {
                client.stop(left.orElseThrow());
            }
        } catch (ResidentException | IOException failure) {
            report(err, "ledger: the program that ran the commands before this one did not end: " + failure.getMessage());
        }
    }

    private static void report(PrintStream err, String message) {
        byte[] bytes = (message + "\n").getBytes(StandardCharsets.UTF_8);
        err.write(bytes, 0, bytes.length);
        err.flush();
    }
}
