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
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;

/**
 * Generates and atomically writes user autostart definition files ({@code systemd --user} service unit and
 * {@code launchd} property list) and builds {@link AutostartEntry} instances compatible with {@link HookAutostart}.
 */
public final class HookAutostartFiles {

    /** Scheduler entry name matching {@link HookAutostart#SAFE_NAME} for {@code systemd} and {@code schtasks}. */
    public static final String AUTOSTART_NAME = "veridger-hook-resident";

    /** LaunchAgent label matching {@link HookAutostart#SAFE_NAME}. */
    public static final String AUTOSTART_LABEL = "org.veridger.hook-resident";

    /** Human-readable description shared across scheduler entries. */
    public static final String DESCRIPTION = "Veridger client hook: resident program";

    private static final String SYSTEMD_HEADER =
            "# Written by ledger-client-hook install-hook: starts the resident program of the Veridger client hook "
                    + "at login. Do not edit: the next run replaces this file.";

    private HookAutostartFiles() {
    }

    /** Returns the scheduler entry name used for the given scheduler kind. */
    public static String entryName(SchedulerKind kind) {
        Objects.requireNonNull(kind, "kind");
        return kind == SchedulerKind.LAUNCHD ? AUTOSTART_LABEL : AUTOSTART_NAME;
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

    /**
     * Quotes one word for a {@code systemd.service(5)} command line inside double quotes, escaping {@code \},
     * {@code "}, {@code %}, and {@code $}.
     */
    public static String systemdWord(String value) {
        PinnedDirs.rejectControlBreaks(value, "systemd argument");
        String escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("%", "%%")
                .replace("$", "$$");
        return "\"" + escaped + "\"";
    }

    /** Escapes text content for an XML element value. */
    public static String xmlText(String value) {
        PinnedDirs.rejectControlBreaks(value, "xml text");
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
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
            words.append(systemdWord(base.get(i)));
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
        out.append("  <key>Label</key><string>").append(xmlText(label)).append("</string>\n");
        out.append("  <key>ProgramArguments</key>\n");
        out.append("  <array>\n");
        for (String word : command) {
            out.append("    <string>").append(xmlText(word)).append("</string>\n");
        }
        out.append("  </array>\n");
        out.append("  <key>RunAtLoad</key><true/>\n");
        out.append("  <key>AbandonProcessGroup</key><true/>\n");
        out.append("</dict>\n");
        out.append("</plist>\n");
        return out.toString();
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
