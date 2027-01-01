// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.veridger.database.driver.DatabaseVersionFailureAnalyzer;
import org.veridger.database.driver.DriverDataSources;
import org.veridger.database.driver.DriverLoader;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.settings.SettingsFileLoader;
import org.veridger.database.settings.UnreadableSettingsException;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.files.InstalledServices;
import org.veridger.files.ServiceRole;
import org.veridger.files.AclAccess;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateFolder;
import org.veridger.files.PrivateTemp;
import org.veridger.servertool.TemporaryFile;
import org.veridger.servertool.secret.SecretInput;
import org.veridger.servertool.Utf8Text;
import org.veridger.servertool.setup.AttachmentKeySetup;

/**
 * The work of {@code host-update} ({@link HostUpdateCommand}), the steps of the privileged host installers and updaters. The web
 * service cannot read the migration files.
 */
@Component
@RequiredArgsConstructor
public final class HostDatabaseUpdate implements HostUpdateDatabaseOperations {
    private static final String POSTGRES_DRIVER = "org.postgresql.Driver";
    private static final String MARKER = ".schema-updates";
    private static final String PRIVATE_DIR = "schema-update";
    private static final String SECRET = "owner-password";
    private static final String DRIVER_JAR = "postgresql.jar";
    private static final Pattern DATABASE_NAME = Pattern.compile("/[A-Za-z0-9_.-]+");
    private static final Pattern SSL_MODE = Pattern.compile("sslmode=(disable|allow|prefer|require|verify-ca|verify-full)");
    private static final String INVALID_ENDPOINT = "Schema updates require a single-host PostgreSQL JDBC URL with an explicit database";
    private static final String LOCAL_YAML = "local.yaml";
    private static final String ATTACHMENT_DIR_KEY = "ledger.attachments.directory";
    private static final String ATTACHMENT_KEY_DIR_KEY = "ledger.attachments.key-directory";
    private static final String ATTACHMENT_ACTIVE_KEY = "ledger.attachments.active-key-id";
    private static final String SERVICE_NAME_KEY = "ledger.service.name";
    private static final String ATTACHMENT_ALLOWED_DIRS = "ledger.attachments.allowed-directories";
    private static final int ATTACHMENT_KEY_BYTES = 32;
    private static final int ATTACHMENT_KEY_ID_BYTES = 8;
    static final int MAX_SETTINGS_BYTES = 1024 * 1024;
    /** The most the credentials file of the owner account may hold: one password and a line end. */
    private static final int MAX_SECRET_BYTES = 64 * 1024;
    private static final SecureRandom KEY_RANDOM = new SecureRandom();

    private final DriverLoader drivers;
    private final DatabaseVersionFailureAnalyzer versionRefusals;

    private record Database(String url, String appAccount, String schema) {
        private Database {
            endpoint(url);
            if (!GrantApplier.isAccountName(appAccount) || !schema.matches(SchemaProperties.NAME_PATTERN)) {
                throw new IllegalArgumentException("Invalid database application account or schema");
            }
        }
    }

    /** The longest a backup of the database may take: pg_dump of a large ledger, far above the backup of a usual one. */
    static final Duration BACKUP_LIMIT = Duration.ofHours(4);
    /** The longest the schema migration may take, waits for locks included. */
    static final Duration MIGRATION_LIMIT = Duration.ofHours(2);

    private record Configuration(Path directory, Database database, Path pgDump, String owner,
            @Nullable String driverHash) {
        Path secret() {
            return directory.resolve(SECRET);
        }
    }

    /**
     * Whether the jars in {@code candidate} need a schema migration; when they do, the host must be provisioned for it and the
     * database settings in {@code etc} must still be the ones it was provisioned with.
     */
    Plan migrationPlan(Path lib, Path candidate, Path etc) throws IOException {
        if (!UpdateMigrationCatalog.requiresMigration(lib, candidate)) {
            return Plan.JARS_ONLY;
        }
        requireDatabaseMatch(load(lib).database(), readDatabase(etc));
        return Plan.MIGRATE;
    }

