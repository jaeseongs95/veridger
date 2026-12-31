// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;
import org.veridger.files.ServicePrincipalAcl;

/**
 * Boundary to the account this process runs as; the owner of every secret path must be that account, and an owner
 * operation of the CLI (a key registration) is recorded in the audit trail under its name. It also names the account that the
 * services run as, which reads the secrets that this process stores for them.
 */
public interface ProcessUser {

    UserPrincipal current(FileSystem fileSystem) throws IOException;

    /** The account that the services run as on a file system with ACLs, the default one when nothing names another. */
    default UserPrincipal service(FileSystem fileSystem) throws IOException {
        return ServicePrincipalAcl.principal(fileSystem);
    }
}
