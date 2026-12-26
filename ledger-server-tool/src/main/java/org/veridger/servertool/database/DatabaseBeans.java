// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

/**
 * The one answer of a command to a bean that is not there because no usable JDBC driver is registered ({@link
 * CliDatabaseCondition}): DRIVER_NOT_CONFIGURED. Every command that works on the ledger database asks for its door through
 * this, so none repeats the check.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DatabaseBeans {

    /**
     * The bean of the database configuration.
     *
     * @throws FailureException DRIVER_NOT_CONFIGURED when there is none
     */
    public static <T> T require(ObjectProvider<T> provider) {
        return provider.getIfAvailable(() -> {
            throw new FailureException(ServerErrorCode.DRIVER_NOT_CONFIGURED);
        });
    }
}
