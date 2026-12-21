// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.install;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.files.FileModes;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PrivateFolder;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.release.SemVer;

/**
 * Shared safe file operations for the server installer: pinned-directory atomic writes and streaming copies (never
 * overwriting through symlinks or junctions), strict manifest version extraction without external Python/PowerShell,
 * private folder creation, and symlink-safe recursive cleanup.
 */
final class InstallFiles {

    private static final int COPY_BUFFER_BYTES = 16_384;
    private static final Pattern STRICT_VERSION = Pattern.compile("^([0-9]+\\.[0-9]+\\.[0-9]+)$");

    private InstallFiles() {
    }

    /** Resolves a rendered platform path onto this host, optionally rooted below {@code root}. */
    static Path hostPath(InstallPlatform.Kind kind, @Nullable Path root, String renderedPath) {
        if (root == null) {
            return Path.of(renderedPath);
        }
        String relative = switch (kind) {
            case LINUX -> renderedPath.replaceFirst("^/", "");
            case WINDOWS -> renderedPath.replaceFirst("^([A-Za-z]):", "$1").replaceFirst("^/", "");
        };
        return root.resolve(relative);
    }

    /** Returns {@code true} when {@code path} exists as a plain regular file or directory without following links. */
    static boolean isPlainEntryPresent(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return !PathGuards.isLinkOrReparse(attrs);
        } catch (IOException absentOrUnreadable) {
            return false;
        }
    }

    /** Returns {@code true} when {@code path} exists as a plain regular file without following links. */
    static boolean isPlainRegularFile(Path path) throws IOException {
        Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(path);
        return attrs.isPresent() && attrs.orElseThrow().isRegularFile();
    }

    private record TargetLocation(Path absolute, Path parent, String fileName) {
    }

    /**
     * Atomically writes {@code bytes} into {@code target} inside a pinned parent directory with the requested POSIX
     * mode applied before rename (no-op on ACL volumes, which inherit directory ACLs).
     */
    static void writeAtomic(Path target, byte[] bytes, String posixMode) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(posixMode, "posixMode");
        TargetLocation location = prepareTarget(target);
        try (PinnedDirectory pinned = PinnedDirectory.open(location.parent())) {
            if (pinned.isDirectory(location.fileName())) {
                throw new FileSystemException(target.toString(), null, "target is a directory");
            }
            PathGuards.readPlainIfPresent(location.absolute());
            try (TemporaryFile temp = new TemporaryFile(Files.createTempFile(
                    location.parent(), ".install-", ".tmp", FileModes.creation(location.parent(), posixMode)))) {
                temp.writeDurably(bytes);
                FileModes.apply(temp.path(), posixMode);
                pinned.verifyUnchanged();
                Files.move(temp.path(), location.absolute(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                temp.moved();
            }
        }
    }

    /**
     * Atomically streams {@code source} to {@code target} without loading the entire file into memory and without
     * calling {@code Files.copy}. Rejects symbolic links and reparse points at either source or destination.
     */
    static void copyAtomic(Path source, Path target, String posixMode) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(posixMode, "posixMode");
        PathGuards.requireNoLinkAncestors(source);
        BasicFileAttributes sourceAttrs = PathGuards.requireNotLink(source);
        if (!sourceAttrs.isRegularFile()) {
            throw new FileSystemException(source.toString(), null, "source is not a regular file");
        }
        TargetLocation location = prepareTarget(target);
        try (PinnedDirectory pinned = PinnedDirectory.open(location.parent())) {
            if (pinned.isDirectory(location.fileName())) {
                throw new FileSystemException(target.toString(), null, "target is a directory");
            }
            PathGuards.readPlainIfPresent(location.absolute());
            try (TemporaryFile temp = new TemporaryFile(Files.createTempFile(
                    location.parent(), ".install-copy-", ".tmp", FileModes.creation(location.parent(), posixMode)))) {
                try (InputStream in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                        FileChannel out = FileChannel.open(temp.path(),
                                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] buffer = new byte[COPY_BUFFER_BYTES];
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        if (read == 0) {
                            continue;
                        }
                        writeFully(out, ByteBuffer.wrap(buffer, 0, read));
                    }
                    out.force(true);
                }
                FileModes.apply(temp.path(), posixMode);
                pinned.verifyUnchanged();
                Files.move(temp.path(), location.absolute(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                temp.moved();
            }
        }
    }

    private static TargetLocation prepareTarget(Path target) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        Path fileNamePath = absolute.getFileName();
        if (parent == null || fileNamePath == null) {
            throw new FileSystemException(target.toString(), null, "target has no parent directory or file name");
        }
        String fileName = PinnedDirectory.requireChildName(fileNamePath.toString());
        Files.createDirectories(parent);
        return new TargetLocation(absolute, parent, fileName);
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.write(buffer) < 0) {
                throw new IOException("unexpected EOF while writing channel");
            }
        }
    }

    /** Reads strict {@code X.Y.Z} {@code Implementation-Version} directly from {@code jarFile}'s manifest. */
    static String readManifestVersion(Path jarFile) throws IOException {
        PathGuards.requireNoLinkAncestors(jarFile);
        BasicFileAttributes attrs = PathGuards.requireNotLink(jarFile);
        if (!attrs.isRegularFile()) {
            throw new IOException("JAR file is not a regular file: " + jarFile);
        }
        try (JarFile jar = new JarFile(jarFile.toFile(), false)) {
            Manifest manifest = jar.getManifest();
            if (manifest == null) {
                throw new IOException("JAR manifest is missing in " + jarFile);
            }
            String raw = manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            if (raw == null) {
                throw new IOException("JAR manifest has no Implementation-Version in " + jarFile);
            }
            String trimmed = raw.strip();
            var matcher = STRICT_VERSION.matcher(trimmed);
            if (!matcher.matches() || SemVer.parse(trimmed).isEmpty()) {
                throw new IOException("JAR manifest Implementation-Version is not X.Y.Z: " + jarFile);
            }
            return matcher.group(1);
        }
    }

    /** Creates an owner-only working directory (0700 on POSIX; SYSTEM, Administrators, and current user on ACL). */
    static Path createPrivateDirectory(Path directory) throws IOException {
        PathGuards.requireNoLinkAncestors(directory);
        Path normalized = directory.toAbsolutePath().normalize();
        var exposure = PrivateFolder.ensure(normalized, fileSystem -> {
            WellKnownAccounts accounts = WellKnownAccounts.host();
            var system = ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.SYSTEM, accounts);
            var administrators = ServicePrincipalAcl.principal(fileSystem, WellKnownAccount.ADMINISTRATORS, accounts);
            var current = new SystemProcessUser().current(fileSystem);
            return List.of(
                    java.nio.file.attribute.AclEntry.newBuilder()
                            .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                            .setPrincipal(system)
                            .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class))
                            .setFlags(java.nio.file.attribute.AclEntryFlag.FILE_INHERIT,
                                    java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                            .build(),
                    java.nio.file.attribute.AclEntry.newBuilder()
                            .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                            .setPrincipal(administrators)
                            .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class))
                            .setFlags(java.nio.file.attribute.AclEntryFlag.FILE_INHERIT,
                                    java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                            .build(),
                    java.nio.file.attribute.AclEntry.newBuilder()
                            .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                            .setPrincipal(current)
                            .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class))
                            .setFlags(java.nio.file.attribute.AclEntryFlag.FILE_INHERIT,
                                    java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                            .build());
        });
        if (exposure.isPresent()) {
            throw new IOException("Private directory is overly permissive: " + exposure.orElseThrow().describe());
        }
        return normalized;
    }

    /** Encodes a {@code char[]} secret as UTF-8 bytes with trailing LF into {@code target}, then wipes buffers. */
    static void writeSecretLine(Path target, char[] secret) throws IOException {
        CharBuffer chars = CharBuffer.wrap(secret);
        ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(chars);
        } catch (CharacterCodingException invalid) {
            throw new IOException("Secret cannot be encoded as UTF-8", invalid);
        }
        byte[] content = new byte[encoded.remaining() + 1];
        try {
            encoded.get(content, 0, content.length - 1);
            content[content.length - 1] = '\n';
            try (FileChannel channel = FileChannel.open(target,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                writeFully(channel, ByteBuffer.wrap(content));
                channel.force(true);
            }
        } finally {
            Arrays.fill(content, (byte) 0);
            if (encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
        }
    }

    /** Best-effort overwrite of a temporary secret file with zeros before deletion. */
    static void wipeAndDelete(Path file) throws IOException {
        try {
            Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(file);
            if (attrs.isPresent() && attrs.orElseThrow().isRegularFile()) {
                long size = attrs.orElseThrow().size();
                if (size > 0 && size <= 1024 * 1024) {
                    byte[] zeros = new byte[(int) size];
                    try (FileChannel channel = FileChannel.open(file,
                            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                        writeFully(channel, ByteBuffer.wrap(zeros));
                        channel.force(true);
                    }
                }
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Recursively removes a plain directory tree without following symbolic links or reparse points. */
    static void deleteDirectoryNoFollow(Path directory) throws IOException {
        Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(directory);
        if (attrs.isEmpty()) {
            return;
        }
        if (!attrs.orElseThrow().isDirectory()) {
            throw new FileSystemException(directory.toString(), null, "not a directory");
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                BasicFileAttributes entryAttrs = Files.readAttributes(
                        entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (PathGuards.isLinkOrReparse(entryAttrs)) {
                    throw new FileSystemException(entry.toString(), null, "refusing to delete symbolic link");
                }
                if (entryAttrs.isDirectory()) {
                    deleteDirectoryNoFollow(entry);
                } else {
                    Files.deleteIfExists(entry);
                }
            }
        }
        Files.deleteIfExists(directory);
    }
}
