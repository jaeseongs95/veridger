// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.deploy.DeployOptions;
import org.veridger.cli.deploy.HostCommands;
import org.veridger.cli.deploy.HostCommands.CommandResult;
import org.veridger.cli.deploy.HostCommands.CommandSpec;
import org.veridger.cli.deploy.JvmPreset;
import org.veridger.cli.deploy.SystemHostUpdateHealthProbe;
import org.veridger.cli.secret.ConsoleSecretInput;
import org.veridger.cli.secret.SecretInput;
import org.veridger.cli.secret.StdinSecretInput;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.PosixAccess;
import org.veridger.files.PrivateTemp;

/**
 * Concrete {@link InstallStepRunner} executing all verified {@code ledger-cli.jar} subcommands through
 * {@link HostCommands} with sanitized environments, secret-free command lines, and temporary owner-only stdin files
 * wiped and deleted in {@code finally}.
 */
final class SystemInstallStepRunner implements InstallStepRunner {

    private static final Duration COMMAND_TIMEOUT = Duration.ofMinutes(15);
    private static final Duration DEFAULT_HEALTH_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration HEALTH_POLL_INTERVAL = Duration.ofSeconds(1);
    private static final long MAX_OUTPUT_BYTES = 256 * 1024;

    @FunctionalInterface
    private interface StdinAction {
        void run(Path secretFile) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface HealthProbe {
        boolean isUp(URI uri) throws IOException, InterruptedException;
    }

    private final HostCommands commands;
    private final SystemInstallPlatform platform;
    private final Function<Boolean, SecretInput> secretInputs;
    private final HealthProbe healthProbe;
    private final Clock clock;
    private final Duration healthTimeout;

    SystemInstallStepRunner(HostCommands commands, SystemInstallPlatform platform,
            Supplier<InputStream> standardInput) {
        this(commands, platform,
                stdin -> stdin ? new StdinSecretInput(standardInput.get()) : new ConsoleSecretInput(),
                defaultHealthProbe(),
                Clock.systemUTC(),
                DEFAULT_HEALTH_TIMEOUT);
    }

    SystemInstallStepRunner(HostCommands commands, SystemInstallPlatform platform,
            Function<Boolean, SecretInput> secretInputs, HealthProbe healthProbe, Clock clock,
            Duration healthTimeout) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.secretInputs = Objects.requireNonNull(secretInputs, "secretInputs");
        this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.healthTimeout = Objects.requireNonNull(healthTimeout, "healthTimeout");
    }

    @Override
    public void renderDeployCheck(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        args.add(nonexistentSecretsArg(plan));
        args.add("render-deploy");
        args.add("--check");
        args.addAll(plan.renderArguments());
        requireSuccess(runJar(plan, plan.stagedCliJar(), args, null, false), "render-deploy --check");
    }

    @Override
    public void prepareHost(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        args.add(nonexistentSecretsArg(plan));
        args.add("prepare-host");
        args.add("--jars=" + plan.jars());
        args.add("--driver-jar=" + plan.driverJar());
        if (plan.winsw() != null) {
            args.add("--winsw=" + plan.winsw());
        }
        args.addAll(plan.renderArguments());
        requireSuccess(runJar(plan, plan.stagedCliJar(), args, null, false), "prepare-host");
    }

    @Override
    public void secretSetJdbcPassword(InstallPlan plan) throws IOException, InterruptedException {
        if (Files.exists(plan.jdbcPasswordSecretFile(), LinkOption.NOFOLLOW_LINKS)) {
            List<String> args = serviceSecretsArgs(plan);
            args.add("secret-set");
            args.add("ledger.jdbc.password");
            args.add("--if-absent");
            requireSuccess(runJar(plan, plan.installedCliJar(), args, null, platform.requiresServiceUser()),
                    "secret-set ledger.jdbc.password");
            return;
        }
        withSecretFile(plan, platform.requiresServiceUser(),
                "Database application account password (ledger.jdbc.password): ", secretFile -> {
                    List<String> args = serviceSecretsArgs(plan);
                    args.add("secret-set");
                    args.add("ledger.jdbc.password");
                    args.add("--if-absent");
                    args.add("--stdin");
                    requireSuccess(runJar(plan, plan.installedCliJar(), args, secretFile,
                            platform.requiresServiceUser()), "secret-set ledger.jdbc.password");
                });
    }

