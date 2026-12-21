// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileSystemException;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.TemporaryFile;
import org.veridger.cli.UsageException;
import org.veridger.files.FileModes;
import org.springframework.stereotype.Component;

/**
 * Writes rendered files below a root. Each file is written the way the secret store writes a secret: a temporary file in the
 * directory of the target, then an atomic move over the target, so a reader (systemd, the service) never sees half a
 * file and a failed write leaves the previous file as it was. The mode {@code rw-r--r--} is given when the temporary file
 * is created and explicitly applied via {@link FileModes#apply} before the atomic move so a restrictive caller {@code umask}
 * cannot strip the group or world read bits: the files hold no secret and the service users have to read them. The jars and the
 * driver of an installation are copied the same way ({@link #copy}). It is a component because it changes the file system.
 *
 * <p>Without a root a file is written at its own path, and that path has to be a path of this host: a Windows drive path on a
 * host that has no drives, or a path of the root of a Linux file system on a host that has none, is no path of the host but a
 * relative one that would be written below the working directory. {@link #ownPath} refuses it (naming the option
 * {@code platform}), and {@link #requireReachable} lets a command do that before it reads or changes anything. How a path
 * that a platform wrote into its files is put below a root is that platform's ({@link HostPaths}); this class holds no form of
 * the paths of any operating system.
 */
@Component
public final class DeployFiles {

    /** What a file that this command did not render and that is replaced is kept as. */
    public static final String BACKUP_SUFFIX = ".backup";

    /** What happened to the backup of a file that this command did not render and that is replaced: made now, or found and left as it was. */
    public enum Backup {
        /** The previous file was moved to {@code <file>.backup} by this run (the first run). */
        MOVED,
        /** The backup was there already with the same bytes as the file (a rollback copied it back): it is left as it is. */
        KEPT
    }

    /**
     * @param paths the platform that rendered the files: where its paths are on this host
     * @param root the directory the absolute paths of the files are put below (what the platform makes of them: on Windows a
     *             drive letter becomes a directory name, {@code C:/x} is {@code <root>/C/x}), or null to write each file at
     *             its own path, as an installation does
     * @param backups told the backup file of every foreign file that is replaced ({@link #BACKUP_SUFFIX}), and whether this
     *                run moved the file there or the backup was there already
     * @return the files written, in order
     * @throws UsageException INVALID_DEPLOY_VALUE naming {@code platform}, before the first file is written, when there is no
     *         root and a file has no path on this host
     * @throws FailureException DEPLOY_WRITE_FAILED naming the file and the kind of failure (for a backup that holds other bytes
     *         both files)
     */
    public List<Path> write(HostPaths paths, @Nullable Path root, List<RenderedFile> files, BiConsumer<Path, Backup> backups) {
        List<Path> targets = targets(paths, root, files);
        List<Path> written = new ArrayList<>();
        for (int index = 0; index < files.size(); index++) {
            Path target = targets.get(index);
            try {
                writeOne(target, files.get(index).content(), backups);
            } catch (BackupDiffersException e) {
                throw new FailureException(ErrorCode.DEPLOY_WRITE_FAILED, e, e.files(), e.getClass().getSimpleName());
            } catch (IOException e) {
                throw new FailureException(ErrorCode.DEPLOY_WRITE_FAILED, e, target.toString(),
                        e.getClass().getSimpleName());
            }
            written.add(target);
        }
        return written;
    }

    /**
     * As {@link #write}, for a command that reports a failure of the host itself ({@code prepare-host}: the failure of the
     * file is the {@link IOException}, which the command turns into HOST_FAILED, see {@link HostFiles#failure}).
     *
     * @throws IOException the file that could not be written, or {@link BackupDiffersException} naming the file and its backup
     */
    public List<Path> writeIntoHost(HostPaths paths, @Nullable Path root, List<RenderedFile> files, BiConsumer<Path, Backup> backups)
            throws IOException {
        List<Path> targets = targets(paths, root, files);
        for (int index = 0; index < files.size(); index++) {
            writeOne(targets.get(index), files.get(index).content(), backups);
        }
        return targets;
    }

    private List<Path> targets(HostPaths paths, @Nullable Path root, List<RenderedFile> files) {
        List<Path> targets = new ArrayList<>();
        for (RenderedFile file : files) {
            targets.add(paths.hostPath(root, file.path()));
        }
        return targets;
    }

