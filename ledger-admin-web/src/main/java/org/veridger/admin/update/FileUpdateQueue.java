// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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

    @Override
    public UpdateStatus readStatus() {
        Path realDirectory;
        try {
            if (!isPlainDirectory(directory) || hasLinkOrReparseAncestor(directory)) {
                return UpdateStatus.idle();
            }
            realDirectory = requireCanonicalDirectChild(directory);
        } catch (IOException unreadable) {
            LOG.warn("could not verify update directory {}", directory.getFileName(), unreadable);
            return UpdateStatus.idle();
        }
        Path request = directory.resolve(REQUEST_FILE);
        if (isSafeStateFile(request, realDirectory)) {
            Properties props = loadProperties(request);
            return new UpdateStatus(UpdateStatus.State.PENDING, props.getProperty("targetVersion", ""),
                    props.getProperty("requestedAt", ""), "");
        }
        Path status = directory.resolve(STATUS_FILE);
        if (isSafeStateFile(status, realDirectory)) {
            Properties props = loadProperties(status);
            UpdateStatus.State state = parseState(props.getProperty("state", "IDLE"));
            return new UpdateStatus(state, props.getProperty("targetVersion", ""),
                    props.getProperty("updatedAt", ""), props.getProperty("detail", ""));
        }
        return UpdateStatus.idle();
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
        if (!isPlainDirectory(directory)) {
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
        if (!isPlainDirectory(child)) {
            throw new IOException(label + " directory is not a real directory");
        }
        Path realChild = child.toRealPath();
        if (!Objects.equals(realChild, realParent.resolve(child.getFileName()))) {
            throw new IOException(label + " directory resolved outside update directory");
        }
        return realChild;
    }

    private static boolean isSafeStateFile(Path file, Path realDirectory) {
        try {
            if (!isPlainRegularFile(file)) {
                return false;
            }
            return Objects.equals(file.toRealPath(), realDirectory.resolve(file.getFileName()));
        } catch (IOException unreadable) {
            LOG.warn("could not verify update state file {}", file.getFileName(), unreadable);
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

    private static boolean isPlainDirectory(Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private static boolean isPlainRegularFile(Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return attributes.isRegularFile() && !attributes.isSymbolicLink() && !attributes.isOther();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private static void rejectLinkOrReparse(Path path) throws IOException {
        if (isLinkOrReparse(path)) {
            throw new IOException("refusing symbolic link or reparse point in update directory: " + path.getFileName());
        }
    }

    private static void writeUtf8NoFollow(Path file, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }
    }

    private static Properties loadProperties(Path file) {
        try {
            if (!isPlainRegularFile(file) || Files.size(file) > MAX_STATE_FILE_BYTES) {
                LOG.warn("refusing oversized or non-regular update state file {}", file.getFileName());
                return new Properties();
            }
            String raw;
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                long size = channel.size();
                if (size < 0 || size > MAX_STATE_FILE_BYTES) {
                    LOG.warn("refusing oversized update state file {}", file.getFileName());
                    return new Properties();
                }
                ByteBuffer buffer = ByteBuffer.allocate((int) size);
                while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                    // Read until EOF or the validated size.
                }
                buffer.flip();
                raw = StandardCharsets.UTF_8.decode(buffer).toString();
            }
            if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            Properties parsed = new Properties();
            try (Reader reader = new java.io.StringReader(raw)) {
                parsed.load(reader);
            }
            return parsed;
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("could not read update state file {}", file.getFileName(), e);
            return new Properties();
        }
    }

    private static UpdateStatus.State parseState(String raw) {
        if ("PENDING".equals(raw)) {
            return UpdateStatus.State.PENDING;
        }
        if ("SUCCEEDED".equals(raw)) {
            return UpdateStatus.State.SUCCEEDED;
        }
        if ("ROLLED_BACK".equals(raw)) {
            return UpdateStatus.State.ROLLED_BACK;
        }
        if ("RECOVERY_REQUIRED".equals(raw)) {
            return UpdateStatus.State.RECOVERY_REQUIRED;
        }
        if ("FAILED".equals(raw)) {
            return UpdateStatus.State.FAILED;
        }
        return UpdateStatus.State.IDLE;
    }
}
