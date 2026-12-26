// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.veridger.files.OwnedPath;

/**
 * The copy of the light client and the resident program that the agents of this PC run as their MCP server,
 * {@code <home>/.veridger/agent/}. An agent runs it as long as it runs itself, and an open jar cannot be replaced on every file
 * system the product supports: run from the plugin folder it would block the update of the plugin. The path is the same for every
 * release, because it stands in the settings of the agents. A copy of an earlier release works with a program of a later one
 * ({@link SharedResident}), so one that is in use stays until a later start.
 */
final class AgentProgram {

    private static final String FOLDER = "agent";

    private final ClientEnvironment environment;
    private final Path folder;

    AgentProgram(ClientEnvironment environment) {
        this.environment = environment;
        this.folder = environment.home().resolve(".veridger").resolve(FOLDER);
    }

    /** The jar that an agent runs. */
    Path jar() {
        return folder.resolve(environment.clientJar().getFileName());
    }

    /**
     * Makes the copy, or brings it to this release.
     *
     * @throws IOException if there is no copy afterwards, or if it is not the account's own
     */
    void install() throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(folder, environment.userName());
        files.createDirectoriesBelow(environment.home(), folder);
        // the program first: the client is what an agent starts, and it finds the program next to it
        for (Path source : List.of(environment.clientJar().resolveSibling(ResidentJar.FILE_NAME), environment.clientJar())) {
            Path copy = folder.resolve(source.getFileName());
            boolean there = Files.exists(copy, LinkOption.NOFOLLOW_LINKS);
            if (there) {
                OwnedPath.require(copy);
            }
            if (!there || Files.mismatch(source, copy) >= 0) {
                put(source, copy, files, there);
            }
        }
    }

    /** Brings the copy to this release if an agent has been given one. */
    void refresh() throws IOException {
        if (Files.exists(jar(), LinkOption.NOFOLLOW_LINKS)) {
            install();
        }
    }

    private static void put(Path source, Path copy, OwnerOnlyFiles files, boolean there) throws IOException {
        Path partial = copy.resolveSibling(copy.getFileName() + ".tmp-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        try {
            files.writeNew(partial, Files.readAllBytes(source));
            Files.move(partial, copy, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException inUse) {
            Files.deleteIfExists(partial);
            if (!there) {
                throw inUse;
            }
            // an agent runs the copy of an earlier release, which goes on working; a later start replaces it
        }
    }
}
