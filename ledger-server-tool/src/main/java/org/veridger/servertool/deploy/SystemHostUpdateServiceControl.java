// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PathGuards;

/**
 * Capability-selected {@link HostUpdateServiceControl} backed by {@link HostCommands}.
 *
 * <p>Selects WinSW wrappers inside {@code lib} when both {@code <mcp>.exe} and {@code <admin>.exe} exist as plain regular
 * files, otherwise selects {@code systemctl} from fixed absolute system locations ({@code /usr/bin/systemctl} or
 * {@code /bin/systemctl}). Never branches on OS name strings and never passes arguments through a shell.
 */
public final class SystemHostUpdateServiceControl implements HostUpdateServiceControl {

    static final List<Path> DEFAULT_SYSTEMCTL_PATHS = List.of(
            Path.of("/usr/bin/systemctl"), Path.of("/bin/systemctl"));
    private static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration QUERY_TIMEOUT = Duration.ofSeconds(15);
    private static final long MAX_OUTPUT_BYTES = 64L * 1024L;
    private static final Pattern SERVICE_NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{0,28}$");
    private static final Map<String, Phase> WINSW_PHASES = Map.ofEntries(
            Map.entry("started", Phase.ACTIVE),
            Map.entry("running", Phase.ACTIVE),
            Map.entry("active (running)", Phase.ACTIVE),
            Map.entry("starting", Phase.ACTIVATING),
            Map.entry("startpending", Phase.ACTIVATING),
            Map.entry("activating", Phase.ACTIVATING),
            Map.entry("restarting", Phase.AUTO_RESTART),
            Map.entry("stopped", Phase.INACTIVE),
            Map.entry("nonexistent", Phase.INACTIVE),
            Map.entry("inactive", Phase.INACTIVE),
            Map.entry("inactive (stopped)", Phase.INACTIVE));
    private static final Map<String, Phase> SYSTEMD_PHASES = Map.of(
            "active", Phase.ACTIVE,
            "activating", Phase.ACTIVATING,
            "failed", Phase.FAILED,
            "inactive", Phase.INACTIVE);

    private static final List<Path> RUNUSER_PATHS =
            List.of(Path.of("/usr/sbin/runuser"), Path.of("/sbin/runuser"), Path.of("/usr/bin/runuser"), Path.of("/bin/runuser"));

    private final HostCommands commands;
    private final Path lib;
    private final List<Path> systemctlCandidates;
    private final @Nullable Path sc;
    private final ServiceStartHold startHold = new ServiceStartHold();

    /**
     * Creates a service controller that looks for WinSW wrappers in {@code lib}, then for {@code systemctl} at the candidates.
     * The services of the wrappers are held with {@code sc}; null where the host has none.
     */
    SystemHostUpdateServiceControl(HostCommands commands, Path lib, List<Path> systemctlCandidates, @Nullable Path sc) {
        this.sc = sc;
        this.commands = Objects.requireNonNull(commands, "commands");
        this.lib = Objects.requireNonNull(lib, "lib").toAbsolutePath().normalize();
        this.systemctlCandidates = List.copyOf(Objects.requireNonNull(systemctlCandidates, "systemctlCandidates"));
    }

    @Override
    public void stopServices(String mcpService, String adminService) throws IOException, InterruptedException {
        requireServiceName(mcpService);
        requireServiceName(adminService);
        Path mcpWrapper = plainWrapperOrNull(mcpService);
        Path adminWrapper = plainWrapperOrNull(adminService);
        if (mcpWrapper != null && adminWrapper != null) {
            // before the status is asked: a stopped service whose restart is due would start while its files are replaced
            startHold.hold(this::serviceControl, mcpService, lib);
            startHold.hold(this::serviceControl, adminService, lib);
            SideBySide.run(List.of(() -> stopWinswService(mcpWrapper, mcpService),
                    () -> stopWinswService(adminWrapper, adminService)));
            return;
        }
        Path systemctl = requireSystemctl();
        runChecked(List.of(systemctl.toString(), "stop", mcpService, adminService), "systemctl stop");
    }

    @Override
    public void startServices(String mcpService, String adminService) throws IOException, InterruptedException {
        requireServiceName(mcpService);
        requireServiceName(adminService);
        Path mcpWrapper = plainWrapperOrNull(mcpService);
        Path adminWrapper = plainWrapperOrNull(adminService);
        if (mcpWrapper != null && adminWrapper != null) {
            releaseServices();
            SideBySide.run(Stream.of(mcpService, adminService)
                    .filter(service -> !startHold.keptOff(service))
                    .<SideBySide.Step>map(service -> () -> runChecked(List.of(
                            (Objects.equals(service, mcpService) ? mcpWrapper : adminWrapper).toString(), "start"),
                            service + " start"))
                    .toList());
            return;
        }
        Path systemctl = requireSystemctl();
        runChecked(List.of(systemctl.toString(), "start", mcpService, adminService), "systemctl start");
    }

    @Override
    public @Nullable List<String> serviceAccountCommand(String service) throws IOException {
        requireServiceName(service);
        if (plainWrapperOrNull(service) != null) {
            return null;
        }
        return accountCommand(Path.of(DeployLayout.UNIT_DIRECTORY, service + ".service"), RUNUSER_PATHS);
    }