    @Override
    public String tokenGenerateAdmin(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = serviceSecretsArgs(plan);
        args.add("token-generate");
        args.add("ledger.admin.token");
        args.add("--print");
        CommandResult result = requireSuccess(
                runJar(plan, plan.installedCliJar(), args, null, platform.requiresServiceUser()),
                "token-generate ledger.admin.token");
        return result.stdout();
    }

    @Override
    public String tokenGenerateMcp(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = serviceSecretsArgs(plan);
        args.add("token-generate");
        args.add("ledger.mcp.token");
        args.add("--print");
        args.add("--copy-to=ledger.admin.agent-token");
        CommandResult result = requireSuccess(
                runJar(plan, plan.installedCliJar(), args, null, platform.requiresServiceUser()),
                "token-generate ledger.mcp.token");
        return result.stdout();
    }

    @Override
    public String driverRegister(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = serviceSecretsArgs(plan);
        args.add("driver-register");
        args.add("--jar=" + plan.layout().etc() + "/drivers/" + plan.driverFileName());
        args.add("--class=" + plan.options().driverClass());
        CommandResult result = requireSuccess(
                runJar(plan, plan.installedCliJar(), args, null, platform.requiresServiceUser()),
                "driver-register");
        return result.stdout();
    }

    @Override
    public void initAttachmentKey(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = List.of(
                "host-update", "init-attachment-key",
                "--etc=" + plan.etc(),
                "--service-account=" + plan.serviceAccount());
        requireSuccess(runJar(plan, plan.installedCliJar(), args, null, false), "host-update init-attachment-key");
    }

    @Override
    public void hostUpdateProvision(InstallPlan plan) throws IOException, InterruptedException {
        Path pgDump = Objects.requireNonNull(plan.pgDump(), "pgDump");
        withSecretFile(plan, false,
                "PostgreSQL owner password (stored for host schema updates): ", secretFile -> {
                    List<String> args = List.of(
                            "host-update", "provision",
                            "--lib=" + plan.lib(),
                            "--etc=" + plan.etc(),
                            "--driver-jar=" + plan.driverJar(),
                            "--pg-dump=" + pgDump,
                            "--owner-account=" + plan.options().ownerAccount(),
                            "--jdbc-url=" + plan.options().jdbcUrl(),
                            "--app-account=" + plan.options().appAccount(),
                            "--stdin");
                    requireSuccess(runJar(plan, plan.installedCliJar(), args, secretFile, false),
                            "host-update provision");
                });
    }

    @Override
    public void setup(InstallPlan plan, boolean useProvisionedOwnerPassword)
            throws IOException, InterruptedException {
        List<String> args = setupArgs(plan);
        if (useProvisionedOwnerPassword) {
            requireSuccess(runJar(plan, plan.installedCliJar(), args, plan.ownerPasswordFile(),
                    platform.requiresServiceUser()), "setup");
            return;
        }
        withSecretFile(plan, platform.requiresServiceUser(),
                "Database DDL owner password (" + plan.options().ownerAccount() + "): ", secretFile ->
                        requireSuccess(runJar(plan, plan.installedCliJar(), args, secretFile,
                                platform.requiresServiceUser()), "setup"));
    }

    private static List<String> setupArgs(InstallPlan plan) {
        List<String> args = serviceSecretsArgs(plan);
        args.add("setup");
        args.add("--owner-account=" + plan.options().ownerAccount());
        args.add("--app-account=" + plan.options().appAccount());
        args.add("--stdin");
        return args;
    }

    @Override
    public void verifyHealth(InstallPlan plan) throws IOException, InterruptedException {
        Instant deadline = Instant.now(clock).plus(healthTimeout);
        waitUntilUp(URI.create("http://127.0.0.1:" + plan.mcpPort() + "/healthz"), "MCP", deadline);
        waitUntilUp(URI.create("http://127.0.0.1:" + plan.adminPort() + "/healthz"), "Admin", deadline);
    }

    @Override
    public void requireFreePorts(InstallPlan plan) throws IOException {
        requireFreePort(plan.mcpPort(), DeployOptions.MCP_PORT);
        requireFreePort(plan.adminPort(), DeployOptions.ADMIN_PORT);
    }

    private static void requireFreePort(int port, String option) throws IOException {
        try (ServerSocket probe = new ServerSocket()) {
            probe.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        } catch (BindException held) {
            throw new IOException("port " + port + " (--" + option + ") is in use by another program or reserved by the system",
                    held);
        }
    }

