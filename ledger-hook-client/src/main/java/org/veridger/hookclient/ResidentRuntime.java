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
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.files.OwnedPath;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;

/**
 * The copy of the resident program that actually runs. The running program keeps its jar open, and an open jar cannot be
 * replaced or deleted on every file system the product supports; run from the plugin folder it would block the update or the
 * removal of the plugin. So the client copies the file to a folder of its own,
 * {@code <home>/.veridger/resident-runtime/<build>/}, and starts the program from the copy. There is one copy per build,
 * shared by the programs of every key folder; a copy is made once, into a file of its own that is moved into place in one step,
 * so a copy that exists is complete. No copy is started before it is found to be the account's own, in folders that no other
 * account can change, and byte for byte the file it is a copy of.
 */
public final class ResidentRuntime {

    private static final String FOLDER = "resident-runtime";
    private static final long REMOVE_FIRST_WAIT_MILLIS = 5;
    private static final long REMOVE_LONGEST_WAIT_MILLIS = 50;
    private static final long REMOVE_WAIT_LIMIT_MILLIS = 1_000;

    private final Path home;
    private final Path root;
    private final OwnerOnlyFiles files;
    private final Ticker ticker;

    ResidentRuntime(Path home, OwnerOnlyFiles files, Ticker ticker) {
        this.home = home;
        this.root = home.resolve(".veridger").resolve(FOLDER);
        this.files = files;
        this.ticker = ticker;
    }

    /**
     * The copy of the program of this build; made now if it does not exist.
     *
     * @throws IOException when the copy or a folder of it is not the account's own ({@link OwnedPath}), or the copy is another
     *         program than the file next to the client
     */
    public Path install(ResidentJar jar) throws IOException {
        Path folder = root.resolve(jar.build());
        Path copy = folder.resolve(ResidentJar.FILE_NAME);
        files.createDirectoriesBelow(home, folder);
        if (!Files.exists(copy, LinkOption.NOFOLLOW_LINKS)) {
            create(jar, copy);
        }
        OwnedPath.require(copy);
        if (Files.mismatch(jar.file(), copy) >= 0) {
            throw new FileSystemException(copy.toString(), null, "it is not the program of this version; remove the file and try again");
        }
        return copy;
    }

    private void create(ResidentJar jar, Path copy) throws IOException {
        Path partial = PinnedDirectory.real(copy)
                .resolveSibling(ResidentJar.FILE_NAME + ".tmp-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        try {
            files.copyNew(jar.file(), partial);
            // without ATOMIC_MOVE, which would replace the copy that another client made and may run already
            Files.move(partial, copy);
        } catch (IOException failure) {
            try {
                PinnedDirectory.discard(partial);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            // another client may have made the copy first: it is complete, because it was moved into place in one step
            if (!Files.exists(copy, LinkOption.NOFOLLOW_LINKS)) {
                throw failure;
            }
        }
    }

    /**
     * Removes the copies of other builds, as far as nobody holds them (a running program of an older build keeps its copy; that
     * one stays until the next start). Returns how many copies could not be removed.
     */
    public int pruneOtherBuilds(String keepBuild) throws IOException {
        if (notPlainDirectory(root.getParent()) || notPlainDirectory(root)) {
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
        if (PathGuards.isLinkOrReparse(attributes) || !attributes.isDirectory()) {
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
                long pause = Math.min(wait, REMOVE_WAIT_LIMIT_MILLIS - waited);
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

    private static boolean notPlainDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = readAttributesIfPresent(path);
        return attributes == null || !attributes.isDirectory() || PathGuards.isLinkOrReparse(attributes);
    }

    private static @Nullable BasicFileAttributes readAttributesIfPresent(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }
}
