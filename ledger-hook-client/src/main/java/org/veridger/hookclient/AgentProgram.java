// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.veridger.files.OwnedPath;
import org.veridger.files.PinnedDirectory;

/**
 * The copy of the light client and the resident program that the agents of this PC run as their MCP server,
 * {@code <home>/.veridger/agent/}. An agent runs it as long as it runs itself, and an open jar cannot be replaced on every file
 * system the product supports: run from the plugin folder it would block the update of the plugin. The path is the same for every
 * release, because it stands in the settings of the agents. A copy of an earlier release works with a program of a later one
 * ({@link SharedResident}), so one that is in use stays until a later start. The other way round is not promised: where the program
 * cannot be replaced, the client next to it stays as well.
 */
final class AgentProgram {

    private final ClientEnvironment environment;
    private final Path home;
    private final Path folder;

    /** @param home the home folder of the account, in which the copy is */
    AgentProgram(ClientEnvironment environment, Path home) {
        this.environment = environment;
        this.home = home;
        this.folder = home.resolve(".veridger").resolve("agent");
    }

    static AgentProgram of(ClientEnvironment environment) {
        return new AgentProgram(environment, environment.home());
    }

    /** The jar that an agent runs. */
    Path jar() {
        return folder.resolve(environment.clientJar().getFileName().toString());
    }

    /**
     * Makes the copy, or brings it to this release.
     *
     * @throws IOException if there is no copy afterwards, or if it is not the account's own
     */
    void install() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(folder, environment.userName());
        files.createDirectoriesBelow(home, folder);
        // the program first: the client is what an agent starts, and it finds the program next to it
        boolean programIsOfThisRelease = bring(environment.clientJar().resolveSibling(ResidentJar.FILE_NAME), files);
        if (programIsOfThisRelease || !Files.exists(jar(), LinkOption.NOFOLLOW_LINKS)) {
            bring(environment.clientJar(), files);
        }
    }

    /** Makes the copy of this file, or brings it to this release, and says whether it is of this release now. */
    private boolean bring(Path source, OwnerOnlyFiles files) throws IOException {
        Path copy = folder.resolve(source.getFileName().toString());
        boolean there = Files.exists(copy, LinkOption.NOFOLLOW_LINKS);
        if (there) {
            OwnedPath.require(copy);
        }
        return there && Files.mismatch(source, copy) < 0 || put(source, copy, files, there);
    }

    /** Brings the copy to this release if an agent has been given one. */
    void refresh() throws IOException {
        if (Files.exists(jar(), LinkOption.NOFOLLOW_LINKS)) {
            install();
        }
    }

    private static boolean put(Path source, Path copy, OwnerOnlyFiles files, boolean there) throws IOException {
        Path partial = PinnedDirectory.real(copy).resolveSibling(copy.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                + "-" + System.nanoTime());
        try {
            files.copyNew(source, partial);
            Files.move(partial, copy, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException inUse) {
            try {
                PinnedDirectory.discard(partial);
            } catch (IOException cleanup) {
                inUse.addSuppressed(cleanup);
            }
            if (!there) {
                throw inUse;
            }
            // an agent runs the copy of an earlier release, which goes on working; a later start replaces it
            return false;
        }
    }
}
