// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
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

    private final HostCommands commands;
    private final Path lib;
    private final List<Path> systemctlCandidates;

    /** Creates a service controller probing {@code lib} for WinSW wrappers and default system paths for {@code systemctl}. */
    public SystemHostUpdateServiceControl(HostCommands commands, Path lib) {
        this(commands, lib, DEFAULT_SYSTEMCTL_PATHS);
    }

    SystemHostUpdateServiceControl(HostCommands commands, Path lib, List<Path> systemctlCandidates) {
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
            stopWinswService(mcpWrapper, mcpService);
            stopWinswService(adminWrapper, adminService);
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
            runChecked(List.of(mcpWrapper.toString(), "start"), mcpService + " start");
            runChecked(List.of(adminWrapper.toString(), "start"), adminService + " start");
            return;
        }
        Path systemctl = requireSystemctl();
        runChecked(List.of(systemctl.toString(), "start", mcpService, adminService), "systemctl start");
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
        if ("started".equals(normalized) || "running".equals(normalized) || "active (running)".equals(normalized)) {
            return new ServiceState(Phase.ACTIVE, trimmed, trimmed, 0L);
        }
        if ("starting".equals(normalized) || "startpending".equals(normalized) || "activating".equals(normalized)) {
            return new ServiceState(Phase.ACTIVATING, trimmed, trimmed, 0L);
        }
        if ("restarting".equals(normalized)) {
            return new ServiceState(Phase.AUTO_RESTART, trimmed, trimmed, 0L);
        }
        if ("stopped".equals(normalized)
                || "nonexistent".equals(normalized)
                || "inactive".equals(normalized)
                || "inactive (stopped)".equals(normalized)) {
            return new ServiceState(Phase.INACTIVE, trimmed, trimmed, 0L);
        }
        return new ServiceState(Phase.UNKNOWN, trimmed, trimmed, 0L);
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
                arguments, lib, Map.of(), Set.of(), timeout, MAX_OUTPUT_BYTES, null, null);
        return commands.run(spec);
    }

    private static Phase classifySystemdPhase(String activeState, String subState) {
        if (subState.startsWith("auto-restart")) {
            return Phase.AUTO_RESTART;
        }
        if ("active".equals(activeState)) {
            return Phase.ACTIVE;
        }
        if ("activating".equals(activeState)) {
            return Phase.ACTIVATING;
        }
        if ("failed".equals(activeState)) {
            return Phase.FAILED;
        }
        if ("inactive".equals(activeState)) {
            return Phase.INACTIVE;
        }
        return Phase.UNKNOWN;
    }

    private static long parseNonNegativeLong(String raw) {
        try {
            return Math.max(0L, Long.parseLong(raw));
        } catch (NumberFormatException malformed) {
            return 0L;
        }
    }

    private static void requireServiceName(String name) {
        if (name == null || !SERVICE_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid service name");
        }
    }
}