    /** The plan of an update that goes on: where it migrates, the database server is checked too ({@link #requireServer}). */
    @Override
    public Plan plan(Path lib, Path candidate, Path etc) throws IOException {
        Plan plan = migrationPlan(lib, candidate, etc);
        if (plan == Plan.MIGRATE) {
            requireServer(lib);
        }
        return plan;
    }

    /**
     * Refuses the database server that the {@code migrate} of an update would refuse (too old, another product, or no connection),
     * with the text of that refusal, while the services still run and nothing of the installation is changed.
     */
    void requireServer(Path lib) throws IOException {
        Configuration config = load(lib);
        DriverRegistration driver = new DriverRegistration(config.directory().resolve(DRIVER_JAR), POSTGRES_DRIVER,
                config.driverHash(), null);
        LedgerJdbcProperties account = new LedgerJdbcProperties(config.database().url(), config.owner(), ownerPassword(config), 1,
                driver, 30_000L, 600_000L, 0L, null);
        try (RegisteredDriver registered = drivers.load(driver)) {
            // the pool that migrate makes, for the checks it makes with it
            DriverDataSources.create(registered, account, config.database().schema()).close();
        } catch (InfrastructureException refused) {
            FailureAnalysis tooOld = versionRefusals.analyze(refused);
            throw new IOException(tooOld == null
                    ? "The database server cannot be checked with the driver and the owner account of the host" : tooOld.getDescription(),
                    refused);
        }
    }

    @Override
    public @Nullable TrainingDriver trainingDriver(Path lib) {
        try {
            Configuration config = load(lib);
            String digest = config.driverHash();
            return digest == null ? null : new TrainingDriver(config.directory().resolve(DRIVER_JAR), digest, POSTGRES_DRIVER);
        } catch (IOException | IllegalArgumentException notProvisioned) {
            return null;
        }
    }

    /** Writes a pg_dump of the database the host was provisioned for into {@code backup}. */
    @Override
    public void backup(Path lib, Path backup) throws IOException, InterruptedException {
        backup(load(lib), backup);
    }

    /** Applies the schema files of the jars in {@code candidate} as the provisioned owner account; the log goes to {@code backup}. */
    @Override
    public void migrate(Path lib, Path candidate, Path backup) throws IOException, InterruptedException {
        migrate(load(lib), candidate, backup);
    }