    private void writeOne(Path target, String content, BiConsumer<Path, Backup> backups) throws IOException {
        keepForeign(target, backups);
        replace(target, out -> out.write(content.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The backup that a file that this command did not render could not be moved to, because it is there and holds other bytes: neither file is
     * changed. A refusal of its own (and no {@code FileAlreadyExistsException}), so the report of a failure names what the
     * operator has to look at: the file and its backup.
     */
    static final class BackupDiffersException extends FileSystemException {

        @Serial
        private static final long serialVersionUID = 1L;

        BackupDiffersException(Path file, Path backup) {
            super(file.toString(), backup.toString(), "the backup holds other bytes than the file");
        }

        /** Both files, as a report names them. */
        String files() {
            return getFile() + " and " + getOtherFile();
        }
    }

    /**
     * A file of that name that this command did not render (a hand-written one, the unit of an earlier installation) is moved to
     * {@code <file>.backup} before it is replaced, so the earlier installation can be put back (the rollback of the installation).
     * When the backup is already there it is never overwritten: with the same bytes as the file (the rollback of the README
     * copies the backup back and leaves it) it is the backup of this very file, so it stays as it is and the file is replaced;
     * with other bytes it is the backup of another file, the write is refused with {@link BackupDiffersException} and nothing of
     * either file is changed. A file this command rendered (it says so, {@link Text#MARKER}) is replaced as it is: every run
     * after the first finds its own file.
     */
    private void keepForeign(Path target, BiConsumer<Path, Backup> backups) throws IOException {
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                // the marker is ASCII: a one-byte decoding finds it in any text and never fails on a file of another encoding
                || Files.readString(target, StandardCharsets.ISO_8859_1).contains(Text.MARKER)) {
            return;
        }
        Path backup = target.resolveSibling(target.getFileName() + BACKUP_SUFFIX);
        Backup how;
        if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS) || Files.mismatch(target, backup) != -1) {
                throw new BackupDiffersException(target, backup);
            }
            how = Backup.KEPT;
        } else {
            // no REPLACE_EXISTING and no ATOMIC_MOVE (which may replace silently): a backup that appeared meanwhile fails the move
            Files.move(target, backup);
            how = Backup.MOVED;
        }
        backups.accept(backup, how);
    }

    /**
     * The path of a file on this host when there is no root: the path itself, which the file system of the host must call
     * absolute ({@link Path#isAbsolute}). What a platform does with a root is its own ({@link HostPaths}).
     *
     * @throws UsageException INVALID_DEPLOY_VALUE naming {@code platform} when the path is not an absolute path of this host
     *         (it is the path of the other platform)
     */
    public Path ownPath(String path) {
        try {
            Path own = Path.of(path);
            if (own.isAbsolute()) {
                return own;
            }
        } catch (InvalidPathException e) {
            throw new UsageException(ErrorCode.INVALID_DEPLOY_VALUE, e, DeployOptions.PLATFORM);
        }
        throw new UsageException(ErrorCode.INVALID_DEPLOY_VALUE, DeployOptions.PLATFORM);
    }

    /** Refuses a layout whose folders are no paths of this host (see {@link #ownPath}); nothing is read or written. */
    public void requireReachable(HostPaths paths, @Nullable Path root, DeployLayout layout) {
        paths.hostPath(root, layout.lib());
        paths.hostPath(root, layout.etc());
        paths.hostPath(root, layout.data());
        if (layout.logs() != null) {
            paths.hostPath(root, layout.logs());
        }
    }

    /**
     * Copies a file the way a rendered file is written: a temporary file in the directory of the target, mode
     * {@code rw-r--r--} (where the file system has modes), then an atomic move over the target. A jar that a running process
     * has open (Linux) keeps its old content for that process.
     */
    public void copy(Path source, Path target) throws IOException {
        replace(target, out -> {
            try (InputStream in = Files.newInputStream(source)) {
                in.transferTo(out);
            }
        });
    }

    /** What writes the content of a file. */
    @FunctionalInterface
    private interface Content {

        void writeTo(OutputStream out) throws IOException;
    }

    private void replace(Path target, Content content) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        try (TemporaryFile temp = new TemporaryFile(Files.createTempFile(directory, "..render-", ".tmp",
                FileModes.creation(directory, FileModes.WORLD_READABLE)))) {
            Path temporary = temp.path();
            try (OutputStream out = Files.newOutputStream(temporary)) {
                content.writeTo(out);
            }
            // POSIX createTempFile masks its creation mode with the caller's umask; apply the exact mode before rename.
            FileModes.apply(temporary, FileModes.WORLD_READABLE);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp.moved();
        }
    }
}
