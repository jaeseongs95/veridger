// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.secret;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;

import org.veridger.application.ServiceAccountProperties;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WindowsServiceAccount;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The account of this process (JDK ProcessHandle) resolved to a principal of the given file system, so it compares equal to file
 * owners, and the account of the services that the settings of the installation name.
 */
@Component
public class SystemProcessUser implements ProcessUser {

    private final WindowsServiceAccount serviceAccount;

    @Autowired
    SystemProcessUser(ServiceAccountProperties service) {
        this.serviceAccount = service.account();
    }

    /** For a command without the settings of an installation: the services run as the default account. */
    public SystemProcessUser() {
        this.serviceAccount = WindowsServiceAccount.LOCAL_SERVICE;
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
