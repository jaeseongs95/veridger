// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.servertool.secret.SecretFolder;

/**
 * Where a path, as a platform writes it into the files it renders ({@code /etc/x} for systemd, {@code C:/ProgramData/x}
 * for WinSW), is on the host that runs the command. The syntax of those paths is the platform's own and belongs to its
 * {@link ServicePlatform}; the code that writes, copies or looks at the files of an installation asks it and holds no form of
 * any operating system.
 */
public interface HostPaths {

    /**
     * @param root the directory every path is put below (a test, or a staging directory), or null for the real path
     * @param path a path in the syntax of this platform
     * @return the path below {@code root}, or the path itself when there is no root
     * @throws org.veridger.commandline.UsageException INVALID_DEPLOY_VALUE naming {@code platform} when there is no root and the path
     *         is not an absolute path of this host (it is a path of the other platform)
     */
    Path hostPath(@Nullable Path root, String path);

    /**
     * The folders of the secrets of an installation on this host: the secret directory, the folder of each use
     * ({@link SecretFolder}) and the key folder of the attachments. The key folder is outside the settings folder, in no folder
     * that a process imports as a configuration tree.
     */
    default List<Path> secretFolders(DeployLayout layout, @Nullable Path root) {
        List<Path> folders = new ArrayList<>();
        folders.add(hostPath(root, layout.secretDirectory()));
        for (SecretFolder folder : SecretFolder.all()) {
            folders.add(hostPath(root, layout.secretFolder(folder)));
        }
        folders.add(hostPath(root, layout.attachmentKeyDirectory()));
        return List.copyOf(folders);
    }
}
