// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.Closeable;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.util.backoff.BackOff;
import org.veridger.attestation.Sha256Hex;
import org.veridger.commandline.FailureException;
import org.veridger.files.PathGuards;
import org.veridger.files.PrivateTemp;
import org.veridger.servertool.FolderRemoval;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.AotStart;
import org.veridger.servertool.deploy.DeployOptions;
import org.veridger.servertool.deploy.HealthPolling;
import org.veridger.servertool.deploy.HostCommands;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;
import org.veridger.servertool.deploy.HostUpdateHealthProbe;
import org.veridger.servertool.deploy.JvmPreset;
import org.veridger.servertool.deploy.TrainingDriver;
import org.veridger.servertool.secret.SecretInput;

/**
 * Concrete {@link InstallStepRunner} executing the subcommands of the verified release jar
 * ({@link InstallPlan#installedServerCommands}) through {@link HostCommands} with sanitized environments, secret-free command lines, and temporary owner-only stdin files
 * wiped and deleted whether the command succeeds or not.
 */
final class SystemInstallStepRunner implements InstallStepRunner {

    private static final Duration COMMAND_TIMEOUT = Duration.ofMinutes(15);
    static final Duration DEFAULT_HEALTH_TIMEOUT = Duration.ofSeconds(60);
    private static final long MAX_OUTPUT_BYTES = 256 * 1024;

    @FunctionalInterface
    private interface StdinAction {
        void run(Path secretFile) throws IOException, InterruptedException;
    }

    private final HostCommands commands;
    private final SystemInstallPlatform platform;
    private final Function<Boolean, SecretInput> secretInputs;
    private final Supplier<HostUpdateHealthProbe> healthProbes;
    private final Function<Duration, BackOff> healthWaits;
    private final Clock clock;
    private final Duration healthTimeout;

