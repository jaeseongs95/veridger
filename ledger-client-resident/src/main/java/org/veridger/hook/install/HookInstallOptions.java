// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.ProductVersion;
import org.veridger.files.PathGuards;
import org.veridger.hook.Client;

/**
 * Parsed CLI options for {@code install-hook}, accepting the option forms of both the POSIX and Windows installers
 * without relying on shell parsing or operating-system name checks.
 */
public record HookInstallOptions(
        String version,
        boolean versionGiven,
        @Nullable String releaseTag,
        String repo,
        @Nullable Path jarsDir,
        Set<Client> hosts,
        @Nullable Path javaExecutable,
        @Nullable Path dataDir,
        @Nullable Path homeDir,
        @Nullable Path configDir,
        @Nullable Path cliBin,
        boolean autostart,
        boolean installCli,
        boolean smoke,
        boolean help) {

    /** The release of this program. */
    public static final String DEFAULT_VERSION = "v" + ProductVersion.current().text();
    public static final String DEFAULT_REPO = "jaeseongs95/veridger";
    public static final String LOCAL_INSTALL_TAG = "local";
    public static final String USAGE =
            "Usage: install-hook --jars=<dir> [--version=latest|vX.Y.Z] [--release-tag=vX.Y.Z] "
                    + "[--hosts=codex,claude,antigravity] [--java=<path>] [--repo=<owner/name>] "
                    + "[--data-dir=<dir>] [--home-dir=<dir>] [--config-dir=<dir>] [--cli-bin=<dir>] "
                    + "[--no-autostart] [--no-cli] [--no-smoke]";

    // The scripts in deploy/ and the release module accept the same tags and repositories (one set of test values holds them to
    // it); this program does not carry the release module.
    private static final String VERSION_NUMBERS =
            "(?:0|[1-9][0-9]{0,8})\\.(?:0|[1-9][0-9]{0,8})\\.(?:0|[1-9][0-9]{0,8})";
    private static final Pattern VERSION_TAG = Pattern.compile("v" + VERSION_NUMBERS);
    private static final Pattern INSTALL_TAG = Pattern.compile("local|" + VERSION_NUMBERS);
    private static final String REPO_SEGMENT = "(?!\\.(?:/|$))[A-Za-z0-9_.-]{1,100}";
    private static final Pattern REPO_PATTERN = Pattern.compile("(?!.*\\.\\.)" + REPO_SEGMENT + "/" + REPO_SEGMENT);
    private static final Set<Client> DEFAULT_HOSTS = Set.of(Client.CODEX, Client.CLAUDE, Client.ANTIGRAVITY);
    /** The names of the hosts in {@code --hosts}; {@code gemini} is another name of Antigravity. */
    private static final Map<String, Client> HOSTS_BY_NAME = Map.of("codex", Client.CODEX, "claude", Client.CLAUDE,
            "antigravity", Client.ANTIGRAVITY, "gemini", Client.ANTIGRAVITY);

    public HookInstallOptions {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(hosts, "hosts");
        hosts = Collections.unmodifiableSet(new LinkedHashSet<>(hosts));
        if (!help) {
            validateVersion(version);
            if (releaseTag != null && !VERSION_TAG.matcher(releaseTag).matches()) {
                throw new HookInstallException("invalid --release-tag value (expected vX.Y.Z)", null);
            }
            if (!REPO_PATTERN.matcher(repo).matches()) {
                throw new HookInstallException("invalid --repo value", null);
            }
            if (hosts.isEmpty()) {
                throw new HookInstallException("at least one host must be selected", null);
            }
            String computed = resolveInstallTag(version, versionGiven, releaseTag);
            if (!INSTALL_TAG.matcher(computed).matches()) {
                throw new HookInstallException("invalid install tag: " + computed, null);
            }
        }
    }

    /** Returns the version directory name under {@code veridger-hook/} and {@code veridger-cli/}. */
    public String installTag() {
        return resolveInstallTag(version, versionGiven, releaseTag);
    }

    /** Parses command-line arguments following {@code install-hook}. */
    public static HookInstallOptions parse(List<String> args) {
        Objects.requireNonNull(args, "args");
        String version = DEFAULT_VERSION;
        boolean versionGiven = false;
        String releaseTag = null;
        String repo = DEFAULT_REPO;
        Path jarsDir = null;
        String hostsCsv = "codex,claude,antigravity";
        Path javaExecutable = null;
        Path dataDir = null;
        Path homeDir = null;
        Path configDir = null;
        Path cliBin = null;
        boolean autostart = true;
        boolean installCli = true;
        boolean smoke = true;

        // a request for help is answered whatever else the command line holds, so no other argument is checked
        if (args.stream().map(raw -> raw.toLowerCase(Locale.ROOT)).anyMatch(lower -> "-h".equals(lower) || "--help".equals(lower))) {
            return new HookInstallOptions(
                    DEFAULT_VERSION, false, null, DEFAULT_REPO, null, DEFAULT_HOSTS,
                    null, null, null, null, null, true, true, true, true);
        }
        int index = 0;
        while (index < args.size()) {
            String raw = args.get(index);
            String lower = raw.toLowerCase(Locale.ROOT);
            if ("--no-autostart".equals(lower)) {
                autostart = false;
                index++;
            } else if ("--no-cli".equals(lower)) {
                installCli = false;
                index++;
            } else if ("--no-smoke".equals(lower)) {
                smoke = false;
                index++;
            } else if ("--version".equals(lower)) {
                version = requireNextValue(args, index, "--version");
                versionGiven = true;
                index += 2;
            } else if (lower.startsWith("--version=")) {
                version = requireInlineValue(raw, "--version=");
                versionGiven = true;
                index++;
            } else if ("--release-tag".equals(lower)) {
                releaseTag = requireNextValue(args, index, "--release-tag");
                index += 2;
            } else if (lower.startsWith("--release-tag=")) {
                releaseTag = requireInlineValue(raw, "--release-tag=");
                index++;
            } else if ("--repo".equals(lower)) {
                repo = requireNextValue(args, index, "--repo");
                index += 2;
            } else if (lower.startsWith("--repo=")) {
                repo = requireInlineValue(raw, "--repo=");
                index++;
            } else if ("--jars".equals(lower)) {
                jarsDir = parseSafePath(requireNextValue(args, index, "--jars"), "--jars");
                index += 2;
            } else if (lower.startsWith("--jars=")) {
                jarsDir = parseSafePath(requireInlineValue(raw, "--jars="), "--jars");
                index++;
            } else if ("--java".equals(lower)) {
                javaExecutable = parseSafePath(requireNextValue(args, index, "--java"), "--java");
                index += 2;
            } else if (lower.startsWith("--java=")) {
                javaExecutable = parseSafePath(requireInlineValue(raw, "--java="), "--java");
                index++;
            } else if ("--data-dir".equals(lower)) {
                dataDir = parseSafePath(requireNextValue(args, index, "--data-dir"), "--data-dir");
                index += 2;
            } else if (lower.startsWith("--data-dir=")) {
                dataDir = parseSafePath(requireInlineValue(raw, "--data-dir="), "--data-dir");
                index++;
            } else if ("--home-dir".equals(lower)) {
                homeDir = parseSafePath(requireNextValue(args, index, "--home-dir"), "--home-dir");
                index += 2;
            } else if (lower.startsWith("--home-dir=")) {
                homeDir = parseSafePath(requireInlineValue(raw, "--home-dir="), "--home-dir");
                index++;
            } else if ("--config-dir".equals(lower)) {
                configDir = parseSafePath(requireNextValue(args, index, "--config-dir"), "--config-dir");
                index += 2;
            } else if (lower.startsWith("--config-dir=")) {
                configDir = parseSafePath(requireInlineValue(raw, "--config-dir="), "--config-dir");
                index++;
            } else if ("--cli-bin".equals(lower)) {
                cliBin = parseSafePath(requireNextValue(args, index, "--cli-bin"), "--cli-bin");
                index += 2;
            } else if (lower.startsWith("--cli-bin=")) {
                cliBin = parseSafePath(requireInlineValue(raw, "--cli-bin="), "--cli-bin");
                index++;
            } else if (lower.startsWith("--hosts=")) {
                hostsCsv = requireInlineValue(raw, "--hosts=");
                index++;
            } else if ("--hosts".equals(lower)) {
                int cursor = index + 1;
                StringBuilder collected = new StringBuilder();
                while (cursor < args.size() && !args.get(cursor).startsWith("--")) {
                    if (!collected.isEmpty()) {
                        collected.append(',');
                    }
                    collected.append(args.get(cursor));
                    cursor++;
                }
                if (collected.isEmpty()) {
                    throw new HookInstallException("missing value for option: --hosts", null);
                }
                hostsCsv = collected.toString();
                index = cursor;
            } else {
                throw new HookInstallException("unknown option: " + raw, null);
            }
        }

        Set<Client> hosts = parseHosts(hostsCsv);
        return new HookInstallOptions(
                version, versionGiven, releaseTag, repo, jarsDir, hosts,
                javaExecutable, dataDir, homeDir, configDir, cliBin, autostart, installCli, smoke, false);
    }

    /** Parses and validates the comma-separated host list, mapping {@code gemini} to {@link Client#ANTIGRAVITY}. */
    static Set<Client> parseHosts(String hostsCsv) {
        Objects.requireNonNull(hostsCsv, "hosts");
        Set<Client> selected = new LinkedHashSet<>();
        for (String token : hostsCsv.split(",")) {
            String normalized = token.strip().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty()) {
                Client host = HOSTS_BY_NAME.get(normalized);
                if (host == null) {
                    throw new HookInstallException(
                            "unknown host: " + normalized + " (expected codex, claude, antigravity or gemini)", null);
                }
                selected.add(host);
            }
        }
        if (selected.isEmpty()) {
            throw new HookInstallException("at least one host must be selected", null);
        }
        return Collections.unmodifiableSet(selected);
    }

    private static String resolveInstallTag(String version, boolean versionGiven, @Nullable String releaseTag) {
        if (releaseTag != null) {
            return stripVersionPrefix(releaseTag);
        }
        if (!versionGiven || "latest".equals(version)) {
            return LOCAL_INSTALL_TAG;
        }
        return stripVersionPrefix(version);
    }

    private static String stripVersionPrefix(String tag) {
        return tag.startsWith("v") ? tag.substring(1) : tag;
    }

    private static void validateVersion(String version) {
        if (!"latest".equals(version) && !VERSION_TAG.matcher(version).matches()) {
            throw new HookInstallException("invalid --version tag (expected latest or vX.Y.Z)", null);
        }
    }

    private static String requireNextValue(List<String> args, int index, String option) {
        if (index + 1 >= args.size() || args.get(index + 1).isEmpty() || args.get(index + 1).startsWith("--")) {
            throw new HookInstallException("missing value for option: " + option, null);
        }
        return args.get(index + 1);
    }

    private static String requireInlineValue(String raw, String prefix) {
        String value = raw.substring(prefix.length());
        if (value.isEmpty()) {
            throw new HookInstallException("missing value for option: " + raw, null);
        }
        return value;
    }

    private static Path parseSafePath(String raw, String option) {
        try {
            return PathGuards.userPath(raw);
        } catch (InvalidPathException rejected) {
            throw new HookInstallException("invalid path for " + option + ": " + rejected.getMessage(), rejected);
        }
    }
}
