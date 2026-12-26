// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The folders of this PC with the signing keys and the token of the server: the key folder, the folder of the hook in the home folder,
 * and the state folder of the program. No tool that an agent calls takes a file out of them or puts one into them.
 */
@Component
@RequiredArgsConstructor
public final class PrivateFolders {

    private final KeyStoreProperties settings;

    /**
     * Whether the path is one of these folders or in one, however it is spelled. A folder that is still missing is one of them too: the
     * program makes it when it needs it.
     *
     * @param path        an absolute path; what it names may be missing
     * @param stateFolder the state folder of this program
     */
    public boolean hold(Path path, Path stateFolder) throws IOException {
        for (Path folder : folders(stateFolder)) {
            if (isAtOrBelow(path, folder)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAtOrBelow(Path path, Path folder) throws IOException {
        Path there = folder;
        while (there != null && !Files.exists(there)) {
            there = there.getParent();
        }
        if (there == null) {
            return false;
        }
        Path missing = there.relativize(folder);
        for (Path above = path; above != null; above = above.getParent()) {
            if (Files.exists(above) && Files.isSameFile(there, above)
                    && (Objects.equals(there, folder) || above.relativize(path).normalize().startsWith(missing))) {
                return true;
            }
        }
        return false;
    }

    private List<Path> folders(Path stateFolder) {
        List<Path> folders = new ArrayList<>(List.of(stateFolder));
        for (KeyFolder named : List.of(settings.folder(),
                KeyFolder.of(settings.userHome(), KeyFolder.DEFAULT_IN_HOME.subList(0, 1)))) {
            if (named instanceof KeyFolder.Usable(Path directory)) {
                folders.add(directory);
            }
        }
        return folders;
    }
}
