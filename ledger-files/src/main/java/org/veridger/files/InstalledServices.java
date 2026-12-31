// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.attribute.UserPrincipal;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The services of a Windows installation and the accounts they run as.
 *
 * @param account  the kind of account
 * @param instance the name of the installation, which names the virtual accounts; not read for the built-in accounts
 */
public record InstalledServices(WindowsServiceAccount account, String instance) {

    public InstalledServices {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(instance, "instance");
        if (account == WindowsServiceAccount.VIRTUAL_SERVICE && instance.isBlank()) {
            throw new IllegalArgumentException("virtual accounts are named after the services: the name of the installation is "
                    + "missing");
        }
    }

    /** Both services as the one default account. */
    public static InstalledServices localService() {
        return new InstalledServices(WindowsServiceAccount.LOCAL_SERVICE, "");
    }

    /** The name that the service control manager takes for the account of {@code role}. */
    public String logonName(ServiceRole role) {
        return account == WindowsServiceAccount.VIRTUAL_SERVICE ? "NT SERVICE\\" + role.serviceName(instance)
                : account.accountName();
    }

    /**
     * The accounts of {@code roles} on {@code fileSystem}, each once. A virtual account exists only once its service is
     * registered.
     */
    public Set<UserPrincipal> principals(FileSystem fileSystem, Collection<ServiceRole> roles) throws IOException {
        Set<UserPrincipal> principals = new LinkedHashSet<>();
        for (ServiceRole role : roles) {
            principals.add(principal(fileSystem, role));
        }
        return principals;
    }

    /** The account of {@code role} on {@code fileSystem}. */
    public UserPrincipal principal(FileSystem fileSystem, ServiceRole role) throws IOException {
        return principal(fileSystem, role, WellKnownAccounts.host());
    }

    /** As {@link #principal(FileSystem, ServiceRole)}, with the names of the well-known accounts that {@code names} gives. */
    public UserPrincipal principal(FileSystem fileSystem, ServiceRole role, WellKnownAccounts names) throws IOException {
        WellKnownAccount wellKnown = account.account();
        return wellKnown == null ? fileSystem.getUserPrincipalLookupService().lookupPrincipalByName(logonName(role))
                : ServicePrincipalAcl.principal(fileSystem, wellKnown, names);
    }
}
