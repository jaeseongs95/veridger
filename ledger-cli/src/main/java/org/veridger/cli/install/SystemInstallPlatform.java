// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.veridger.cli.deploy.HostCommands;
import org.veridger.cli.deploy.HostCommands.CommandResult;
import org.veridger.cli.deploy.HostCommands.CommandSpec;
import org.veridger.cli.deploy.JvmPreset;
import org.veridger.cli.TemporaryFile;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.PathGuards;
import org.veridger.files.PosixAccess;
import org.veridger.files.PrivateTemp;

/**
 * Default {@link InstallPlatform} implementation backed solely by {@link HostCommands} and capability-aware
 * {@code ledger-files} APIs. Contains zero OS-name sniffing, zero direct {@code ProcessBuilder} calls, and zero
 * environment-variable reads.
 */
final class SystemInstallPlatform implements InstallPlatform {

    private static final Duration TOOL_TIMEOUT = Duration.ofMinutes(2);
    private static final long MAX_TOOL_OUTPUT_BYTES = 64 * 1024;
    private static final int USERADD_ALREADY_EXISTS = 9;
    private static final Pattern STRICT_VERSION = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+$");
    private static final Pattern WINDOWS_RUNNING_STATE = Pattern.compile("(?m)^\\s*STATE\\s*:\\s*4\\b");
    private static final String EXECUTABLE_MODE = "rwxr-xr-x";
    private static final String PRIVATE_DIR_MODE = "rwx------";
    private static final Path DEFAULT_WINDOWS_SYSTEM_DIR = Path.of("C:/Windows/System32");
    private static final byte[] UTF16LE_BOM = { (byte) 0xFF, (byte) 0xFE };
    private static final String WINDOWS_TASK_EXECUTION_LIMIT = "PT7H";
    private static final String WINDOWS_TASK_INTERVAL = "PT1M";

    private final Kind kind;
    private final HostCommands commands;
    private final Path windowsSystemDirectory;
    private final List<Path> linuxSystemDirs;

    SystemInstallPlatform(Kind kind, HostCommands commands) {
        this(kind, commands, DEFAULT_WINDOWS_SYSTEM_DIR,
                List.of(Path.of("/bin"), Path.of("/usr/bin"), Path.of("/sbin"), Path.of("/usr/sbin")));
    }

