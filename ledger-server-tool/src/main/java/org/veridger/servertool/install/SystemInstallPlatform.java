// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.io.ClassPathResource;
import org.veridger.commandline.FailureException;
import org.veridger.files.FileKind;
import org.veridger.files.InstalledServices;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PosixAccess;
import org.veridger.files.PrivateTemp;
import org.veridger.files.ServiceFileText;
import org.veridger.files.ServiceRole;
import org.veridger.files.WindowsServiceAccount;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.TemporaryFile;
import org.veridger.servertool.deploy.AttachmentKeyRelocation;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.HostCommands;
import org.veridger.servertool.deploy.HostCommands.CommandResult;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;
import org.veridger.servertool.deploy.JvmPreset;
import org.veridger.servertool.deploy.ServiceAccess;
import org.veridger.servertool.deploy.ServiceStartHold;
import org.veridger.servertool.deploy.SideBySide;

/**
 * Default {@link InstallPlatform} implementation backed solely by {@link HostCommands} and capability-aware
 * {@code ledger-files} APIs. Contains zero OS-name sniffing, zero direct {@code ProcessBuilder} calls, and zero
 * environment-variable reads: the Windows folder comes from the {@code SystemRoot} of the environment that {@link #ofHost} is
 * given.
 */
@Slf4j
final class SystemInstallPlatform implements InstallPlatform {

    private static final Duration TOOL_TIMEOUT = Duration.ofMinutes(2);
    private static final long MAX_TOOL_OUTPUT_BYTES = 64 * 1024;
    private static final int USERADD_ALREADY_EXISTS = 9;
    /** The exit code of {@code systemctl stop} for a unit that is not installed. */
    private static final int SYSTEMCTL_NOT_INSTALLED = 5;
    /** The exit code of {@code sc query} for a service that is not installed (ERROR_SERVICE_DOES_NOT_EXIST). */
    private static final int SC_NO_SUCH_SERVICE = 1060;
    private static final Pattern STRICT_VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+$");
    /**
     * The state line of {@code sc query}: the number of the state and its name. The label before the colon is in the language of
     * the system ({@code STATE} only in English), the name is not translated.
     */
    private static final Pattern WINDOWS_STATE = Pattern.compile("(?m)^[^:\\r\\n]+:\\s*[1-7]\\s+"
            + "(STOPPED|START_PENDING|STOP_PENDING|RUNNING|CONTINUE_PENDING|PAUSE_PENDING|PAUSED)\\s*$");
    /** A text that a POSIX shell takes as one word as it is. */
    private static final Pattern PLAIN_SHELL_WORD = Pattern.compile("^[A-Za-z0-9_@%+=:,./-]+$");
    /** What {@code veridger-updater.cmd} refuses in a path: characters that {@code cmd.exe} reads, and a last backslash. */
    private static final Pattern REFUSED_BY_UPDATER_SCRIPT = Pattern.compile("\\\\$|[&|<>^%!*?;`'\"]");
    private static final String PRIVATE_DIR_MODE = "rwx------";
    private static final String SYSTEM_ROOT = "SystemRoot";
    private static final List<Path> LINUX_SYSTEM_DIRS = List.of(
            Path.of("/bin"), Path.of("/usr/bin"), Path.of("/sbin"), Path.of("/usr/sbin"));
    private static final byte[] UTF16LE_BOM = { (byte) 0xFF, (byte) 0xFE };
    /** The scheduled task of the updater without its XML declaration; a {@code {name}} in it is a value of the installation. */
    private static final String WINDOWS_TASK_TEMPLATE = "updater-task.template";
    private static final Pattern TEMPLATE_VALUE = Pattern.compile("\\{([a-zA-Z]+)}");
    private static final String WINDOWS_TASK_EXECUTION_LIMIT = "PT7H";
    private static final String WINDOWS_TASK_INTERVAL = "PT1M";

