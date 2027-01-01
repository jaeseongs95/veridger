// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.servertool.deploy.HostCommands.CommandResult;

/**
 * Keeps services of Windows from starting while their files change. A stopped service can have a restart of its failure
 * actions due, which no stop takes back; Windows does not start a disabled service. {@link #release} gives each service the
 * start type that it had. That type is also written beside the programs, where only an administrator writes, before the service
 * is disabled: a run that is ended before it releases leaves it for the next one, and a run that registered the services anew
 * takes it away by {@link #end}.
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

    /** The record of the start types of held services, in the folder of the programs. */
    static final String RECORD = ".service-start";
    private static final Set<String> RESTORABLE = Set.of("auto", "delayed-auto", "demand");

    private final Map<String, String> former = new LinkedHashMap<>();
    private final Set<String> keptOff = new LinkedHashSet<>();
    private @Nullable Path recordFile;

    /**
     * Disables {@code service}, if it is installed, and remembers how it started, also in the folder {@code lib} of the
     * programs.
     */
    public void hold(ServiceControl sc, String service, Path lib) throws IOException, InterruptedException {
        Optional<String> type = startType(sc, service);
        if (type.isEmpty()) {
            return;
        }
        Path record = lib.resolve(RECORD);
        recordFile = record;
        if (!former.containsKey(service)) {
            String before = type.orElseThrow();
            if (Objects.equals(before, DISABLED)) {
                // a run that was ended before it could release leaves this; an installed service starts with the host
                String recorded = recorded(record).get(service);
                if (recorded == null) {
                    // no run of ours disabled it: the operator did, and it stays so
                    LOG.warn("the service {} is disabled; it stays disabled and is not started", service);
                    keptOff.add(service);
                }
                before = recorded == null ? DISABLED : recorded;
            }
            former.put(service, before);
            write(record, former);
        }
        configure(sc, service, DISABLED);
    }

    /** Whether {@code service} was disabled before it was held, so that it is neither started nor waited for. */
    public boolean keptOff(String service) {
        return keptOff.contains(service);
    }

    /** Disables a service that was kept off again, after a new registration gave it a start type. */
    public void keepOff(ServiceControl sc, String service) throws IOException, InterruptedException {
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
        if (recordFile != null) {
            discard(recordFile);
        }
    }

    /**
     * Ends the hold of services that have their start type from a new registration. Without the record in {@code lib}, a
     * service that the operator disables from now on is not taken for one that a run left disabled. The record of an earlier
     * run goes too, also when this run held no service.
     */
    public void end(Path lib) throws IOException {
        former.clear();
        discard(lib.resolve(RECORD));
    }

    private static void discard(Path record) throws IOException {
        Path folder = record.toAbsolutePath().getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            return;
        }
        try (PinnedDirectory pinned = PinnedDirectory.open(folder.toRealPath())) {
            pinned.deleteIfExists(RECORD);
        }
    }

    private static Map<String, String> recorded(Path record) throws IOException {
        Map<String, String> types = new LinkedHashMap<>();
        if (Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)) {
            for (String line : Files.readAllLines(record)) {
                int equals = line.indexOf('=');
                if (equals > 0 && RESTORABLE.contains(line.substring(equals + 1))) {
                    types.put(line.substring(0, equals), line.substring(equals + 1));
                }
            }
        }
        return types;
    }

    private static void write(Path record, Map<String, String> types) throws IOException {
        Path folder = record.toAbsolutePath().getParent();
        // without the folder there is no installation whose run another one could continue
        if (folder == null || !Files.isDirectory(folder)) {
            return;
        }
        Map<String, String> all = recorded(record);
        all.putAll(types);
        byte[] content = all.entrySet().stream().map(type -> type.getKey() + "=" + type.getValue() + "\n")
                .collect(Collectors.joining()).getBytes(StandardCharsets.UTF_8);
        try (PinnedDirectory pinned = PinnedDirectory.open(folder.toRealPath())) {
            pinned.writeAtomic(RECORD, NewFile.of(NewFileMode.WORLD_READABLE).over(NewFile.Existing.ANY_FILE),
                    out -> out.write(content));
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
