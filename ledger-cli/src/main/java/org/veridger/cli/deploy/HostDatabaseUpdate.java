// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.yaml.snakeyaml.error.YAMLException;
import org.veridger.cli.StreamCliOutput;
import org.veridger.cli.secret.ConsoleSecretInput;
import org.veridger.cli.secret.SecretInput;
import org.veridger.cli.secret.StandardInput;
import org.veridger.cli.secret.StdinSecretInput;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.database.schema.GrantApplier;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.PosixAccess;
import org.veridger.files.PrivateFolder;
import org.veridger.files.PrivateTemp;
import org.veridger.files.WellKnownAccount;

/** Internal commands used by the privileged host installers and updaters. The web service cannot read the migration files. */
public final class HostDatabaseUpdate {
    private static final String POSTGRES_DRIVER = "org.postgresql.Driver";
    private static final String MARKER = ".schema-updates";
    private static final String PRIVATE_DIR = "schema-update";
    private static final String SECRET = "owner-password";
    private static final Pattern DATABASE_NAME = Pattern.compile("/[A-Za-z0-9_.-]+");
    private static final Pattern SSL_MODE = Pattern.compile("sslmode=(disable|allow|prefer|require|verify-ca|verify-full)");
    private static final String INVALID_ENDPOINT = "Schema updates require a single-host PostgreSQL JDBC URL with an explicit database";
    private static final String LOCAL_YAML = "local.yaml";
    private static final String ATTACHMENT_DIR_KEY = "ledger.attachments.directory";
    private static final String ATTACHMENT_KEY_DIR_KEY = "ledger.attachments.key-directory";
    private static final String ATTACHMENT_ACTIVE_KEY = "ledger.attachments.active-key-id";
    private static final int ATTACHMENT_KEY_BYTES = 32;
    private static final int ATTACHMENT_KEY_ID_BYTES = 8;
    private static final long MAX_SETTINGS_BYTES = 1024L * 1024L;
    private static final SecureRandom KEY_RANDOM = new SecureRandom();

    private enum Operation {
        PROVISION("provision"),
        PLAN("plan"),
        BACKUP("backup"),
        MIGRATE("migrate"),
        INIT_ATTACHMENT_KEY("init-attachment-key");

        private final String cliName;

        Operation(String cliName) {
            this.cliName = cliName;
        }

        static Operation read(String[] args) {
            for (Operation operation : values()) {
                if (args.length > 1 && Objects.equals(operation.cliName, args[1])) {
                    return operation;
                }
            }
            throw new IllegalArgumentException("Unknown host-update operation");
        }
    }

    private record Database(String url, String appAccount, String schema) {
        private Database {
            endpoint(url);
            if (!GrantApplier.isAccountName(appAccount) || (!schema.isEmpty() && !schema.matches("[a-z][a-z0-9_]{0,29}"))) {
                throw new IllegalArgumentException("Invalid database application account or schema");
            }
        }
    }

    private record Configuration(Path directory, Database database, Path pgDump, String owner, String driverHash) {
        Path secret() {
            return directory.resolve(SECRET);
        }
    }

    private HostDatabaseUpdate() {
    }

    public static int run(String[] args) {
        return run(args, StandardInput::ofProcess);
    }

    static int run(String[] args, Supplier<InputStream> standardInput) {
        return run(args, standardInput, new SystemHostAccounts(), PosixAccess::give);
    }

