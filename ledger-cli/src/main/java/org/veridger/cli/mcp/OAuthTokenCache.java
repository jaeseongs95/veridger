// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.cli.secret.ProcessUser;
import org.veridger.files.FileProtection;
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
    private final JsonMapper json;
    private final ProcessUser processUser;
    private final Path directory;
    private final WellKnownAccounts accounts;
    private final UnaryOperator<FileProtection> protectionOf;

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
        this.protectionOf = Objects.requireNonNull(protectionOf);
        this.json = Objects.requireNonNull(json);
        this.processUser = Objects.requireNonNull(processUser);
        this.directory = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        this.accounts = Objects.requireNonNull(accounts);
    }

    /** The folder of the credentials, for messages that tell the user where the cache would live. */
    Path directory() {
        return directory;
    }

    /** Locks a resource/issuer identity until its cached token has been read, refreshed or replaced. */
    Locked lock(String requestedResource, String resource, String issuer) throws IOException {
        Identity identity = new Identity(requestedResource, resource, issuer);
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
        FileChannel channel = null;
        FileLock fileLock = null;
        try {
            requirePrivateFile(lockPath, protection, owner);
            channel = FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            fileLock = acquire(channel);
            if (!fileLock.isValid()) {
                throw new IOException("OAuth cache lock is invalid");
            }
            return new Locked(identity, protection, owner, channel, fileLock);
        } catch (IOException | RuntimeException failure) {
            if (fileLock != null) {
                try {
                    fileLock.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
    }

    private static FileLock acquire(FileChannel channel) throws IOException {
        while (true) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException busyInThisProcess) {
                // FileChannel reports a same-process overlap as an exception instead of blocking.
                Thread.onSpinWait();
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for the OAuth cache lock", interrupted);
            }
        }
    }

    private static Path userHomeDirectory() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException("The current user's home directory is unavailable");
        }
        return Path.of(home).resolve(".veridger").resolve("oauth");
    }

    private static FileProtection protection(Path path, ProcessUser processUser) throws IOException {
        return FileProtection.select(path.getFileSystem(), fileSystem ->
                        new FileProtection.Acl(processUser.current(fileSystem)))
                .orElseThrow(() -> new IOException("Private OAuth cache protection is unavailable"));
    }

    private void ensurePrivateDirectory(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        if (path == null) {
            throw new IOException("Private OAuth cache directory has no parent");
        }
        if (attributesIfPresent(path).isEmpty()) {
            try {
                java.nio.file.Files.createDirectory(path, protection.directoryAttributes());
                requireSettled(path, protection, "New OAuth cache directory is not private");
            } catch (FileAlreadyExistsException race) {
                // The next check validates the directory made by the other process.
                if (attributesIfPresent(path).isEmpty()) {
                    throw race;
                }
            }
        }
        requirePrivateDirectory(path, protection, owner);
    }

    /** ACL file systems: creates {@code ~/.veridger} private to the account when absent, and accepts an existing one that is safe. */
    private void ensureTrustedParent(Path path, FileProtection protection, UserPrincipal owner) throws IOException {
        if (path == null) {
            throw new IOException("Private OAuth cache directory has no parent");
        }
        if (attributesIfPresent(path).isEmpty()) {
            try {
                java.nio.file.Files.createDirectory(path, protection.directoryAttributes());
                requireSettled(path, protection, "New OAuth cache directory is not private");
            } catch (FileAlreadyExistsException race) {
                // The next check validates the directory made by the other process.
                if (attributesIfPresent(path).isEmpty()) {
                    throw race;
                }
            }
        }
        requireTrustedAncestor(path, owner);
    }

    /**
     * Accepts a directory above the cache when it is a real directory owned by the account, the system or the administrators and
     * no other account may add to, delete from, rename in or re-permission it. Other accounts may read it.
     */
    private void requireTrustedAncestor(Path path, UserPrincipal current) throws IOException {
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
        AclFileAttributeView view = java.nio.file.Files.getFileAttributeView(path, AclFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new IOException("The permissions of a directory above the OAuth cache cannot be read: " + path);
        }
        Optional<UserPrincipal> controlling = OAuthCacheAncestors.controllingPrincipal(view.getAcl(), current,
                accounts);
        if (controlling.isPresent()) {
            throw new IOException("A directory above the OAuth cache lets another account change it ("
                    + controlling.orElseThrow().getName() + "): " + path);
        }
    }

    private void requireOwnedHome(Path home, UserPrincipal owner) throws IOException {
        if (home == null) {
            throw new IOException("Current user's home directory is unavailable");
        }
        BasicFileAttributes attributes = java.nio.file.Files.readAttributes(home, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink()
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
                requireSettled(path, protection, "New OAuth cache lock is not private");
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
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()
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
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                // Read until EOF or the exact size checked above.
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
        Path temporary = java.nio.file.Files.createTempFile(directory, ".oauth-", ".tmp",
                protection.fileAttributes());
        boolean moved = false;
        try {
            requireSettled(temporary, protection, "New OAuth cache file is not private");
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(contents);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                java.nio.file.Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IOException("Atomic OAuth cache writes are unavailable", unsupported);
            }
            moved = true;
            requirePrivateFile(target, protection, owner);
        } finally {
            if (!moved) {
                java.nio.file.Files.deleteIfExists(temporary);
            }
        }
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

    /** A credential record whose implicit Java representation never contains secrets. */
    static final class Entry {

        private final String resource;
        private final String requestedResource;
        private final String issuer;
        private final String clientId;
        private final String redirectUri;
        private final String tokenEndpoint;
        private final String accessToken;
        private final String refreshToken;
        private final Long expiresAtEpochMillis;

        @JsonCreator
        Entry(@JsonProperty("requested_resource") String requestedResource, @JsonProperty("resource") String resource,
                @JsonProperty("issuer") String issuer,
                @JsonProperty("client_id") String clientId, @JsonProperty("redirect_uri") String redirectUri,
                @JsonProperty("token_endpoint") String tokenEndpoint, @JsonProperty("access_token") String accessToken,
                @JsonProperty("refresh_token") String refreshToken,
                @JsonProperty("expires_at_epoch_millis") Long expiresAtEpochMillis) {
            this.requestedResource = requestedResource;
            this.resource = resource;
            this.issuer = issuer;
            this.clientId = clientId;
            this.redirectUri = redirectUri;
            this.tokenEndpoint = tokenEndpoint;
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresAtEpochMillis = expiresAtEpochMillis;
        }

        @JsonProperty("requested_resource") public String requestedResource() { return requestedResource; }
        @JsonProperty("resource") public String resource() { return resource; }
        @JsonProperty("issuer") public String issuer() { return issuer; }
        @JsonProperty("client_id") public String clientId() { return clientId; }
        @JsonProperty("redirect_uri") public String redirectUri() { return redirectUri; }
        @JsonProperty("token_endpoint") public String tokenEndpoint() { return tokenEndpoint; }
        @JsonProperty("access_token") public String accessToken() { return accessToken; }
        @JsonProperty("refresh_token") public String refreshToken() { return refreshToken; }
        @JsonProperty("expires_at_epoch_millis") public Long expiresAtEpochMillis() { return expiresAtEpochMillis; }

        @Override
        public String toString() {
            return "OAuthTokenCache.Entry[redacted]";
        }
    }

    private record Index(@JsonProperty("client_id") String clientId) {
    }

    final class Locked implements AutoCloseable {

        private final Identity identity;
        private final FileProtection protection;
        private final UserPrincipal owner;
        private final FileChannel channel;
        private final FileLock fileLock;
        private boolean closed;

        private Locked(Identity identity, FileProtection protection, UserPrincipal owner, FileChannel channel,
                FileLock fileLock) {
            this.identity = identity;
            this.protection = protection;
            this.owner = owner;
            this.channel = channel;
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
            Entry entry = readEntry(entryPath);
            if (entry == null || !Objects.equals(identity.requestedResource(), entry.requestedResource())
                    || !Objects.equals(identity.resource(), entry.resource())
                    || !Objects.equals(identity.issuer(), entry.issuer()) || !Objects.equals(clientId, entry.clientId())
                    || blank(entry.redirectUri()) || blank(entry.tokenEndpoint()) || blank(entry.accessToken())) {
                return Optional.empty();
            }
            return Optional.of(entry);
        }

        void write(Entry entry) throws IOException {
            if (!Objects.equals(identity.requestedResource(), entry.requestedResource())
                    || !Objects.equals(identity.resource(), entry.resource())
                    || !Objects.equals(identity.issuer(), entry.issuer())
                    || blank(entry.clientId()) || blank(entry.redirectUri()) || blank(entry.tokenEndpoint())
                    || blank(entry.accessToken())) {
                throw new IOException("OAuth cache record does not match its identity");
            }
            Path indexPath = indexPath(identity);
            String previousClientId = attributesIfPresent(indexPath).isPresent() ? readIndex(indexPath) : null;
            byte[] contents;
            try {
                contents = json.writeValueAsBytes(entry);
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
            if (!blank(previousClientId) && !Objects.equals(previousClientId, entry.clientId())) {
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

        private String readIndex(Path path) throws IOException {
            byte[] bytes = readPrivateFile(path, protection, owner);
            try {
                Index index = json.readValue(bytes, Index.class);
                return index == null ? null : index.clientId();
            } catch (JacksonException malformed) {
                return null;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        private Entry readEntry(Path path) throws IOException {
            byte[] bytes = readPrivateFile(path, protection, owner);
            try {
                return json.readValue(bytes, Entry.class);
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

        private boolean blank(String value) {
            return value == null || value.isBlank();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException failure = null;
            try {
                fileLock.close();
            } catch (IOException closeFailure) {
                failure = closeFailure;
            }
            try {
                channel.close();
            } catch (IOException closeFailure) {
                if (failure == null) {
                    failure = closeFailure;
                } else {
                    failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