    SystemInstallStepRunner(HostCommands commands, SystemInstallPlatform platform,
            Function<Boolean, SecretInput> secretInputs, Supplier<HostUpdateHealthProbe> healthProbes,
            Function<Duration, BackOff> healthWaits, Clock clock, Duration healthTimeout) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.secretInputs = Objects.requireNonNull(secretInputs, "secretInputs");
        this.healthProbes = Objects.requireNonNull(healthProbes, "healthProbes");
        this.healthWaits = Objects.requireNonNull(healthWaits, "healthWaits");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.healthTimeout = Objects.requireNonNull(healthTimeout, "healthTimeout");
    }

    private static final String OWN_CHANGE_OF_ACCOUNTS = "--" + DeployOptions.INSTALLER_CHANGES_ACCOUNT + "=true";

    @Override
    public void renderDeployCheck(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        args.add(nonexistentSecretsArg(plan));
        args.add(OWN_CHANGE_OF_ACCOUNTS);
        args.add("render-deploy");
        args.add("--check");
        args.addAll(plan.renderArguments());
        requireSuccess(runJar(plan, plan.stagedServerCommands(), args, null, false), "render-deploy --check");
    }

    @Override
    public String prepareHost(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        args.add(nonexistentSecretsArg(plan));
        args.add(OWN_CHANGE_OF_ACCOUNTS);
        args.add("prepare-host");
        args.add("--jars=" + plan.jars());
        args.add("--driver-jar=" + plan.driverJar());
        if (plan.winsw() != null) {
            args.add("--winsw=" + plan.winsw());
        }
        args.addAll(plan.renderArguments());
        return requireSuccess(runJar(plan, plan.stagedServerCommands(), args, null, false), "prepare-host").stderr();
    }

    @Override
    public void secretSetJdbcPassword(InstallPlan plan) throws IOException, InterruptedException {
        Path stored = plan.jdbcPasswordSecretFile();
        // a link is refused here, and a folder is no stored secret either
        Optional<BasicFileAttributes> present = PathGuards.readPlainIfPresent(stored);
        if (present.isPresent()) {
            if (!present.orElseThrow().isRegularFile()) {
                throw new IOException("the stored secret is not a regular file: " + stored);
            }
            List<String> args = serviceSecretsArgs(plan);
            args.add("secret-set");
            args.add("ledger.jdbc.password");
            args.add("--if-absent");
            requireSuccess(runJar(plan, plan.installedServerCommands(), args, null, platform.requiresServiceUser()),
                    "secret-set ledger.jdbc.password");
            return;
        }
        withSecretFile(plan,
                "Database application account password (ledger.jdbc.password): ", secretFile -> {
                    List<String> args = serviceSecretsArgs(plan);
                    args.add("secret-set");
                    args.add("ledger.jdbc.password");
                    args.add("--if-absent");
                    args.add("--stdin");
                    requireSuccess(runJar(plan, plan.installedServerCommands(), args, secretFile,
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
                runJar(plan, plan.installedServerCommands(), args, null, platform.requiresServiceUser()),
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
                runJar(plan, plan.installedServerCommands(), args, null, platform.requiresServiceUser()),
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
                runJar(plan, plan.installedServerCommands(), args, null, platform.requiresServiceUser()),
                "driver-register");
        return result.stdout();
    }

    @Override
    public void initAttachmentKey(InstallPlan plan) throws IOException, InterruptedException {
        List<String> args = List.of(
                "host-update", "init-attachment-key",
                "--etc=" + plan.etc(),
                "--service-account=" + plan.serviceAccount());
        requireSuccess(runJar(plan, plan.installedServerCommands(), args, null, false), "host-update init-attachment-key");
    }

    @Override
    public void hostUpdateProvision(InstallPlan plan) throws IOException, InterruptedException {
        Path pgDump = Objects.requireNonNull(plan.pgDump(), "pgDump");
        withSecretFile(plan,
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
                    requireSuccess(runJar(plan, plan.installedServerCommands(), args, secretFile, false),
                            "host-update provision");
                });
    }

    @Override
    public void setup(InstallPlan plan, boolean useProvisionedOwnerPassword)
            throws IOException, InterruptedException {
        List<String> args = setupArgs(plan);
        if (useProvisionedOwnerPassword) {
            requireSuccess(runJar(plan, plan.installedServerCommands(), args, plan.ownerPasswordFile(),
                    platform.requiresServiceUser(), driverEnvironment(plan)), "setup");
            return;
        }
        withSecretFile(plan,
                "Database DDL owner password (" + plan.options().ownerAccount() + "): ", secretFile ->
                        requireSuccess(runJar(plan, plan.installedServerCommands(), args, secretFile,
                                platform.requiresServiceUser(), driverEnvironment(plan)), "setup"));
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
    public List<AotStart.Uncached> buildAotCaches(InstallPlan plan) throws InterruptedException {
        if (!platform.requiresServiceUser()) {
            return AotStart.build(commands, plan.lib(), plan.etc(), plan.java(), installedDriver(plan));
        }
        List<String> account;
        try {
            account = List.of(platform.requireTool("runuser").toString(), "-u", plan.serviceAccount(), "--");
        } catch (IOException noTool) {
            account = List.of();
        }
        return AotStart.buildAs(commands, plan.lib(), plan.etc(), plan.java(), account);
    }

    /** The driver that this run checked and put into the settings folder, or null where it is not there to be read. */
    private static @Nullable TrainingDriver installedDriver(InstallPlan plan) {
        Path driver = plan.installedDriverJar();
        try {
            return new TrainingDriver(driver, Sha256Hex.of(Files.readAllBytes(driver)), plan.options().driverClass());
        } catch (IOException unreadable) {
            return null;
        }
    }

    @Override
    public void removeUnusedAotCaches(InstallPlan plan) throws IOException {
        AotStart.removeUnused(plan.lib());
    }

    @Override
    public void verifyHealth(InstallPlan plan) throws IOException, InterruptedException {
        verifyHealth(plan, Set.of());
    }

    @Override
    public void verifyHealth(InstallPlan plan, Set<String> keptOff) throws IOException, InterruptedException {
        HealthPolling polling = new HealthPolling(healthWaits, clock, healthTimeout);
        try (HostUpdateHealthProbe probe = healthProbes.get()) {
            if (!keptOff.contains(plan.mcpServiceName())) {
                waitUntilUp(polling, probe, plan.mcpPort(), "MCP");
            }
            if (!keptOff.contains(plan.adminServiceName())) {
                waitUntilUp(polling, probe, plan.adminPort(), "Admin");
            }
        }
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

    private static void waitUntilUp(HealthPolling polling, HostUpdateHealthProbe probe, int port, String label)
            throws IOException, InterruptedException {
        polling.await(() -> {
            HostUpdateHealthProbe.ProbeResult answer = probe.probe(port);
            return answer.up() ? Optional.empty() : Optional.of(new IOException(label + " server at http://127.0.0.1:" + port
                    + "/healthz did not report UP before timeout: " + answer.detail()));
        });
    }

    /**
     * Runs {@code action} with a file that holds the secret and is this account's alone, as its folder is, also when the command runs as
     * the service account: this program opens the file and hands the open file on as the standard input of the command.
     */
    private void withSecretFile(InstallPlan plan, String prompt, StdinAction action)
            throws IOException, InterruptedException {
        SecretInput input = secretInputs.apply(plan.options().stdin());
        char[] secret = input.read(prompt);
        if (secret == null || secret.length == 0) {
            throw new FailureException(ServerErrorCode.EMPTY_SECRET);
        }
        try {
            for (char ch : secret) {
                if (ch == '\r' || ch == '\n') {
                    throw new IOException("secret must not contain line breaks");
                }
            }
            Path tempDir = InstallFiles.createPrivateDirectory(
                    plan.lib().resolve(".install-stdin-" + UUID.randomUUID()));
            // resources, so that each of the two is always tried and a failure of it is added to the one of the action
            try (Closeable _ = () -> FolderRemoval.remove(tempDir)) {
                Path secretFile = PrivateTemp.file(tempDir, "secret-", ".tmp");
                try (Closeable _ = () -> InstallFiles.wipeAndDelete(secretFile)) {
                    InstallFiles.writeSecretLine(secretFile, secret);
                    action.run(secretFile);
                }
            }
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    /** The driver that this run installed, for a command that does not read the registration of the admin web. */
    private Map<String, String> driverEnvironment(InstallPlan plan) {
        TrainingDriver driver = platform.requiresServiceUser() ? null : installedDriver(plan);
        return driver == null ? Map.of() : Map.of(
                "LEDGER_JDBC_DRIVER_JAR", driver.jar().toString(),
                "LEDGER_JDBC_DRIVER_SHA256", driver.sha256(),
                "LEDGER_JDBC_DRIVER_CLASS_NAME", driver.className());
    }

    private CommandResult runJar(InstallPlan plan, Path jar, List<String> cliArgs, @Nullable Path stdinFile,
            boolean asServiceUser) throws IOException, InterruptedException {
        return runJar(plan, jar, cliArgs, stdinFile, asServiceUser, Map.of());
    }

    private CommandResult runJar(InstallPlan plan, Path jar, List<String> cliArgs, @Nullable Path stdinFile,
            boolean asServiceUser, Map<String, String> environment) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        if (asServiceUser) {
            Path runuser = platform.requireTool("runuser");
            command.add(runuser.toString());
            command.add("-u");
            command.add(plan.serviceAccount());
            command.add("--");
        }
        command.add(plan.java());
        command.addAll(JvmPreset.commandArguments());
        command.add("-jar");
        command.add(jar.toString());
        command.addAll(cliArgs);
        Path workingDir = Files.isDirectory(plan.lib()) ? plan.lib() : plan.jars();
        Map<String, String> overrides = new LinkedHashMap<>(environment);
        if (!asServiceUser) {
            // an administrator's command reads nothing that the account of the admin web writes
            overrides.put("LEDGER_SECRETS_DRIVER_STATE", plan.etc().resolve(".no-driver-state").toString());
        }
        CommandSpec spec = new CommandSpec(
                command, workingDir, overrides, CommandSpec.MIGRATION_STRIPPED_PREFIXES,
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

    /** A command of this tool logs its errors to the standard error; its standard output can hold a new token and is not shown. */
    private static CommandResult requireSuccess(CommandResult result, String step) throws IOException {
        StepOutput.requireSuccess(result, step, result.stderr());
        return result;
    }
}