    private void waitUntilUp(URI endpoint, String label, Instant deadline)
            throws IOException, InterruptedException {
        Semaphore sleeper = new Semaphore(0);
        IOException lastError = null;
        while (true) {
            try {
                if (healthProbe.isUp(endpoint)) {
                    return;
                }
            } catch (IOException probeFailure) {
                lastError = probeFailure;
            }
            if (!Instant.now(clock).isBefore(deadline)) {
                throw new IOException(label + " server at " + endpoint
                        + " did not report UP before timeout", lastError);
            }
            if (sleeper.tryAcquire(HEALTH_POLL_INTERVAL.toMillis(), TimeUnit.MILLISECONDS)) {
                return;
            }
        }
    }

    private void withSecretFile(InstallPlan plan, boolean readableByServiceUser, String prompt, StdinAction action)
            throws IOException, InterruptedException {
        SecretInput input = secretInputs.apply(plan.options().stdin());
        char[] secret = input.read(prompt);
        if (secret == null || secret.length == 0) {
            throw new FailureException(ErrorCode.EMPTY_SECRET);
        }
        Path tempDir = null;
        Path secretFile = null;
        try {
            for (char ch : secret) {
                if (ch == '\r' || ch == '\n') {
                    throw new IOException("secret must not contain line breaks");
                }
            }
            tempDir = InstallFiles.createPrivateDirectory(
                    plan.lib().resolve(".install-stdin-" + UUID.randomUUID()));
            secretFile = PrivateTemp.file(tempDir, "secret-", ".tmp");
            InstallFiles.writeSecretLine(secretFile, secret);
            if (readableByServiceUser && FileKind.of(secretFile) == FileKind.POSIX) {
                var lookup = secretFile.getFileSystem().getUserPrincipalLookupService();
                UserPrincipal owner = lookup.lookupPrincipalByName(plan.serviceAccount());
                GroupPrincipal group = lookup.lookupPrincipalByGroupName(plan.serviceAccount());
                PosixAccess.give(tempDir, "rwx------", owner, group);
                PosixAccess.give(secretFile, FileModes.PRIVATE, owner, group);
            }
            action.run(secretFile);
        } finally {
            Arrays.fill(secret, '\0');
            if (secretFile != null) {
                InstallFiles.wipeAndDelete(secretFile);
            }
            if (tempDir != null) {
                InstallFiles.deleteDirectoryNoFollow(tempDir);
            }
        }
    }

    private CommandResult runJar(InstallPlan plan, Path jar, List<String> cliArgs, @Nullable Path stdinFile,
            boolean asServiceUser) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        if (asServiceUser) {
            Path runuser = platform.requireTool("runuser");
            command.add(runuser.toString());
            command.add("-u");
            command.add(plan.serviceAccount());
            command.add("--");
        }
        command.add(plan.java());
        command.add(JvmPreset.OPTIONS);
        command.add("-jar");
        command.add(jar.toString());
        command.addAll(cliArgs);
        Path workingDir = Files.isDirectory(plan.lib()) ? plan.lib() : plan.jars();
        CommandSpec spec = new CommandSpec(
                command, workingDir, Map.of(), CommandSpec.MIGRATION_STRIPPED_PREFIXES,
                COMMAND_TIMEOUT, MAX_OUTPUT_BYTES, null, stdinFile);
        return commands.run(spec);
    }

    private static List<String> serviceSecretsArgs(InstallPlan plan) {
        List<String> args = new ArrayList<>();
        if (plan.platformKind() == InstallPlatform.Kind.LINUX) {
            args.add("--ledger.secrets.instance=" + plan.instanceName());
        } else {
            args.add("--ledger.secrets.home=" + plan.layout().etc());
        }
        return args;
    }

    private static String nonexistentSecretsArg(InstallPlan plan) {
        return plan.platformKind() == InstallPlatform.Kind.WINDOWS
                ? "--ledger.secrets.home=C:/nonexistent"
                : "--ledger.secrets.home=/nonexistent";
    }

    private static CommandResult requireSuccess(CommandResult result, String step) throws IOException {
        if (result.timedOut()) {
            throw new IOException(step + " timed out");
        }
        if (result.exitCode() != 0) {
            throw new IOException(step + " failed (exit " + result.exitCode() + ")");
        }
        return result;
    }

    private static HealthProbe defaultHealthProbe() {
        return uri -> {
            try (SystemHostUpdateHealthProbe probe = SystemHostUpdateHealthProbe.defaultProbe()) {
                return probe.probe(uri.getPort()).up();
            }
        };
    }
}
