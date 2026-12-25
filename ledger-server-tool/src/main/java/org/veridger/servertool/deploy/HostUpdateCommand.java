// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.CommandName;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.StandardInput;
import org.veridger.commandline.UsageException;
import org.veridger.files.FileKind;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.ServerToolApplication;
import org.veridger.servertool.secret.ConsoleSecretInput;
import org.veridger.servertool.secret.SecretInput;
import org.veridger.servertool.secret.StdinSecretInput;

/**
 * {@code host-update <operation> --name=<value>...}: the steps of the host installers and updaters that run as root or in an
 * elevated prompt ({@link HostDatabaseUpdate} does the work). {@code main} runs it without the application context
 * ({@link ServerToolApplication}); it is a bean as every command of {@link ServerCommand} is.
 *
 * <p>Each operation takes its own options, all required except {@code --stdin}: an option of another operation is refused
 * (UNKNOWN_OPTION), and so is a Spring property, which nothing reads without the context. The command line is checked before
 * anything is read or written. A step that fails is HOST_UPDATE_FAILED with the reason of the step (the updaters show the text
 * after {@code host-update: } as the reason of a failed update).
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class HostUpdateCommand implements Command {

    static final String LIB = HostUpdateApplyOptions.OPTION_LIB;
    static final String ETC = HostUpdateApplyOptions.OPTION_ETC;
    static final String CANDIDATE = "candidate";
    static final String BACKUP_DIRECTORY = "backup";
    static final String DRIVER_JAR = "driver-jar";
    static final String PG_DUMP = "pg-dump";
    static final String OWNER_ACCOUNT = "owner-account";
    static final String JDBC_URL = "jdbc-url";
    static final String APP_ACCOUNT = "app-account";
    static final String SERVICE_ACCOUNT = "service-account";
    static final String STDIN = "stdin";
    static final String NAME = HostUpdateApplyOptions.OPTION_NAME;
    static final String MCP_PORT = HostUpdateApplyOptions.OPTION_MCP_PORT;
    static final String ADMIN_PORT = HostUpdateApplyOptions.OPTION_ADMIN_PORT;
    static final String REPO = HostUpdateApplyOptions.OPTION_REPO;
    static final String HEALTH_CEILING = HostUpdateApplyOptions.OPTION_HEALTH_CEILING;
    static final String JAVA = HostUpdateApplyOptions.OPTION_JAVA;

    /** The operations, each with the options it requires, the optional valued options, and the flags it accepts. */
    @RequiredArgsConstructor
    enum Operation {
        PROVISION("provision", List.of(LIB, ETC, DRIVER_JAR, PG_DUMP, OWNER_ACCOUNT, JDBC_URL, APP_ACCOUNT), Set.of(), Set.of(STDIN)),
        PLAN("plan", List.of(LIB, CANDIDATE, ETC), Set.of(), Set.of()),
        BACKUP("backup", List.of(LIB, BACKUP_DIRECTORY), Set.of(), Set.of()),
        MIGRATE("migrate", List.of(LIB, CANDIDATE, BACKUP_DIRECTORY), Set.of(), Set.of()),
        INIT_ATTACHMENT_KEY("init-attachment-key", List.of(ETC, SERVICE_ACCOUNT), Set.of(), Set.of()),
        APPLY("apply", List.of(NAME, LIB, ETC, MCP_PORT, ADMIN_PORT, REPO), Set.of(HEALTH_CEILING, JAVA), Set.of());

        private final String cliName;
        private final List<String> required;
        private final Set<String> optional;
        private final Set<String> flags;

        boolean accepts(String option) {
            return required.contains(option) || optional.contains(option) || flags.contains(option);
        }

        static Optional<Operation> parse(String word) {
            return Arrays.stream(values()).filter(operation -> Objects.equals(operation.cliName, word)).findFirst();
        }
    }

    private final CliOutput output;
    private final Supplier<InputStream> standardInput;
    private final HostAccounts accounts;
    private final HostDatabaseUpdate.PosixFileWriter posix;

    /** The command that {@code main} runs without the application context, which has no bean to give. */
    public HostUpdateCommand(CliOutput output) {
        this(output, new SystemHostAccounts());
    }

    @Autowired
    HostUpdateCommand(CliOutput output, HostAccounts accounts) {
        this(output, StandardInput::ofProcess, accounts, HostDatabaseUpdate::writePinned);
    }

    @Override
    public CommandName name() {
        return ServerCommand.HOST_UPDATE;
    }

    @Override
    public Set<String> options() {
        return Stream.of(Operation.values()).flatMap(operation -> Stream.concat(
                Stream.concat(operation.required.stream(), operation.optional.stream()),
                operation.flags.stream())).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (operands.isEmpty()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 1) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        Operation operation = Operation.parse(operands.getFirst())
                .orElseThrow(() -> new UsageException(ServerErrorCode.HOST_UPDATE_UNKNOWN_OPERATION));
        for (String option : arguments.getOptionNames()) {
            if (!operation.accepts(option)) {
                throw new UsageException(ErrorCode.UNKNOWN_OPTION);
            }
        }
        try {
            switch (operation) {
                case PROVISION -> {
                    Path lib = path(arguments, LIB);
                    Path etc = path(arguments, ETC);
                    Path driver = path(arguments, DRIVER_JAR);
                    Path pgDump = path(arguments, PG_DUMP);
                    String owner = CliOptions.required(arguments, OWNER_ACCOUNT);
                    String url = CliOptions.required(arguments, JDBC_URL);
                    String app = CliOptions.required(arguments, APP_ACCOUNT);
                    SecretInput input = CliOptions.flag(arguments, STDIN) ? new StdinSecretInput(standardInput.get())
                            : new ConsoleSecretInput();
                    HostDatabaseUpdate.provision(lib, etc, driver, pgDump, owner, url, app, input);
                }
                case PLAN -> {
                    Path lib = path(arguments, LIB);
                    Path candidate = path(arguments, CANDIDATE);
                    Path etc = path(arguments, ETC);
                    output.info(HostDatabaseUpdate.plan(lib, candidate, etc).name());
                }
                case BACKUP -> {
                    Path lib = path(arguments, LIB);
                    Path backup = path(arguments, BACKUP_DIRECTORY);
                    HostDatabaseUpdate.backup(lib, backup);
                }
                case MIGRATE -> {
                    Path lib = path(arguments, LIB);
                    Path candidate = path(arguments, CANDIDATE);
                    Path backup = path(arguments, BACKUP_DIRECTORY);
                    HostDatabaseUpdate.migrate(lib, candidate, backup);
                }
                case INIT_ATTACHMENT_KEY -> {
                    Path etc = path(arguments, ETC);
                    String serviceAccount = CliOptions.required(arguments, SERVICE_ACCOUNT);
                    HostDatabaseUpdate.initAttachmentKey(etc, serviceAccount, FileKind.of(etc) == FileKind.POSIX, accounts,
                            posix);
                }
                case APPLY -> {
                    String name = CliOptions.required(arguments, NAME);
                    Path lib = CliPaths.given(CliOptions.required(arguments, LIB), ErrorCode.INVALID_OPTION_VALUE);
                    Path etc = CliPaths.given(CliOptions.required(arguments, ETC), ErrorCode.INVALID_OPTION_VALUE);
                    int mcpPort = positiveNumber(CliOptions.required(arguments, MCP_PORT));
                    int adminPort = positiveNumber(CliOptions.required(arguments, ADMIN_PORT));
                    String repo = CliOptions.required(arguments, REPO);
                    Duration healthCeiling = CliOptions.value(arguments, HEALTH_CEILING)
                            .map(raw -> Duration.ofSeconds(positiveNumber(raw)))
                            .orElse(HostUpdateApplyOptions.DEFAULT_HEALTH_CEILING);
                    String rawJava = CliOptions.valueOrNull(arguments, JAVA);
                    Path javaExe = rawJava == null ? null : CliPaths.given(rawJava, ErrorCode.INVALID_OPTION_VALUE);
                    HostUpdateApplyOptions options = applyOptions(
                            name, lib, etc, mcpPort, adminPort, repo, healthCeiling, javaExe);
                    HostUpdateApplyResult result = HostUpdateApplyService.apply(options, output);
                    if (!result.succeeded()) {
                        throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, result.detail());
                    }
                    if (!result.detail().isBlank()) {
                        output.info(result.detail());
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new FailureException(ServerErrorCode.HOST_UPDATE_INTERRUPTED, interrupted);
        } catch (IOException | IllegalArgumentException failure) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, failure, String.valueOf(failure.getMessage()));
        }
    }

    private static int positiveNumber(String raw) {
        return DeployForms.positiveNumber(raw).orElseThrow(() -> new UsageException(ErrorCode.INVALID_OPTION_VALUE));
    }

    /** The options of {@code apply}; a value that they refuse is a mistake of the command line, not a failed update. */
    private static HostUpdateApplyOptions applyOptions(String name, Path lib, Path etc, int mcpPort, int adminPort, String repo,
            Duration healthCeiling, @Nullable Path javaExecutable) {
        try {
            return new HostUpdateApplyOptions(name, lib, etc, mcpPort, adminPort, repo, healthCeiling, javaExecutable);
        } catch (IllegalArgumentException refused) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, refused);
        }
    }

    /**
     * The path of a required option, checked by the one rule of a path that a person gives ({@link CliPaths#given}).
     *
     * @throws UsageException MISSING_ARGUMENT when it is absent, INVALID_OPTION_VALUE when it is no path of this file system
     *         or one that the rule refuses (a device name, a stream, a UNC path)
     */
    private static Path path(ApplicationArguments arguments, String name) {
        return CliPaths.given(CliOptions.required(arguments, name), ErrorCode.INVALID_OPTION_VALUE);
    }
}