    /** What a service of Windows is doing, as far as an installation cares. */
    private enum WindowsServiceState {
        /** Not installed. */
        ABSENT,
        STOPPED,
        RUNNING,
        /** Starting, stopping, pausing or paused: not at work, and not stopped either. */
        BETWEEN;

        /** The state that {@code sc.exe} calls {@code word}; every word but the ones of a stopped and a running service is between. */
        static WindowsServiceState reported(String word) {
            return Stream.of(STOPPED, RUNNING).filter(state -> Objects.equals(state.name(), word)).findFirst().orElse(BETWEEN);
        }
    }

    private final Kind kind;
    private final HostCommands commands;
    private final @Nullable Path windowsSystemDirectory;
    private final List<Path> linuxSystemDirs;
    private final ServiceAccess serviceAccess;
    private final ServiceStartHold startHold = new ServiceStartHold();

    /** @param windowsSystemDirectory the folder of the Windows system tools; null when it is not known or not needed */
    SystemInstallPlatform(Kind kind, HostCommands commands, @Nullable Path windowsSystemDirectory,
            List<Path> linuxSystemDirs, ServiceAccess serviceAccess) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.windowsSystemDirectory = windowsSystemDirectory;
        this.linuxSystemDirs = List.copyOf(Objects.requireNonNull(linuxSystemDirs, "linuxSystemDirs"));
        this.serviceAccess = Objects.requireNonNull(serviceAccess, "serviceAccess");
    }

    /** The platform of this host: on Windows the system tools are those below the {@code SystemRoot} of {@code environment}. */
    static SystemInstallPlatform ofHost(Kind kind, HostCommands commands, PropertyResolver environment,
            ServiceAccess serviceAccess) {
        Path systemDirectory = kind == Kind.WINDOWS ? windowsSystemDirectory(environment) : null;
        return new SystemInstallPlatform(kind, commands, systemDirectory, LINUX_SYSTEM_DIRS, serviceAccess);
    }

    private static Path windowsSystemDirectory(PropertyResolver environment) {
        String systemRoot = environment.getProperty(SYSTEM_ROOT);
        try {
            Path windows = PathGuards.userPath(systemRoot);
            if (windows.isAbsolute()) {
                return windows.resolve("System32");
            }
        } catch (InvalidPathException refused) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, refused,
                    "the environment variable " + SYSTEM_ROOT + " names no Windows folder");
        }
        throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED,
                "the environment variable " + SYSTEM_ROOT + " is not an absolute path: " + systemRoot);
    }

    /** Whether this platform creates a dedicated OS service user and runs secret/DB steps under it. */
    boolean requiresServiceUser() {
        return kind == Kind.LINUX;
    }

    @Override
    public boolean initializesAttachmentKeyAsInstaller() {
        return kind == Kind.LINUX;
    }

    @Override
    public void verifyToolsAvailable(InstallPlan plan) throws IOException {
        if (kind == Kind.LINUX) {
            requireTool("systemctl");
            requireTool("useradd");
            requireTool("runuser");
        } else {
            requireWindowsTool("sc.exe");
            if (plan.updaterSource() != null) {
                requireWindowsTool("schtasks.exe");
            }
        }
    }

    @Override
    public Set<String> queryRunningServices(InstallPlan plan) throws IOException, InterruptedException {
        Set<String> running = new LinkedHashSet<>();
        List<String> services = List.of(plan.mcpServiceName(), plan.adminServiceName());
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            for (String service : services) {
                CommandResult result = runTool(plan, List.of(systemctl.toString(), "is-active", "--quiet", service));
                if (result.timedOut()) {
                    throw new IOException("systemctl is-active " + service + " timed out");
                }
                if (result.succeeded()) {
                    running.add(service);
                }
            }
        } else {
            for (String service : services) {
                if (windowsServiceState(plan, service) == WindowsServiceState.RUNNING) {
                    running.add(service);
                }
            }
        }
        return running;
    }

    private WindowsServiceState windowsServiceState(InstallPlan plan, String service)
            throws IOException, InterruptedException {
        Path sc = requireWindowsTool("sc.exe");
        CommandResult result = runTool(plan, List.of(sc.toString(), "query", service));
        if (!result.timedOut() && result.exitCode() == SC_NO_SUCH_SERVICE) {
            return WindowsServiceState.ABSENT;
        }
        requireSuccess(result, "sc.exe query " + service);
        Matcher state = WINDOWS_STATE.matcher(result.stdout());
        if (!state.find()) {
            throw new IOException("sc.exe query " + service + " names no state of the service");
        }
        return WindowsServiceState.reported(state.group(1));
    }

    @Override
    public void holdServices(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            return;
        }
        for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
            startHold.hold(serviceControl(plan), service, plan.lib());
        }
    }

    @Override
    public Set<String> keptOffServices(InstallPlan plan) {
        return Stream.of(plan.mcpServiceName(), plan.adminServiceName())
                .filter(startHold::keptOff)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void releaseServices(InstallPlan plan) throws IOException {
        startHold.release(serviceControl(plan));
    }

    @Override
    public void endHold(InstallPlan plan) throws IOException {
        startHold.end(plan.lib());
    }

    private ServiceStartHold.ServiceControl serviceControl(InstallPlan plan) {
        return arguments -> {
            List<String> command = new ArrayList<>();
            command.add(requireWindowsTool("sc.exe").toString());
            command.addAll(arguments);
            return runTool(plan, command);
        };
    }

    @Override
    public void stopServices(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
                CommandResult stopped = runTool(plan, List.of(systemctl.toString(), "stop", service));
                if (stopped.timedOut() || stopped.exitCode() != SYSTEMCTL_NOT_INSTALLED) {
                    requireSuccess(stopped, "systemctl stop " + service);
                }
            }
            return;
        }
        SideBySide.run(Stream.of(plan.mcpServiceName(), plan.adminServiceName())
                .<SideBySide.Step>map(service -> () -> stopWindowsService(plan, service))
                .toList());
    }

    private void stopWindowsService(InstallPlan plan, String service) throws IOException, InterruptedException {
        WindowsServiceState state = windowsServiceState(plan, service);
        if (state == WindowsServiceState.ABSENT || state == WindowsServiceState.STOPPED) {
            return;
        }
        Path wrapper = plan.lib().resolve(service + ".exe");
        if (!InstallFiles.isPlainRegularFile(wrapper)) {
            throw new IOException("the service " + service + " runs, but its wrapper is missing: " + wrapper);
        }
        requireSuccess(runTool(plan, List.of(wrapper.toString(), "stop", "/stopwait")), service + ".exe stop");
    }

    @Override
    public AttachmentKeyRelocation.Reversal ensureServiceUser(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            ensureLinuxUser(plan);
            // a user that was added stays: it owns nothing that a failed run leaves behind
            return () -> {
            };
        }
        return ensureWindowsAccounts(plan);
    }

    private void ensureLinuxUser(InstallPlan plan) throws IOException, InterruptedException {
        Path useradd = requireTool("useradd");
        CommandResult added = runTool(plan, List.of(
                useradd.toString(), "--system", "--user-group", "--no-create-home",
                "--shell", "/usr/sbin/nologin", plan.serviceAccount()));
        if (added.timedOut() || added.exitCode() != USERADD_ALREADY_EXISTS) {
            requireSuccess(added, "useradd " + plan.serviceAccount());
        }
        Path runuser = requireTool("runuser");
        CommandResult javaCheck = runTool(plan, List.of(
                runuser.toString(), "-u", plan.serviceAccount(), "--", plan.java(), "-version"));
        if (!javaCheck.succeeded()) {
            throw new IOException("service user " + plan.serviceAccount() + " cannot execute " + plan.java()
                    + ": use a Java 25 runtime readable and executable by every account"
                    + StepOutput.shown(javaCheck.stdout(), javaCheck.stderr()));
        }
    }

    private AttachmentKeyRelocation.Reversal ensureWindowsAccounts(InstallPlan plan)
            throws IOException, InterruptedException {
        InstalledServices target = plan.layout().services();
        InstalledServices former = installedServices(plan);
        boolean virtual = target.account() == WindowsServiceAccount.VIRTUAL_SERVICE;
        // a first installation has no files that another account could not read
        boolean changing = DeployLayout.installedWindowsAccount(plan.etc()).isPresent() && target.account() != former.account();
        List<ServiceRole> existing = new ArrayList<>();
        List<ServiceRole> created = new ArrayList<>();
        AttachmentKeyRelocation.Reversal access = () -> {
        };
        try {
            // a virtual account is known only while its service is registered, and the files are given to it before the start
            if (virtual) {
                Path sc = requireWindowsTool("sc.exe");
                for (ServiceRole role : ServiceRole.values()) {
                    String service = role.serviceName(plan.instanceName());
                    if (windowsServiceState(plan, service) == WindowsServiceState.ABSENT) {
                        // before the tool runs: an interrupt can arrive after the service is there
                        created.add(role);
                        requireSuccess(runTool(plan, List.of(sc.toString(), "create", service, "binPath=",
                                "\"" + plan.lib().resolve(service + ".exe") + "\"", "start=", "demand", "obj=",
                                target.logonName(role))), "sc.exe create " + service);
                    } else {
                        existing.add(role);
                    }
                }
            }
            if (changing) {
                access = serviceAccess.apply(plan.layout(),
                        path -> InstallFiles.hostPath(kind, plan.root(), path), former);
            }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            try {
                removeRegistrations(plan, created);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                failure.addSuppressed(interrupted);
            }
            throw failure;
        }
        AttachmentKeyRelocation.Reversal granted = access;
        return () -> {
            List<Exception> failures = new ArrayList<>();
            try {
                granted.run();
            } catch (IOException notRestored) {
                failures.add(notRestored);
            }
            try {
                if (changing) {
                    configureAccounts(plan, existing, former);
                }
                removeRegistrations(plan, created);
            } catch (IOException notRestored) {
                failures.add(notRestored);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                failures.add(interrupted);
            }
            if (!failures.isEmpty()) {
                // only the message is shown to the operator
                IOException all = new IOException("the accounts of the services could not be put back completely: "
                        + failures.stream()
                        .map(failure -> Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName()))
                        .collect(Collectors.joining("; ")));
                failures.forEach(all::addSuppressed);
                throw all;
            }
        };
    }

    /** The accounts that the settings in place name: the one default account where they name none. */
    private InstalledServices installedServices(InstallPlan plan) throws IOException {
        String account = DeployLayout.installedWindowsAccount(plan.etc()).orElse(DeployLayout.WINDOWS_SERVICE_ACCOUNT);
        return plan.layout().withServiceAccount(account).services();
    }

    private void configureAccounts(InstallPlan plan, List<ServiceRole> roles, InstalledServices services)
            throws IOException, InterruptedException {
        Path sc = requireWindowsTool("sc.exe");
        for (ServiceRole role : roles) {
            configureAccount(plan, sc, role, services);
        }
    }

    private void configureAccount(InstallPlan plan, Path sc, ServiceRole role, InstalledServices services)
            throws IOException, InterruptedException {
        String service = role.serviceName(plan.instanceName());
        requireSuccess(runTool(plan, List.of(sc.toString(), "config", service, "obj=", services.logonName(role))),
                "sc.exe config " + service);
    }

    private void removeRegistrations(InstallPlan plan, List<ServiceRole> roles) throws IOException, InterruptedException {
        Path sc = requireWindowsTool("sc.exe");
        for (ServiceRole role : roles) {
            String service = role.serviceName(plan.instanceName());
            if (windowsServiceState(plan, service) != WindowsServiceState.ABSENT) {
                requireSuccess(runTool(plan, List.of(sc.toString(), "delete", service)), "sc.exe delete " + service);
            }
        }
    }

    @Override
    public void installUpdater(InstallPlan plan, Path updaterSource) throws IOException, InterruptedException {
        InstallOptions.requireValidPort(plan.mcpPort(), InstallOptions.MCP_PORT);
        InstallOptions.requireValidPort(plan.adminPort(), InstallOptions.ADMIN_PORT);
        if (kind == Kind.LINUX) {
            installLinuxUpdater(plan, updaterSource);
        } else {
            installWindowsUpdater(plan, updaterSource);
        }
    }

    @Override
    public void writeUpdaterMetadata(InstallPlan plan, String installedVersion) throws IOException {
        InstallOptions.requireValidPort(plan.mcpPort(), InstallOptions.MCP_PORT);
        InstallOptions.requireValidPort(plan.adminPort(), InstallOptions.ADMIN_PORT);
        try {
            if (kind == Kind.WINDOWS) {
                InstallFiles.writeAtomic(
                        plan.lib().resolve(".updater-java"),
                        plan.java().getBytes(StandardCharsets.UTF_8));
            }
            if (!installedVersion.isEmpty()) {
                if (!STRICT_VERSION.matcher(installedVersion).matches()) {
                    throw new IOException("invalid installed version format (expected X.Y.Z)");
                }
                InstallFiles.writeAtomic(
                        plan.lib().resolve(".installed-version"),
                        (installedVersion + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException writeFailure) {
            throw new IOException("failed to write updater metadata (.updater-java / .installed-version)",
                    writeFailure);
        }
    }

    @Override
    public void writeSchemaUpdatesMarker(InstallPlan plan) throws IOException {
        InstallFiles.writeAtomic(plan.lib().resolve(".schema-updates"), new byte[0]);
    }

    @Override
    public void registerAndStartServices(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            requireSuccess(runTool(plan, List.of(systemctl.toString(), "daemon-reload")), "systemctl daemon-reload");
            requireSuccess(runTool(plan, List.of(systemctl.toString(), "enable",
                    plan.mcpServiceName(), plan.adminServiceName())), "systemctl enable");
            Path unitDir = Objects.requireNonNull(plan.unitDirectory(), "unitDirectory");
            Path updaterPathUnit = unitDir.resolve(plan.updaterName() + ".path");
            if (InstallFiles.isPlainRegularFile(updaterPathUnit)) {
                requireSuccess(runTool(plan, List.of(systemctl.toString(), "enable", "--now",
                        plan.updaterName() + ".path")), "systemctl enable updater path");
            }
            requireSuccess(runTool(plan, List.of(systemctl.toString(), "restart",
                    plan.mcpServiceName(), plan.adminServiceName())), "systemctl restart");
            return;
        }
        for (ServiceRole role : ServiceRole.values()) {
            registerWindowsService(plan, role, plan.layout().services());
        }
        Set<String> keptOff = keptOffServices(plan);
        for (String service : keptOff) {
            startHold.keepOff(serviceControl(plan), service);
        }
        SideBySide.run(Stream.of(plan.mcpServiceName(), plan.adminServiceName())
                .filter(service -> !keptOff.contains(service))
                .<SideBySide.Step>map(service -> () -> requireSuccess(runTool(plan,
                        List.of(plan.lib().resolve(service + ".exe").toString(), "start")), service + ".exe start"))
                .toList());
    }

    @Override
    public void restoreServices(InstallPlan plan, Set<String> previouslyRunning)
            throws IOException, InterruptedException {
        if (previouslyRunning.isEmpty()) {
            return;
        }
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            requireSuccess(runTool(plan, List.of(systemctl.toString(), "daemon-reload")),
                    "systemctl daemon-reload (restore)");
            List<String> args = new ArrayList<>();
            args.add(systemctl.toString());
            args.add("restart");
            args.addAll(previouslyRunning);
            requireSuccess(runTool(plan, args), "systemctl restart (restore)");
            return;
        }
        // the settings that were put back name the accounts that the services had
        InstalledServices former = installedServices(plan);
        for (ServiceRole role : ServiceRole.values()) {
            String service = role.serviceName(plan.instanceName());
            if (!previouslyRunning.contains(service)) {
                continue;
            }
            Path wrapper = plan.lib().resolve(service + ".exe");
            if (!InstallFiles.isPlainRegularFile(wrapper)) {
                throw new IOException("the service " + service + " ran before, but its wrapper is missing: " + wrapper);
            }
            registerWindowsService(plan, role, former);
            requireSuccess(runTool(plan, List.of(wrapper.toString(), "start")), service + ".exe start (restore)");
        }
    }

    /**
     * Registers the service of the wrapper beside the jars under its account. A registration that is there is removed
     * first, because the wrapper refuses to install twice; one that is not there makes that step fail, which says nothing.
     */
    private void registerWindowsService(InstallPlan plan, ServiceRole role, InstalledServices services)
            throws IOException, InterruptedException {
        Path sc = requireWindowsTool("sc.exe");
        String service = role.serviceName(plan.instanceName());
        Path wrapper = plan.lib().resolve(service + ".exe");
        runTool(plan, List.of(wrapper.toString(), "uninstall"));
        requireSuccess(runTool(plan, List.of(wrapper.toString(), "install")), service + ".exe install");
        configureAccount(plan, sc, role, services);
    }

    @Override
    public void removeUpdaterRegistration(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            cleanUp(plan, "systemctl disable --now " + plan.updaterName() + ".path",
                    List.of(systemctl.toString(), "disable", "--now", plan.updaterName() + ".path"));
            cleanUp(plan, "systemctl daemon-reload", List.of(systemctl.toString(), "daemon-reload"));
            return;
        }
        Path schtasks = requireWindowsTool("schtasks.exe");
        cleanUp(plan, "schtasks.exe /delete " + plan.windowsTaskName(),
                List.of(schtasks.toString(), "/delete", "/f", "/tn", plan.windowsTaskName()));
    }

    /**
     * Runs a step that takes away what a failed installation registered. A step that fails does not stop the ones after it, but
     * is logged, so the operator knows what is left on the host.
     */
    private void cleanUp(InstallPlan plan, String step, List<String> arguments) throws IOException, InterruptedException {
        CommandResult result = runTool(plan, arguments);
        if (!result.succeeded()) {
            LOG.warn("install: the updater registration may be left on this host: {} {}{}", step,
                    result.timedOut() ? "timed out" : "failed (exit " + result.exitCode() + ")",
                    StepOutput.shown(result.stdout(), result.stderr()));
        }
    }

    @Override
    public String mcpCheckHint(InstallPlan plan) {
        String mcpUrl = "http://127.0.0.1:" + plan.mcpPort() + "/mcp";
        if (kind == Kind.LINUX) {
            // the service account has no home folder, and the program that runs the check keeps its files in one: the data folder of
            // the service, which nobody but the account can enter
            return "runuser -u " + shellWord(plan.serviceAccount()) + " -- " + shellWord(plan.java())
                    + " " + JvmPreset.OPTIONS + " -Duser.home=" + shellWord(plan.layout().data()) + " -jar "
                    + shellWord(plan.installedCliJar().toString())
                    + " --ledger.secrets.instance=" + plan.instanceName()
                    + " mcp-check --url=" + mcpUrl;
        }
        return "\"" + plan.java() + "\" " + JvmPreset.OPTIONS + " -jar \"" + plan.installedCliJar()
                + "\" \"--ledger.secrets.home=" + plan.layout().etc()
                + "\" mcp-check --url=" + mcpUrl;
    }

    /** The value as one word of a POSIX shell: as it is when no character of it means anything there, else in single quotes. */
    static String shellWord(String value) {
        return PLAIN_SHELL_WORD.matcher(value).matches() ? value : "'" + value.replace("'", "'\\''") + "'";
    }

    /** One quoted argument of the updater script, which refuses the same characters when the task runs. */
    private static String batchArgument(String name, Path value) {
        String text = value.toString().replace('/', '\\');
        if (REFUSED_BY_UPDATER_SCRIPT.matcher(text).find()) {
            throw new IllegalArgumentException("the updater script refuses the --" + name + " path " + text
                    + ": it must not contain any of & | < > ^ % ! * ? ; ` ' \" or end with a backslash");
        }
        return "\"--" + name + "=" + text + "\"";
    }

    static String formatWindowsTaskXml(InstallPlan plan) {
        Path target = plan.lib().resolve(plan.platformKind().updaterFileName());
        String description = plan.instanceName() + " host updater with SHA-256 verification";
        String command = target.toString().replace('/', '\\');
        String arguments = "--name=" + plan.instanceName()
                + " " + batchArgument("lib", plan.lib())
                + " " + batchArgument("etc", plan.etc())
                + " --mcp-port=" + plan.mcpPort()
                + " --admin-port=" + plan.adminPort()
                + " --repo=" + plan.repo();
        String workingDirectory = plan.lib().toString().replace('/', '\\');
        Map<String, String> values = Map.of(
                "description", description,
                "interval", WINDOWS_TASK_INTERVAL,
                "executionTimeLimit", WINDOWS_TASK_EXECUTION_LIMIT,
                "command", command,
                "arguments", arguments,
                "workingDirectory", workingDirectory);
        // one pass over the template, so a brace in a path is never taken for a value of the template
        return "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n" + TEMPLATE_VALUE.matcher(windowsTaskTemplate())
                .replaceAll(name -> Matcher.quoteReplacement(ServiceFileText.xmlText(values.get(name.group(1)))));
    }

    private static String windowsTaskTemplate() {
        try {
            return new ClassPathResource(WINDOWS_TASK_TEMPLATE, SystemInstallPlatform.class)
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("the template " + WINDOWS_TASK_TEMPLATE + " cannot be read", unreadable);
        }
    }

    private static byte[] encodeUtf16LeWithBom(String xml) {
        byte[] body = xml.getBytes(StandardCharsets.UTF_16LE);
        byte[] out = new byte[UTF16LE_BOM.length + body.length];
        System.arraycopy(UTF16LE_BOM, 0, out, 0, UTF16LE_BOM.length);
        System.arraycopy(body, 0, out, UTF16LE_BOM.length, body.length);
        return out;
    }

    static String formatSystemdServiceUnit(InstallPlan plan) {
        Path updaterTarget = plan.lib().resolve(plan.platformKind().updaterFileName());
        return "[Unit]\n"
                + "Description=" + plan.instanceName() + " host updater with SHA-256 verification\n"
                + "After=network-online.target\n"
                + "\n"
                + "[Service]\n"
                + "Type=oneshot\n"
                + "TimeoutStartSec=7h\n"
                + "ExecStart=" + ServiceFileText.systemdWord(updaterTarget.toString())
                + " --name=" + plan.instanceName()
                + " " + ServiceFileText.systemdWord("--lib=" + plan.lib())
                + " " + ServiceFileText.systemdWord("--etc=" + plan.etc())
                + " --mcp-port=" + plan.mcpPort()
                + " --admin-port=" + plan.adminPort()
                + " --repo=" + plan.repo()
                + " " + ServiceFileText.systemdWord("--java=" + plan.java()) + "\n";
    }

    static String formatSystemdPathUnit(InstallPlan plan) {
        String requestPath = plan.layout().updateDirectory() + "/request.properties";
        return "[Unit]\n"
                + "Description=Watch " + requestPath + " for Admin Web updates\n"
                + "\n"
                + "[Path]\n"
                + "PathExists=" + requestPath + "\n"
                + "Unit=" + plan.updaterName() + ".service\n"
                + "\n"
                + "[Install]\n"
                + "WantedBy=multi-user.target\n";
    }

    private void installLinuxUpdater(InstallPlan plan, Path updaterSource) throws IOException {
        PathGuards.requireNoLinkAncestors(plan.etc());
        PathGuards.requirePlainDirectory(plan.etc());
        Path updateDir = plan.etc().resolve("update");
        PathGuards.readPlainIfPresent(updateDir);
        Path target = plan.lib().resolve(plan.platformKind().updaterFileName());
        // the units are made before anything is written: a value that they refuse leaves the installation as it was
        byte[] serviceUnit = formatSystemdServiceUnit(plan).getBytes(StandardCharsets.UTF_8);
        byte[] pathUnit = formatSystemdPathUnit(plan).getBytes(StandardCharsets.UTF_8);
        InstallFiles.copyAtomic(updaterSource, target, NewFileMode.WORLD_EXECUTABLE);
        Files.createDirectories(updateDir);
        PathGuards.requirePlainDirectories(updateDir, true);
        if (FileKind.of(updateDir) == FileKind.POSIX) {
            var lookup = updateDir.getFileSystem().getUserPrincipalLookupService();
            UserPrincipal owner = lookup.lookupPrincipalByName(plan.serviceAccount());
            GroupPrincipal group = lookup.lookupPrincipalByGroupName(plan.serviceAccount());
            PosixAccess.give(updateDir, PRIVATE_DIR_MODE, owner, group);
        }
        Path unitDir = Objects.requireNonNull(plan.unitDirectory(), "unitDirectory");
        InstallFiles.writeAtomic(unitDir.resolve(plan.updaterName() + ".service"), serviceUnit);
        InstallFiles.writeAtomic(unitDir.resolve(plan.updaterName() + ".path"), pathUnit);
    }

    private void installWindowsUpdater(InstallPlan plan, Path updaterSource)
            throws IOException, InterruptedException {
        Path target = plan.lib().resolve(plan.platformKind().updaterFileName());
        // checked before anything is written: a folder that the updater script refuses leaves the installation as it was
        Path schtasks = requireWindowsTool("schtasks.exe");
        String taskXml = formatWindowsTaskXml(plan);
        InstallFiles.copyAtomic(updaterSource, target, NewFileMode.WORLD_READABLE);
        try (TemporaryFile xmlFile = new TemporaryFile(PrivateTemp.file(plan.lib(), ".veridger-task-", ".xml"))) {
            xmlFile.writeDurably(encodeUtf16LeWithBom(taskXml));
            requireSuccess(runTool(plan, List.of(
                    schtasks.toString(), "/create", "/f", "/tn", plan.windowsTaskName(),
                    "/xml", xmlFile.path().toString())),
                    "schtasks.exe /create " + plan.windowsTaskName());
        }
    }

    /**
     * A tool of the system in one of the system folders. Links are followed on purpose, here and for the tools of
     * {@code SystemRoot}: distributions make these folders and tools links, and whoever can write them, or set the environment of
     * an installation that runs as administrator, already decides what the installation runs.
     */
    Path requireTool(String name) throws IOException {
        for (Path dir : linuxSystemDirs) {
            Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        throw new IOException("Required system tool not found: " + name);
    }

    Path requireWindowsTool(String name) throws IOException {
        if (windowsSystemDirectory == null) {
            throw new IOException("Required system tool not found: " + name + " (the Windows system folder is not known)");
        }
        Path candidate = windowsSystemDirectory.resolve(name);
        if (Files.isRegularFile(candidate)) {
            return candidate;
        }
        throw new IOException("Required system tool not found: " + candidate);
    }

    private CommandResult runTool(InstallPlan plan, List<String> arguments)
            throws IOException, InterruptedException {
        // only the working folder of a tool that is named by its full path; what is written to lib goes through InstallFiles
        Path workingDir = Files.isDirectory(plan.lib()) ? plan.lib() : plan.jars();
        CommandSpec spec = CommandSpec.forJava(arguments, workingDir, TOOL_TIMEOUT, MAX_TOOL_OUTPUT_BYTES);
        return commands.run(spec);
    }

    /** The tools of the system write their errors to either output, and neither ever holds a secret. */
    private static void requireSuccess(CommandResult result, String step) throws IOException {
        StepOutput.requireSuccess(result, step, result.stdout(), result.stderr());
    }
}
