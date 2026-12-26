// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.IOException;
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
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PrivateFolder;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.release.SemVer;
import org.veridger.commandline.SystemProcessUser;

/**
 * Shared safe file operations for the server installer: pinned-directory atomic writes and streaming copies (never
 * overwriting through symlinks or junctions), strict manifest version extraction without external Python/PowerShell,
 * private folder creation, and symlink-safe recursive cleanup.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class InstallFiles {

    private static final Pattern STRICT_VERSION = Pattern.compile("^([0-9]+\\.[0-9]+\\.[0-9]+)$");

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

    /** Returns {@code true} when {@code path} exists as a plain regular file without following links. */
    static boolean isPlainRegularFile(Path path) throws IOException {
        Optional<BasicFileAttributes> attrs = PathGuards.readPlainIfPresent(path);
        return attrs.isPresent() && attrs.orElseThrow().isRegularFile();
    }

    private record TargetLocation(Path parent, String fileName) {
    }

    /** Replaces {@code target} by {@code bytes}, which everybody can read whatever the umask is. */
    static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        writeAtomic(target, NewFile.of(NewFileMode.WORLD_READABLE), out -> out.write(bytes));
    }

    /**
     * Replaces {@code target} by {@code content} through its pinned folder ({@link PinnedDirectory#writeAtomic}), which is made when
     * it is missing. The owner, the group and the mode are those of {@code file} before the new file has the name; on a failure
     * {@code target} stays as it was.
     */
    static void writeAtomic(Path target, NewFile file, PinnedDirectory.Content content) throws IOException {
        Objects.requireNonNull(target, "target");
        TargetLocation location = prepareTarget(target);
        try (PinnedDirectory pinned = PinnedDirectory.open(location.parent())) {
            if (pinned.isDirectory(location.fileName())) {
                throw new FileSystemException(target.toString(), null, "target is a directory");
            }
            pinned.writeAtomic(location.fileName(), file, content);
        }
    }

    /**
     * Replaces {@code target} by a copy of {@code source}, which is not held in memory. The source is read through its own pinned
     * folder, so a link is refused there as it is at the target.
     */
    static void copyAtomic(Path source, Path target, NewFile file) throws IOException {
        Path absolute = Objects.requireNonNull(source, "source").toAbsolutePath();
        Path folder = absolute.getParent();
        if (folder == null) {
            throw new FileSystemException(source.toString(), null, "source is not a regular file");
        }
        try (PinnedDirectory from = PinnedDirectory.open(folder)) {
            writeAtomic(target, file, out -> from.copyTo(absolute.getFileName().toString(), Long.MAX_VALUE, out));
        }
    }

    static void copyAtomic(Path source, Path target, NewFileMode mode) throws IOException {
        copyAtomic(source, target, NewFile.of(mode));
    }

    /** The place of {@code target}, its folder made when it is missing: never below a link, which is looked for first. */
    private static TargetLocation prepareTarget(Path target) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        Path fileNamePath = absolute.getFileName();
        if (parent == null || fileNamePath == null) {
            throw new FileSystemException(target.toString(), null, "target has no parent directory or file name");
        }
        String fileName = PinnedDirectory.requireChildName(fileNamePath.toString());
        PathGuards.requirePlainDirectories(parent, false);
        Files.createDirectories(parent);
        return new TargetLocation(parent, fileName);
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
            var current = SystemProcessUser.create().current(fileSystem);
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

    /**
     * Best-effort overwrite of a temporary secret file with zeros before deletion. Neither is done through a link or a junction
     * that has taken the place of a folder above it since.
     */
    static void wipeAndDelete(Path file) throws IOException {
        PathGuards.requireNoLinkAncestors(file);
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
            PinnedDirectory.discard(file);
        }
    }

    /** Recursively removes a plain directory tree without following symbolic links or reparse points, in it or above it. */
    static void deleteDirectoryNoFollow(Path directory) throws IOException {
        PathGuards.requireNoLinkAncestors(directory);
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
                    PinnedDirectory.discard(entry);
                }
            }
        }
        PinnedDirectory.discard(directory);
    }
}
