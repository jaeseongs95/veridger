// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The copy of the resident program that actually runs. The running program keeps its jar open, and an open jar cannot be
 * replaced or deleted on every file system the product supports; run from the plugin folder it would block the update or the
 * removal of the plugin. So the client copies the file to a folder of its own,
 * {@code <home>/.veridger/resident-runtime/<build>/}, and starts the program from the copy. There is one copy per build,
 * shared by the programs of every key folder; a copy is made once, into a file of its own that is moved into place in one step,
 * so a copy that exists is complete.
 */
public final class ResidentRuntime {

    private static final String FOLDER = "resident-runtime";
    private static final long REMOVE_FIRST_WAIT_MILLIS = 5;
    private static final long REMOVE_LONGEST_WAIT_MILLIS = 50;
    static final long REMOVE_WAIT_LIMIT_MILLIS = 1_000;

    private final Path root;
    private final OwnerOnlyFiles files;
    private final Ticker ticker;
    private final long removeWaitLimitMillis;

    public ResidentRuntime(Path home, OwnerOnlyFiles files) {
        this(home, files, Ticker.SYSTEM, REMOVE_WAIT_LIMIT_MILLIS);
    }

    ResidentRuntime(Path home, OwnerOnlyFiles files, Ticker ticker) {
        this(home, files, ticker, REMOVE_WAIT_LIMIT_MILLIS);
    }

    ResidentRuntime(Path home, OwnerOnlyFiles files, Ticker ticker, long removeWaitLimitMillis) {
        this.root = home.resolve(".veridger").resolve(FOLDER);
        this.files = files;
        this.ticker = ticker;
        this.removeWaitLimitMillis = removeWaitLimitMillis;
    }

    /** The copy of the program of this build; made now if it does not exist. */
    public Path install(ResidentJar jar) throws IOException {
        rejectLinkOrReparse(root);
        Path folder = root.resolve(jar.build());
        rejectLinkOrReparse(folder);
        Path copy = folder.resolve(ResidentJar.FILE_NAME);
        if (isPlainRegularFile(copy)) {
            return copy;
        }
        rejectLinkOrReparse(copy);
        files.createDirectories(folder);
        Path partial = folder
                .resolve(ResidentJar.FILE_NAME + ".tmp-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        try {
            Files.copy(jar.file(), partial);
            Files.move(partial, copy, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            Files.deleteIfExists(partial);
            if (isPlainRegularFile(copy)) {
                // another client made the copy first: it is complete, because it was moved into place in one step
                return copy;
            }
            throw failure;
        }
        return copy;
    }

    /**
     * Removes the copies of other builds, as far as nobody holds them (a running program of an older build keeps its copy; that
     * one stays until the next start). Returns how many copies could not be removed.
     */
    public int pruneOtherBuilds(String keepBuild) throws IOException {
        if (!isPlainDirectory(root)) {
            return 0;
        }
        int kept = 0;
        try (DirectoryStream<Path> builds = Files.newDirectoryStream(root)) {
            for (Path build : builds) {
                if (!Objects.equals(keepBuild, build.getFileName().toString()) && !remove(build)) {
                    kept++;
                }
            }
        }
        return kept;
    }

    private boolean remove(Path build) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(build);
        if (attributes == null) {
            return true;
        }
        if (attributes.isSymbolicLink() || attributes.isOther() || !attributes.isDirectory()) {
            return deleteWithBackoff(build);
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(build)) {
            for (Path entry : entries) {
                if (!deleteWithBackoff(entry)) {
                    return false;
                }
            }
        } catch (IOException unreadable) {
            return false;
        }
        return deleteWithBackoff(build);
    }

    /**
     * Deletes {@code path} using pure Java NIO with short exponential backoff when an ending process briefly keeps a file handle
     * open after exit (matching {@link AddressFile} replacement semantics without native Win32 handle polling).
     */
    private boolean deleteWithBackoff(Path path) {
        long waited = 0;
        long wait = REMOVE_FIRST_WAIT_MILLIS;
        while (true) {
            try {
                Files.deleteIfExists(path);
                return true;
            } catch (DirectoryNotEmptyException nonEmpty) {
                return false;
            } catch (IOException inUse) {
                long pause = Math.min(wait, removeWaitLimitMillis - waited);
                if (pause <= 0) {
                    return false;
                }
                try {
                    ticker.sleep(pause);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                waited += pause;
                wait = Math.min(wait * 2, REMOVE_LONGEST_WAIT_MILLIS);
            }
        }
    }

    private static boolean isPlainRegularFile(Path path) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(path);
        return attributes != null && attributes.isRegularFile()
                && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    private static boolean isPlainDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(path);
        return attributes != null && attributes.isDirectory()
                && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    private static void rejectLinkOrReparse(Path path) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(path);
        if (attributes != null && (attributes.isSymbolicLink() || attributes.isOther())) {
            throw new FileSystemException(path.toString(), null, "symbolic link or reparse point");
        }
    }

    private static @Nullable BasicFileAttributes readAttributesIfPresent(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }
}