    /** {@code runuser} for the account that {@code unit} names; empty where either is missing. */
    static List<String> accountCommand(Path unit, List<Path> tools) throws IOException {
        if (!Files.isRegularFile(unit)) {
            return List.of();
        }
        Optional<String> account = SystemdUnits.serviceAccountOf(Files.readAllLines(unit));
        Optional<Path> tool = tools.stream().filter(Files::isExecutable).findFirst();
        if (account.isEmpty() || tool.isEmpty()) {
            return List.of();
        }
        return List.of(tool.orElseThrow().toString(), "-u", account.orElseThrow(), "--");
    }

    @Override
    public boolean keptOff(String service) {
        return startHold.keptOff(service);
    }

    @Override
    public void releaseServices() throws IOException {
        startHold.release(this::serviceControl);
    }

    private HostCommands.CommandResult serviceControl(List<String> arguments) throws IOException, InterruptedException {
        if (sc == null) {
            throw new IOException("sc.exe was not found: the Windows folder is not known");
        }
        List<String> command = new ArrayList<>();
        command.add(sc.toString());
        command.addAll(arguments);
        return run(command, CONTROL_TIMEOUT);
    }

    @Override
    public ServiceState queryState(String serviceName) throws IOException, InterruptedException {
        requireServiceName(serviceName);
        Path wrapper = plainWrapperOrNull(serviceName);
        if (wrapper != null) {
            HostCommands.CommandResult result = run(List.of(wrapper.toString(), "status"), QUERY_TIMEOUT);
            if (result.timedOut()) {
                return ServiceState.unknown();
            }
            return parseWinswState(result.stdout());
        }
        Path systemctl = requireSystemctl();
        HostCommands.CommandResult result = run(List.of(
                systemctl.toString(), "show", "-p", "ActiveState", "-p", "SubState", "-p", "NRestarts", serviceName),
                QUERY_TIMEOUT);
        if (!result.succeeded()) {
            return ServiceState.unknown();
        }
        return parseSystemdState(result.stdout());
    }

    /** Parses {@code systemctl show -p ActiveState -p SubState -p NRestarts} output. */
    static ServiceState parseSystemdState(String output) {
        String activeState = "unknown";
        String subState = "unknown";
        long restarts = 0L;
        for (String line : output.split("\\R")) {
            int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String key = line.substring(0, separator).strip();
            String value = line.substring(separator + 1).strip();
            if ("ActiveState".equals(key) && !value.isEmpty()) {
                activeState = value;
            } else if ("SubState".equals(key) && !value.isEmpty()) {
                subState = value;
            } else if ("NRestarts".equals(key) && !value.isEmpty()) {
                restarts = parseNonNegativeLong(value);
            }
        }
        Phase phase = classifySystemdPhase(activeState, subState);
        return new ServiceState(phase, activeState, subState, restarts);
    }

    /** Parses WinSW 2.x/3.x {@code status} output tokens. */
    static ServiceState parseWinswState(String output) {
        String trimmed = output.strip();
        String normalized = trimmed.toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return ServiceState.unknown();
        }
        return new ServiceState(WINSW_PHASES.getOrDefault(normalized, Phase.UNKNOWN), trimmed, trimmed, 0L);
    }

    private void stopWinswService(Path wrapper, String serviceName) throws IOException, InterruptedException {
        HostCommands.CommandResult status = run(List.of(wrapper.toString(), "status"), QUERY_TIMEOUT);
        if (!status.timedOut() && parseWinswState(status.stdout()).phase() == Phase.INACTIVE) {
            return;
        }
        runChecked(List.of(wrapper.toString(), "stop", "/stopwait"), serviceName + " stop");
    }

    private @Nullable Path plainWrapperOrNull(String serviceName) throws IOException {
        Path candidate = lib.resolve(serviceName + ".exe");
        Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(candidate);
        if (attrs.isPresent() && attrs.orElseThrow().isRegularFile()) {
            return candidate;
        }
        return null;
    }

    private Path requireSystemctl() {
        for (Path candidate : systemctlCandidates) {
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        throw new UnsupportedOperationException("Neither WinSW service wrappers nor systemctl are available");
    }

    private void runChecked(List<String> arguments, String label) throws IOException, InterruptedException {
        HostCommands.CommandResult result = run(arguments, CONTROL_TIMEOUT);
        if (result.timedOut()) {
            throw new IOException(label + " timed out after " + CONTROL_TIMEOUT.toSeconds() + "s");
        }
        if (result.exitCode() != 0) {
            throw new IOException(label + " failed with exit code " + result.exitCode());
        }
    }

    private HostCommands.CommandResult run(List<String> arguments, Duration timeout)
            throws IOException, InterruptedException {
        HostCommands.CommandSpec spec = new HostCommands.CommandSpec(
                arguments, lib, Map.of(), HostCommands.CommandSpec.INJECTION_PREFIXES, timeout, MAX_OUTPUT_BYTES, null, null);
        return commands.run(spec);
    }

    private static Phase classifySystemdPhase(String activeState, String subState) {
        if (subState.startsWith("auto-restart")) {
            return Phase.AUTO_RESTART;
        }
        return SYSTEMD_PHASES.getOrDefault(activeState, Phase.UNKNOWN);
    }

    private static long parseNonNegativeLong(String raw) {
        try {
            return Math.max(0L, Long.parseLong(raw));
        } catch (NumberFormatException malformed) {
            return 0L;
        }
    }

    private static void requireServiceName(String name) {
        if (!SERVICE_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid service name");
        }
    }
}
