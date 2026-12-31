// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.LedgerCommand;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;

/**
 * {@code prepare-host --jars=<dir> --driver-jar=<file> [--winsw=<file>] <the options of render-deploy>}: everything an
 * installation does to the files of the host before the secrets exist, in Java, so that the installers keep only what Java
 * cannot do (creating the service user, switching to it, the service managers). The same options as
 * {@code render-deploy} validate first, and a refused value changes nothing. What is done to the folders and the jars is
 * the business of the platform ({@link ServicePlatform#prepare}); then the rendered files are written, and a platform that is
 * not the platform of this host is refused before anything is read (without {@code --root}):
 *
 * <ul>
 * <li>Linux (run as root): the directories, the three jars and the JDBC driver jar copied with mode 0644 ({@link LinuxPlatform}).
 * <li>Windows (run in an elevated prompt): the home and its folders closed to every account but SYSTEM and Administrators, the
 *     secrets of an earlier run given back to the installer, the jars, the two WinSW executables and the driver copied
 *     ({@link WindowsPlatform}).
 * </ul>
 *
 * <p>Ownership and the modes of a directory are set with the attribute views of the file system, chosen by what the file
 * system supports (never by the name of the operating system). A file system that has neither the POSIX view nor the ACL view
 * is refused. An existing directory gets the same owner and mode as a new one (a re-run is an upgrade). A file that this command
 * did not render and that a rendered file replaces is kept ({@link DeployFiles#BACKUP_SUFFIX}). {@code --root} puts everything below a directory (a test).
 * The Java 25 check is the JVM's own: the jars are compiled for Java 25 and another runtime refuses to load them.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class PrepareHostCommand implements LedgerCommand {

    static final String JARS = "jars";
    static final String DRIVER_JAR = "driver-jar";
    /** Gives every file of the installation to the accounts of the services again, after a restore. */
    static final String REGRANT = "regrant";

    /** The options of the command; the documentation test reads this set, so an option cannot be added undocumented. */
    public static final Set<String> OPTION_NAMES = optionNames();

    // asked for when the command runs: every command line makes every command, and this one would bring the seed with it
    private final ObjectProvider<DeployInputReader> inputs;
    private final DeployRenderer renderer;
    private final DeployFiles files;
    private final ServicePlatforms platforms;
    private final CliOutput output;
    private final AttachmentKeyRelocation keyRelocation;
    private final ServiceAccess serviceAccess;
    private final CliMessages messages;

    private static Set<String> optionNames() {
        Set<String> names = new HashSet<>(DeployOptions.ALL);
        names.addAll(List.of(JARS, DRIVER_JAR, DeployOptions.WINSW, REGRANT));
        return Set.copyOf(names);
    }

    @Override
    public ServerCommand name() {
        return ServerCommand.PREPARE_HOST;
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
        DeployInput input = inputs.getObject().read(context);
        DeployParameters parameters = input.parameters();
        DeployLayout layout = parameters.layout();
        ServicePlatform platform = platforms.of(layout.platform());
        files.requireReachable(platform, input.root(), layout);
        boolean regrant = CliOptions.flag(context, REGRANT);
        if (regrant && layout.platform() != DeployLayout.Platform.WINDOWS) {
            // a POSIX restore keeps the owner and the mode that the next run of this command sets anyway
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, REGRANT);
        }
        Path jars = CliPaths.given(CliOptions.required(context, JARS), ErrorCode.INVALID_OPTION_VALUE);
        Path driver = CliPaths.given(CliOptions.required(context, DRIVER_JAR), ErrorCode.INVALID_OPTION_VALUE);
        List<Path> wrappers = platforms.capability(layout.platform(), ServiceWrappers.class)
                .map(wrapping -> wrapping.wrappers(context)).orElseGet(() -> noWrapper(context));
        List<Path> sources = new ArrayList<>(List.of(jars.resolve(DeployLayout.CLI_JAR),
                jars.resolve(DeployLayout.MCP_JAR), jars.resolve(DeployLayout.ADMIN_JAR), driver));
        sources.addAll(wrappers);
        try {
            platform.requireSameServiceAccount(layout, input.root(), call.settings());
            for (Path source : sources) {
                if (!Files.isRegularFile(source)) {
                    throw new FailureException(ServerErrorCode.HOST_FAILED, source.toString(), "NoSuchFile");
                }
            }
        } catch (IOException e) {
            throw HostFiles.failure(e);
        }
        // the keys move before the folders are made and before the settings that name their new folder are written
        Optional<AttachmentKeyRelocation.Moved> keys = relocateKeys(platform, input.root(), layout);
        boolean prepared = false;
        try {
            // before a JAR is replaced, so that a run that stops here leaves no program that starts an earlier one
            AotStart.reset(platform.hostPath(input.root(), layout.lib()));
            platform.prepare(layout, input.root(), jars, driver, wrappers);
            for (Path file : files.writeIntoHost(platform, input.root(), renderer.render(parameters),
                    BackupNotice.told(output, messages))) {
                output.info(messages.get("render-deploy.written", file.toString()));
            }
            if (regrant) {
                serviceAccess.apply(layout, path -> platform.hostPath(input.root(), path), layout.services());
            }
            prepared = true;
        } catch (IOException e) {
            throw HostFiles.failure(e);
        } finally {
            if (!prepared) {
                keys.ifPresent(this::putKeysBack);
            }
        }
        keys.ifPresent(moved -> output.info(
                messages.get("prepare-host.keys-moved", moved.from().toString(), moved.to().toString())));
        output.info(messages.get("prepare-host.prepared", layout.name()));
    }

    private Optional<AttachmentKeyRelocation.Moved> relocateKeys(ServicePlatform platform, @Nullable Path root,
            DeployLayout layout) {
        try {
            return keyRelocation.relocate(platform.hostPath(root, layout.etc()),
                    platform.hostPath(root, layout.attachmentKeyDirectory()));
        } catch (IOException failure) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, failure, String.valueOf(failure.getMessage()));
        }
    }

    private void putKeysBack(AttachmentKeyRelocation.Moved keys) {
        try {
            keys.undo();
        } catch (IOException failure) {
            output.warn("Could not move the attachment keys back to " + keys.from() + "; they are in " + keys.to());
        }
    }

    /** A platform whose service manager needs no wrapper program ({@link ServiceWrappers}) is not given one: the option is refused. */
    private static List<Path> noWrapper(CommandContext context) {
        if (CliOptions.value(context, DeployOptions.WINSW).isPresent()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return List.of();
    }
}
