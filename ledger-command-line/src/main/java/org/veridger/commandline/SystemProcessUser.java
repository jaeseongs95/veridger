// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.veridger.files.InstalledServices;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServiceRole;

/**
 * The account of this process (JDK ProcessHandle) resolved to a principal of the given file system, so it compares equal to file
 * owners, and the accounts of the services. Each program makes its bean: the one of the server names the accounts that the settings of the
 * installation give.
 */
@RequiredArgsConstructor
public class SystemProcessUser implements ProcessUser {

    private final InstalledServices installed;

    /** For a command without the settings of an installation: the services run as LocalService. */
    public static SystemProcessUser create() {
        return new SystemProcessUser(InstalledServices.localService());
    }

    @Override
    public UserPrincipal current(FileSystem fileSystem) throws IOException {
        if (ProcessAccount.name().isEmpty()) {
            throw new FailureException(ErrorCode.UNKNOWN_PROCESS_USER);
        }
        return ProcessAccount.principal(fileSystem);
    }

    @Override
    public Set<UserPrincipal> services(FileSystem fileSystem, Set<ServiceRole> roles) throws IOException {
        return installed.principals(fileSystem, roles);
    }
}
