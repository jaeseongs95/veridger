// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WindowsServiceAccount;

/**
 * The account of this process (JDK ProcessHandle) resolved to a principal of the given file system, so it compares equal to file
 * owners, and the account of the services. Each program makes its bean: the one of the server names the account that the settings of the
 * installation give.
 */
@RequiredArgsConstructor
public class SystemProcessUser implements ProcessUser {

    private final WindowsServiceAccount serviceAccount;

    /** For a command without the settings of an installation: the services run as the default account. */
    public static SystemProcessUser create() {
        return new SystemProcessUser(WindowsServiceAccount.LOCAL_SERVICE);
    }

    @Override
    public UserPrincipal current(FileSystem fileSystem) throws IOException {
        if (ProcessAccount.name().isEmpty()) {
            throw new FailureException(ErrorCode.UNKNOWN_PROCESS_USER);
        }
        return ProcessAccount.principal(fileSystem);
    }

    @Override
    public UserPrincipal service(FileSystem fileSystem) throws IOException {
        return ServicePrincipalAcl.principal(fileSystem, serviceAccount);
    }
}
