// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Function;
import org.veridger.files.InstalledServices;

/** Gives the files of a Windows installation that is there to the accounts that its services are to run as. */
public interface ServiceAccess {

    /**
     * Writes, path by path, what the accounts of {@code layout} may do, and takes away what the other service accounts had. A
     * path is never open wider in between: each ACL is replaced in one call. A run that fails puts back what it had changed.
     *
     * @param layout the installation with the accounts that are to have the files
     * @param host   the file of a path of the installation
     * @param former the accounts that have the files now, for a file that is made after this call and put back with the rest
     * @return puts every path back as this call found it
     */
    AttachmentKeyRelocation.Reversal apply(DeployLayout layout, Function<String, Path> host, InstalledServices former)
            throws IOException;
}
