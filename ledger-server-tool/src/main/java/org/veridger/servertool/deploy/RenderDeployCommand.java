// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;

/**
 * {@code render-deploy --java=<path> --jdbc-url=<url> --app-account=<account> [...]}: writes the definition of the two
 * services (systemd units, or WinSW configurations) and the settings files, from the parameters ({@link DeployParameters}, {@link DeployRenderer}). It needs no database and writes no secret.
 * All parameters are validated before the first file is written, so a refused value leaves nothing written; so is a platform
 * whose paths are not paths of this host (without {@code --root}, the files of the other platform would be written below the
 * working directory: that is refused, naming {@code --platform}). {@code --root}
 * writes below a directory instead of at the paths of the files (a test, or a look at the files before they are put in
 * place). The command is the one {@code deploy/install.sh} (Linux) and {@code deploy/install.cmd} (Windows,
 * {@code --platform=windows}) call; they run it as root or as an administrator, which is the only reason the files can be
 * put into {@code /etc} or the service directories. The targets (a personal PC, a Windows server, a Linux server) differ by
 * the options only: {@code --platform}, {@code --home} and the host names (the one name each service accepts in its Host check
 * besides the loopback names; a reverse proxy and its certificate are the operator's).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class RenderDeployCommand implements LedgerCommand {

    /** The options of the command; the documentation test reads this set, so an option cannot be added undocumented. */
    public static final Set<String> OPTION_NAMES = DeployOptions.NAMES;

    // asked for when the command runs: every command line makes every command, and this one would bring the seed with it
    private final ObjectProvider<DeployInputReader> inputs;
    private final DeployRenderer renderer;
    private final DeployFiles files;
    private final ServicePlatforms platforms;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.RENDER_DEPLOY;
    }

    @Override
    public Set<String> options() {
        return OPTION_NAMES;
    }

    @Override
    public void run(CommandContext context, CommandCall call) {
        List<String> operands = CliOptions.operands(context);
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        boolean check = CliOptions.flag(context, DeployOptions.CHECK);
        DeployInput input = inputs.getObject().read(context);
        DeployParameters parameters = input.parameters();
        Path root = input.root();
        ServicePlatform platform = platforms.of(parameters.layout().platform());
        files.requireReachable(platform, root, parameters.layout());
        try {
            platform.requireSameServiceAccount(parameters.layout(), root, call.settings());
        } catch (IOException e) {
            throw HostFiles.failure(e);
        }
        if (check) {
            // the installers run this before they change anything: a bad option stops them while nothing exists yet
            output.info(messages.get("render-deploy.checked", parameters.layout().name()));
            return;
        }
        for (Path file : files.write(platform, root, renderer.render(parameters), BackupNotice.told(output, messages))) {
            output.info(messages.get("render-deploy.written", file.toString()));
        }
    }
}
