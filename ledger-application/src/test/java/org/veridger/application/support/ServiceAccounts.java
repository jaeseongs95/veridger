// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.files.WindowsServiceAccount;

/** The account of the services as the tests name it by hand. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServiceAccounts {

    /** The account that the services run as when the settings name none. */
    public static final ServiceAccountProperties DEFAULT = new ServiceAccountProperties(WindowsServiceAccount.LOCAL_SERVICE, "");
}
