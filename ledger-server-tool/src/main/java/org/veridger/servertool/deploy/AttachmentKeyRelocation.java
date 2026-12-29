// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.NewFile;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.files.PosixAccess;
import org.veridger.files.PrivateTemp;
import org.veridger.servertool.FolderRemoval;
import org.veridger.servertool.Utf8Text;

/**
 * The one-time move of the key folder of the attachments out of the settings folder ({@code <etc>/attachment-keys}, the default
 * before 18.2.0) to {@link DeployLayout#attachmentKeyDirectory()}. The installer and {@code prepare-host} move it before they write
 * the settings that name the new folder; the host updater, which writes no settings, also changes that one line of
 * {@code application.yaml}. A folder that {@code local.yaml} names is the owner's and is never moved.
 *
 * <p>The folder is renamed where the file system can do that atomically, which keeps every file, owner, mode and ACL. Across
 * volumes it is copied into a staging folder beside the new one, which takes the new name only when every file of it is the same
 * as its original, and only then are the originals removed. A move that fails leaves the old folder as it was. Both folders at
 * once are refused: which of them holds the keys is not guessed, and no key file is ever replaced. A host update that stopped
 * after the move and before the line of {@code application.yaml} was changed changes that line when it runs again.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AttachmentKeyRelocation {

    private static final String STAGING_SUFFIX = ".moving";
    private static final String APPLICATION_YAML = "application.yaml";
    private static final String LOCAL_YAML = "local.yaml";
    private static final String KEY_DIRECTORY = "ledger.attachments.key-directory";
    /** The other spelling that Spring Boot binds to the same setting. */
    private static final String KEY_DIRECTORY_CAMEL = "ledger.attachments.keyDirectory";

    /** The changes of the file system, so that a test can make one of them fail. */
    interface FileOps {

        FileOps SYSTEM = new FileOps() {
        };

        default void rename(Path from, Path to) throws IOException {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        }

        /** A new staging folder in {@code above}, private to its owner from its first moment. */
        default Path staging(Path above, String prefix) throws IOException {
            return PrivateTemp.directory(above, prefix);
        }

        /**
         * Writes {@code target}, which has to be free, as the bytes of {@code source}: a temporary file of the folder that takes
         * the name only when it is whole and flushed. Where there are POSIX permissions it has the owner, group and mode of the
         * source from the start.
         */
        default void copy(Path source, Path target) throws IOException {
            NewFile protection = FileKind.of(source) == FileKind.POSIX ? NewFile.like(PosixAccess.read(source))
                    : NewFile.of(NewFileMode.PRIVATE);
            try (PinnedDirectory folder = PinnedDirectory.open(source.getParent())) {
                HostDatabaseUpdate.writePinned(target.getParent(), target.getFileName().toString(),
                        protection.over(NewFile.Existing.NOTHING),
                        out -> folder.copyTo(source.getFileName().toString(), Long.MAX_VALUE, out));
            }
        }

        default void delete(Path path) throws IOException {
            Files.delete(path);
        }
    }

    /** Puts a move back, for a run that fails after it. */
    @FunctionalInterface
    public interface Reversal {
        void run() throws IOException;
    }

    /** A move that was made: from where, to where, and how to take it back. */
    public record Moved(Path from, Path to, Reversal reversal) {

        public void undo() throws IOException {
            reversal.run();
        }
    }

    /**
     * Moves the key folder of the settings folder {@code etc} to {@code target}; for a run that writes the settings afterward.
     * Empty when there is no such folder (a new installation, or an earlier run moved it) or when {@code local.yaml} names a key
     * folder.
     *
     * @throws IOException when both folders exist, or the folder cannot be moved; the old folder is then as it was
     */
    public static Optional<Moved> relocate(Path etc, Path target) throws IOException {
        return relocate(etc, target, FileOps.SYSTEM);
    }

    static Optional<Moved> relocate(Path etc, Path target, FileOps files) throws IOException {
        Path former = etc.resolve(DeployLayout.ATTACHMENT_KEYS);
        if (!Files.exists(former, LinkOption.NOFOLLOW_LINKS) || Objects.equals(former, target)
                || namedByTheOwner(etc)) {
            return Optional.empty();
        }
        move(former, target, files);
        return Optional.of(new Moved(former, target, () -> move(target, former, files)));
    }

    /**
     * The move during a host update of the instance {@code name}: only for the standard layout of this host, and only while
     * {@code application.yaml} names the former folder as the installer wrote it. That line is changed with the move.
     */
    public static Optional<Moved> relocateOnUpdate(String name, Path etc) throws IOException {
        Path target;
        if (FileKind.of(etc) == FileKind.POSIX) {
            DeployLayout layout = DeployLayout.linux(name);
            if (!Objects.equals(etc, Path.of(layout.etc()))) {
                return Optional.empty();
            }
            target = Path.of(layout.attachmentKeyDirectory());
        } else {
            Path home = etc.getParent();
            if (home == null || !Objects.equals(etc.getFileName(), Path.of("etc"))) {
                return Optional.empty();
            }
            target = home.resolve(DeployLayout.ATTACHMENT_KEYS);
        }
        return relocateAndRepoint(etc, target);
    }

    static Optional<Moved> relocateAndRepoint(Path etc, Path target) throws IOException {
        Path settings = etc.resolve(APPLICATION_YAML);
        if (!Files.isRegularFile(settings, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        String text = Utf8Text.decode(PathGuards.readPlainFile(settings, HostDatabaseUpdate.MAX_SETTINGS_BYTES),
                APPLICATION_YAML);
        String formerLine = keyDirectoryLine(etc.resolve(DeployLayout.ATTACHMENT_KEYS));
        if (!text.contains(formerLine)) {
            return Optional.empty();
        }
        Optional<Moved> moved = relocate(etc, target);
        if (moved.isEmpty()) {
            moved = movedEarlier(etc, target);
        }
        if (moved.isEmpty()) {
            return moved;
        }
        Moved keys = moved.orElseThrow();
        try {
            write(settings, text.replace(formerLine, keyDirectoryLine(target)));
        } catch (IOException failure) {
            try {
                keys.undo();
            } catch (IOException undo) {
                failure.addSuppressed(undo);
            }
            throw failure;
        }
        // the settings name the former folder again before the keys go back to it: a stop in between leaves the keys at the new
        // place and settings that name the former one, which the next run takes for an earlier move and names again; the other
        // order would leave settings that name an empty folder, which no run repairs
        return Optional.of(new Moved(keys.from(), keys.to(), () -> {
            write(settings, text);
            keys.undo();
        }));
    }

    /**
     * The move that an earlier run made and did not put into the settings: the former folder is gone and {@code target} holds key
     * files. Empty when there is no such move, or when {@code local.yaml} names a key folder.
     */
    private static Optional<Moved> movedEarlier(Path etc, Path target) throws IOException {
        Path former = etc.resolve(DeployLayout.ATTACHMENT_KEYS);
        if (Files.exists(former, LinkOption.NOFOLLOW_LINKS) || Objects.equals(former, target) || namedByTheOwner(etc)) {
            return Optional.empty();
        }
        // the keys are taken only from a plain folder below plain folders; a link there, which a junction is too, is refused
        PathGuards.requireNoLinkAncestors(target);
        if (!PathGuards.readPlainIfPresent(target).map(BasicFileAttributes::isDirectory).orElse(false) || keyFiles(target).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Moved(former, target, () -> move(target, former, FileOps.SYSTEM)));
    }

    /** The line of the shared settings that names the key folder ({@link ServiceSettings#shared}). */
    private static String keyDirectoryLine(Path folder) {
        return "key-directory: " + Text.quoted(folder.toString().replace('\\', '/'));
    }

    private static boolean namedByTheOwner(Path etc) throws IOException {
        return !HostDatabaseUpdate.readSettingsProperties(etc, List.of(LOCAL_YAML),
                List.of(KEY_DIRECTORY, KEY_DIRECTORY_CAMEL)).isEmpty();
    }

    /** Replaces a settings file, which keeps its owner and mode; with ACLs it takes the rights that the folder gives. */
    private static void write(Path file, String content) throws IOException {
        NewFile protection = FileKind.of(file) == FileKind.POSIX ? NewFile.like(PosixAccess.read(file))
                : NewFile.of(NewFileMode.PRIVATE);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        HostDatabaseUpdate.writePinned(file.getParent(), file.getFileName().toString(), protection, out -> out.write(bytes));
    }

    private static void move(Path from, Path to, FileOps files) throws IOException {
        PathGuards.requirePlainDirectories(from, true);
        // the new place and every folder above it are plain folders or missing: no link leads the keys elsewhere
        PathGuards.requirePlainDirectories(to, false);
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException("Both " + from + " and " + to + " hold attachment keys or were made for them, so "
                    + "nothing was moved. Compare the files, keep one folder with every key at the place that the settings name, "
                    + "remove the other one and run the update again.");
        }
        // below a staging root nothing has made the folders above the new place yet; on a host they are there
        Path above = to.toAbsolutePath().getParent();
        if (above != null && !Files.isDirectory(above, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(above);
            PathGuards.requirePlainDirectories(above, true);
        }
        try {
            files.rename(from, to);
        } catch (AtomicMoveNotSupportedException otherVolume) {
            copyAndRemove(from, to, files);
        }
    }

    private static void copyAndRemove(Path from, Path to, FileOps files) throws IOException {
        Path above = Objects.requireNonNull(to.toAbsolutePath().getParent());
        String prefix = to.getFileName() + STAGING_SUFFIX;
        // what an interrupted run left: a part of a copy, the originals of which are all still in place
        removeStaging(above, prefix);
        List<Path> originals = keyFiles(from);
        // private to its owner from its first moment, so no key is ever in a folder that others may read
        Path staging = files.staging(above, prefix);
        try {
            protectLike(from, staging);
            for (Path original : originals) {
                copyVerified(original, staging.resolve(original.getFileName()), files);
            }
            files.rename(staging, to);
        } catch (IOException failure) {
            try {
                FolderRemoval.remove(staging);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        try {
            for (Path original : originals) {
                files.delete(original);
            }
            files.delete(from);
        } catch (IOException failure) {
            try {
                for (Path copy : keyFiles(to)) {
                    Path original = from.resolve(copy.getFileName());
                    if (!Files.exists(original, LinkOption.NOFOLLOW_LINKS)) {
                        copyVerified(copy, original, files);
                    }
                }
                FolderRemoval.remove(to);
            } catch (IOException restore) {
                failure.addSuppressed(restore);
                throw new IOException("The attachment keys could not be removed from " + from + " and it could not be restored; "
                        + to + " holds a complete copy of them", failure);
            }
            throw failure;
        }
    }

    /** Removes the staging folders of earlier runs, whose names begin with {@code prefix}. */
    private static void removeStaging(Path above, String prefix) throws IOException {
        List<Path> left = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(above, prefix + "*")) {
            entries.forEach(left::add);
        }
        for (Path staging : left) {
            FolderRemoval.remove(staging);
        }
    }

    /** The files of a key folder, which holds nothing but plain files. */
    private static List<Path> keyFiles(Path folder) throws IOException {
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            for (Path entry : entries) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Not a plain file in the folder of the attachment keys: " + entry);
                }
                found.add(entry);
            }
        }
        return found;
    }

    private static void copyVerified(Path source, Path target, FileOps files) throws IOException {
        files.copy(source, target);
        protectLike(source, target);
        if (Files.mismatch(source, target) != -1L) {
            throw new IOException("The copy of the attachment key " + source.getFileName() + " differs from the original");
        }
    }

    /** The owner, group and mode, or the ACL, of {@code source}. */
    private static void protectLike(Path source, Path target) throws IOException {
        if (FileKind.of(source) == FileKind.POSIX) {
            PosixAccess.restore(target, PosixAccess.read(source));
        } else {
            AclAccess.set(target, AclAccess.read(source));
        }
    }
}
