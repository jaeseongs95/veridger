// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.veridger.admin.app.LedgerAdminProperties;

/**
 * File-backed {@link UpdateQueue} inside the admin web's writable settings directory ({@code ledger.admin.update.directory}).
 * Refuses symbolic links and reparse points (including directory junctions) at every ancestor and child segment, verifies
 * canonical resolution via {@link Path#toRealPath}, and writes {@code request.properties} atomically via temporary rename so
 * the external host updater never observes a half-written request.
 */
@Component
public final class FileUpdateQueue implements UpdateQueue {

    private static final Logger LOG = LoggerFactory.getLogger(FileUpdateQueue.class);
    private static final String REQUEST_FILE = "request.properties";
    private static final String STATUS_FILE = "status.properties";
    private static final String STAGED_DIR = "staged";
    private static final String SHA256SUMS = "SHA256SUMS";
    private static final long MAX_STATE_FILE_BYTES = 64L * 1024L;

    private final Path directory;

    public FileUpdateQueue(LedgerAdminProperties properties) {
        this.directory = properties.update().directory().toAbsolutePath().normalize();
    }

    /**
     * What one state file holds: nothing ({@link #ABSENT}), its properties, or a content that cannot be read
     * ({@link #UNREADABLE}: not a plain file, outside the update directory, too large, unreadable or malformed).
     */
    private record StateFile(@Nullable Properties values, boolean readable) {
        static final StateFile ABSENT = new StateFile(null, true);
        static final StateFile UNREADABLE = new StateFile(null, false);
    }

    /**
     * The state recorded in the update directory. Only a directory or a state file that does not exist means that nothing
     * was recorded ({@code IDLE}); a directory or a state file that is there but cannot be read, or a status without a
     * state of this version, is {@code UNKNOWN}, never a default that would let an update start.
     */
    @Override
    public UpdateStatus readStatus() {
        Path realDirectory;
        try {
            if (!exists(directory)) {
                return UpdateStatus.idle();
            }
            if (notPlainDirectory(directory) || hasLinkOrReparseAncestor(directory)) {
                LOG.warn("refusing update directory {} that is not a plain directory", directory.getFileName());
                return UpdateStatus.unknown();
            }
            realDirectory = requireCanonicalDirectChild(directory);
        } catch (IOException unreadable) {
            LOG.warn("could not verify update directory {}", directory.getFileName(), unreadable);
            return UpdateStatus.unknown();
        }
        StateFile request = readStateFile(directory.resolve(REQUEST_FILE), realDirectory);
        if (!request.readable()) {
            return UpdateStatus.unknown();
        }
        Properties requested = request.values();
        if (requested != null) {
            return new UpdateStatus(UpdateStatus.State.PENDING, requested.getProperty("targetVersion", ""),
                    requested.getProperty("requestedAt", ""), "");
        }
        StateFile status = readStateFile(directory.resolve(STATUS_FILE), realDirectory);
        if (!status.readable()) {
            return UpdateStatus.unknown();
        }
        Properties recorded = status.values();
        if (recorded == null) {
            return UpdateStatus.idle();
        }
        return new UpdateStatus(UpdateStatus.State.parse(recorded.getProperty("state")),
                recorded.getProperty("targetVersion", ""), recorded.getProperty("updatedAt", ""),
                recorded.getProperty("detail", ""));
    }

    @Override
    public Path createVerificationDirectory() throws IOException {
        Path realDirectory = ensurePlainUpdateDirectory();
        Path verifyDir = directory.resolve(".verify-" + UUID.randomUUID());
        rejectLinkOrReparse(verifyDir);
        Path created = Files.createDirectory(verifyDir);
        requirePlainChildDirectory(realDirectory, created, "verification");
        return created;
    }

