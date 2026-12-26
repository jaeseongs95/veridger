// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The accounts that every Windows has and that the product means by a word and not by a name: the service account, the system and
 * the group of the administrators. The name of such an account depends on the display language of Windows (the group of the
 * administrators is {@code BUILTIN\Administrators} in English and has another name in German), its security identifier (SID) does
 * not (<a href="https://learn.microsoft.com/en-us/windows/win32/secauthz/well-known-sids">well-known SIDs</a>). So the product
 * holds the SID, and
 * {@link WellKnownAccounts} says what the host calls the account.
 */
@RequiredArgsConstructor
public enum WellKnownAccount {

    /** The predefined local account that the services run as by default (LocalService): no person's account, no password. */
    SERVICE("S-1-5-19"),
    /** The predefined local account that acts as the computer on the network (NetworkService). */
    NETWORK_SERVICE("S-1-5-20"),
    /** The local system (LocalSystem). */
    SYSTEM("S-1-5-18"),
    /** The built-in group of the administrators of the computer. */
    ADMINISTRATORS("S-1-5-32-544"),
    /** The built-in World group (Everyone). */
    EVERYONE("S-1-1-0"),
    /** The built-in Authenticated Users group. */
    AUTHENTICATED_USERS("S-1-5-11"),
    /** The built-in Users group. */
    USERS("S-1-5-32-545");

    /** The security identifier in its string form, the same on every Windows whatever its language. */
    @Getter
    private final String sid;
}
