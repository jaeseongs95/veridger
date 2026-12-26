// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.ServiceFileText;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;
import org.veridger.hookclient.WindowsCommandLine;

/**
 * Generates and atomically writes user autostart definition files ({@code systemd --user} service unit and
 * {@code launchd} property list) and builds {@link AutostartEntry} instances compatible with {@link HookAutostart}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookAutostartFiles {

    /** Scheduler entry name matching {@link HookAutostart#SAFE_NAME} for {@code systemd}. */
    public static final String AUTOSTART_NAME = "veridger-hook-resident";

    /** Name of the Scheduled Task of Windows. Earlier releases use it too, so a registration replaces the task of an older jar. */
    public static final String WINDOWS_TASK_NAME = "Veridger Hook Resident";

    /** LaunchAgent label matching {@link HookAutostart#SAFE_NAME}. */
    public static final String AUTOSTART_LABEL = "org.veridger.hook-resident";

    /** Human-readable description shared across scheduler entries. */
    public static final String DESCRIPTION = "Veridger client hook: resident program";

    private static final String SYSTEMD_HEADER =
            "# Written by ledger-client-hook install-hook: starts the resident program of the Veridger client hook "
                    + "at login. Do not edit: the next run replaces this file.";

    private static final String WINDOWS_TASK_TEMPLATE = "resident-task.template";
    private static final Pattern TEMPLATE_VALUE = Pattern.compile("\\{([a-zA-Z]+)}");

    /** Returns the scheduler entry name used for the given scheduler kind. */
    public static String entryName(SchedulerKind kind) {
        Objects.requireNonNull(kind, "kind");
        return switch (kind) {
            case SCHTASKS -> WINDOWS_TASK_NAME;
            case LAUNCHD -> AUTOSTART_LABEL;
            case SYSTEMD_USER, NONE -> AUTOSTART_NAME;
        };
    }

    /** Returns the conventional {@code systemd --user} unit path under {@code configDir}. */
    public static Path systemdUnitPath(Path configDir) {
        Objects.requireNonNull(configDir, "configDir");
        return configDir.resolve("systemd").resolve("user").resolve(AUTOSTART_NAME + ".service");
    }

    /** Returns the conventional {@code launchd} user agent plist path under {@code homeDir}. */
    public static Path launchdPlistPath(Path homeDir, String label) {
        Objects.requireNonNull(homeDir, "homeDir");
        HookAutostart.validateName(label);
        return homeDir.resolve("Library").resolve("LaunchAgents").resolve(label + ".plist");
    }

    /** Renders the {@code systemd --user} unit file starting and stopping the resident hook program. */
    public static String renderSystemdUnit(String javaExecutable, List<String> jvmFlags, String jarPath) {
        Objects.requireNonNull(javaExecutable, "javaExecutable");
        Objects.requireNonNull(jvmFlags, "jvmFlags");
        Objects.requireNonNull(jarPath, "jarPath");
        List<String> base = baseCommandWords(javaExecutable, jvmFlags, jarPath);
        StringBuilder words = new StringBuilder();
        for (int i = 0; i < base.size(); i++) {
            if (i > 0) {
                words.append(' ');
            }
            words.append(ServiceFileText.systemdWord(base.get(i)));
        }
        return SYSTEMD_HEADER + "\n"
                + "[Unit]\n"
                + "Description=" + DESCRIPTION + "\n"
                + "[Service]\n"
                + "Type=oneshot\n"
                + "RemainAfterExit=yes\n"
                + "TimeoutStartSec=120\n"
                + "KillMode=process\n"
                + "ExecStart=" + words + " start\n"
                + "ExecStop=" + words + " stop\n"
                + "[Install]\n"
                + "WantedBy=default.target\n";
    }

    /** Renders the {@code launchd} plist file starting the resident hook program at login. */
    public static String renderLaunchdPlist(
            String label, String javaExecutable, List<String> jvmFlags, String jarPath) {
        HookAutostart.validateName(label);
        Objects.requireNonNull(javaExecutable, "javaExecutable");
        Objects.requireNonNull(jvmFlags, "jvmFlags");
        Objects.requireNonNull(jarPath, "jarPath");
        List<String> command = startCommand(javaExecutable, jvmFlags, jarPath);
        StringBuilder out = new StringBuilder();
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                + "\"https://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        out.append("<plist version=\"1.0\">\n");
        out.append("<dict>\n");
        out.append("  <key>Label</key><string>").append(ServiceFileText.xmlText(label)).append("</string>\n");
        out.append("  <key>ProgramArguments</key>\n");
        out.append("  <array>\n");
        for (String word : command) {
            out.append("    <string>").append(ServiceFileText.xmlText(word)).append("</string>\n");
        }
        out.append("  </array>\n");
        out.append("  <key>RunAtLoad</key><true/>\n");
        out.append("  <key>AbandonProcessGroup</key><true/>\n");
        out.append("</dict>\n");
        out.append("</plist>\n");
        return out.toString();
    }

    /**
     * Renders the Scheduled Task of Windows that runs the command of the entry at each logon of {@code user}: with the least
     * privilege, hidden, without a time limit and as one instance. A trigger without a user would mean the logon of anybody,
     * which only an administrator may register.
     */
    static String renderWindowsTask(AutostartEntry entry, String user) throws IOException {
        List<String> command = entry.command();
        Map<String, String> values = Map.of(
                "description", entry.description(),
                "user", user,
                "command", command.getFirst(),
                "arguments", WindowsCommandLine.of(command.subList(1, command.size())),
                "workingDirectory", entry.workingDirectory().toString());
        String template = new ClassPathResource(WINDOWS_TASK_TEMPLATE, HookAutostartFiles.class)
                .getContentAsString(StandardCharsets.UTF_8);
        // one pass over the template, so a brace in a path is never taken for a value of the template
        return "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n" + TEMPLATE_VALUE.matcher(template).replaceAll(name ->
                Matcher.quoteReplacement(ServiceFileText.xmlText(values.get(name.group(1)))));
    }

    /** Writes the {@code systemd --user} unit file atomically through {@link PinnedDirectory}. */
    public static Path writeSystemdUnit(
            Path configDir, Path javaExecutable, List<String> jvmFlags, Path jarPath) throws IOException {
        Path unitPath = systemdUnitPath(configDir);
        String content = renderSystemdUnit(javaExecutable.toString(), jvmFlags, jarPath.toString());
        writeAtomic(unitPath, content);
        return unitPath;
    }

    /** Writes the {@code launchd} plist file atomically through {@link PinnedDirectory}. */
    public static Path writeLaunchdPlist(
            Path homeDir, String label, Path javaExecutable, List<String> jvmFlags, Path jarPath) throws IOException {
        Path plistPath = launchdPlistPath(homeDir, label);
        String content = renderLaunchdPlist(label, javaExecutable.toString(), jvmFlags, jarPath.toString());
        writeAtomic(plistPath, content);
        return plistPath;
    }

    /** Removes a previously written definition file safely without creating missing parent directories. */
    public static void deleteIfExists(Path definitionFile) throws IOException {
        PinnedDirs.deleteFileIfExists(definitionFile);
    }

    /**
     * Builds an {@link AutostartEntry} for {@link HookAutostart#register(AutostartEntry)}. When registering with
     * {@link SchedulerKind#SCHTASKS}, prefers a plain sibling {@code javaw.exe} beside {@code javaExecutable} when
     * present so logon startup does not open a console window.
     */
    public static AutostartEntry buildEntry(
            SchedulerKind kind,
            Path javaExecutable,
            List<String> jvmFlags,
            Path jarPath,
            Path workingDirectory,
            @Nullable Path definitionFile) throws IOException {
        Objects.requireNonNull(kind, "kind");
        Path launcher = kind == SchedulerKind.SCHTASKS ? resolveWindowlessLauncher(javaExecutable) : javaExecutable;
        List<String> command = startCommand(launcher.toString(), jvmFlags, jarPath.toString());
        return new AutostartEntry(entryName(kind), command, workingDirectory, DESCRIPTION, definitionFile);
    }

    private static Path resolveWindowlessLauncher(Path javaExecutable) throws IOException {
        Path parent = javaExecutable.getParent();
        if (parent == null) {
            return javaExecutable;
        }
        Path candidate = parent.resolve("javaw.exe");
        try {
            BasicFileAttributes attrs =
                    Files.readAttributes(candidate, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!PathGuards.isLinkOrReparse(attrs) && attrs.isRegularFile()) {
                return candidate;
            }
        } catch (NoSuchFileException absent) {
            return javaExecutable;
        }
        return javaExecutable;
    }

    private static List<String> baseCommandWords(String javaExecutable, List<String> jvmFlags, String jarPath) {
        List<String> words = new ArrayList<>();
        words.add(javaExecutable);
        words.addAll(jvmFlags);
        words.add("-jar");
        words.add(jarPath);
        return words;
    }

    private static List<String> startCommand(String javaExecutable, List<String> jvmFlags, String jarPath) {
        List<String> words = baseCommandWords(javaExecutable, jvmFlags, jarPath);
        words.add("start");
        return List.copyOf(words);
    }

    private static void writeAtomic(Path file, String content) throws IOException {
        Path parent = PinnedDirs.requireParent(file);
        String fileName = PinnedDirs.requireFileName(file);
        try (PinnedDirectory dir = PinnedDirs.openOrCreate(parent)) {
            dir.writeAtomic(fileName, content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