    @Override
    public void stageAndRequest(ReleaseInfo release, Map<String, Path> verifiedJars, Map<String, String> sha256ByName,
            String sha256SumsContent, String requestedBy, Instant requestedAt) throws IOException {
        Path realDirectory = ensurePlainUpdateDirectory();
        Path requestTarget = directory.resolve(REQUEST_FILE);
        rejectLinkOrReparse(requestTarget);
        if (Files.exists(requestTarget, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("an update request is already pending");
        }
        Path staged = directory.resolve(STAGED_DIR);
        rejectLinkOrReparse(staged);
        Files.createDirectories(staged);
        Path realStaged = requirePlainChildDirectory(realDirectory, staged, "staged");

        for (Map.Entry<String, Path> entry : verifiedJars.entrySet()) {
            Path destination = staged.resolve(entry.getKey()).normalize();
            if (!Objects.equals(destination.getParent(), staged)) {
                throw new IOException("staged artifact path escaped staging directory");
            }
            rejectLinkOrReparse(destination);
            Path jarTmp = staged.resolve(entry.getKey() + ".tmp");
            rejectLinkOrReparse(jarTmp);
            Files.copy(entry.getValue(), jarTmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(jarTmp, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            if (!Objects.equals(destination.toRealPath(), realStaged.resolve(destination.getFileName()))) {
                throw new IOException("staged artifact resolved outside staging directory");
            }
        }

        Path sumsTarget = staged.resolve(SHA256SUMS);
        rejectLinkOrReparse(sumsTarget);
        Path sumsTmp = staged.resolve(SHA256SUMS + ".tmp");
        rejectLinkOrReparse(sumsTmp);
        writeUtf8NoFollow(sumsTmp, sha256SumsContent);
        Files.move(sumsTmp, sumsTarget, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

        Properties request = new Properties();
        request.setProperty("targetVersion", release.version().text());
        request.setProperty("tagName", release.tagName());
        request.setProperty("requestedBy", requestedBy);
        request.setProperty("requestedAt", requestedAt.toString());
        for (Map.Entry<String, String> entry : sha256ByName.entrySet()) {
            request.setProperty("sha256." + entry.getKey(), entry.getValue());
        }

        Path requestTmp = directory.resolve(REQUEST_FILE + ".tmp");
        rejectLinkOrReparse(requestTmp);
        try (Writer writer = Files.newBufferedWriter(requestTmp, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) {
            request.store(writer, "Veridger staged update request");
        }
        Files.move(requestTmp, requestTarget, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private Path ensurePlainUpdateDirectory() throws IOException {
        rejectAncestorLinks(directory);
        rejectLinkOrReparse(directory);
        Files.createDirectories(directory);
        rejectAncestorLinks(directory);
        if (notPlainDirectory(directory)) {
            throw new IOException("update directory is not a real directory");
        }
        return requireCanonicalDirectChild(directory);
    }

    private static Path requireCanonicalDirectChild(Path path) throws IOException {
        Path real = path.toRealPath();
        Path parent = path.getParent();
        if (parent != null && !Objects.equals(real, parent.toRealPath().resolve(path.getFileName()))) {
            throw new IOException("refusing symbolic link or reparse point in update directory: " + path.getFileName());
        }
        return real;
    }

    private static Path requirePlainChildDirectory(Path realParent, Path child, String label) throws IOException {
        rejectLinkOrReparse(child);
        if (notPlainDirectory(child)) {
            throw new IOException(label + " directory is not a real directory");
        }
        Path realChild = child.toRealPath();
        if (!Objects.equals(realChild, realParent.resolve(child.getFileName()))) {
            throw new IOException(label + " directory resolved outside update directory");
        }
        return realChild;
    }

    /**
     * Reads one state file of the update directory. A file that does not exist, or that disappears while it is read (the
     * host updater consumed it), is {@link StateFile#ABSENT}; any other failure is {@link StateFile#UNREADABLE}.
     */
    private static StateFile readStateFile(Path file, Path realDirectory) {
        try {
            if (notPlainRegularFile(file)) {
                LOG.warn("refusing update state file {} that is not a plain file", file.getFileName());
                return StateFile.UNREADABLE;
            }
            if (!Objects.equals(file.toRealPath(), realDirectory.resolve(file.getFileName()))) {
                LOG.warn("refusing update state file {} that resolves outside the update directory", file.getFileName());
                return StateFile.UNREADABLE;
            }
            return new StateFile(loadProperties(file), true);
        } catch (NoSuchFileException missing) {
            return StateFile.ABSENT;
        } catch (IOException | IllegalArgumentException unreadable) {
            LOG.warn("could not read update state file {}", file.getFileName(), unreadable);
            return StateFile.UNREADABLE;
        }
    }

    /** Whether anything (a link included, followed or not) is at {@code path}. */
    private static boolean exists(Path path) throws IOException {
        try {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private static boolean hasLinkOrReparseAncestor(Path path) throws IOException {
        for (Path cursor = path.getParent(); cursor != null; cursor = cursor.getParent()) {
            if (isLinkOrReparse(cursor)) {
                return true;
            }
        }
        return false;
    }

    private static void rejectAncestorLinks(Path path) throws IOException {
        if (hasLinkOrReparseAncestor(path)) {
            throw new IOException("refusing symbolic link or reparse point ancestor for update directory");
        }
    }

    private static boolean isLinkOrReparse(Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return attributes.isSymbolicLink() || attributes.isOther();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    /** Whether {@code path} is anything but a plain directory: missing, a link, a reparse point or not a directory. */
    private static boolean notPlainDirectory(Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return !attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther();
        } catch (NoSuchFileException missing) {
            return true;
        }
    }

    /**
     * Whether {@code path} is anything but a plain file: a link, a reparse point or not a regular file.
     *
     * @throws NoSuchFileException when nothing is at {@code path}
     */
    private static boolean notPlainRegularFile(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return !attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther();
    }

    private static void rejectLinkOrReparse(Path path) throws IOException {
        if (isLinkOrReparse(path)) {
            throw new IOException("refusing symbolic link or reparse point in update directory: " + path.getFileName());
        }
    }

    private static void writeUtf8NoFollow(Path file, String text) throws IOException {
        // Files.writeString writes every byte (UTF-8); NOFOLLOW_LINKS is an open option of it as well
        Files.writeString(file, text, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * The properties of a state file that was checked to be a plain file in the update directory.
     *
     * @throws IOException when it is larger than {@link #MAX_STATE_FILE_BYTES}, cannot be read or is not UTF-8
     * @throws IllegalArgumentException when it is not in the format of {@link Properties#load(Reader)}
     */
    private static Properties loadProperties(Path file) throws IOException {
        String raw;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size > MAX_STATE_FILE_BYTES) {
                throw new IOException("update state file " + file.getFileName() + " is larger than "
                        + MAX_STATE_FILE_BYTES + " bytes");
            }
            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            // read until the end of the file or the validated size
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    break;
                }
            }
            buffer.flip();
            raw = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(buffer).toString();
        }
        if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
            raw = raw.substring(1);
        }
        Properties parsed = new Properties();
        try (Reader reader = new StringReader(raw)) {
            parsed.load(reader);
        }
        return parsed;
    }
}