    SystemInstallPlatform(Kind kind, HostCommands commands, Path windowsSystemDirectory, List<Path> linuxSystemDirs) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.windowsSystemDirectory = Objects.requireNonNull(windowsSystemDirectory, "windowsSystemDirectory");
        this.linuxSystemDirs = List.copyOf(Objects.requireNonNull(linuxSystemDirs, "linuxSystemDirs"));
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public boolean requiresServiceUser() {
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
                if (result.succeeded()) {
                    running.add(service);
                }
            }
        } else {
            Path sc = requireWindowsTool("sc.exe");
            for (String service : services) {
                CommandResult result = runTool(plan, List.of(sc.toString(), "query", service));
                if (result.succeeded() && WINDOWS_RUNNING_STATE.matcher(result.stdout()).find()) {
                    running.add(service);
                }
            }
        }
        return running;
    }

    @Override
    public void stopServices(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            runTool(plan, List.of(systemctl.toString(), "stop", plan.mcpServiceName(), plan.adminServiceName()));
            return;
        }
        for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
            Path wrapper = plan.lib().resolve(service + ".exe");
            if (InstallFiles.isPlainRegularFile(wrapper)) {
                runTool(plan, List.of(wrapper.toString(), "stop", "/stopwait"));
            }
        }
    }

    @Override
    public void ensureServiceUser(InstallPlan plan) throws IOException, InterruptedException {
        if (kind != Kind.LINUX) {
            return;
        }
        Path useradd = requireTool("useradd");
        CommandResult added = runTool(plan, List.of(
                useradd.toString(), "--system", "--user-group", "--no-create-home",
                "--shell", "/usr/sbin/nologin", plan.serviceAccount()));
        if (added.timedOut() || (added.exitCode() != 0 && added.exitCode() != USERADD_ALREADY_EXISTS)) {
            throw new IOException("useradd failed for service account " + plan.serviceAccount()
                    + " (exit " + added.exitCode() + ")");
        }
        Path runuser = requireTool("runuser");
        CommandResult javaCheck = runTool(plan, List.of(
                runuser.toString(), "-u", plan.serviceAccount(), "--", plan.java(), "-version"));
        if (!javaCheck.succeeded()) {
            throw new IOException("service user " + plan.serviceAccount() + " cannot execute " + plan.java()
                    + ": use a Java 25 runtime readable and executable by every account");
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
                        plan.java().getBytes(StandardCharsets.UTF_8),
                        FileModes.WORLD_READABLE);
            }
            if (!installedVersion.isEmpty()) {
                if (!STRICT_VERSION.matcher(installedVersion).matches()) {
                    throw new IOException("invalid installed version format (expected X.Y.Z)");
                }
                InstallFiles.writeAtomic(
                        plan.lib().resolve(".installed-version"),
                        (installedVersion + "\n").getBytes(StandardCharsets.UTF_8),
                        FileModes.WORLD_READABLE);
            }
        } catch (IOException writeFailure) {
            throw new IOException("failed to write updater metadata (.updater-java / .installed-version)",
                    writeFailure);
        }
    }

    @Override
    public void writeSchemaUpdatesMarker(InstallPlan plan) throws IOException {
        InstallFiles.writeAtomic(plan.lib().resolve(".schema-updates"), new byte[0], FileModes.WORLD_READABLE);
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
        Path sc = requireWindowsTool("sc.exe");
        for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
            Path wrapper = plan.lib().resolve(service + ".exe");
            runTool(plan, List.of(wrapper.toString(), "uninstall"));
            requireSuccess(runTool(plan, List.of(wrapper.toString(), "install")), service + ".exe install");
            requireSuccess(runTool(plan, List.of(sc.toString(), "config", service, "obj=", plan.serviceAccount())),
                    "sc.exe config " + service);
        }
        for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
            Path wrapper = plan.lib().resolve(service + ".exe");
            requireSuccess(runTool(plan, List.of(wrapper.toString(), "start")), service + ".exe start");
        }
    }

    @Override
    public void restoreServices(InstallPlan plan, Set<String> previouslyRunning)
            throws IOException, InterruptedException {
        if (previouslyRunning.isEmpty()) {
            return;
        }
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            runTool(plan, List.of(systemctl.toString(), "daemon-reload"));
            List<String> args = new ArrayList<>();
            args.add(systemctl.toString());
            args.add("restart");
            args.addAll(previouslyRunning);
            requireSuccess(runTool(plan, args), "systemctl restart (restore)");
            return;
        }
        Path sc = requireWindowsTool("sc.exe");
        for (String service : List.of(plan.mcpServiceName(), plan.adminServiceName())) {
            if (!previouslyRunning.contains(service)) {
                continue;
            }
            Path wrapper = plan.lib().resolve(service + ".exe");
            if (!InstallFiles.isPlainRegularFile(wrapper)) {
                continue;
            }
            runTool(plan, List.of(wrapper.toString(), "install"));
            runTool(plan, List.of(sc.toString(), "config", service, "obj=", plan.serviceAccount()));
            requireSuccess(runTool(plan, List.of(wrapper.toString(), "start")), service + ".exe start (restore)");
        }
    }

    @Override
    public void removeUpdaterRegistration(InstallPlan plan) throws IOException, InterruptedException {
        if (kind == Kind.LINUX) {
            Path systemctl = requireTool("systemctl");
            runTool(plan, List.of(systemctl.toString(), "disable", "--now", plan.updaterName() + ".path"));
            runTool(plan, List.of(systemctl.toString(), "daemon-reload"));
            return;
        }
        Path schtasks = requireWindowsTool("schtasks.exe");
        runTool(plan, List.of(schtasks.toString(), "/delete", "/f", "/tn", plan.windowsTaskName()));
    }

    @Override
    public String mcpCheckHint(InstallPlan plan) {
        String mcpUrl = "http://127.0.0.1:" + plan.mcpPort() + "/mcp";
        if (kind == Kind.LINUX) {
            return "runuser -u " + plan.serviceAccount() + " -- " + plan.java()
                    + " " + JvmPreset.OPTIONS + " -jar " + plan.installedCliJar()
                    + " --ledger.secrets.instance=" + plan.instanceName()
                    + " mcp-check --url=" + mcpUrl;
        }
        return "\"" + plan.java() + "\" " + JvmPreset.OPTIONS + " -jar \"" + plan.installedCliJar()
                + "\" --ledger.secrets.home=" + plan.layout().etc()
                + " mcp-check --url=" + mcpUrl;
    }

    static String systemdQuote(String value) {
        String escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("%", "%%")
                .replace("$", "$$");
        return "\"" + escaped + "\"";
    }

    /** Escapes text for XML 1.0 element content and rejects disallowed control, surrogate, and non-character code points. */
    static String xmlEscape(String value) {
        Objects.requireNonNull(value, "value");
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (cp < 0x20 || cp == 0x7F || (cp >= 0xD800 && cp <= 0xDFFF) || cp == 0xFFFE || cp == 0xFFFF) {
                throw new IllegalArgumentException("XML value contains a disallowed control or non-character code point");
            }
            switch (cp) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    static String formatWindowsTaskXml(InstallPlan plan) {
        Path target = plan.lib().resolve(plan.platformKind().updaterFileName());
        String description = plan.instanceName() + " host updater with SHA-256 verification";
        String command = target.toString().replace('/', '\\');
        String arguments = plan.instanceName() + " " + plan.mcpPort() + " " + plan.adminPort() + " " + plan.repo();
        String workingDirectory = plan.lib().toString().replace('/', '\\');
        return "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n"
                + "<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\n"
                + "  <RegistrationInfo>\n"
                + "    <Description>" + xmlEscape(description) + "</Description>\n"
                + "  </RegistrationInfo>\n"
                + "  <Triggers>\n"
                + "    <TimeTrigger>\n"
                + "      <Repetition>\n"
                + "        <Interval>" + WINDOWS_TASK_INTERVAL + "</Interval>\n"
                + "        <StopAtDurationEnd>false</StopAtDurationEnd>\n"
                + "      </Repetition>\n"
                + "      <StartBoundary>2000-01-01T00:00:00</StartBoundary>\n"
                + "      <Enabled>true</Enabled>\n"
                + "    </TimeTrigger>\n"
                + "  </Triggers>\n"
                + "  <Principals>\n"
                + "    <Principal id=\"Author\">\n"
                + "      <UserId>S-1-5-18</UserId>\n"
                + "      <RunLevel>HighestAvailable</RunLevel>\n"
                + "    </Principal>\n"
                + "  </Principals>\n"
                + "  <Settings>\n"
                + "    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\n"
                + "    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\n"
                + "    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\n"
                + "    <AllowHardTerminate>true</AllowHardTerminate>\n"
                + "    <StartWhenAvailable>true</StartWhenAvailable>\n"
                + "    <Enabled>true</Enabled>\n"
                + "    <ExecutionTimeLimit>" + WINDOWS_TASK_EXECUTION_LIMIT + "</ExecutionTimeLimit>\n"
                + "  </Settings>\n"
                + "  <Actions Context=\"Author\">\n"
                + "    <Exec>\n"
                + "      <Command>" + xmlEscape(command) + "</Command>\n"
                + "      <Arguments>" + xmlEscape(arguments) + "</Arguments>\n"
                + "      <WorkingDirectory>" + xmlEscape(workingDirectory) + "</WorkingDirectory>\n"
                + "    </Exec>\n"
                + "  </Actions>\n"
                + "</Task>\n";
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
                + "ExecStart=" + systemdQuote(updaterTarget.toString())
                + " --name=" + plan.instanceName()
                + " --mcp-port=" + plan.mcpPort()
                + " --admin-port=" + plan.adminPort()
                + " --repo=" + plan.repo()
                + " " + systemdQuote("--java=" + plan.java()) + "\n";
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
        InstallFiles.copyAtomic(updaterSource, target, EXECUTABLE_MODE);
        Files.createDirectories(updateDir);
        if (FileKind.of(updateDir) == FileKind.POSIX) {
            var lookup = updateDir.getFileSystem().getUserPrincipalLookupService();
            UserPrincipal owner = lookup.lookupPrincipalByName(plan.serviceAccount());
            GroupPrincipal group = lookup.lookupPrincipalByGroupName(plan.serviceAccount());
            PosixAccess.give(updateDir, PRIVATE_DIR_MODE, owner, group);
        }
        Path unitDir = Objects.requireNonNull(plan.unitDirectory(), "unitDirectory");
        InstallFiles.writeAtomic(unitDir.resolve(plan.updaterName() + ".service"),
                formatSystemdServiceUnit(plan).getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
        InstallFiles.writeAtomic(unitDir.resolve(plan.updaterName() + ".path"),
                formatSystemdPathUnit(plan).getBytes(StandardCharsets.UTF_8), FileModes.WORLD_READABLE);
    }

    private void installWindowsUpdater(InstallPlan plan, Path updaterSource)
            throws IOException, InterruptedException {
        Path target = plan.lib().resolve(plan.platformKind().updaterFileName());
        InstallFiles.copyAtomic(updaterSource, target, FileModes.WORLD_READABLE);
        Path schtasks = requireWindowsTool("schtasks.exe");
        String taskXml = formatWindowsTaskXml(plan);
        try (TemporaryFile xmlFile = new TemporaryFile(PrivateTemp.file(plan.lib(), ".veridger-task-", ".xml"))) {
            xmlFile.writeDurably(encodeUtf16LeWithBom(taskXml));
            requireSuccess(runTool(plan, List.of(
                    schtasks.toString(), "/create", "/f", "/tn", plan.windowsTaskName(),
                    "/xml", xmlFile.path().toString())),
                    "schtasks.exe /create " + plan.windowsTaskName());
        }
    }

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
        Path candidate = windowsSystemDirectory.resolve(name);
        if (Files.isRegularFile(candidate)) {
            return candidate;
        }
        throw new IOException("Required system tool not found: " + candidate);
    }

    private CommandResult runTool(InstallPlan plan, List<String> arguments)
            throws IOException, InterruptedException {
        Path workingDir = Files.isDirectory(plan.lib()) ? plan.lib() : plan.jars();
        CommandSpec spec = CommandSpec.forJava(arguments, workingDir, TOOL_TIMEOUT, MAX_TOOL_OUTPUT_BYTES);
        return commands.run(spec);
    }

    private static void requireSuccess(CommandResult result, String step) throws IOException {
        if (result.timedOut()) {
            throw new IOException(step + " timed out");
        }
        if (result.exitCode() != 0) {
            throw new IOException(step + " failed (exit " + result.exitCode() + ")");
        }
    }
}
