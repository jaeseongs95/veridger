// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.HostDefaults;
import org.veridger.commandline.SecretOptions;
import org.veridger.commandline.UsageException;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.InstalledServices;
import org.veridger.files.PathGuards;
import org.veridger.files.ServiceRole;
import org.veridger.files.WindowsServiceAccount;
import org.veridger.release.RepositorySlug;
import org.veridger.release.SemVer;
import org.veridger.seed.SeedBundle;
import org.veridger.seed.SeedUnavailableException;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.DeployForms;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.servertool.deploy.DeployOptions;

/**
 * Parses and validates all post-verification options accepted by the command {@code install}.
 *
 * <p>No secret (database password, admin token, or MCP token) is ever accepted on the command line: JDBC URLs are
 * screened through {@link SecretOptions#carriesPassword(String)} and rejected without echoing the value.
 */
public record InstallOptions(
        String name,
        InstallPlatform.Kind platformKind,
        @Nullable String home,
        String javaPath,
        Path jars,
        @Nullable Path winsw,
        Path driverJar,
        String driverClass,
        String ownerAccount,
        String appAccount,
        String jdbcUrl,
        @Nullable String schema,
        int mcpPort,
        int adminPort,
        @Nullable String mcpHost,
        @Nullable String adminHost,
        @Nullable Path pgDump,
        String repo,
        @Nullable String serviceAccount,
        @Nullable Path updater,
        @Nullable String version,
        @Nullable Path root,
        boolean stdin,
        boolean nonInteractive) {

    public static final String OPTION_NAME = DeployOptions.NAME;
    public static final String PLATFORM = DeployOptions.PLATFORM;
    public static final String OPTION_HOME = DeployOptions.HOME;
    public static final String JAVA = DeployOptions.JAVA;
    public static final String OPTION_JARS = "jars";
    public static final String OPTION_WINSW = DeployOptions.WINSW;
    public static final String DRIVER_JAR = "driver-jar";
    public static final String DRIVER_CLASS = "driver-class";
    public static final String OWNER_ACCOUNT = "owner-account";
    public static final String APP_ACCOUNT = DeployOptions.APP_ACCOUNT;
    public static final String JDBC_URL = DeployOptions.JDBC_URL;
    public static final String OPTION_SCHEMA = DeployOptions.SCHEMA;
    public static final String MCP_PORT = DeployOptions.MCP_PORT;
    public static final String ADMIN_PORT = DeployOptions.ADMIN_PORT;
    public static final String MCP_HOST = DeployOptions.MCP_HOST;
    public static final String ADMIN_HOST = DeployOptions.ADMIN_HOST;
    public static final String PG_DUMP = "pg-dump";
    public static final String OPTION_REPO = "repo";
    public static final String SERVICE_ACCOUNT = DeployOptions.SERVICE_ACCOUNT;
    public static final String OPTION_UPDATER = "updater";
    public static final String OPTION_VERSION = "version";
    public static final String OPTION_ROOT = DeployOptions.ROOT;
    public static final String OPTION_STDIN = "stdin";
    public static final String NON_INTERACTIVE = "non-interactive";

    public static final String DEFAULT_DRIVER_CLASS = "org.postgresql.Driver";
    public static final String DEFAULT_OWNER_ACCOUNT = "ledger_owner";
    public static final String DEFAULT_APP_ACCOUNT = "ledger_app";
    public static final String DEFAULT_REPO = "jaeseongs95/veridger";

    /** The value of {@code --version} for the newest release, exactly in this form, as a tag is exactly {@code vX.Y.Z}. */
    static final String LATEST = "latest";

    static final int MIN_PORT = 1024;
    static final int MAX_PORT = 65535;

    private static final Pattern DRIVER_FILE_NAME = Pattern.compile("^[\\p{L}\\p{M}\\p{N}._+-]+\\.jar$");
    private static final Pattern DRIVER_CLASS_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_$.]*$");
    private static final Pattern LINUX_PATH_SEGMENT = Pattern.compile("^[\\p{L}\\p{M}\\p{N}._+()-]+$");
    private static final Pattern WINDOWS_PATH_SEGMENT = Pattern.compile("^[ \\p{L}\\p{M}\\p{N}._+()-]+$");
    private static final Pattern FORBIDDEN_JAVA_CHARS = Pattern.compile("[\"'%&|^!;<>`=*?{}\\[\\]\\r\\n\\x00]");
    private static final Pattern VERSION_TAG = Pattern.compile("^v([0-9]+\\.[0-9]+\\.[0-9]+)$");

    /** Complete set of declared CLI option names for {@code Command.options()}. */
    public static final Set<String> NAMES = Set.of(
            OPTION_NAME, PLATFORM, OPTION_HOME, JAVA, OPTION_JARS, OPTION_WINSW, DRIVER_JAR, DRIVER_CLASS,
            OWNER_ACCOUNT, APP_ACCOUNT, JDBC_URL, OPTION_SCHEMA, MCP_PORT, ADMIN_PORT,
            MCP_HOST, ADMIN_HOST, PG_DUMP, OPTION_REPO, SERVICE_ACCOUNT, OPTION_UPDATER,
            OPTION_VERSION, OPTION_ROOT, OPTION_STDIN, NON_INTERACTIVE);

    /** Supplies default instance name and loopback ports from the packaged seed bundle. */
    public interface DefaultsSource {
        String instanceName();

        int mcpPort();

        int adminPort();
    }

    /** The defaults of the seed that the jar of this program holds. */
    @Component
    public static final class PackagedDefaultsSource implements DefaultsSource {

        private final SeedBundle bundle = SeedBundle.packaged();

        @Override
        public String instanceName() {
            return readDefault("instance-name");
        }

        @Override
        public int mcpPort() {
            return parseDefaultPort("mcp-port");
        }

        @Override
        public int adminPort() {
            return parseDefaultPort("admin-port");
        }

        private String readDefault(String key) {
            try {
                return bundle.installDefault(key);
            } catch (SeedUnavailableException unavailable) {
                throw new FailureException(ErrorCode.SEED_UNAVAILABLE, unavailable, unavailable.getMessage());
            }
        }

        private int parseDefaultPort(String key) {
            String raw = readDefault(key);
            try {
                return Integer.parseInt(raw);
            } catch (NumberFormatException invalid) {
                throw new FailureException(ErrorCode.SEED_UNAVAILABLE, invalid,
                        "install default " + key + " is not a valid port number");
            }
        }
    }

    /** Parses, optionally prompts for missing required inputs, validates all fields, and returns an {@link InstallPlan}. */
    public static InstallPlan parseAndResolve(ApplicationArguments arguments, DefaultsSource defaults,
            InstallPrompts prompts, Path probePath) {
        Objects.requireNonNull(arguments, "arguments");
        Objects.requireNonNull(defaults, "defaults");
        Objects.requireNonNull(prompts, "prompts");
        Objects.requireNonNull(probePath, "probePath");

        boolean stdin = CliOptions.flag(arguments, OPTION_STDIN);
        boolean nonInteractive = CliOptions.flag(arguments, NON_INTERACTIVE);
        boolean canPrompt = !stdin && !nonInteractive && prompts.canPrompt();

        String rawPlatform = CliOptions.valueOrNull(arguments, PLATFORM);
        InstallPlatform.Kind platformKind = resolvePlatform(rawPlatform, probePath);

        String name = valueOrDefault(CliOptions.valueOrNull(arguments, OPTION_NAME), defaults.instanceName());
        DeployForms.requireName(name, OPTION_NAME);

        String home = CliOptions.valueOrNull(arguments, OPTION_HOME);
        if (platformKind == InstallPlatform.Kind.LINUX && home != null) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, OPTION_HOME);
        }
        String normalizedHome = null;
        if (platformKind == InstallPlatform.Kind.WINDOWS) {
            String candidateHome = home != null ? home : HostDefaults.WINDOWS_HOME_ROOT + "/" + name;
            CliPaths.given(candidateHome, ErrorCode.INVALID_OPTION_VALUE);
            normalizedHome = toForwardSlashes(candidateHome);
        }

        String rawJava = CliOptions.valueOrNull(arguments, JAVA);
        String javaPath = resolveJava(rawJava, platformKind);

        String rawJars = CliOptions.valueOrNull(arguments, OPTION_JARS);
        Path jars = requireSafePath(rawJars, OPTION_JARS);

        String rawWinsw = CliOptions.valueOrNull(arguments, OPTION_WINSW);
        if (rawWinsw == null && platformKind == InstallPlatform.Kind.WINDOWS && canPrompt) {
            rawWinsw = prompts.read("Path to winsw.exe", null);
        }
        if (platformKind == InstallPlatform.Kind.LINUX && rawWinsw != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        Path winsw = platformKind == InstallPlatform.Kind.WINDOWS ? requireSafePath(rawWinsw, OPTION_WINSW) : null;

        String jdbcUrl = CliOptions.valueOrNull(arguments, JDBC_URL);
        if (jdbcUrl == null && canPrompt) {
            jdbcUrl = prompts.read("JDBC URL (e.g. jdbc:postgresql://127.0.0.1:5432/veridger)", null);
        }
        jdbcUrl = requireNonNullOption(jdbcUrl);
        if (SecretOptions.carriesPassword(jdbcUrl)) {
            throw new UsageException(ErrorCode.SECRET_ON_COMMAND_LINE, JDBC_URL);
        }

        String rawDriverJar = CliOptions.valueOrNull(arguments, DRIVER_JAR);
        if (rawDriverJar == null && canPrompt) {
            rawDriverJar = prompts.read("Path to JDBC driver JAR", null);
        }
        Path driverJar = requireSafePath(rawDriverJar, DRIVER_JAR);
        requireDriverFileName(driverJar);

        String driverClass = CliOptions.valueOrNull(arguments, DRIVER_CLASS);
        if (driverClass == null && canPrompt) {
            driverClass = prompts.read("JDBC driver class", DEFAULT_DRIVER_CLASS);
        }
        driverClass = requireDriverClass(driverClass);

        String ownerAccount = CliOptions.valueOrNull(arguments, OWNER_ACCOUNT);
        if (ownerAccount == null && canPrompt) {
            ownerAccount = prompts.read("Database DDL owner account", DEFAULT_OWNER_ACCOUNT);
        }
        ownerAccount = requireAccount(ownerAccount, OWNER_ACCOUNT);

        String appAccount = CliOptions.valueOrNull(arguments, APP_ACCOUNT);
        if (appAccount == null && canPrompt) {
            appAccount = prompts.read("Database application account", DEFAULT_APP_ACCOUNT);
        }
        appAccount = requireAccount(appAccount, APP_ACCOUNT);

        String schema = CliOptions.valueOrNull(arguments, OPTION_SCHEMA);
        if (schema != null && !schema.matches(SchemaProperties.NAME_PATTERN)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, OPTION_SCHEMA);
        }

        int mcpPort = resolvePort(CliOptions.valueOrNull(arguments, MCP_PORT), defaults.mcpPort(), MCP_PORT);
        int adminPort = resolvePort(CliOptions.valueOrNull(arguments, ADMIN_PORT), defaults.adminPort(), ADMIN_PORT);
        if (mcpPort == adminPort) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, ADMIN_PORT);
        }

        String mcpHost = optionalHost(CliOptions.valueOrNull(arguments, MCP_HOST), MCP_HOST);
        String adminHost = optionalHost(CliOptions.valueOrNull(arguments, ADMIN_HOST), ADMIN_HOST);
        if (mcpHost != null && Objects.equals(mcpHost, adminHost)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, ADMIN_HOST);
        }

        String rawPgDump = CliOptions.valueOrNull(arguments, PG_DUMP);
        Path pgDump = null;
        if (rawPgDump != null) {
            pgDump = CliPaths.given(rawPgDump, ErrorCode.INVALID_OPTION_VALUE);
            if (isNotPlatformAbsolute(platformKind, toForwardSlashes(rawPgDump))) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            if (!DEFAULT_DRIVER_CLASS.equals(driverClass)) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
            if (ownerAccount.equalsIgnoreCase(appAccount)) {
                throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, OWNER_ACCOUNT);
            }
        }

        String repo = valueOrDefault(CliOptions.valueOrNull(arguments, OPTION_REPO), DEFAULT_REPO);
        if (!RepositorySlug.isValid(repo)) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }

        String serviceAccount = CliOptions.valueOrNull(arguments, SERVICE_ACCOUNT);

        String rawUpdater = CliOptions.valueOrNull(arguments, OPTION_UPDATER);
        Path updater = rawUpdater == null ? null : CliPaths.given(rawUpdater, ErrorCode.INVALID_OPTION_VALUE);

        String version = CliOptions.valueOrNull(arguments, OPTION_VERSION);
        if (version != null && !LATEST.equals(version)) {
            var matcher = VERSION_TAG.matcher(version);
            if (!matcher.matches() || SemVer.parse(matcher.group(1)).isEmpty()) {
                throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
            }
        }

        String rawRoot = CliOptions.valueOrNull(arguments, OPTION_ROOT);
        Path root = rawRoot == null ? null : CliPaths.given(rawRoot, ErrorCode.INVALID_OPTION_VALUE);

        InstallOptions options = new InstallOptions(
                name, platformKind, normalizedHome, javaPath, jars, winsw, driverJar, driverClass,
                ownerAccount, appAccount, jdbcUrl, schema, mcpPort, adminPort, mcpHost, adminHost,
                pgDump, repo, serviceAccount, updater, version, root, stdin, nonInteractive);
        return buildPlan(options);
    }

    /** Builds a concrete {@link InstallPlan} from validated {@link InstallOptions}. */
    public static InstallPlan buildPlan(InstallOptions options) {
        Objects.requireNonNull(options, "options");
        DeployLayout platformLayout = options.platformKind() == InstallPlatform.Kind.WINDOWS
                ? DeployLayout.windows(options.name(), options.windowsHome(options.name()))
                : DeployLayout.linux(options.name());
        Path root = options.root();
        DeployLayout layout = platformLayout.withServiceAccount(resolveServiceAccount(options, platformLayout));
        Path lib = InstallFiles.hostPath(options.platformKind(), root, layout.lib());
        Path etc = InstallFiles.hostPath(options.platformKind(), root, layout.etc());
        Path data = InstallFiles.hostPath(options.platformKind(), root, layout.data());
        Path logs = layout.logs() == null ? null : InstallFiles.hostPath(options.platformKind(), root, layout.logs());
        Path unitDir = options.platformKind() == InstallPlatform.Kind.LINUX
                ? InstallFiles.hostPath(options.platformKind(), root, DeployLayout.UNIT_DIRECTORY)
                : null;
        Path updaterSource = options.updater();
        if (updaterSource == null) {
            Path candidate = options.jars().resolve(options.platformKind().updaterFileName());
            try {
                if (PathGuards.readPlainIfPresent(candidate).isPresent()) {
                    updaterSource = candidate;
                }
            } catch (IOException refused) {
                throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, refused,
                        "the host updater script beside the JARs is a link or cannot be looked at: " + candidate);
            }
        }
        String driverFileName = requireDriverFileName(options.driverJar());
        return new InstallPlan(options, options.platformKind(), layout, lib, etc, data, logs, unitDir, root,
                options.javaPath(), options.jars(), options.driverJar(), driverFileName, options.winsw(),
                options.pgDump(), updaterSource, options.mcpPort(), options.adminPort(),
                options.repo());
    }

    /**
     * The account that was asked for; on Windows without one, the account of the installation that is there, else that of a new
     * installation. A change to virtual accounts that stopped before the settings said so is finished: the program folder
     * already names the virtual account of the MCP server, and keeping the former account would leave files that it cannot read.
     */
    private static @Nullable String resolveServiceAccount(InstallOptions options, DeployLayout layout) {
        if (options.serviceAccount() != null || options.platformKind() != InstallPlatform.Kind.WINDOWS) {
            return options.serviceAccount();
        }
        Path etc = InstallFiles.hostPath(options.platformKind(), options.root(), layout.etc());
        try {
            Optional<String> installed = DeployLayout.installedWindowsAccount(etc);
            Path lib = InstallFiles.hostPath(options.platformKind(), options.root(), layout.lib());
            if (installed.isPresent() && !namesVirtualAccount(lib, layout.name())) {
                return installed.orElseThrow();
            }
            return DeployLayout.NEW_INSTALLATION_WINDOWS_ACCOUNT;
        } catch (IOException unreadable) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, unreadable,
                    "the settings of the installation cannot be read: " + etc);
        }
    }

    private static boolean namesVirtualAccount(Path folder, String instanceName) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || FileKind.of(folder) != FileKind.ACL) {
            return false;
        }
        String account = new InstalledServices(WindowsServiceAccount.VIRTUAL_SERVICE, instanceName).logonName(ServiceRole.MCP);
        return AclAccess.read(folder).stream().anyMatch(entry -> entry.principal().getName().equalsIgnoreCase(account));
    }

    String windowsHome(String instanceName) {
        return home != null ? home : HostDefaults.WINDOWS_HOME_ROOT + "/" + instanceName;
    }

    static void requireValidPort(int port, String option) {
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option);
        }
    }

    static String requireDriverFileName(Path driverJar) {
        Path fileNamePath = driverJar.getFileName();
        if (fileNamePath == null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        String fileName = fileNamePath.toString();
        if (!DRIVER_FILE_NAME.matcher(fileName).matches()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return fileName;
    }

    private static InstallPlatform.Kind resolvePlatform(@Nullable String rawPlatform, Path probePath) {
        if (rawPlatform != null) {
            try {
                return InstallPlatform.Kind.parse(rawPlatform);
            } catch (IllegalArgumentException invalid) {
                throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, invalid, PLATFORM);
            }
        }
        try {
            return InstallPlatform.Kind.detectFrom(probePath);
        } catch (IOException unreadable) {
            throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED, unreadable,
                    "cannot determine host platform from file system capabilities");
        }
    }

    private static String resolveJava(@Nullable String rawJava, InstallPlatform.Kind platformKind) {
        String candidate = rawJava;
        if (candidate == null) {
            candidate = ProcessHandle.current().info().command()
                    .filter(cmd -> !cmd.isBlank())
                    .orElseThrow(() -> new UsageException(ErrorCode.MISSING_ARGUMENT));
        }
        if (FORBIDDEN_JAVA_CHARS.matcher(candidate).find()) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, JAVA);
        }
        CliPaths.given(candidate, ErrorCode.INVALID_OPTION_VALUE);
        String normalized = toForwardSlashes(candidate);
        if (isNotPlatformAbsolute(platformKind, normalized)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, JAVA);
        }
        return normalized;
    }

    /** Whether the path, written with {@code /}, is no absolute path of the platform made of the segments it allows. */
    private static boolean isNotPlatformAbsolute(InstallPlatform.Kind platformKind, String normalizedPath) {
        if (platformKind == InstallPlatform.Kind.WINDOWS) {
            return normalizedPath.length() <= 3
                    || !isAsciiLetter(normalizedPath.charAt(0))
                    || normalizedPath.charAt(1) != ':'
                    || normalizedPath.charAt(2) != '/'
                    || hasInvalidPathSegment(normalizedPath.substring(3), WINDOWS_PATH_SEGMENT);
        }
        return normalizedPath.length() <= 1
                || normalizedPath.charAt(0) != '/'
                || hasInvalidPathSegment(normalizedPath.substring(1), LINUX_PATH_SEGMENT);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean hasInvalidPathSegment(String rest, Pattern segmentPattern) {
        for (String segment : rest.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || !segmentPattern.matcher(segment).matches()) {
                return true;
            }
        }
        return false;
    }

    private static Path requireSafePath(@Nullable String raw, String option) {
        if (raw == null || raw.isBlank()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        try {
            return CliPaths.given(raw, ErrorCode.INVALID_OPTION_VALUE);
        } catch (InvalidPathException invalid) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, invalid, option);
        }
    }

    private static String requireNonNullOption(@Nullable String value) {
        if (value == null || value.isBlank()) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        return value;
    }

    private static String requireDriverClass(@Nullable String raw) {
        String value = requireNonNullOption(raw);
        if (!DRIVER_CLASS_NAME.matcher(value).matches()) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return value;
    }

    private static String requireAccount(@Nullable String raw, String option) {
        String value = requireNonNullOption(raw);
        if (!GrantApplier.isAccountName(value)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option);
        }
        return value;
    }

    private static int resolvePort(@Nullable String raw, int defaultPort, String option) {
        int port = raw == null ? defaultPort : DeployForms.requirePort(raw, option);
        requireValidPort(port, option);
        return port;
    }

    private static @Nullable String optionalHost(@Nullable String raw, String option) {
        if (raw == null) {
            return null;
        }
        if (!DeployForms.isHostName(raw)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option);
        }
        return raw;
    }

    private static String valueOrDefault(@Nullable String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }

    private static String toForwardSlashes(String path) {
        return path.replace('\\', '/');
    }
}