    static int run(String[] args, Supplier<InputStream> standardInput, HostAccounts accounts, PosixModeApplier posix) {
        try {
            switch (Operation.read(args)) {
                case PROVISION -> {
                    if (args.length != 9 && !(args.length == 10 && "--stdin".equals(args[9]))) {
                        throw new IllegalArgumentException("Invalid host-update provision arguments");
                    }
                    SecretInput input = args.length == 10 ? new StdinSecretInput(standardInput.get()) : new ConsoleSecretInput();
                    provision(Path.of(args[2]), Path.of(args[3]), Path.of(args[4]), Path.of(args[5]),
                            args[6], args[7], args[8], input);
                }
                case PLAN -> {
                    requireLength(args, 5);
                    Path lib = Path.of(args[2]);
                    boolean change = UpdateMigrationCatalog.requiresMigration(lib, Path.of(args[3]));
                    if (change) {
                        Configuration configuration = load(lib);
                        requireDatabaseMatch(configuration.database(), readDatabase(Path.of(args[4])));
                    }
                    StreamCliOutput.hostUpdatePlan(change ? "MIGRATE" : "JARS_ONLY");
                }
                case BACKUP -> {
                    requireLength(args, 4);
                    backup(load(Path.of(args[2])), Path.of(args[3]));
                }
                case MIGRATE -> {
                    requireLength(args, 5);
                    migrate(load(Path.of(args[2])), Path.of(args[3]), Path.of(args[4]));
                }
                case INIT_ATTACHMENT_KEY -> {
                    requireLength(args, 4);
                    Path etc = Path.of(args[2]);
                    initAttachmentKey(etc, args[3], FileKind.of(etc.getFileSystem()) == FileKind.POSIX, accounts, posix);
                }
            }
            return 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (IOException | IllegalArgumentException | org.veridger.cli.FailureException failure) {
            StreamCliOutput.hostUpdateFailure("host-update: " + failure.getMessage());
            return 1;
        }
    }

    private static void requireLength(String[] args, int count) {
        if (args.length != count) {
            throw new IllegalArgumentException("Invalid host-update arguments");
        }
    }

    private static void provision(Path lib, Path etc, Path driver, Path pgDump, String owner, String expectedUrl,
            String expectedApp, SecretInput input) throws IOException {
        Database database = readDatabase(etc);
        if (!Objects.equals(expectedUrl, database.url()) || !Objects.equals(expectedApp, database.appAccount())) {
            throw new IOException("Installer JDBC URL and application account differ from the effective database settings");
        }
        requirePgDump(pgDump);
        if (!GrantApplier.isAccountName(owner) || owner.equalsIgnoreCase(database.appAccount())) {
            throw new IllegalArgumentException("Use a separate PostgreSQL database owner account for schema updates");
        }
        char[] secret = input.read("PostgreSQL owner password (stored for host schema updates): ");
        if (secret == null || secret.length == 0) {
            throw new IllegalArgumentException("A PostgreSQL owner password is required");
        }
        try {
            for (char ch : secret) {
                if (ch == '\r' || ch == '\n') {
                    throw new IllegalArgumentException("PostgreSQL owner password must not contain line breaks");
                }
            }
            Path directory = protect(lib.resolve(PRIVATE_DIR));
            Files.deleteIfExists(lib.resolve(MARKER));
            Path pinnedDriver = directory.resolve("postgresql.jar");
            replacePrivateFile(pinnedDriver, out -> {
                try (var source = Files.newInputStream(driver)) {
                    source.transferTo(out);
                }
            });
            var properties = new Properties();
            properties.setProperty("url", database.url());
            properties.setProperty("appAccount", database.appAccount());
            properties.setProperty("schema", database.schema());
            properties.setProperty("owner", owner);
            properties.setProperty("pgDump", pgDump.toString());
            properties.setProperty("driverHash", HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(pinnedDriver))));
            replacePrivateFile(directory.resolve("settings.properties"), out -> properties.store(out, null));
            replacePrivateFile(directory.resolve(SECRET), out -> {
                var writer = new java.io.OutputStreamWriter(out, java.nio.charset.StandardCharsets.UTF_8);
                writer.append(CharBuffer.wrap(secret)).append('\n');
                writer.flush();
            });
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    @FunctionalInterface
    private interface FileContent {
        void write(OutputStream output) throws IOException;
    }

    private static void replacePrivateFile(Path target, FileContent content) throws IOException {
        Path temporary = PrivateTemp.file(target.getParent(), "private-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) {
                content.write(output);
            }
            if (FileKind.of(temporary.getFileSystem()) == FileKind.ACL) {
                var accounts = new SystemHostAccounts();
                var fileSystem = temporary.getFileSystem();
                var system = accounts.wellKnown(fileSystem, WellKnownAccount.SYSTEM);
                var admins = accounts.wellKnown(fileSystem, WellKnownAccount.ADMINISTRATORS);
                var process = new SystemProcessUser().current(fileSystem);
                AclAccess.set(temporary, List.of(
                        WindowsAccess.allow(system, WindowsAccess.FULL, false),
                        WindowsAccess.allow(admins, WindowsAccess.FULL, false),
                        WindowsAccess.allow(process, WindowsAccess.FULL, false)));
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Configuration load(Path lib) throws IOException {
        Path normalizedLib = lib.toAbsolutePath().normalize();
        requireNoLinkAncestors(normalizedLib, "installation");
        if (isReparseOrLink(normalizedLib)) {
            throw new IOException("Refused a link at the installation directory");
        }
        Path marker = normalizedLib.resolve(MARKER);
        if (isReparseOrLink(marker)) {
            throw new IOException("Refused a link at the schema migration marker");
        }
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Automatic schema migration is not configured on the host");
        }
        Path directory = normalizedLib.resolve(PRIVATE_DIR);
        requirePlainDirectory(directory, "private update");
        Path settingsFile = directory.resolve("settings.properties");
        if (isReparseOrLink(settingsFile) || !Files.isRegularFile(settingsFile, LinkOption.NOFOLLOW_LINKS)
                || Files.size(settingsFile) > MAX_SETTINGS_BYTES) {
            throw new IOException("Refused unsafe host migration settings file");
        }
        var properties = new Properties();
        try (var file = Files.newInputStream(settingsFile, LinkOption.NOFOLLOW_LINKS)) {
            properties.load(file);
        }
        Database database = new Database(properties.getProperty("url"), properties.getProperty("appAccount"),
                properties.getProperty("schema", ""));
        Path pgDump = Path.of(properties.getProperty("pgDump", ""));
        requirePgDump(pgDump);
        String owner = properties.getProperty("owner");
        Path secretFile = directory.resolve(SECRET);
        if (isReparseOrLink(secretFile)) {
            throw new IOException("Refused a link at the host migration credentials");
        }
        if (!GrantApplier.isAccountName(owner) || owner.equalsIgnoreCase(database.appAccount())
                || !Files.isRegularFile(secretFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Host schema migration credentials are incomplete");
        }
        return new Configuration(directory, database, pgDump, owner, properties.getProperty("driverHash"));
    }

    private static void requirePgDump(Path pgDump) throws IOException {
        if (!pgDump.isAbsolute() || !Files.isRegularFile(pgDump) || !Files.isExecutable(pgDump)) {
            throw new IOException("Supply the absolute path to an executable PostgreSQL pg_dump");
        }
    }

    private static Path protect(Path directory) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        if (isReparseOrLink(normalized)) {
            throw new IOException("Refused a link at the private update directory");
        }
        for (Path cursor = normalized.getParent(); cursor != null; cursor = cursor.getParent()) {
            if (isReparseOrLink(cursor)) {
                throw new IOException("Refused a link at the private update directory");
            }
        }
        Path parent = normalized.getParent();
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)
                && (parent == null
                        || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)
                        || !Objects.equals(normalized.toRealPath(),
                                parent.toRealPath().resolve(normalized.getFileName())))) {
            throw new IOException("Refused a link at the private update directory");
        }
        // POSIX: created rwx------ and refused when group or other reach it; ACLs: SYSTEM, the Administrators and this process
        // account alone (the accounts are looked up only on such a file system)
        if (PrivateFolder.ensure(normalized, fileSystem -> {
            var accounts = new SystemHostAccounts();
            var system = accounts.wellKnown(fileSystem, WellKnownAccount.SYSTEM);
            var admins = accounts.wellKnown(fileSystem, WellKnownAccount.ADMINISTRATORS);
            var process = new SystemProcessUser().current(fileSystem);
            return WindowsAccess.closedWith(system, admins, process, WindowsAccess.FULL);
        }).isPresent()) {
            throw new IOException("Private update directory must have mode 0700");
        }
        return normalized;
    }

    private static boolean isReparseOrLink(Path path) throws IOException {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isSymbolicLink() || attrs.isOther();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    @FunctionalInterface
    interface PosixModeApplier {
        void apply(Path path, String mode, UserPrincipal owner, GroupPrincipal group) throws IOException;
    }

    /**
     * Ensures the initial attachment encryption key exists and {@code ledger.attachments.active-key-id} is recorded in
     * {@code local.yaml} while keeping {@code <etc>} and {@code local.yaml} read-only to the service account on POSIX hosts.
     * The key file is owned by the service account (mode {@code 0600}); {@code local.yaml} stays owned by the installer/root
     * with service-group read access (mode {@code 0640}). Idempotent: does nothing when an active key id is already set or
     * when attachments are not configured.
     */
    static String initAttachmentKey(Path etc, String serviceAccount, boolean isPosix, HostAccounts accounts,
            PosixModeApplier posix) throws IOException {
        return initAttachmentKey(etc, serviceAccount, isPosix, accounts, posix, HostDatabaseUpdate::randomKeyId);
    }

    static String initAttachmentKey(Path etc, String serviceAccount, boolean isPosix, HostAccounts accounts,
            PosixModeApplier posix, Supplier<String> keyIdGenerator) throws IOException {
        if (serviceAccount == null || serviceAccount.isBlank()) {
            throw new IllegalArgumentException("Service account name is required");
        }
        requirePlainDirectory(etc, "settings");
        Properties settings = readSettingsProperties(etc,
                List.of(ATTACHMENT_DIR_KEY, ATTACHMENT_KEY_DIR_KEY, ATTACHMENT_ACTIVE_KEY));
        String activeKeyId = settings.getProperty(ATTACHMENT_ACTIVE_KEY);
        if (activeKeyId != null && !activeKeyId.isBlank()) {
            return activeKeyId.strip();
        }
        String directoryValue = settings.getProperty(ATTACHMENT_DIR_KEY);
        String keyDirValue = settings.getProperty(ATTACHMENT_KEY_DIR_KEY);
        if (directoryValue == null || directoryValue.isBlank() || keyDirValue == null || keyDirValue.isBlank()) {
            return null;
        }
        Path attachmentDir = Path.of(directoryValue).toAbsolutePath().normalize();
        Path keyDir = Path.of(keyDirValue).toAbsolutePath().normalize();
        if (keyDir.startsWith(attachmentDir)) {
            throw new IOException("Attachment key directory must not be inside the attachment directory");
        }
        requirePlainDirectory(keyDir, "attachment key");

        UserPrincipal serviceUser = isPosix ? accounts.user(etc.getFileSystem(), serviceAccount) : null;
        GroupPrincipal serviceGroup = isPosix ? accounts.group(etc.getFileSystem(), serviceAccount) : null;

        String keyId = keyIdGenerator.get();
        Path keyTarget = keyDir.resolve(keyId);
        if (isReparseOrLink(keyTarget) || Files.exists(keyTarget, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Attachment key target already exists");
        }
        writeAttachmentKeyFile(keyDir, keyTarget, isPosix, serviceUser, serviceGroup, posix);
        writeLocalYamlActiveKey(etc, keyId, isPosix, serviceGroup, posix);
        return keyId;
    }

    private static String randomKeyId() {
        byte[] idBytes = new byte[ATTACHMENT_KEY_ID_BYTES];
        KEY_RANDOM.nextBytes(idBytes);
        return "key-" + HexFormat.of().formatHex(idBytes);
    }

    private static void requirePlainDirectory(Path directory, String label) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        if (isReparseOrLink(normalized) || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refused missing or non-directory " + label + " path");
        }
        requireNoLinkAncestors(normalized, label);
    }

    private static void requireNoLinkAncestors(Path normalized, String label) throws IOException {
        for (Path cursor = normalized.getParent(); cursor != null; cursor = cursor.getParent()) {
            if (isReparseOrLink(cursor)) {
                throw new IOException("Refused symbolic link ancestor for " + label + " path");
            }
        }
    }

    private static boolean isRegularSettingsFile(Path file) throws IOException {
        if (isReparseOrLink(file)) {
            throw new IOException("Refused unsafe database settings file");
        }
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_SETTINGS_BYTES) {
            throw new IOException("Refused unsafe database settings file");
        }
        return true;
    }

    private static void writeAttachmentKeyFile(Path keyDir, Path target, boolean isPosix, UserPrincipal serviceUser,
            GroupPrincipal serviceGroup, PosixModeApplier posix) throws IOException {
        byte[] keyBytes = new byte[ATTACHMENT_KEY_BYTES];
        KEY_RANDOM.nextBytes(keyBytes);
        Path temporary = PrivateTemp.file(keyDir, ".key-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(keyBytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (isPosix) {
                posix.apply(temporary, "rw-------", serviceUser, serviceGroup);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeLocalYamlActiveKey(Path etc, String keyId, boolean isPosix, GroupPrincipal serviceGroup,
            PosixModeApplier posix) throws IOException {
        Path localFile = etc.resolve(LOCAL_YAML);
        String content;
        String line = ATTACHMENT_ACTIVE_KEY + ": '" + keyId + "'\n";
        if (isRegularSettingsFile(localFile)) {
            String current = Files.readString(localFile, StandardCharsets.UTF_8);
            String separator = current.isEmpty() || current.endsWith("\n") ? "" : "\n";
            String docPrefix = needsDocumentSeparator(current) ? "---\n" : "";
            content = current + separator + docPrefix
                    + "# Added by setup: the key new uploads of the attachments are written with.\n" + line;
        } else {
            content = "# The settings of the owner: setup and the installer never replace this file.\n"
                    + "# Added by setup: the key new uploads of the attachments are written with.\n" + line;
        }
        Path temporary = PrivateTemp.file(etc, ".local-yaml-", ".tmp");
        try {
            byte[] encoded = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (isPosix) {
                posix.apply(temporary, "rw-r-----", null, serviceGroup);
            }
            Files.move(temporary, localFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Database readDatabase(Path settings) throws IOException {
        var keys = List.of("ledger.jdbc.url", "ledger.jdbc.username", "ledger.schema.name");
        Properties properties = readSettingsProperties(settings, keys);
        return new Database(properties.getProperty(keys.get(0)), properties.getProperty(keys.get(1)),
                properties.getProperty(keys.get(2), ""));
    }

    private static Properties readSettingsProperties(Path settings, List<String> keys) throws IOException {
        var loader = new YamlPropertySourceLoader();
        var properties = new Properties();
        for (String name : List.of("application.yaml", LOCAL_YAML)) {
            Path file = settings.resolve(name);
            if (!isRegularSettingsFile(file)) {
                continue;
            }
            List<PropertySource<?>> documents = loadYamlDocuments(name, file, loader);
            validateSettingsDocuments(name, documents, keys);
            for (var document : documents) {
                for (String key : keys) {
                    Object value = document.getProperty(key);
                    if (value != null) {
                        properties.setProperty(key, value.toString());
                    }
                }
            }
        }
        return properties;
    }

    private static List<PropertySource<?>> loadYamlDocuments(String name, Path file, YamlPropertySourceLoader loader)
            throws IOException {
        try {
            return loader.load(name, new FileSystemResource(file));
        } catch (YAMLException invalid) {
            throw new IOException("Invalid YAML syntax in " + name
                    + "; fix the YAML settings file before running automatic schema updates");
        }
    }

    private static boolean needsDocumentSeparator(String current) {
        if (current.isBlank()) {
            return false;
        }
        for (String rawLine : current.lines().toList()) {
            String trimmed = rawLine.strip();
            if ("...".equals(trimmed) || trimmed.startsWith("... ") || trimmed.startsWith("...\t")
                    || "---".equals(trimmed) || trimmed.startsWith("--- ") || trimmed.startsWith("---\t")) {
                return true;
            }
        }
        return false;
    }

    private static void validateSettingsDocuments(String name, List<PropertySource<?>> documents, List<String> keys)
            throws IOException {
        boolean multiDocument = documents.size() > 1;
        for (PropertySource<?> document : documents) {
            if (hasSpringConfigActivate(document)) {
                throw new IOException("Refused " + (multiDocument ? "multi-document " : "")
                        + "YAML with conditional activation in " + name
                        + "; use one document per YAML settings file for automatic schema updates");
            }
            if (multiDocument && hasSpringProfiles(document)) {
                throw new IOException("Refused multi-document YAML with conditional activation in " + name
                        + "; use one document per YAML settings file for automatic schema updates");
            }
        }
        if (!multiDocument) {
            return;
        }
        var seen = new HashSet<String>();
        for (PropertySource<?> document : documents) {
            for (String key : keys) {
                if (!document.containsProperty(key)) {
                    continue;
                }
                if (ATTACHMENT_ACTIVE_KEY.equals(key)) {
                    Object value = document.getProperty(key);
                    if (value == null || value.toString().isBlank()) {
                        continue;
                    }
                }
                if (!seen.add(key)) {
                    throw new IOException("Refused conflicting duplicate setting '" + key + "' across YAML documents in "
                            + name + "; use one document per YAML settings file for automatic schema updates");
                }
            }
        }
    }

    private static boolean hasSpringConfigActivate(PropertySource<?> document) {
        if (document instanceof EnumerablePropertySource<?> enumerable) {
            for (String propertyName : enumerable.getPropertyNames()) {
                if (isSpringConfigActivateKey(propertyName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasSpringProfiles(PropertySource<?> document) {
        if (document instanceof EnumerablePropertySource<?> enumerable) {
            for (String propertyName : enumerable.getPropertyNames()) {
                if (isSpringProfilesKey(propertyName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSpringConfigActivateKey(String key) {
        return "spring.config.activate".equals(key)
                || key.startsWith("spring.config.activate.")
                || key.startsWith("spring.config.activate[");
    }

    private static boolean isSpringProfilesKey(String key) {
        return "spring.profiles".equals(key)
                || key.startsWith("spring.profiles.")
                || key.startsWith("spring.profiles[");
    }

    private static void requireDatabaseMatch(Database saved, Database current) throws IOException {
        if (!Objects.equals(saved, current)) {
            throw new IOException("Database settings changed; provision host schema updates again");
        }
    }

    private static URI endpoint(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalArgumentException(INVALID_ENDPOINT);
        }
        URI uri;
        try {
            uri = new URI(jdbcUrl.substring("jdbc:".length()));
        } catch (java.net.URISyntaxException malformed) {
            throw new IllegalArgumentException(INVALID_ENDPOINT);
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || !DATABASE_NAME.matcher(uri.getRawPath()).matches() || uri.getPort() == 0 || uri.getPort() > 65535
                || (uri.getRawQuery() != null && !SSL_MODE.matcher(uri.getRawQuery()).matches())) {
            throw new IllegalArgumentException(INVALID_ENDPOINT);
        }
        return uri;
    }

    private static void backup(Configuration config, Path backup) throws IOException, InterruptedException {
        protect(backup);
        URI db = endpoint(config.database().url());
        String host = db.getHost().replace("[", "").replace("]", "");
        String port = db.getPort() == -1 ? "5432" : Integer.toString(db.getPort());
        String name = db.getPath().substring(1);
        Path passFile = PrivateTemp.file(config.directory(), "private-", ".tmp");
        Path dump = backup.resolve("database.dump");
        try {
            Path secretFile = config.secret();
            if (isReparseOrLink(secretFile) || !Files.isRegularFile(secretFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Refused unsafe host migration credentials");
            }
            String secret;
            try (var in = Files.newInputStream(secretFile, LinkOption.NOFOLLOW_LINKS)) {
                secret = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(in.readAllBytes())).toString();
            }
            String password = stripSingleTrailingNewline(secret);
            if (password.isEmpty()) {
                throw new IOException("Host schema migration credentials are incomplete");
            }
            String line = formatPgpassLine(host, port, name, config.owner(), password);
            try (var writer = Files.newBufferedWriter(passFile)) {
                writer.append(line).append('\n');
            }
            var arguments = List.of(config.pgDump().toString(), "--no-password", "--format=custom", "--file=" + dump,
                    "--host=" + host, "--port=" + port, "--username=" + config.owner(), "--dbname=" + name);
            var environment = new HashMap<String, String>();
            environment.put("PGPASSFILE", passFile.toString());
            environment.put("PGCONNECT_TIMEOUT", "10");
            if (db.getRawQuery() != null) {
                environment.put("PGSSLMODE", db.getRawQuery().substring("sslmode=".length()));
            }
            HostUpdateProcess.backup(arguments, environment, backup.resolve("backup.log"));
            if (Files.size(dump) == 0) {
                throw new IOException("PostgreSQL backup is empty");
            }
        } finally {
            Files.deleteIfExists(passFile);
        }
    }

    static String stripSingleTrailingNewline(String raw) {
        if (raw.endsWith("\r\n")) {
            return raw.substring(0, raw.length() - 2);
        }
        if (raw.endsWith("\n")) {
            return raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    static String formatPgpassLine(String host, String port, String database, String owner, String password)
            throws IOException {
        return escapePgpass(host) + ":" + escapePgpass(port) + ":" + escapePgpass(database)
                + ":" + escapePgpass(owner) + ":" + escapePgpass(password);
    }

    static String escapePgpass(String text) throws IOException {
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            throw new IOException("PGPASS field must not contain line breaks");
        }
        return text.replace("\\", "\\\\").replace(":", "\\:");
    }

    private static void migrate(Configuration config, Path candidate, Path backup) throws IOException, InterruptedException {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.isRegularFile(bin.resolve("java")) ? bin.resolve("java") : bin.resolve("java.exe");
        var arguments = new ArrayList<>(List.of(java.toString(), JvmPreset.OPTIONS, "-jar",
                candidate.resolve(DeployLayout.CLI_JAR).toString(), "--spring.config.location=classpath:/application.properties",
                "--ledger.secrets.home=" + config.directory().toString().replace('\\', '/'),
                "--ledger.jdbc.url=" + config.database().url(),
                "--ledger.jdbc.username=" + config.database().appAccount(),
                "--ledger.jdbc.pool-size=2", "--ledger.jdbc.driver.jar=" + config.directory().resolve("postgresql.jar"),
                "--ledger.jdbc.driver.class-name=" + POSTGRES_DRIVER,
                "--ledger.jdbc.driver.sha256=" + Objects.requireNonNull(config.driverHash()), "migrate",
                "--owner-account=" + config.owner(), "--app-account=" + config.database().appAccount(), "--stdin"));
        if (!config.database().schema().isEmpty()) {
            arguments.add("--ledger.schema.name=" + config.database().schema());
        }
        HostUpdateProcess.migrate(arguments, config.directory(), config.secret(), backup.resolve("migration.log"));
    }
}
