// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.veridger.files.InstalledServices;
import org.veridger.files.WindowsServiceAccount;

/**
 * The accounts that the services of a Windows installation run as, which every process that makes a private file for them lets
 * read it: {@code ledger.service.account}, and for virtual accounts {@code ledger.service.name}, the name of the installation.
 * The installer renders them into {@code application.yaml} when the account is not LocalService; on a file system with POSIX
 * permissions the private files belong to the service user and this is not looked at.
 */
@ConfigurationProperties(prefix = "ledger.service")
public record ServiceAccountProperties(@DefaultValue("LOCAL_SERVICE") WindowsServiceAccount account,
        @DefaultValue("") String name) {

    public InstalledServices services() {
        return new InstalledServices(account, name);
    }
}