    void provision(Path lib, Path etc, Path driver, Path pgDump, String owner, String expectedUrl,
            String expectedApp, SecretInput input) throws IOException {
        Database database = readDatabase(etc);
        if (!Objects.equals(expectedUrl, database.url()) || !Objects.equals(expectedApp, database.appAccount())) {
            throw new IOException("Installer JDBC URL and application account differ from the effective database settings");
        }
        requirePgDump(pgDump);
        Path driverFile = driver.toAbsolutePath();
        if (driverFile.getParent() == null || driverFile.getFileName() == null) {
            throw new FileSystemException(driver.toString(), null, "the JDBC driver is not a file");
        }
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
            Path pinnedDriver = directory.resolve(DRIVER_JAR);
            String driverHash = copyDriver(driverFile, pinnedDriver);
            var properties = new Properties();
            properties.setProperty("url", database.url());
            properties.setProperty("appAccount", database.appAccount());
            properties.setProperty("schema", database.schema());
            properties.setProperty("owner", owner);
            properties.setProperty("pgDump", pgDump.toString());
            properties.setProperty("driverHash", driverHash);
            replacePrivateFile(directory.resolve("settings.properties"), out -> properties.store(out, null));
            replacePrivateFile(directory.resolve(SECRET), out -> {
                var writer = new java.io.OutputStreamWriter(out, java.nio.charset.StandardCharsets.UTF_8);
                writer.append(CharBuffer.wrap(secret)).append('\n');
                writer.flush();
            });
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    /**
     * Copies the driver, which is neither a link nor below one, and gives the digest of the bytes that were written, not of a file that
     * is read again. {@code driver} is an absolute path that names a file.
     */
    private static String copyDriver(Path driver, Path target) throws IOException {
        var digest = new AtomicReference<@Nullable String>();
        try (PinnedDirectory folder = PinnedDirectory.open(driver.getParent())) {
            replacePrivateFile(target, out -> {
                var copy = new DigestedCopy(out);
                copy.copy(folder, driver.getFileName().toString());
                digest.set(copy.digest());
            });
        }
        return Objects.requireNonNull(digest.get());
    }

    private static void replacePrivateFile(Path target, PinnedDirectory.Content content) throws IOException {
        Path directory = target.getParent();
        writePinned(directory, target.getFileName().toString(), privateFile(directory), content);
    }

    /** A file that this account alone can use; where there are ACLs, SYSTEM and the administrators can as well. */
    private static NewFile privateFile(Path directory) throws IOException {
        NewFile ownerOnly = NewFile.ownerOnly(directory);
        NewFile.Protection own = ownerOnly.protection();
        if (own == null) {
            return ownerOnly;
        }
        var entries = WindowsAccess.fileClosedToThisProcess(directory.getFileSystem());
        return ownerOnly.protectedBy(new NewFile.Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return own.fileAttributes();
            }

            @Override
            public void settle(Path created) throws IOException {
                own.settle(created);
                AclAccess.set(created, entries);
            }
        });
    }

    /** Writes a file through its pinned folder: the {@link PosixFileWriter} of a real host. */
    static void writePinned(Path directory, String name, NewFile file, PinnedDirectory.Content content) throws IOException {
        try (PinnedDirectory folder = PinnedDirectory.open(directory)) {
            folder.writeAtomic(name, file, content);
        }
    }

    private static Configuration load(Path lib) throws IOException {
        // the folders are checked as given, before a parent reference is dropped, so that a link followed by one is seen
        // (PathGuards)
        try {
            PathGuards.requireNoLinkAncestors(lib);
        } catch (IOException refused) {
            throw new IOException("Refused symbolic link ancestor for installation path", refused);
        }
        refuseLink(lib, "Refused a link at the installation directory");
        Path normalizedLib = lib.toAbsolutePath().normalize();
        Path marker = normalizedLib.resolve(MARKER);
        refuseLink(marker, "Refused a link at the schema migration marker");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Automatic schema migration is not configured on the host");
        }
        Path directory = normalizedLib.resolve(PRIVATE_DIR);
        requirePlainDirectory(directory, "private update");
        Path settingsFile = directory.resolve("settings.properties");
        var properties = new Properties();
        properties.load(new ByteArrayInputStream(readSettings(settingsFile, "Refused unsafe host migration settings file")));
        Database database = new Database(properties.getProperty("url"), properties.getProperty("appAccount"),
                properties.getProperty("schema", SchemaProperties.DEFAULT_NAME));
        Path pgDump = Path.of(properties.getProperty("pgDump", ""));
        requirePgDump(pgDump);
        String owner = properties.getProperty("owner");
        Path secretFile = directory.resolve(SECRET);
        refuseLink(secretFile, "Refused a link at the host migration credentials");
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
        try {
            PathGuards.requireNoLinkAncestors(directory);
            PathGuards.readPlainIfPresent(directory);
        } catch (IOException refused) {
            throw new IOException("Refused a link at the private update directory", refused);
        }
        Path normalized = directory.toAbsolutePath().normalize();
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
        if (PrivateFolder.ensure(normalized, WindowsAccess::closedToThisProcess).isPresent()) {
            throw new IOException("Private update directory must have mode 0700");
        }
        return normalized;
    }

    /** Refuses {@code path} with {@code refusal} when it is a symbolic link or a reparse point ({@link PathGuards}). */
    private static void refuseLink(Path path, String refusal) throws IOException {
        try {
            PathGuards.readPlainIfPresent(path);
        } catch (FileSystemException link) {
            throw new IOException(refusal, link);
        }
    }

    /** Writes a file with the owner, the group and the mode of a Linux host ({@link #writePinned} but in a test). */
    @FunctionalInterface
    interface PosixFileWriter {
        void write(Path directory, String name, NewFile file, PinnedDirectory.Content content) throws IOException;
    }

    /**
     * Ensures the initial attachment encryption key exists and {@code ledger.attachments.active-key-id} is recorded in
     * {@code local.yaml} while keeping {@code <etc>} and {@code local.yaml} read-only to the service account on POSIX hosts.
     * The key file is owned by the service account (mode {@code 0600}); {@code local.yaml} stays owned by the installer/root
     * with service-group read access (mode {@code 0640}). Where the file system has ACLs the installing user owns both, and the
     * service account ({@link DeployLayout#windowsServiceAccount}) reads them. Idempotent: does nothing when an active key id is
     * already set or when attachments are not configured.
     */
    @Nullable String initAttachmentKey(Path etc, String serviceAccount, boolean isPosix, @Nullable HostAccounts accounts,
            @Nullable PosixFileWriter posix) throws IOException {
        return initAttachmentKey(etc, serviceAccount, isPosix, accounts, posix, HostDatabaseUpdate::randomKeyId);
    }

    @Nullable String initAttachmentKey(Path etc, String serviceAccount, boolean isPosix, @Nullable HostAccounts accounts,
            @Nullable PosixFileWriter posix, Supplier<String> keyIdGenerator) throws IOException {
        if (serviceAccount.isBlank()) {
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
        Path keyDir = settingsPath(keyDirValue, "attachment key");
        requirePlainDirectory(keyDir, "attachment key");
        Path attachmentDir = settingsPath(directoryValue, "attachment");
        requireOutside(keyDir, attachmentDir, "the attachment directory");
        for (Path selectable : selectableDirectories(etc)) {
            requireOutside(keyDir, selectable, "a directory that can be selected for the attachments (allowed-directories)");
        }

        UserPrincipal serviceUser = isPosix ? Objects.requireNonNull(accounts).user(etc.getFileSystem(), serviceAccount) : null;
        GroupPrincipal serviceGroup = isPosix ? Objects.requireNonNull(accounts).group(etc.getFileSystem(), serviceAccount) : null;

        String keyId = keyIdGenerator.get();
        Path keyTarget = keyDir.resolve(keyId);
        refuseLink(keyTarget, "Attachment key target already exists");
        if (Files.exists(keyTarget, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Attachment key target already exists");
        }
        InstalledServices services = isPosix ? null : new InstalledServices(DeployLayout.windowsServiceAccount(serviceAccount),
                readSettingsProperties(etc, List.of(SERVICE_NAME_KEY)).getProperty(SERVICE_NAME_KEY, ""));
        writeAttachmentKeyFile(keyDir, keyId, services, serviceUser, serviceGroup, posix);
        writeLocalYamlActiveKey(etc, keyId, isPosix, serviceGroup, posix);
        return keyId;
    }

    private static String randomKeyId() {
        byte[] idBytes = new byte[ATTACHMENT_KEY_ID_BYTES];
        KEY_RANDOM.nextBytes(idBytes);
        return "key-" + HexFormat.of().formatHex(idBytes);
    }

    /**
     * The absolute path of a folder that the settings name, checked as it is written there and normalized only then
     * ({@link PathGuards#userPath}); the refusal says why without the path.
     */
    private static Path settingsPath(String value, String label) throws IOException {
        try {
            return PathGuards.userPath(value).toAbsolutePath().normalize();
        } catch (InvalidPathException refused) {
            throw new IOException("Refused " + label + " path: " + refused.getReason(), refused);
        }
    }

    /**
     * The key folder is outside {@code storage} once the links of both are followed: the attachments may lie behind a link
     * (another disk). A folder that cannot be looked at is refused. The key file is made new in the key folder, so it is where
     * that folder is. The places that uploads were sent to are in the database and are checked where a key is read.
     */
    private static void requireOutside(Path keyDir, Path storage, String what) throws IOException {
        if (PathGuards.leadsInto(keyDir, storage)) {
            throw new IOException("Attachment key directory must not be inside " + what);
        }
    }

    /** The absolute entries of {@code allowed-directories}, bound as the services bind them: a later file replaces the list. */
    static List<Path> selectableDirectories(Path etc) throws IOException {
        var loader = new SettingsFileLoader();
        var documents = new ArrayList<PropertySource<?>>();
        for (String name : List.of("application.yaml", LOCAL_YAML)) {
            Path file = etc.resolve(name);
            if (isRegularSettingsFile(file)) {
                documents.addAll(loadYamlDocuments(name, file, loader));
            }
        }
        // the binder takes the first source that has the list, so the one that wins comes first
        Collections.reverse(documents);
        List<String> entries;
        try {
            entries = new Binder(ConfigurationPropertySources.from(documents))
                    .bind(ATTACHMENT_ALLOWED_DIRS, Bindable.listOf(String.class)).orElseGet(List::of);
        } catch (BindException invalid) {
            throw new IOException("Invalid " + ATTACHMENT_ALLOWED_DIRS + " in the settings", invalid);
        }
        var folders = new ArrayList<Path>();
        for (String entry : entries) {
            try {
                Path folder = Path.of(entry);
                if (folder.isAbsolute()) {
                    folders.add(folder.normalize());
                }
            } catch (InvalidPathException refused) {
                throw new IOException("Refused allowed attachment directory path: " + refused.getReason(), refused);
            }
        }
        return folders;
    }

    private static void requirePlainDirectory(Path directory, String label) throws IOException {
        // every folder from the root down to the directory itself, walked as given (PathGuards.requirePlainDirectories); the
        // refusal says why (missing, a link or reparse point, not a folder) without the path
        try {
            PathGuards.requirePlainDirectories(directory, true);
        } catch (NoSuchFileException missing) {
            throw new IOException("Refused missing " + label + " path", missing);
        } catch (FileSystemException refused) {
            throw new IOException("Refused " + label + " path: " + refused.getReason(), refused);
        }
    }

    private static boolean isRegularSettingsFile(Path file) throws IOException {
        refuseLink(file, "Refused unsafe database settings file");
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * The bytes of a settings file, read as the plain file it names ({@link PathGuards#readPlainFile}): never through a link,
     * never more than {@link #MAX_SETTINGS_BYTES}, and never a file swapped in between a check and the read.
     */
    private static byte[] readSettings(Path file, String refusal) throws IOException {
        try {
            return PathGuards.readPlainFile(file, MAX_SETTINGS_BYTES);
        } catch (IOException refused) {
            throw new IOException(refusal, refused);
        }
    }

    /** Writes the key: for the service user where {@code services} is null (POSIX), else for the accounts of both services. */
    private static void writeAttachmentKeyFile(Path keyDir, String keyId, @Nullable InstalledServices services,
            @Nullable UserPrincipal serviceUser, @Nullable GroupPrincipal serviceGroup, @Nullable PosixFileWriter posix)
            throws IOException {
        byte[] keyBytes = new byte[ATTACHMENT_KEY_BYTES];
        KEY_RANDOM.nextBytes(keyBytes);
        try {
            if (services == null) {
                Objects.requireNonNull(posix).write(keyDir, keyId, NewFile.of(NewFileMode.PRIVATE)
                        .ownedBy(serviceUser, serviceGroup).over(NewFile.Existing.NOTHING), out -> out.write(keyBytes));
            } else {
                writePinned(keyDir, keyId, NewFile.ownerAndServices(keyDir, services, EnumSet.allOf(ServiceRole.class))
                        .over(NewFile.Existing.NOTHING), out -> out.write(keyBytes));
            }
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    private static void writeLocalYamlActiveKey(Path etc, String keyId, boolean isPosix, @Nullable GroupPrincipal serviceGroup,
            @Nullable PosixFileWriter posix) throws IOException {
        Path localFile = etc.resolve(LOCAL_YAML);
        String existingContent = isRegularSettingsFile(localFile)
                ? Utf8Text.decode(readSettings(localFile, "Refused unsafe database settings file"), LOCAL_YAML)
                : null;
        String content = AttachmentKeySetup.formatLocalYamlWithActiveKey(existingContent, keyId);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (isPosix) {
            Objects.requireNonNull(posix).write(etc, LOCAL_YAML, NewFile.of(NewFileMode.GROUP_READABLE).ownedBy(null, serviceGroup),
                    out -> out.write(bytes));
        } else {
            // the services read this file: where the file system has ACLs it takes the rights that the folder gives
            writePinned(etc, LOCAL_YAML, NewFile.of(NewFileMode.PRIVATE), out -> out.write(bytes));
        }
    }

    private static Database readDatabase(Path settings) throws IOException {
        var keys = List.of("ledger.jdbc.url", "ledger.jdbc.username", "ledger.schema.name");
        Properties properties = readSettingsProperties(settings, keys);
        return new Database(properties.getProperty(keys.get(0)), properties.getProperty(keys.get(1)),
                properties.getProperty(keys.get(2), SchemaProperties.DEFAULT_NAME));
    }

    private static Properties readSettingsProperties(Path settings, List<String> keys) throws IOException {
        return readSettingsProperties(settings, List.of("application.yaml", LOCAL_YAML), keys);
    }

    /** The values of {@code keys} in the files {@code names} of the settings folder, a later file over an earlier one. */
    static Properties readSettingsProperties(Path settings, List<String> names, List<String> keys) throws IOException {
        var loader = new SettingsFileLoader();
        var properties = new Properties();
        for (String name : names) {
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

    private static List<PropertySource<?>> loadYamlDocuments(String name, Path file, SettingsFileLoader loader)
            throws IOException {
        try {
            return loader.load(name, new ByteArrayResource(readSettings(file, "Refused unsafe database settings file"), name));
        } catch (UnreadableSettingsException invalid) {
            throw new IOException("Invalid YAML syntax in " + name + (invalid.line() == 0 ? "" : ", line " + invalid.line())
                    + "; fix the YAML settings file before running automatic schema updates", invalid);
        }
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

    private static URI endpoint(@Nullable String jdbcUrl) {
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
        Path dump = backup.resolve("database.dump");
        try (TemporaryFile passGuard = new TemporaryFile(PrivateTemp.file(config.directory(), "private-", ".tmp"))) {
            Path passFile = passGuard.path();
            String line = formatPgpassLine(host, port, name, config.owner(), ownerPassword(config));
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
            HostUpdateProcess.backup(arguments, environment, backup.resolve("backup.log"), BACKUP_LIMIT);
            if (Files.size(dump) == 0) {
                throw new IOException("PostgreSQL backup is empty");
            }
        }
    }

    private static String ownerPassword(Configuration config) throws IOException {
        String secret;
        try {
            secret = Utf8Text.decode(PathGuards.readPlainFile(config.secret(), MAX_SECRET_BYTES), SECRET);
        } catch (IOException refused) {
            throw new IOException("Refused unsafe host migration credentials", refused);
        }
        String password = stripSingleTrailingNewline(secret);
        if (password.isEmpty()) {
            throw new IOException("Host schema migration credentials are incomplete");
        }
        return password;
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
        Path java = currentJava(System.getProperty("java.home"));
        var arguments = new ArrayList<>(List.of(java.toString()));
        arguments.addAll(JvmPreset.commandArguments());
        arguments.addAll(List.of("-jar",
                DeployLayout.serverCommands(candidate).toString(), "--spring.config.location=classpath:/application.properties",
                "--ledger.secrets.home=" + config.directory().toString().replace('\\', '/'),
                "--ledger.jdbc.url=" + config.database().url(),
                "--ledger.jdbc.username=" + config.database().appAccount(),
                "--ledger.jdbc.pool-size=2", "--ledger.jdbc.driver.jar=" + config.directory().resolve(DRIVER_JAR),
                "--ledger.jdbc.driver.class-name=" + POSTGRES_DRIVER,
                "--ledger.jdbc.driver.sha256=" + Objects.requireNonNull(config.driverHash()), "migrate",
                "--owner-account=" + config.owner(), "--app-account=" + config.database().appAccount(),
                "--ledger.schema.name=" + config.database().schema(), "--stdin"));
        HostUpdateProcess.migrate(arguments, config.directory(), config.secret(), backup.resolve("migration.log"),
                MIGRATION_LIMIT);
    }

    static Path currentJava(String javaHome) {
        return ProcessHandle.current().info().command()
                .filter(command -> !command.isBlank())
                .map(Path::of)
                .orElseGet(() -> {
                    Path bin = Path.of(javaHome, "bin");
                    Path standard = bin.resolve("java");
                    return Files.isRegularFile(standard) ? standard : bin.resolve("java.exe");
                });
    }
}
