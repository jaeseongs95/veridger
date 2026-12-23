// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.cli.secret.ProcessUser;
import org.veridger.files.AclAccess;
import org.veridger.files.FileLocks;
import org.veridger.files.FileProtection;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.WellKnownAccounts;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owner-only, cross-process cache for OAuth credentials used by the CLI. The folder that holds the credentials
 * ({@code ~/.veridger/oauth}) must be private to the account of this process wherever the file system can say so. What is
 * required of the folders above it depends on the kind of file system, which is chosen by its attribute views and never by the
 * name of the operating system:
 * <ul>
 * <li>POSIX permissions: the home must be owned by the account and {@code ~/.veridger} must be private to it (unchanged).
 * <li>ACLs: the home and {@code ~/.veridger} may be owned by the account, the system or the administrators and may carry other
 * entries (a Windows home is usually owned by the system and inherits entries for the system and the administrators), as long
 * as no other ordinary account is allowed to add to, delete from, rename in or re-permission them
 * ({@link OAuthCacheAncestors}), and they are real directories, not links.
 * </ul>
 * Whenever no safe folder can be had, {@link #lock} throws an {@link IOException} and nothing is written.
 */
@Component
public final class OAuthTokenCache {

    private static final int MAX_RECORD_BYTES = 64 * 1024;
    /**
     * How long a sign-in waits for another one of the same resource and issuer, which holds the lock through its browser login
     * (five minutes at most, {@code OAuthAccessTokenProvider}) and its token requests. Past it the cache is reported unavailable
     * for this sign-in, which goes on without it.
     */
    static final Duration LOCK_WAIT = Duration.ofMinutes(6);
    private final JsonMapper json;
    private final ProcessUser processUser;
    private final Path directory;
    private final WellKnownAccounts accounts;
    private final UnaryOperator<FileProtection> protectionOf;
    private final Duration lockWait;

    @Autowired
    public OAuthTokenCache(JsonMapper json, ProcessUser processUser) {
        this(json, processUser, userHomeDirectory());
    }

    OAuthTokenCache(JsonMapper json, ProcessUser processUser, Path directory) {
        this(json, processUser, directory, WellKnownAccounts.host());
    }

    OAuthTokenCache(JsonMapper json, ProcessUser processUser, Path directory, WellKnownAccounts accounts) {
        this(json, processUser, directory, accounts, UnaryOperator.identity());
    }

    /** {@code protectionOf} lets a test observe how the protection chosen for the file system is used. */
    OAuthTokenCache(JsonMapper json, ProcessUser processUser, Path directory, WellKnownAccounts accounts,
            UnaryOperator<FileProtection> protectionOf) {
        this(json, processUser, directory, accounts, protectionOf, LOCK_WAIT);
    }

    /** {@code lockWait} is how long {@link #lock} waits for another holder ({@link #LOCK_WAIT} outside the tests). */
    OAuthTokenCache(JsonMapper json, ProcessUser processUser, Path directory, WellKnownAccounts accounts,
            UnaryOperator<FileProtection> protectionOf, Duration lockWait) {
        this.lockWait = Objects.requireNonNull(lockWait);
        this.protectionOf = Objects.requireNonNull(protectionOf);
        this.json = Objects.requireNonNull(json);
        this.processUser = Objects.requireNonNull(processUser);
        this.directory = Objects.requireNonNull(directory).toAbsolutePath();
        this.accounts = Objects.requireNonNull(accounts);
    }

    /** The folder of the credentials, for messages that tell the user where the cache would live. */
    Path directory() {
        return directory;
    }

    /** Locks a resource/issuer identity until its cached token has been read, refreshed or replaced. */
    Locked lock(String requestedResource, String resource, String issuer) throws IOException {
        Identity identity = new Identity(requestedResource, resource, issuer);
        PathGuards.requirePlainStepsBack(directory);
        FileProtection protection = protectionOf.apply(protection(directory, processUser));
        UserPrincipal owner = processUser.current(directory.getFileSystem());
        Path parent = directory.getParent();
        Path home = parent == null ? null : parent.getParent();
        if (protection instanceof FileProtection.Acl) {
            requireTrustedAncestor(home, owner);
            ensureTrustedParent(parent, protection, owner);
        } else {
            requireOwnedHome(home, owner);
            ensurePrivateDirectory(parent, protection, owner);
        }
        ensurePrivateDirectory(directory, protection, owner);

        Path lockPath = directory.resolve("lock-" + digest(identity.requestedResource() + "\0"
                + identity.resource() + "\0" + identity.issuer()) + ".lck");
        ensurePrivateLockFile(lockPath, protection, owner);
        requirePrivateFile(lockPath, protection, owner);
        FileLocks.Held fileLock = FileLocks.lock(lockPath, lockWait);
        return new Locked(identity, protection, owner, fileLock);
    }

    private static Path userHomeDirectory() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException("The current user's home directory is unavailable");
        }
        return Path.of(home).resolve(".veridger").resolve("oauth");
    }

    private static FileProtection protection(Path path, ProcessUser processUser) throws IOException {
        return FileProtection.select(path, fileSystem ->
                        new FileProtection.Acl(processUser.current(fileSystem)))
                .orElseThrow(() -> new IOException("Private OAuth cache protection is unavailable"));
    }

    private void ensurePrivateDirectory(@Nullable Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        createPrivateDirectoryIfAbsent(path, protection);
        requirePrivateDirectory(path, protection, owner);
    }

    /**
     * Creates {@code path} with the private protection when it is absent (another process may make it at the same time; the
     * caller's check then judges that directory). A missing path (the parent of a root) is refused.
     */
    private void createPrivateDirectoryIfAbsent(@Nullable Path path, FileProtection protection) throws IOException {
        if (path == null) {
            throw new IOException("Private OAuth cache directory has no parent");
        }
        if (attributesIfPresent(path).isEmpty()) {
            try {
                java.nio.file.Files.createDirectory(path, protection.directoryAttributes());
                settleNew(path, protection, "New OAuth cache directory is not private");
            } catch (FileAlreadyExistsException race) {
                // The next check validates the directory made by the other process.
                if (attributesIfPresent(path).isEmpty()) {
                    throw race;
                }
            }
        }
    }

    /** ACL file systems: creates {@code ~/.veridger} private to the account when absent, and accepts an existing one that is safe. */
    private void ensureTrustedParent(@Nullable Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        createPrivateDirectoryIfAbsent(path, protection);
        requireTrustedAncestor(path, owner);
    }

    /**
     * Accepts a directory above the cache when it is a real directory owned by the account, the system or the administrators and
     * no other account may add to, delete from, rename in or re-permission it. Other accounts may read it.
     */
    private void requireTrustedAncestor(@Nullable Path path, UserPrincipal current) throws IOException {
        if (path == null) {
            throw new IOException("Current user's home directory is unavailable");
        }
        BasicFileAttributes attributes = java.nio.file.Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!OAuthCacheAncestors.plainDirectory(attributes)) {
            throw new IOException("A directory above the OAuth cache is a link or not a directory: " + path);
        }
        UserPrincipal pathOwner = java.nio.file.Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
        if (!OAuthCacheAncestors.trusted(pathOwner, current, accounts)) {
            throw new IOException("A directory above the OAuth cache is owned by another account: " + path);
        }
        // the ACL view is taken in ledger-files (a file system without ACLs is refused there); here only the entries are judged
        List<AclEntry> acl = AclAccess.read(path);
        Optional<UserPrincipal> controlling = OAuthCacheAncestors.controllingPrincipal(acl, current, accounts);
        if (controlling.isPresent()) {
            throw new IOException("A directory above the OAuth cache lets another account change it ("
                    + controlling.orElseThrow().getName() + "): " + path);
        }
    }

    private void requireOwnedHome(@Nullable Path home, UserPrincipal owner) throws IOException {
        if (home == null) {
            throw new IOException("Current user's home directory is unavailable");
        }
        BasicFileAttributes attributes = java.nio.file.Files.readAttributes(home, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!OAuthCacheAncestors.plainDirectory(attributes)
                || !Objects.equals(owner, java.nio.file.Files.getOwner(home, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Current user's home directory is unsafe for an OAuth cache");
        }
    }

    private void requirePrivateDirectory(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        BasicFileAttributes attributes = java.nio.file.Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!OAuthCacheAncestors.plainDirectory(attributes)
                || !Objects.equals(owner, java.nio.file.Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("OAuth cache directory is not a private directory");
        }
        requireNoExposure(path, protection);
    }

    private void ensurePrivateLockFile(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        if (attributesIfPresent(path).isEmpty()) {
            try {
                java.nio.file.Files.createFile(path, protection.fileAttributes());
                settleNew(path, protection, "New OAuth cache lock is not private");
            } catch (FileAlreadyExistsException race) {
                // The following validation checks the one lock file created by the other process.
                if (attributesIfPresent(path).isEmpty()) {
                    throw race;
                }
            }
        }
        requirePrivateFile(path, protection, owner);
    }

    private void requirePrivateFile(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        BasicFileAttributes attributes = java.nio.file.Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || PathGuards.isLinkOrReparse(attributes)
                || !Objects.equals(owner, java.nio.file.Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("OAuth cache file is not a private regular file");
        }
        requireNoExposure(path, protection);
    }

    private static void requireNoExposure(Path path, FileProtection protection) throws IOException {
        if (protection.openExposure(path).isPresent()) {
            throw new IOException("OAuth cache path has permissions outside the current account");
        }
    }

    private Optional<BasicFileAttributes> attributesIfPresent(Path path) throws IOException {
        try {
            return Optional.of(java.nio.file.Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    private byte[] readPrivateFile(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        requirePrivateFile(path, protection, owner);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size < 0 || size > MAX_RECORD_BYTES) {
                throw new IOException("OAuth cache record size is invalid");
            }
            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining()) {
                // Read until EOF or the exact size checked above.
                if (channel.read(buffer) < 0) {
                    break;
                }
            }
            if (buffer.hasRemaining()) {
                throw new IOException("OAuth cache record ended unexpectedly");
            }
            return buffer.array();
        }
    }

    private void writeAtomic(Path target, byte[] contents, FileProtection protection, UserPrincipal owner)
            throws IOException {
        requirePrivateDirectory(directory, protection, owner);
        Optional<BasicFileAttributes> existing = attributesIfPresent(target);
        if (existing.isPresent()) {
            requirePrivateFile(target, protection, owner);
        }
        NewFile file = NewFile.of(NewFileMode.PRIVATE).protectedBy(new NewFile.Protection() {
            @Override
            public FileAttribute<?>[] fileAttributes() {
                return protection.fileAttributes();
            }

            @Override
            public void settle(Path created) throws IOException {
                requireSettled(created, protection, "New OAuth cache file is not private");
            }
        });
        // the cache folder itself is no link (checked above), a folder above the home of the user may be one
        try (PinnedDirectory folder = PinnedDirectory.open(directory.toRealPath())) {
            folder.writeAtomic(target.getFileName().toString(), file, out -> out.write(contents));
        }
        requirePrivateFile(target, protection, owner);
    }

    /**
     * For a path this process has just created, before a byte of a credential is written: makes the account of this process its
     * owner and leaves only the entries of the policy. A process that runs elevated (an administrator's terminal, a CI runner)
     * owns what it creates as the administrators group, not as its account, so the owner of a new path is taken over here; the
     * check of an existing path ({@link #requirePrivateDirectory}, {@link #requirePrivateFile}) stays strict about the owner.
     */
    private static void requireSettled(Path path, FileProtection protection, String message) throws IOException {
        if (protection.settle(path, true).isPresent()) {
            throw new IOException(message);
        }
    }

    /** As {@link #requireSettled}; a path that stays exposed is deleted again, so that no later sign-in finds it. */
    private static void settleNew(Path path, FileProtection protection, String message) throws IOException {
        try {
            requireSettled(path, protection, message);
        } catch (IOException failure) {
            try {
                java.nio.file.Files.deleteIfExists(path);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    record Identity(String requestedResource, String resource, String issuer) {
        Identity {
            Objects.requireNonNull(requestedResource);
            Objects.requireNonNull(resource);
            Objects.requireNonNull(issuer);
        }
    }

    /** A credential record; its text form names no value, so no secret ends up in a log or a failure. */
    record Entry(String requestedResource, String resource, String issuer, String clientId, String redirectUri,
            String tokenEndpoint, String accessToken, @Nullable String refreshToken, @Nullable Long expiresAtEpochMillis) {

        @Override
        public String toString() {
            return "OAuthTokenCache.Entry[redacted]";
        }
    }

    /** A credential record as its file holds it: a damaged file can miss any field. Its text form names no value either. */
    private record StoredEntry(@JsonProperty("requested_resource") @Nullable String requestedResource,
            @JsonProperty("resource") @Nullable String resource, @JsonProperty("issuer") @Nullable String issuer,
            @JsonProperty("client_id") @Nullable String clientId, @JsonProperty("redirect_uri") @Nullable String redirectUri,
            @JsonProperty("token_endpoint") @Nullable String tokenEndpoint,
            @JsonProperty("access_token") @Nullable String accessToken,
            @JsonProperty("refresh_token") @Nullable String refreshToken,
            @JsonProperty("expires_at_epoch_millis") @Nullable Long expiresAtEpochMillis) {

        static StoredEntry of(Entry entry) {
            return new StoredEntry(entry.requestedResource(), entry.resource(), entry.issuer(), entry.clientId(),
                    entry.redirectUri(), entry.tokenEndpoint(), entry.accessToken(), entry.refreshToken(),
                    entry.expiresAtEpochMillis());
        }

        /** The credential, or nothing when the file is of another identity or registration, or misses a value. */
        Optional<Entry> entryOf(Identity identity, String registeredClientId) {
            if (!Objects.equals(identity.requestedResource(), requestedResource)
                    || !Objects.equals(identity.resource(), resource) || !Objects.equals(identity.issuer(), issuer)
                    || !Objects.equals(registeredClientId, clientId)
                    || redirectUri == null || redirectUri.isBlank() || tokenEndpoint == null || tokenEndpoint.isBlank()
                    || accessToken == null || accessToken.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new Entry(identity.requestedResource(), identity.resource(), identity.issuer(),
                    registeredClientId, redirectUri, tokenEndpoint, accessToken, refreshToken, expiresAtEpochMillis));
        }

        @Override
        public String toString() {
            return "OAuthTokenCache.StoredEntry[redacted]";
        }
    }

    private record Index(@JsonProperty("client_id") @Nullable String clientId) {
    }

    final class Locked implements AutoCloseable {

        private final Identity identity;
        private final FileProtection protection;
        private final UserPrincipal owner;
        private final FileLocks.Held fileLock;
        private boolean closed;

        private Locked(Identity identity, FileProtection protection, UserPrincipal owner, FileLocks.Held fileLock) {
            this.identity = identity;
            this.protection = protection;
            this.owner = owner;
            this.fileLock = fileLock;
        }

        Optional<Entry> read() throws IOException {
            Path indexPath = indexPath(identity);
            Optional<BasicFileAttributes> indexAttributes = attributesIfPresent(indexPath);
            if (indexAttributes.isEmpty()) {
                return Optional.empty();
            }
            String clientId = readIndex(indexPath);
            if (clientId == null || clientId.isBlank()) {
                return Optional.empty();
            }
            Path entryPath = entryPath(identity, clientId);
            if (attributesIfPresent(entryPath).isEmpty()) {
                return Optional.empty();
            }
            StoredEntry stored = readEntry(entryPath);
            return stored == null ? Optional.empty() : stored.entryOf(identity, clientId);
        }

        void write(Entry entry) throws IOException {
            if (!Objects.equals(identity.requestedResource(), entry.requestedResource())
                    || !Objects.equals(identity.resource(), entry.resource())
                    || !Objects.equals(identity.issuer(), entry.issuer())
                    || entry.clientId().isBlank() || entry.redirectUri().isBlank() || entry.tokenEndpoint().isBlank()
                    || entry.accessToken().isBlank()) {
                throw new IOException("OAuth cache record does not match its identity");
            }
            Path indexPath = indexPath(identity);
            String previousClientId = attributesIfPresent(indexPath).isPresent() ? readIndex(indexPath) : null;
            byte[] contents;
            try {
                contents = json.writeValueAsBytes(StoredEntry.of(entry));
            } catch (JacksonException invalid) {
                throw new IOException("OAuth cache record could not be serialized", invalid);
            }
            try {
                writeAtomic(entryPath(identity, entry.clientId()), contents, protection, owner);
            } finally {
                Arrays.fill(contents, (byte) 0);
            }
            byte[] index;
            try {
                index = json.writeValueAsBytes(new Index(entry.clientId()));
            } catch (JacksonException invalid) {
                throw new IOException("OAuth cache index could not be serialized", invalid);
            }
            try {
                writeAtomic(indexPath(identity), index, protection, owner);
            } finally {
                Arrays.fill(index, (byte) 0);
            }
            if (previousClientId != null && !previousClientId.isBlank()
                    && !Objects.equals(previousClientId, entry.clientId())) {
                Path previousPath = entryPath(identity, previousClientId);
                if (attributesIfPresent(previousPath).isPresent()) {
                    requirePrivateFile(previousPath, protection, owner);
                    java.nio.file.Files.delete(previousPath);
                }
            }
        }

        void invalidate() throws IOException {
            Path indexPath = indexPath(identity);
            Optional<BasicFileAttributes> indexAttributes = attributesIfPresent(indexPath);
            if (indexAttributes.isEmpty()) {
                return;
            }
            String clientId = readIndex(indexPath);
            if (clientId != null && !clientId.isBlank()) {
                Path entryPath = entryPath(identity, clientId);
                if (attributesIfPresent(entryPath).isPresent()) {
                    requirePrivateFile(entryPath, protection, owner);
                    java.nio.file.Files.delete(entryPath);
                }
            }
            requirePrivateFile(indexPath, protection, owner);
            java.nio.file.Files.delete(indexPath);
        }

        private @Nullable String readIndex(Path path) throws IOException {
            byte[] bytes = readPrivateFile(path, protection, owner);
            try {
                // the JSON text null is read as no index at all
                Index index = json.readerFor(Index.class).readValue(bytes);
                return index == null ? null : index.clientId();
            } catch (JacksonException malformed) {
                return null;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        private @Nullable StoredEntry readEntry(Path path) throws IOException {
            byte[] bytes = readPrivateFile(path, protection, owner);
            try {
                return json.readerFor(StoredEntry.class).readValue(bytes);
            } catch (JacksonException malformed) {
                return null;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        private Path indexPath(Identity key) {
            return directory.resolve("index-" + digest(key.requestedResource() + "\0" + key.resource() + "\0"
                    + key.issuer()) + ".json");
        }

        private Path entryPath(Identity key, String clientId) {
            return directory.resolve("token-" + digest(key.requestedResource() + "\0" + key.resource() + "\0"
                    + key.issuer() + "\0" + clientId) + ".json");
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            fileLock.close();
        }
    }
}
