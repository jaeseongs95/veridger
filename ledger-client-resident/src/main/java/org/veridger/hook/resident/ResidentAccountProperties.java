// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.veridger.files.ProcessAccount;

/**
 * Account setting for the resident hook state folder ({@code ledger.hook.user-name}): on file systems with ACLs, names
 * the owner-only principal for newly created resident state files. Defaults to {@link ProcessAccount#name()}.
 */
@ConfigurationProperties("ledger.hook")
public record ResidentAccountProperties(@Nullable String userName) {

    @Override
    public String userName() {
        return userName == null || userName.isBlank() ? ProcessAccount.name().orElse("") : userName;
    }
}
