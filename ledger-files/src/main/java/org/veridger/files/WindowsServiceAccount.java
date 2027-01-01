// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.util.Arrays;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The accounts that the two services can run as on Windows: those of the service control manager, which log on without a
 * password (<a href="https://learn.microsoft.com/en-us/windows/win32/api/winsvc/nf-winsvc-changeserviceconfigw">
 * ChangeServiceConfigW</a>, {@code lpPassword}). The installation has no way to be given the password of another account. A
 * virtual account ({@code NT SERVICE\<service>}) belongs to one service, so each service has an account of its own
 * ({@link InstalledServices}); a managed service account is an account of a domain that its administrator grants to the
 * computer first.
 */
@Getter
@RequiredArgsConstructor
public enum WindowsServiceAccount {

    /** The least privileges on the computer and no identity on the network. */
    LOCAL_SERVICE("NT AUTHORITY\\LocalService", WellKnownAccount.SERVICE),
    /** The privileges of {@link #LOCAL_SERVICE}, and the identity of the computer on the network. */
    NETWORK_SERVICE("NT AUTHORITY\\NetworkService", WellKnownAccount.NETWORK_SERVICE),
    /** The system itself, with every privilege on the computer. */
    LOCAL_SYSTEM("LocalSystem", WellKnownAccount.SYSTEM),
    /** An account of its own for each service; no identity of its own on the network. */
    VIRTUAL_SERVICE("virtual", null);

    /**
     * The name of the account in {@code --service-account}: what the service control manager takes, the same in every language
     * of Windows, or {@code virtual}.
     */
    private final String accountName;
    /** The account as the file system finds it, by its SID; null where the service names it. */
    private final @Nullable WellKnownAccount account;

    /** The account that {@code name} names in {@code --service-account}, in any case. */
    public static Optional<WindowsServiceAccount> named(String name) {
        return Arrays.stream(values()).filter(known -> known.accountName.equalsIgnoreCase(name)).findFirst();
    }
}
