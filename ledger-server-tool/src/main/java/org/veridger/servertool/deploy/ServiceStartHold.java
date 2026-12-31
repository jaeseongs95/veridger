// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.veridger.servertool.deploy.HostCommands.CommandResult;

/**
 * Keeps services of Windows from starting while their files change. A stopped service can have a restart of its failure
 * actions due, which no stop takes back; Windows does not start a disabled service. {@link #release} gives each service the
 * start type that it had.
 */
@Slf4j
public final class ServiceStartHold {

    /** Runs {@code sc.exe} with {@code arguments}. */
    @FunctionalInterface
    public interface ServiceControl {
        CommandResult run(List<String> arguments) throws IOException, InterruptedException;
    }

    /** The exit code of {@code sc.exe} for a service that is not installed (ERROR_SERVICE_DOES_NOT_EXIST). */
    private static final int NO_SUCH_SERVICE = 1060;
    private static final String DISABLED = "disabled";
    /** The start type in {@code sc.exe qc}; the label before it is in the language of the system, its name is not. */
    private static final Pattern START_TYPE = Pattern.compile(
            "(?m):\\s*[234]\\s+(AUTO_START|DEMAND_START|DISABLED)([ \\t]+\\(DELAYED\\))?\\s*$");

    private final Map<String, String> former = new LinkedHashMap<>();

    /** Disables {@code service}, if it is installed, and remembers how it started. */
    public void hold(ServiceControl sc, String service) throws IOException, InterruptedException {
        Optional<String> type = startType(sc, service);
        if (type.isEmpty()) {
            return;
        }
        if (!former.containsKey(service)) {
            String before = type.orElseThrow();
            if (Objects.equals(before, DISABLED)) {
                // a run that was ended before it could release leaves this; an installed service starts with the host
                LOG.warn("the service {} was disabled; it is set to start automatically", service);
                before = "auto";
            }
            former.put(service, before);
        }
        configure(sc, service, DISABLED);
    }

    /** Gives every held service its start type again; one that is gone by now needs none. */
    public void release(ServiceControl sc) throws IOException {
        IOException failure = null;
        for (Map.Entry<String, String> held : List.copyOf(former.entrySet())) {
            try {
                if (startType(sc, held.getKey()).isPresent()) {
                    configure(sc, held.getKey(), held.getValue());
                }
                former.remove(held.getKey());
            } catch (IOException notReleased) {
                if (failure == null) {
                    failure = notReleased;
                } else {
                    failure.addSuppressed(notReleased);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while the start type of " + held.getKey() + " was put back", interrupted);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** As {@code sc.exe config} names it; empty for a service that is not installed. */
    private static Optional<String> startType(ServiceControl sc, String service) throws IOException, InterruptedException {
        CommandResult result = sc.run(List.of("qc", service));
        if (!result.timedOut() && result.exitCode() == NO_SUCH_SERVICE) {
            return Optional.empty();
        }
        Matcher type = START_TYPE.matcher(result.stdout());
        if (!result.succeeded() || !type.find()) {
            throw new IOException("sc.exe qc " + service + " names no start type of the service");
        }
        return Optional.of(switch (type.group(1)) {
            case "AUTO_START" -> type.group(2) == null ? "auto" : "delayed-auto";
            case "DEMAND_START" -> "demand";
            default -> DISABLED;
        });
    }

    private static void configure(ServiceControl sc, String service, String type) throws IOException, InterruptedException {
        if (!sc.run(List.of("config", service, "start=", type)).succeeded()) {
            throw new IOException("sc.exe config " + service + " start= " + type + " failed");
        }
    }
}
